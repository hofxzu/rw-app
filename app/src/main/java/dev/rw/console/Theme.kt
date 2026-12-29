package dev.rw.console

import androidx.compose.foundation.background
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

private val graphite=Color(0xFF151319)
private val Night = darkColorScheme(
    primary=Color(0xFFBA8AFE),onPrimary=Color(0xFF21112F),
    primaryContainer=Color(0xFF432671),onPrimaryContainer=Color(0xFFE9D9FF),
    secondary=Color(0xFFD1ABFF),tertiary=Color(0xFF49DBAC),
    background=graphite,onBackground=Color(0xFFF8F6FF),surfaceContainerLowest=graphite,surfaceDim=graphite,
    surface=Color(0xFF211C30),onSurface=Color(0xFFF3EDF9),
    surfaceVariant=Color(0xFF2C2440),onSurfaceVariant=Color(0xFFC5B9D2),
    surfaceContainer=Color(0xFF251E35),surfaceContainerHigh=Color(0xFF342747),
    outline=Color(0xFF75618E),outlineVariant=Color(0xFF43354F),
    error=Color(0xFFFF8383),onError=Color(0xFF3B141C),errorContainer=Color(0xFF4A242C),onErrorContainer=Color(0xFFFFCFD1)
)
private val OledNight = Night.copy(
    background=Color.Black,surface=Color(0xFF0B0A0E),surfaceVariant=Color(0xFF17131D),
    surfaceContainer=Color(0xFF100D14),surfaceContainerLow=Color(0xFF0A090D),
    surfaceContainerLowest=Color.Black,surfaceContainerHigh=Color(0xFF1B1525),
    surfaceContainerHighest=Color(0xFF271E33),surfaceDim=Color.Black,surfaceBright=Color(0xFF251E2F),
    outline=Color(0xFF6D5B83),outlineVariant=Color(0xFF31283A)
)
private val Day = lightColorScheme(
    primary=Color(0xFF6731B7),onPrimary=Color.White,
    primaryContainer=Color(0xFFE9DAFF),onPrimaryContainer=Color(0xFF32175D),
    secondary=Color(0xFF7543AE),tertiary=Color(0xFF087457),
    background=Color(0xFFF5F0FA),onBackground=Color(0xFF282136),
    surface=Color.White,onSurface=Color(0xFF2C2437),
    surfaceVariant=Color(0xFFF0E8F8),onSurfaceVariant=Color(0xFF615371),
    surfaceContainer=Color.White,surfaceContainerHigh=Color(0xFFEEE5F6),
    outline=Color(0xFF9785A9),outlineVariant=Color(0xFFDBCEE6),
    error=Color(0xFFB22236),onError=Color.White,errorContainer=Color(0xFFFFD8E0),onErrorContainer=Color(0xFF791C37)
)
val Ru = staticCompositionLocalOf { false }
val Dark = staticCompositionLocalOf { true }
internal val Oled = staticCompositionLocalOf { false }
internal fun appearanceScheme(mode:Appearance,systemDark:Boolean):ColorScheme=when(mode) {
    Appearance.SYSTEM -> if(systemDark)Night else Day
    Appearance.DARK -> Night
    Appearance.OLED -> OledNight
    Appearance.LIGHT -> Day
}
@Composable fun tr(ru: String,en: String) = if(Ru.current) ru else en
val palette @Composable get() = MaterialTheme.colorScheme
val canvas @Composable get() = canvasColor(Dark.current,Oled.current)
val muted @Composable get() = palette.onSurfaceVariant
val green @Composable get() = palette.tertiary
internal fun statusAmber(dark:Boolean) = if(dark) Color(0xFFF2B65E) else Color(0xFF8C5109)
val amber @Composable get() = statusAmber(Dark.current)
val violet @Composable get() = palette.primary
internal val chartColor @Composable get()=appearanceScheme(Appearance.SYSTEM,Dark.current).primary
val mono = FontFamily.Monospace
val radius = RoundedCornerShape(16.dp)
val gap = 12.dp

