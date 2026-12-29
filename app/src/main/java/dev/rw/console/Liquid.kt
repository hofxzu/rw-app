package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*

// The approved reference has a calm canvas and no decorative wave: the material carries the depth.
private class Scene(val glass:Boolean,val list:LazyListState?)
private val LocalScene=staticCompositionLocalOf<Scene?> { null }
@Composable internal fun pageScroll()=LocalScene.current?.list ?: rememberLazyListState()

@Composable
internal fun GlassPage(
    mode:DockRenderMode,scroll:LazyListState?=null,
    modifier:Modifier=Modifier,horizontalAlignment:Alignment.Horizontal=Alignment.Start,
    content:@Composable ColumnScope.()->Unit
) {
    val scene=remember(mode.glass,scroll){Scene(mode.glass,scroll)}
    CompositionLocalProvider(LocalScene provides scene) {
        Column(modifier.fillMaxSize(),horizontalAlignment=horizontalAlignment,content=content)
    }
}

@Composable
internal fun Lens(modifier:Modifier=Modifier,curve:Dp=28.dp,accent:Boolean=false,profile:Boolean=false,amethyst:Boolean=false,content:@Composable BoxScope.()->Unit) {
    val glass=LocalScene.current?.glass!=false
    val dark=Dark.current
    val shape=RoundedCornerShape(curve)
    val custom=LocalAccent.current
    val backing=if(dark && !Oled.current)Color(0xFF181525) else palette.background
    val shade=if(dark)Color.Black else custom?.shadow ?: Color(0xFF644497)
    val edge=custom?.shadow?.copy(alpha=29/255f) ?: Color(0x1D542F86)
    val glint=if(accent)custom?.glint ?: Color.White else Color.White
    Box(modifier
        .shadow(10.dp,shape,clip=false,ambientColor=shade.copy(alpha=.35f),spotColor=shade.copy(alpha=.40f))
        .clip(shape).drawWithCache {
            val radius=minOf(curve.toPx(),size.minDimension*.5f)
            val width=.75.dp.toPx()
            val inset=Offset(width*.5f,width*.5f)
            val bounds=Size((size.width-width).coerceAtLeast(0f),(size.height-width).coerceAtLeast(0f))
            val inner=CornerRadius((radius-width*.5f).coerceAtLeast(0f))
            // Amethyst is a deep translucent material, not a tint over the page.
            val stops=custom?.stops ?: amethystStops(dark)
            val positions=amethystPositions(dark)
            val sheet=amethystSheet(dark)
            val fill=when {
                accent -> Brush.verticalGradient(custom?.button ?: listOf(Color(0xE88E56F0),Color(0xE95C2BC6)))
                amethyst -> Brush.linearGradient(*stops.zip(positions).map {(color,at) -> at to color.copy(alpha=sheet)}.toTypedArray(),
                    start=Offset.Zero,end=Offset(size.width,size.height))
                else -> null
            }
            val wash=when {
                accent -> Brush.linearGradient(listOf(glint.copy(alpha=accentSheen(dark)),Color.Transparent),
                    start=Offset.Zero,end=Offset(size.width*.72f,size.height*.62f))
                amethyst -> Brush.linearGradient(listOf(glint.copy(alpha=amethystSheen(dark)),Color.Transparent),
                    start=Offset.Zero,end=Offset(size.width*.72f,size.height*.62f))
                dark -> Brush.linearGradient(listOf(Color(0x2AF9F9FF),Color(0x0FF4F5FF),Color(0x16EBEDFF)))
                else -> Brush.linearGradient(listOf(Color(0xADFFFFFF),Color(0x5AFFFFFF),Color(0x56FAF9FF)))
            }
            // build68: optical depth inside the glass (lit core, darker bottom, inner bevel) instead of an opaque slab.
            val core=Brush.radialGradient(listOf((custom?.rim ?: amethystCore(dark)).copy(alpha=if(dark).26f else .45f),Color.Transparent),
                center=Offset(size.width*.56f,size.height*.30f),radius=maxOf(size.width,size.height)*.72f)
            val depth=Brush.verticalGradient(0f to Color.Transparent,.58f to Color.Transparent,
                1f to Color.Black.copy(alpha=if(dark).22f else .06f))
            val bevelInset=width*2.2f
            val bevelBounds=Size((size.width-bevelInset*2).coerceAtLeast(0f),(size.height-bevelInset*2).coerceAtLeast(0f))
            val glassRim=custom?.rim ?: amethystRim(dark)
            val bevel=Brush.linearGradient(listOf(glint.copy(alpha=if(dark).26f else .70f),Color.Transparent,
                Color.Transparent,glassRim.copy(alpha=if(dark).22f else .45f)),
                start=Offset.Zero,end=Offset(size.width,size.height))
            val rim=if(amethyst)glassRim else glint
            val line=if(amethyst)Brush.linearGradient(0f to rim.copy(alpha=.72f),.5f to rim.copy(alpha=.14f),
                    1f to rim.copy(alpha=.46f),end=Offset(size.width,size.height))
                else Brush.linearGradient(0f to glint.copy(.8f),.30f to glint.copy(.1f),
                    .64f to glint.copy(if(dark).075f else .42f),1f to glint.copy(.64f),end=Offset(size.width,size.height))
            onDrawWithContent {
                if(!glass) {
                    drawRect(if(accent)custom?.button?.last()?.copy(alpha=1f) ?: Color(0xFF6731B7) else backing)
                    drawContent()
                    return@onDrawWithContent
                }
                if(fill!=null)drawRoundRect(fill,cornerRadius=CornerRadius(radius)) else drawRect(backing)
                if(profile && !amethyst)drawRect(if(dark)Color(0x41201239) else Color(0x44FFFFFF))
                drawRoundRect(wash,cornerRadius=CornerRadius(radius))
                if(amethyst) {
                    drawRoundRect(core,cornerRadius=CornerRadius(radius))
                    drawRoundRect(depth,cornerRadius=CornerRadius(radius))
                }
                if(!dark)drawRoundRect(edge,cornerRadius=CornerRadius(radius),style=Stroke(width*3.5f))
                if(amethyst)drawRoundRect(bevel,Offset(bevelInset,bevelInset),bevelBounds,
                    CornerRadius((radius-bevelInset).coerceAtLeast(0f)),style=Stroke(width*1.1f))
                drawRoundRect(line,inset,bounds,inner,style=Stroke(width))
                drawContent()
            }
        },content=content)
}

@Composable internal fun FocusPanel(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    Box(modifier.fillMaxWidth().neutralGlass(26.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
    }
}
