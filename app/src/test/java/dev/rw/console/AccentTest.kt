package dev.rw.console

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class AccentTest {
    private fun readable(ink:Color,background:Color) {
        val a=ink.luminance()+.05f
        val b=background.luminance()+.05f
        val ratio=maxOf(a,b)/minOf(a,b)
        assertTrue("$ink on $background: $ratio",ratio>=4.5f)
    }

    @Test fun exactRgbAndWheel() {
        for(rgb in listOf(0,0xffffff,1,0x009080,0x808080,0xff0000,0x9956f5,0xf0fd04)) {
            assertEquals(rgb,accentHsv(rgb).rgb())
            assertEquals(rgb,parseAccentHex(accentHex(rgb)))
        }
        assertEquals("#00000F",accentHex(15))
        assertEquals(0xab00cd,parseAccentHex("ab00Cd"))
        for(value in listOf("","#1","1234567","#00000G","ff000000"))assertNull(parseAccentHex(value))
        val red=AccentHsv(0f,1f,1f)
        assertEquals(0xffffff,red.at(0f,0f).rgb())
        assertEquals(0x00ffff,red.at(-2f,0f).rgb())
        assertEquals(0,red.copy(value=0f).rgb())
    }

    @Test fun customAccentKeepsSurfacesAndStatusColoursReadable() {
        val samples=buildSet {
            addAll(listOf(0,0x010101,0x767676,0xfefefe,0xffffff,0x9956f5))
            for(h in 0 until 360 step 30)for(v in listOf(.25f,1f))add(AccentHsv(h.toFloat(),1f,v).rgb())
        }
        for(mode in listOf(Appearance.DARK,Appearance.OLED,Appearance.LIGHT)) {
            val dark=mode!=Appearance.LIGHT
            val original=appearanceScheme(mode,dark)
            val page=canvasColor(dark,mode==Appearance.OLED)
            for(rgb in samples) {
                val accent=AccentPalette(rgb,dark)
                val colors=accent.scheme(original)
                assertEquals(page,colors.background)
                assertEquals(original.surface,colors.surface)
                assertEquals(original.tertiary,colors.tertiary)
                assertEquals(original.error,colors.error)
                assertEquals(neutralStops(dark).map { it.alpha },neutralStops(dark,accent).map { it.alpha })
                assertEquals(neutralWash(dark).map { it.alpha },neutralWash(dark,accent).map { it.alpha })
                readable(colors.onPrimary,colors.primary)
                readable(colors.onSecondary,colors.secondary)
                readable(colors.onPrimaryContainer,colors.primaryContainer)
                readable(colors.primary,colors.primaryContainer)
                for(bg in listOf(page,colors.surface,colors.surfaceVariant,colors.surfaceContainerHigh)) {
                    readable(colors.primary,bg)
                    readable(colors.secondary,bg)
                }
                assertEquals(activePillPositions(dark).size,accent.pill.size)
                for(stop in accent.pill)readable(accent.ink,stop.copy(alpha=.94f).compositeOver(original.surface))
                for(stop in accent.button) {
                    val bg=stop.compositeOver(page)
                    readable(Color.White,bg)
                    readable(Color.White,accent.glint.copy(alpha=accentSheen(dark)).compositeOver(bg))
                }
                val selection=selectionFill(dark,colors.primaryContainer)
                val inks=listOf(colors.primary,colors.onSurface,colors.onSurfaceVariant,accent.ink,
                    colors.tertiary,colors.error,statusAmber(dark))
                for(sheet in neutralStops(dark,accent))for(wash in neutralWash(dark,accent)) {
                    for(alpha in listOf(0f,.5f,1f)) {
                        val base=selection.copy(alpha=alpha).compositeOver(sheet.compositeOver(page))
                        val bg=wash.copy(alpha=wash.alpha*(1f-alpha)).compositeOver(base)
                        for(ink in inks)readable(ink,bg)
                    }
                }
            }
        }
    }
}