// Approved glass material (build67): calm canvas, deep amethyst hero card and dock pill.
// Kept out of the Night/OledNight/Day schemes so the dock and panels keep their stable colours.
internal fun canvasColor(dark:Boolean,oled:Boolean)=when {
    oled -> Color.Black
    dark -> graphite
    else -> Color(0xFFF5F0FA)
}
internal fun amethystStops(dark:Boolean)=if(dark)
    listOf(Color(0xFF43206F),Color(0xFF2E1053),Color(0xFF250E43),Color(0xFF3B1467))
else listOf(Color(0xFFF3ECFD),Color(0xFFE7DAFF),Color(0xFFDECCFA))
// Position lists always match their stop lists, so a theme with fewer colours never indexes past the end.
internal fun amethystPositions(dark:Boolean)=if(dark)listOf(0f,.35f,.62f,1f) else listOf(0f,.5f,1f)
internal fun activePillPositions(dark:Boolean)=if(dark)listOf(0f,.5f,1f) else listOf(0f,1f)
internal fun amethystRim(dark:Boolean)=if(dark)Color(0xFFD9C9F2) else Color(0xFFB79BE0)
// build68: the same amethyst tone, translucent so the material reads as glass instead of a solid fill.
internal fun amethystSheet(dark:Boolean)=if(dark).72f else .78f
internal fun amethystCore(dark:Boolean)=if(dark)Color(0xFF9A6BEA) else Color.White
// build68 review: accent buttons keep the exact build67 sheen; only the amethyst card uses the build68 one.
internal fun accentSheen(dark:Boolean)=if(dark).10f else .38f
internal fun amethystSheen(dark:Boolean)=if(dark).14f else .32f
internal fun blendOver(top:Color,alpha:Float,bottom:Color)=Color(
    red=top.red*alpha+bottom.red*(1-alpha),green=top.green*alpha+bottom.green*(1-alpha),
    blue=top.blue*alpha+bottom.blue*(1-alpha),alpha=1f)
internal fun activePillStops(dark:Boolean)=if(dark)
    listOf(Color(0xFF351060),Color(0xFF2B0D50),Color(0xFF37105D))
else listOf(Color(0xFFE6D6FF),Color(0xFFD4BEF8))
internal fun activePillInk(dark:Boolean)=if(dark)Color(0xFFEFE6FF) else Color(0xFF2B1047)
internal fun activePillRim(dark:Boolean)=if(dark)Color(0xFFC49BFF) else Color(0xFF8B6CBE)

// The dock keeps its original colours and variable Montserrat metrics.
private val dockScheme @Composable get() = appearanceScheme(
    if(Oled.current)Appearance.OLED else Appearance.SYSTEM,Dark.current)

@Composable fun PanelTheme(mode:Appearance,russian:Boolean,accentRgb:Int?=null,content:@Composable ()->Unit) {
    val isDark=mode==Appearance.DARK || mode==Appearance.OLED ||
        (mode==Appearance.SYSTEM && isSystemInDarkTheme())
    val accent=remember(accentRgb,isDark) { accentRgb?.let { AccentPalette(it,isDark) } }
    val base=appearanceScheme(mode,isDark)
    val colors=remember(base,accent) { accent?.scheme(base) ?: base }
    CompositionLocalProvider(Ru provides russian,Dark provides isDark,Oled provides (mode==Appearance.OLED),
        LocalAccent provides accent) {
        ConsoleTheme(colors,content)
    }
}

@Composable internal fun DockTheme(content:@Composable ()->Unit)=ConsoleTheme(dockScheme,content)

