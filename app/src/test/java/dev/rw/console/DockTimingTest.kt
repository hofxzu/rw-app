package dev.rw.console

import org.junit.Assert.*
import org.junit.Test

class DockTimingTest {
    @Test fun keepsFullCountersWhenDetailedWindowRollsOver() {
        val t=DockTiming();t.begin();t.tap(0)
        repeat(400){i->t.frame(i.toLong()*1_000_000,if(i<40)30_000_000 else 10_000_000,20_000_000,0,0,0,0)}
        val report=t.summary()
        assertTrue(report.contains("taps=1 frames=360 missed=0"))
        assertTrue(report.contains("all_frames=400 all_missed=40"))
    }
    @Test fun onlyTimingNearAnExplicitTapIsReported() {
        val t=DockTiming();t.begin();t.frame(1L,100L,20L,1L,1L,-1L,0)
        t.tap(1_000_000_000L)
        t.frame(999_999_999L,99_000_000L,16_000_000L,1L,1L,-1L,0)
        t.frame(1_010_000_000L,12_000_000L,16_000_000L,2_000_000L,4_000_000L,-1L,0)
        t.frame(1_040_000_000L,28_000_000L,16_000_000L,6_000_000L,9_000_000L,15_000_000L,1,7_000_000L,2_000_000L,3_000_000L,4_000_000L,1_000_000L)
        t.frame(1_610_000_000L,99_000_000L,16_000_000L,1L,1L,-1L,0)
        val report=t.summary()
        assertTrue(report.contains("taps=1 frames=2 missed=1 callbacks_dropped=1"));assertTrue(report.contains("max_total_ms=28.0"));assertTrue(report.contains("p95_deadline_ms=16.0 p95_delay_ms=7.0 p95_animation_ms=2.0 p95_sync_ms=3.0 p95_command_ms=4.0 p95_swap_ms=1.0"))
        t.begin();assertTrue(t.summary().contains("taps=0 frames=0"))
    }
}
