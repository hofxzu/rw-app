package dev.rw.console

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.*
import java.util.Locale
import kotlin.math.ceil

/** Opt-in, in-memory timings only. No account IDs, URL, device identifiers, or network. */
internal class DockTiming {
    private data class Frame(val total:Long,val deadline:Long,val layout:Long,val draw:Long,val gpu:Long,
        val delay:Long,val animation:Long,val sync:Long,val command:Long,val swap:Long)
    private val frames=ArrayDeque<Frame>()
    private val tapTimes=ArrayDeque<Long>()
    private var taps=0
    private var dropped=0
    private var totalFrames=0
    private var totalMissed=0
    @Synchronized fun begin() {frames.clear();tapTimes.clear();taps=0;dropped=0;totalFrames=0;totalMissed=0}
    @Synchronized fun tap(now:Long) {if(tapTimes.size>=24)tapTimes.removeFirst();tapTimes.addLast(now);taps++}
    @Synchronized fun frame(start:Long,total:Long,deadline:Long,layout:Long,draw:Long,gpu:Long,drop:Int,
        delay:Long=-1,animation:Long=-1,sync:Long=-1,command:Long=-1,swap:Long=-1) {
        if(total<0L || tapTimes.none {start>=it && start-it<=600_000_000L})return
        totalFrames++
        if(deadline>0 && total>deadline)totalMissed++
        if(frames.size>=360)frames.removeFirst()
        frames.addLast(Frame(total,deadline,layout,draw,gpu,delay,animation,sync,command,swap))
        dropped+=drop.coerceAtLeast(0)
    }
    @Synchronized fun summary():String {
        fun ms(ns:Long)=String.format(Locale.ROOT,"%.1f",ns/1_000_000.0)
        fun p95(select:(Frame)->Long):String {
            val sorted=frames.map(select).filter {it>=0}.sorted()
            return if(sorted.isEmpty())"n/a" else ms(sorted[(ceil(sorted.size*.95).toInt()-1).coerceAtLeast(0)])
        }
        val missed=frames.count{it.deadline>0 && it.total>it.deadline}
        return "RW App dock frame timings · ${BuildConfig.VERSION_NAME}\ntaps=$taps frames=${frames.size} missed=$missed callbacks_dropped=$dropped\n"+
            "p95_total_ms=${p95 {it.total}} p95_layout_ms=${p95 {it.layout}} p95_draw_ms=${p95 {it.draw}} p95_gpu_ms=${p95 {it.gpu}}\n"+
            "p95_deadline_ms=${p95 {it.deadline}} p95_delay_ms=${p95 {it.delay}} p95_animation_ms=${p95 {it.animation}} p95_sync_ms=${p95 {it.sync}} p95_command_ms=${p95 {it.command}} p95_swap_ms=${p95 {it.swap}}\n"+
            "max_total_ms=${frames.maxOfOrNull{it.total}?.let(::ms) ?: "n/a"}\n"+
            "all_frames=$totalFrames all_missed=$totalMissed"
    }
}
internal val LocalDockPerf=staticCompositionLocalOf<DockPerf?> {null}

internal class DockPerf(private val window:Window) {
    private val timing=DockTiming()
    private var thread:HandlerThread?=null
    private var listener:Window.OnFrameMetricsAvailableListener?=null
    private var measuredMode=DockRenderMode.STANDARD
    var active by mutableStateOf(false)
        private set
    var report by mutableStateOf("")
        private set
    fun start(mode:DockRenderMode):Boolean {
        if(active)return true
        timing.begin()
        measuredMode=mode
        report=""
        val h=HandlerThread("dock-frame-timings").also {it.start()}
        val fallback=(1_000_000_000.0/(window.decorView.display?.refreshRate?.takeIf{it>0f} ?: 60f)).toLong()
        val l=Window.OnFrameMetricsAvailableListener {_,metric,dropped ->
            val deadline=if(Build.VERSION.SDK_INT>=31)metric.getMetric(FrameMetrics.DEADLINE).takeIf{it>0L} ?: fallback else fallback
            val gpu=if(Build.VERSION.SDK_INT>=31)metric.getMetric(FrameMetrics.GPU_DURATION) else -1L
            timing.frame(metric.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),metric.getMetric(FrameMetrics.TOTAL_DURATION),deadline,
                metric.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),metric.getMetric(FrameMetrics.DRAW_DURATION),gpu,dropped,
                metric.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION),metric.getMetric(FrameMetrics.ANIMATION_DURATION),
                metric.getMetric(FrameMetrics.SYNC_DURATION),metric.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION),
                metric.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION))
        }
        return try {
            window.addOnFrameMetricsAvailableListener(l,Handler(h.looper));thread=h;listener=l;active=true;true
        } catch(_:RuntimeException) {h.quitSafely();false}
    }
    fun tap() {if(active)timing.tap(System.nanoTime())}
    fun stop():String {
        listener?.let {window.removeOnFrameMetricsAvailableListener(it)};listener=null
        thread?.quitSafely();thread=null;active=false
        report=timing.summary()+"\nrender_mode="+measuredMode.wire
        return report
    }
}