@OptIn(ExperimentalTextApi::class)
@Composable
private fun ConsoleTheme(scheme:ColorScheme,content:@Composable ()->Unit) {
    val family = remember {
        FontFamily(*listOf(400,500,600,700,800).map { weight ->
            Font(R.font.montserrat, FontWeight(weight),
                variationSettings=FontVariation.Settings(FontVariation.weight(weight)))
        }.toTypedArray())
    }
    val type=remember(family) {
        fun style(size: Int,height: Int,weight: Int=500) =
        TextStyle(fontFamily=family,fontWeight=FontWeight(weight),fontSize=size.sp,lineHeight=height.sp)
        Typography(
        headlineMedium=style(25,33,700),headlineSmall=style(22,29,700),
        titleLarge=style(20,27,700),titleMedium=style(15,20,600),titleSmall=style(14,20,600),
        bodyLarge=style(16,23),bodyMedium=style(14,21),bodySmall=style(12,17),
        labelLarge=style(14,20,600),labelMedium=style(12,17,600),labelSmall=style(11,14,600)
        )
    }
    MaterialTheme(colorScheme=scheme,typography=type,shapes=Shapes(
        small=RoundedCornerShape(8.dp),medium=RoundedCornerShape(16.dp),large=RoundedCornerShape(16.dp)),content=content)
}

