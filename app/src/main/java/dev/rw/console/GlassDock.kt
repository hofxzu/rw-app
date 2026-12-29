package dev.rw.console

import android.os.Build
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.flow.first
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.ceil

internal val DockGap=8.dp
internal val DockHeight=62.dp
internal val DockInset=staticCompositionLocalOf {0.dp}
@Composable internal fun screenPadding(top:Dp=16.dp)=PaddingValues(start=16.dp,end=16.dp,top=top,bottom=16.dp+DockInset.current)

@RequiresApi(33)
private fun glassRefraction(width:Float,height:Float,bend:Float,blur:android.graphics.RenderEffect):android.graphics.RenderEffect {
    // Capsule edge refraction in local pixels; the input is only the app's recorded page.
    val shader=RuntimeShader("""
        uniform shader content;
        uniform float2 bounds;
        uniform float bend;
        half4 main(float2 p) {
            float r = bounds.y * 0.5;
            float2 q = p - bounds * 0.5;
            float2 v = float2(sign(q.x) * max(abs(q.x) - max(bounds.x * 0.5 - r, 0.0), 0.0), q.y);
            float d = length(v);
            float rim = smoothstep(r * 0.52, r, d);
            float2 normal = v / max(d, 1.0);
            float2 samplePoint = clamp(p - normal * bend * rim * rim, float2(0.0), bounds - float2(1.0));
            return content.eval(samplePoint);
        }
    """.trimIndent())
    shader.setFloatUniform("bounds",width,height)
    shader.setFloatUniform("bend",bend)
    val lens=android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"content")
    return android.graphics.RenderEffect.createChainEffect(lens,blur)
}
@RequiresApi(31)
private fun frostEffect(width:Float,height:Float,radius:Float,bend:Float,refract:Boolean):RenderEffect {
    val blur=android.graphics.RenderEffect.createBlurEffect(radius,radius,Shader.TileMode.CLAMP)
    val effect=if(refract && Build.VERSION.SDK_INT>=33)runCatching {glassRefraction(width,height,bend,blur)}.getOrDefault(blur)else blur
    return effect.asComposeRenderEffect()
}

// Standard keeps the light glass material without a live backdrop texture.
internal enum class DockRenderMode(val wire:String,val glass:Boolean,val capture:Boolean,val liftedLens:Boolean) {
    STANDARD("standard",true,false,false),
    MAXIMUM("maximum",true,true,true),
    OFF("off",false,false,false);
    companion object {
        fun fromWire(value:String?)=entries.firstOrNull {it.wire==value} ?: STANDARD
    }
}

/** No bitmap readback, file capture or external content. The GPU only reuses current draw commands. */
@Composable internal fun BackdropPage(source:GraphicsLayer?,content:@Composable ()->Unit) {
    val modifier=Modifier.fillMaxSize().then(if(source==null)Modifier else Modifier.drawWithContent {
        source.record(size=IntSize(size.width.roundToInt(),size.height.roundToInt())) {
            this@drawWithContent.drawContent()
        }
        drawLayer(source)
    })
    Box(modifier.background(canvas)) { content() }
}

