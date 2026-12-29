package dev.rw.console

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

// Null preserves every original colour, including gradients which have no single RGB equivalent.
internal val LocalAccent=staticCompositionLocalOf<AccentPalette?> { null }
internal const val ACCENT_KEY="accentRgb"

internal class AccentPalette(rgb:Int,private val dark:Boolean) {
    private val seed=Color(rgb or 0xff000000.toInt())
    private val brightness=maxOf(seed.red,seed.green,seed.blue)

    // Interpolate in sRGB towards black or white, using relative luminance for contrast.
    private fun tone(target:Float):Color {
        val lighter=seed.luminance()<target
        val end=if(lighter)Color.White else Color.Black
        var low=0f
        var high=1f
        repeat(11) {
            val mid=(low+high)*.5f
            val color=blendOver(end,mid,seed)
            if((color.luminance()<target)==lighter)low=mid else high=mid
        }
        return blendOver(end,high,seed)
    }

    private val strong=if(dark).44f else .076f
    private val readable=if(dark)seed.luminance()>=strong else seed.luminance()<=strong
    val primary=if(readable)seed else tone(strong)
    val container=tone(if(dark).018f+.012f*brightness else .82f+.06f*brightness)
    val ink=tone(if(dark).87f else .022f)
    val rim=tone(if(dark).61f else .36f)
    val shadow=tone(.08f)
    val stops=if(dark)listOf(tone(.032f+.012f*brightness),tone(.017f),tone(.009f),tone(.025f))
        else listOf(tone(.91f),tone(.80f),tone(.72f+.04f*brightness))
    val pill=if(dark)listOf(tone(.029f),tone(.014f),tone(.025f)) else listOf(tone(.75f),tone(.61f))
    val pillRim=tone(if(dark).48f else .21f)
    val avatar=if(dark)listOf(tone(.29f),tone(.12f)) else listOf(tone(.42f),tone(.24f))

    // White glyphs sit above both the translucent fill and the existing highlight.
    private val top=tone(if(dark).082f else .055f)
    val button=listOf(top.copy(alpha=232/255f),tone(.033f).copy(alpha=233/255f))
    val glint=if(dark)Color.White else blendOver(Color.White,.25f,top)

    fun scheme(base:ColorScheme):ColorScheme {
        val onPrimary=if(dark)Color.Black else Color.White
        return base.copy(
            primary=primary,onPrimary=onPrimary,primaryContainer=container,onPrimaryContainer=ink,
            secondary=tone(if(dark).59f else .09f),onSecondary=onPrimary,
            secondaryContainer=container,onSecondaryContainer=ink,
            inversePrimary=tone(if(dark).07f else .52f),surfaceTint=primary
        )
    }
}