private fun glyph(name: String,d: String) = ImageVector.Builder(name,24.dp,24.dp,24f,24f).apply {
    addPath(pathData=PathParser().parsePathString(d).toNodes(),
        stroke=SolidColor(Color.Black),strokeLineWidth=1.8f,
        strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
}.build()

object Marks {
    val People by lazy { glyph("Users","M3 20v-1a5 5 0 0 1 5 -5h2a5 5 0 0 1 5 5v1M9 10a3.5 3.5 0 1 1 0 -7a3.5 3.5 0 1 1 0 7M16 4a3.5 3.5 0 0 1 0 6M18 14a5 5 0 0 1 3 5v1") }
    val Nodes by lazy { glyph("Nodes","M5 3h14q2 0 2 2v3q0 2 -2 2H5q-2 0 -2 -2V5q0 -2 2 -2ZM5 14h14q2 0 2 2v3q0 2 -2 2H5q-2 0 -2 -2v-3q0 -2 2 -2ZM7 6.5h1M7 17.5h1") }
    val Pulse by lazy { glyph("Pulse","M2 12h5l3 -9l4 18l3 -9h5") }
    val Grid by lazy { glyph("Overview","M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z") }
    val More by lazy { glyph("More","M5 11a1 1 0 1 0 0 2a1 1 0 1 0 0 -2M12 11a1 1 0 1 0 0 2a1 1 0 1 0 0 -2M19 11a1 1 0 1 0 0 2a1 1 0 1 0 0 -2") }
    val Transfer by lazy { glyph("Traffic","M7 3v18m-4 -4l4 4l4 -4M17 21V3m-4 4l4 -4l4 4") }
    val Filter by lazy { glyph("Filters","M3 7h3m5 0h10M3 17h10m5 0h3M8.5 4.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0 -5M15.5 14.5a2.5 2.5 0 1 0 0 5a2.5 2.5 0 1 0 0 -5") }
    val Globe by lazy { glyph("Browser","M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0 -20M2 12h20M12 2C7 7 7 17 12 22C17 17 17 7 12 2Z") }
    val Out by lazy { glyph("Open externally","M14 3h7v7M21 3L11 13M10 5H5q-2 0 -2 2v12q0 2 2 2h12q2 0 2 -2v-5") }
    val Clock by lazy { glyph("Clock","M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0 -20M12 7v5l3 2") }
    val Chip by lazy { glyph("System","M5 5h14v14H5zM9 9h6v6H9zM9 2v3m6 -3v3M9 19v3m6 -3v3M2 9h3m-3 6h3M19 9h3m-3 6h3") }
    val Shield by lazy { glyph("Protected","M12 2L3 6v5q1 7 9 11q8 -4 9 -11V6ZM8 12l3 3l5 -6") }
    val Copy by lazy { glyph("Copy","M9 9h11v11H9zM5 15H4a2 2 0 0 1 -2 -2V4a2 2 0 0 1 2 -2h9a2 2 0 0 1 2 2v1") }
}

internal val quietLine @Composable get()=palette.onSurface.copy(alpha=if(Dark.current).10f else .12f)
internal val glassInk @Composable get()=LocalAccent.current?.ink ?: if(Dark.current)Color(0xFFF0EAFD) else Color(0xFF382855)

// Share the hero hues. The quieter sheet lets the page canvas show through.
internal fun neutralStops(dark:Boolean,accent:AccentPalette?=null)=(accent?.stops ?: amethystStops(dark))
    .map { it.copy(alpha=if(dark).46f else .36f) }
internal fun neutralWash(dark:Boolean,accent:AccentPalette?=null):List<Color> {
    val light=if(dark)accent?.rim ?: amethystRim(true) else Color.White
    return if(dark)listOf(light.copy(.085f),light.copy(.012f),light.copy(.036f))
        else listOf(light.copy(.63f),light.copy(.20f),light.copy(.13f))
}

// The standard light container is too dark for the green online label.
internal fun selectionFill(dark:Boolean,container:Color)=
    if(dark)container else blendOver(Color.White,.24f,container)

@Composable internal fun Modifier.neutralGlass(curve:Dp,selected:Boolean=false,lift:Boolean=true):Modifier {
    val dark=Dark.current
    val accent=LocalAccent.current
    val shade=if(dark)Color.Black else accent?.shadow ?: Color(0xFF644497)
    val edge=accent?.shadow?.copy(alpha=29/255f) ?: Color(0x1D542F86)
    val glint=accent?.rim ?: amethystRim(dark)
    val selection=selectionFill(dark,palette.primaryContainer)
    val tint by animateColorAsState(if(selected)selection else selection.copy(alpha=0f),
        tween(QUICK_MOTION),label="surface selection")
    val shape=RoundedCornerShape(curve)
    val base=if(lift) shadow(10.dp,shape,clip=false,
        ambientColor=shade.copy(alpha=.35f),spotColor=shade.copy(alpha=.40f)) else this
    return base.clip(shape).drawWithCache {
        val radius=minOf(curve.toPx(),size.minDimension*.5f)
        val width=.75.dp.toPx()
        val inset=Offset(width*.5f,width*.5f)
        val bounds=Size((size.width-width).coerceAtLeast(0f),(size.height-width).coerceAtLeast(0f))
        val inner=CornerRadius((radius-width*.5f).coerceAtLeast(0f))
        val sheet=Brush.linearGradient(neutralStops(dark,accent))
        val wash=Brush.linearGradient(neutralWash(dark,accent))
        val line=Brush.linearGradient(0f to glint.copy(alpha=.52f),.30f to glint.copy(alpha=.10f),
            .64f to glint.copy(alpha=.065f),1f to glint.copy(alpha=.36f),
            end=Offset(size.width,size.height))
        onDrawBehind {
            drawRect(sheet)
            if(tint.alpha>0f)drawRoundRect(tint,cornerRadius=CornerRadius(radius))
            // Selected rows drop the light sheen over the violet fill; plain rows keep it unchanged.
            drawRoundRect(wash,cornerRadius=CornerRadius(radius),alpha=1f-tint.alpha)
            if(!dark)drawRoundRect(edge,cornerRadius=CornerRadius(radius),style=Stroke(width*3.5f))
            drawRoundRect(line,inset,bounds,inner,style=Stroke(width))
        }
    }
}

@Composable internal fun SettingsPanel(content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().neutralGlass(26.dp).padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
}

@Composable internal fun GroupSurface(
    modifier:Modifier=Modifier,selected:Boolean=false,content:@Composable BoxScope.()->Unit
) {
    Box(modifier.neutralGlass(23.dp,selected)) {
        CompositionLocalProvider(LocalContentColor provides palette.onSurface) { content() }
    }
}

@Composable internal fun Group(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    GroupSurface(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp),content=content)
    }
}

@Composable internal fun Modifier.noticeBand()=background(palette.primaryContainer)

/** A single stationary ambient backdrop makes the translucent material readable. */
@Composable internal fun Modifier.glassAmbient():Modifier {
    val scheme=dockScheme
    val dark=Dark.current
    if(Oled.current)return this.background(Color.Black)
    return this.background(scheme.background).drawWithCache {
        val extent=maxOf(size.width,size.height).coerceAtLeast(1f)
        val upper=Brush.radialGradient(listOf(scheme.primary.copy(alpha=if(dark).12f else .045f),Color.Transparent),
            center=Offset(size.width*.92f,0f),radius=extent*.70f)
        val lower=Brush.radialGradient(listOf(scheme.secondary.copy(alpha=if(dark).07f else .025f),Color.Transparent),
            center=Offset(0f,size.height),radius=extent*.68f)
        onDrawBehind { drawRect(upper);drawRect(lower) }
    }
}