@Composable internal fun GlassDock(
    tabs:List<Screen>,icons:List<ImageVector>,labels:List<String>,selected:Int,weights:List<Float>,source:GraphicsLayer?,intended:Int,select:(Screen)->Unit,
    mode:DockRenderMode,modifier:Modifier=Modifier,activateSelected:Boolean=false
) {
    val compact=LocalDensity.current.fontScale>1.18f
    val dark=Dark.current
    val shape=RoundedCornerShape(50)
    val glass=if(mode.capture)rememberGraphicsLayer() else null
    val base=lerp(palette.surface,palette.primary,if(dark).075f else .04f)
    val rim=if(dark)Color.White else palette.onSurface
    // The base and inactive labels keep the original dock scheme.
    val accent=LocalAccent.current
    val pill=accent?.pill ?: activePillStops(dark)
    val pillAt=activePillPositions(dark)
    val pillInk=accent?.ink ?: activePillInk(dark)
    val pillRim=accent?.pillRim ?: activePillRim(dark)
    val inactive=muted
    val fallback=base.copy(alpha=.96f)
    val standardTint=base.copy(alpha=if(dark).84f else .86f)
    val tint=base.copy(alpha=if(dark).52f else .63f)
    val drawGlass=mode.capture && source!=null && Build.VERSION.SDK_INT>=31
    val motion=remember {FlDockMotion(intended)}
    val latestSelect by rememberUpdatedState(select)
    val latestSelected by rememberUpdatedState(selected)
    val latestIntended by rememberUpdatedState(intended)
    val latestActivateSelected by rememberUpdatedState(activateSelected)
    val haptic=LocalHapticFeedback.current
    val perf=LocalDockPerf.current
    var glowAt by remember {mutableStateOf(Offset.Zero)}
    LaunchedEffect(intended) {motion.rest(intended)}
    // Like upstream Ticker/SpringSimulation: one continuous elapsed-time clock, even across retargets.
    LaunchedEffect(motion) {
        while(true) {
            snapshotFlow {motion.running}.first {it}
            var previous:Long?=null
            do {
                val now=withFrameNanos {it}
                val scale=coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
                if(scale==0f)motion.snap()
                else motion.tick((previous?.let {(now-it)/1_000_000_000.0} ?: 0.0)/scale)
                previous=now
            } while(motion.running)
        }
    }
    Box(modifier.fillMaxWidth().padding(horizontal=21.dp).padding(bottom=DockGap)
        .height(DockHeight)
        .pointerInput(tabs,weights) {
            awaitEachGesture {
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                down.consume();perf?.tap()
                val layout=FlDockLayout.of(size.width.toDouble(),density.toDouble(),tabs.size)
                val tracker=VelocityTracker().apply {addPosition(down.uptimeMillis,down.position)}
                var current=layout.index(layout.position(down.position.x.toDouble()))
                var release=current
                var commit=false
                var cancelled=false
                var dragging=false
                glowAt=down.position
                motion.press(current)
                try {
                    while(true) {
                        val event=awaitPointerEvent(PointerEventPass.Initial)
                        val p=event.changes.firstOrNull {it.id==down.id} ?: break
                        if(p.isConsumed || event.changes.any {it.id!=down.id && it.pressed})cancelled=true
                        tracker.addPosition(p.uptimeMillis,p.position)
                        val dx=abs(p.position.x-down.position.x)
                        val dy=abs(p.position.y-down.position.y)
                        if(!dragging && dy>viewConfiguration.touchSlop && dy>dx)cancelled=true
                        if(!cancelled && dx>18.dp.toPx())dragging=true
                        if(!cancelled && dragging) {
                            glowAt=p.position
                            val position=layout.position(p.position.x.toDouble())
                            val overshoot=p.position.x-p.position.x.coerceIn(0f,size.width.toFloat())
                            motion.slide(position,flRubber(overshoot.toDouble(),minOf(size.width,size.height)*7.0/32.0))
                            val next=layout.index(position)
                            if(next!=current){current=next;haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)}
                        }
                        val up=p.changedToUp()
                        p.consume()
                        if(up) {
                            val inBounds=p.position.y in 0f..size.height.toFloat() || dragging && dy<size.height
                            commit=!cancelled && inBounds
                            release=if(dragging)layout.projected(motion.lens.target,current,tracker.calculateVelocity().x.toDouble()) else current
                            break
                        }
                        if(!p.pressed)break
                    }
                } finally {
                    motion.release(if(commit)release else latestIntended)
                    if(commit && (release!=latestSelected || release!=latestIntended || !dragging && latestActivateSelected))latestSelect(tabs[release])
                }
            }
        }
        .graphicsLayer {
            val swell=1.0+motion.swell.value*minOf(.25,16.dp.toPx()/size.width.coerceAtLeast(1f).toDouble())
            scaleX=(swell*(1+abs(motion.stretch.value)/size.width.coerceAtLeast(1f)*.5)).toFloat()
            scaleY=swell.toFloat()
            translationX=motion.stretch.value.toFloat()
            clip=false
        }
        .testTag("glass-dock")) {
        // Keep the expensive backdrop independent of the moving foreground lens.
        Box(Modifier.matchParentSize().shadow(8.dp,shape,clip=false).clip(shape).graphicsLayer().drawWithCache {
            // Maximum alone requires a source texture and blur/refraction shader.
            val crop=IntSize(ceil(size.width/3f).toInt().coerceAtLeast(1),ceil(size.height/3f).toInt().coerceAtLeast(1))
            val sx=crop.width/size.width.coerceAtLeast(1f)
            val sy=crop.height/size.height.coerceAtLeast(1f)
            val blur=if(drawGlass && size.width>0 && size.height>0)
                runCatching {frostEffect(crop.width.toFloat(),crop.height.toFloat(),10.dp.toPx()*sx,6.dp.toPx()*sx,true)}.getOrNull() else null
            glass?.renderEffect=blur
            val shine=Brush.verticalGradient(listOf(rim.copy(alpha=if(dark).10f else .05f),Color.Transparent,rim.copy(alpha=if(dark).025f else .02f)))
            onDrawWithContent {
                val src=source
                if(glass!=null && blur!=null && src!=null && src.size.width>0 && src.size.height>0) {
                    val left=(src.size.width-size.width)/2f
                    val top=src.size.height-size.height-DockGap.toPx()
                    glass.record(size=crop) {
                        scale(sx,sy,pivot=Offset.Zero) {translate(-left,-top) {drawLayer(src)}}
                    }

                    scale(1f/sx,1f/sy,pivot=Offset.Zero) {drawLayer(glass)}
                    drawRect(tint)
                } else drawRect(when(mode){
                    DockRenderMode.STANDARD->standardTint
                    DockRenderMode.MAXIMUM->fallback
                    DockRenderMode.OFF->base
                })
                if(mode.glass)drawRect(shine)
                drawContent()
            }
        }.border(1.dp,Brush.verticalGradient(listOf(rim.copy(alpha=if(dark).28f else .20f),rim.copy(alpha=.07f),rim.copy(alpha=.20f))),shape))
        // A separate light overlay does not trigger a new backdrop capture.
        if(mode.glass)Spacer(Modifier.matchParentSize().clip(shape).graphicsLayer().drawWithContent {
            val intensity=(.06*motion.glow.value*motion.glow.value).toFloat().coerceIn(0f,.12f)
            if(intensity>0f)drawRect(Brush.radialGradient(listOf(rim.copy(alpha=intensity),rim.copy(alpha=intensity*.7f),Color.Transparent),
                center=glowAt,radius=28.dp.toPx()*(1f+3f*motion.spread.value.toFloat()).coerceAtLeast(.1f)))
            drawContent()
        })
        BoxWithConstraints(Modifier.matchParentSize(),contentAlignment=Alignment.Center) {
            val d=LocalDensity.current
            val dockWidth=with(d){maxWidth.toPx()}.toDouble()
            val layout=FlDockLayout.of(dockWidth,d.density.toDouble(),tabs.size)
            val lensWidth=with(d){layout.lens.toFloat().toDp()}
            val lensHeight=(maxHeight-8.dp).coerceAtLeast(1.dp)
            val inset=with(d){layout.origin.toFloat().toDp()}
            Box(Modifier.size(lensWidth,lensHeight).graphicsLayer {
                val raised=motion.lift.value.coerceIn(0.0,1.0)
                val stretch=motion.jelly.value
                val growth=16.dp.toPx()*raised
                val w=(size.width+growth)*(1+stretch)
                val h=(size.height+growth)*(1-stretch*1.4)
                scaleX=(w/size.width.coerceAtLeast(1f)).toFloat()
                scaleY=(h/size.height.coerceAtLeast(1f)).toFloat()
                translationX=(layout.center(motion.lens.value)-dockWidth/2).toFloat()
                clip=false
            }.testTag("dock-lens")) {
                Spacer(Modifier.matchParentSize().graphicsLayer {compositingStrategy=CompositingStrategy.ModulateAlpha;alpha=if(mode.liftedLens)(1-motion.lift.value.coerceIn(0.0,1.0)).toFloat() else 1f}.drawWithCache {
                    val body=if(mode.glass)Brush.verticalGradient(*pill.zip(pillAt).map {(color,at) -> at to color.copy(alpha=.94f)}.toTypedArray())
                        else SolidColor(pill[minOf(1,pill.lastIndex)].copy(alpha=.94f))
                    val edge=Brush.verticalGradient(listOf(pillRim.copy(alpha=.65f),pillRim.copy(alpha=.25f),pillRim.copy(alpha=.55f)))
                    val radius=CornerRadius(size.height/2f)
                    onDrawBehind {drawRoundRect(body,cornerRadius=radius);drawRoundRect(edge,cornerRadius=radius,style=Stroke(.8.dp.toPx()))}
                })
                if(mode.liftedLens)Spacer(Modifier.matchParentSize().graphicsLayer {compositingStrategy=CompositingStrategy.ModulateAlpha;alpha=motion.lift.value.coerceIn(0.0,1.0).toFloat()}.drawWithCache {
                    val body=Brush.verticalGradient(listOf(pillRim.copy(alpha=if(dark).30f else .62f),pill[0].copy(alpha=.19f),pillRim.copy(alpha=if(dark).09f else .24f)))
                    val edge=Brush.verticalGradient(listOf(pillRim.copy(alpha=.64f),pillRim.copy(alpha=.16f),pillRim.copy(alpha=.40f)))
                    val radius=CornerRadius(size.height/2f)
                    onDrawBehind {drawRoundRect(body,cornerRadius=radius);drawRoundRect(edge,cornerRadius=radius,style=Stroke(1.dp.toPx()))}
                })
            }
            Row(Modifier.fillMaxSize().padding(horizontal=inset)) {
                tabs.forEachIndexed { index,tab ->
                    val active=index==selected
                    Box(Modifier.weight(1f).fillMaxHeight().clickable(interactionSource=null,indication=null) {if(index!=selected || index!=intended || activateSelected) {motion.rest(index);select(tab)}}
                        .testTag("tab-$tab").semantics(mergeDescendants=true) {this.selected=active;role=Role.Tab},contentAlignment=Alignment.Center) {
                        DockLabel(icons[index],labels[index],compact,inactive,Modifier.fillMaxWidth())
                        DockLabel(icons[index],labels[index],compact,pillInk,Modifier.fillMaxWidth().clearAndSetSemantics {}.graphicsLayer {
                            // Non-overlapping icon and label need no offscreen alpha texture.
                            compositingStrategy=CompositingStrategy.ModulateAlpha
                            alpha=(1-abs(motion.lens.value-index)).coerceIn(0.0,1.0).toFloat()
                        })
                    }
                }
            }
        }
    }
}

@Composable private fun DockLabel(icon:ImageVector,label:String,compact:Boolean,color:Color,modifier:Modifier) {
    Column(modifier,verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
        Icon(icon,if(compact)label else null,tint=color,modifier=Modifier.size(28.dp))
        if(!compact)Text(label,color=color,style=MaterialTheme.typography.labelSmall.copy(fontSize=9.5.sp),
            modifier=Modifier.padding(start=2.dp,top=2.dp,end=2.dp),maxLines=1,overflow=TextOverflow.Ellipsis)
    }
}