@Composable fun Tile(icon:ImageVector,tint:Color=muted) {
    Icon(icon,null,tint=tint,modifier=Modifier.size(21.dp))
}

@Composable fun Panel(modifier: Modifier=Modifier,selected:Boolean=false,content: @Composable ColumnScope.()->Unit) {
    GroupSurface(modifier.fillMaxWidth(),selected=selected) {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
    }
}

@Composable internal fun GlassFilterChip(selected:Boolean,onClick:()->Unit,label:@Composable ()->Unit,modifier:Modifier=Modifier) {
    FilterChip(selected,onClick,label,modifier=modifier,shape=RoundedCornerShape(50),
        colors=FilterChipDefaults.filterChipColors(containerColor=palette.surfaceVariant,
            labelColor=muted,selectedContainerColor=palette.primaryContainer,selectedLabelColor=palette.onPrimaryContainer),
        border=null)
}

@Composable internal fun SectionTitle(text:String,modifier:Modifier=Modifier) {
    Text(text,modifier.semantics { heading() },color=palette.onBackground,
        style=MaterialTheme.typography.titleLarge.copy(fontSize=18.sp,lineHeight=24.sp,letterSpacing=(-.4).sp))
}

@Composable internal fun SectionRule(modifier:Modifier=Modifier) =
    HorizontalDivider(modifier,thickness=.65.dp,color=quietLine)

@Composable internal fun ListRow(modifier:Modifier,selected:Boolean=false,content:@Composable ColumnScope.()->Unit) {
    Column(modifier.fillMaxWidth().neutralGlass(20.dp,selected,lift=false)) {
        Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=14.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
    }
}

@Composable fun Heading(text: String,modifier: Modifier=Modifier) {
    Text(text,modifier.semantics { heading() },style=MaterialTheme.typography.titleMedium)
}
@Composable fun Small(text: String,modifier: Modifier=Modifier,color: Color=muted) =
    Text(text,modifier,color=color,style=MaterialTheme.typography.bodySmall)

@Composable fun Tag(text:String,tint:Color=Color.Unspecified) {
    Text(text,color=if(tint==Color.Unspecified)muted else tint,style=MaterialTheme.typography.labelMedium)
}

@Composable fun statusColor(status: String) = when(status) {
    "ACTIVE","ONLINE" -> green
    "LIMITED","CONNECTING" -> amber
    "EXPIRED","OFFLINE" -> palette.error
    else -> muted
}
@Composable fun statusText(s: String) = when(s) {
    "ACTIVE" -> tr("Активен","Active")
    "DISABLED" -> tr("Отключён","Disabled")
    "LIMITED" -> tr("Лимит","Limited")
    "EXPIRED" -> tr("Истёк","Expired")
    "ONLINE" -> tr("Онлайн","Online")
    "OFFLINE" -> tr("Офлайн","Offline")
    "CONNECTING" -> tr("Подключение","Connecting")
    else -> s
}
@Composable fun Status(s: String) = Tag(statusText(s),statusColor(s))
fun bytes(n: Long): String {
    val units = listOf("B","KiB","MiB","GiB","TiB","PiB","EiB")
    var value=n.toDouble()
    var i=0
    while(abs(value)>=1024 && i<units.lastIndex) { value/=1024; i++ }
    return String.format(Locale.ROOT,"%.2f",value).trimEnd('0').trimEnd('.')+" "+units[i]
}
fun date(iso: String,withTime: Boolean=false): String = try {
    Instant.parse(iso).atZone(ZoneId.systemDefault()).format(
        DateTimeFormatter.ofPattern(if(withTime) "dd.MM.yyyy HH:mm" else "dd.MM.yyyy"))
} catch (_: Exception) { "—" }
