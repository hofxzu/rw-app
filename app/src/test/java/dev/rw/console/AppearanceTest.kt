package dev.rw.console

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    @Test fun oledUsesPureBlackWithoutChangingDefaultDarkOrLight() {
        val dark=appearanceScheme(Appearance.DARK,false)
        val light=appearanceScheme(Appearance.LIGHT,true)
        val oled=appearanceScheme(Appearance.OLED,false)
        assertEquals(Color.Black,oled.background)
        assertEquals(Color.Black,oled.surfaceContainerLowest)
        assertEquals(Color(0xFF151319),dark.background)
        assertEquals(dark.background,canvasColor(true,false))
        assertNotEquals(Color.Black,light.background)
        assertEquals(dark.primary,oled.primary)
        assertEquals(dark.tertiary,oled.tertiary)
        assertEquals(dark.background,appearanceScheme(Appearance.SYSTEM,true).background)
        assertEquals(light.background,appearanceScheme(Appearance.SYSTEM,false).background)
        assertEquals(oled.background,appearanceScheme(Appearance.OLED,true).background)
    }
    @Test fun contentHasReadableTextInEveryTheme() {
        fun contrast(a:Color,b:Color):Float {
            val left=a.luminance()+.05f
            val right=b.luminance()+.05f
            return maxOf(left,right)/minOf(left,right)
        }
        for (mode in Appearance.entries) for (dark in listOf(false,true)) {
            val c=appearanceScheme(mode,dark)
            if(mode==Appearance.OLED)assertEquals(Color.Black,c.background)
            for (bg in listOf(c.background,c.surface,c.surfaceVariant)) {
                for (fg in listOf(c.onSurface,c.onSurfaceVariant,c.primary,c.tertiary,c.error)) {
                    assertTrue("$mode $fg on $bg",contrast(fg,bg)>=4.5f)
                }
            }
            assertTrue(contrast(c.onPrimary,c.primary)>=4.5f)
            assertTrue(contrast(c.onPrimaryContainer,c.primaryContainer)>=4.5f)
        }
    }

    @Test fun originalDockColoursStayInTheApprovedTheme() {
        for (dark in listOf(false,true)) {
            val dock=appearanceScheme(Appearance.SYSTEM,dark)
            assertEquals(if(dark)Color(0xFFBA8AFE) else Color(0xFF6731B7),dock.primary)
            assertEquals(if(dark)Color(0xFF211C30) else Color.White,dock.surface)
            assertEquals(if(dark)Color(0xFF151319) else Color(0xFFF5F0FA),dock.background)
        }
    }

    @Test fun approvedGlassMaterialIsCalmAmethystWithoutChangingThemes() {
        // build67 reference: calm canvas, deep amethyst hero card and dock pill, no decorative wave.
        assertEquals(Color(0xFF151319),canvasColor(dark=true,oled=false))
        assertEquals(Color.Black,canvasColor(dark=true,oled=true))
        assertEquals(Color(0xFFF5F0FA),canvasColor(dark=false,oled=false))
        assertEquals(listOf(Color(0xFF43206F),Color(0xFF2E1053),Color(0xFF250E43),Color(0xFF3B1467)),amethystStops(true))
        assertEquals(listOf(Color(0xFFF3ECFD),Color(0xFFE7DAFF),Color(0xFFDECCFA)),amethystStops(false))
        assertEquals(Color(0xFFD9C9F2),amethystRim(true))
        assertEquals(listOf(Color(0xFF351060),Color(0xFF2B0D50),Color(0xFF37105D)),activePillStops(true))
        assertEquals(Color(0xFFEFE6FF),activePillInk(true))
        assertEquals(Color(0xFFC49BFF),activePillRim(true))
        // The window, full-screen forms and content use the same graphite canvas.
        assertEquals(Color(0xFF151319),appearanceScheme(Appearance.DARK,false).background)
        assertEquals(Color(0xFFF5F0FA),appearanceScheme(Appearance.LIGHT,true).background)
    }

    @Test fun glassGradientStopsAlwaysMatchTheirPositions() {
        // build67 regression: light amethyst/pill have fewer colours than dark, so the renderer must zip, not index.
        for (dark in listOf(false,true)) {
            val amethyst=amethystStops(dark)
            val amethystAt=amethystPositions(dark)
            assertEquals("amethyst stops/positions dark=$dark",amethyst.size,amethystAt.size)
            assertEquals(0f,amethystAt.first())
            assertEquals(1f,amethystAt.last())
            assertEquals(amethystAt,amethystAt.sorted())
            val pill=activePillStops(dark)
            val pillAt=activePillPositions(dark)
            assertEquals("pill stops/positions dark=$dark",pill.size,pillAt.size)
            assertEquals(0f,pillAt.first())
            assertEquals(1f,pillAt.last())
            assertEquals(pillAt,pillAt.sorted())
            assertTrue(pill.size>=2)
        }
    }

    @Test fun glassInkReadsOnTheAmethystMaterialsInEveryTheme() {
        fun contrast(a:Color,b:Color):Float {
            val left=a.luminance()+.05f
            val right=b.luminance()+.05f
            return maxOf(left,right)/minOf(left,right)
        }
        for (dark in listOf(false,true)) {
            val ink=if(dark)Color(0xFFF0EAFD) else Color(0xFF382855)   // glassInk in Theme.kt
            val body=appearanceScheme(if(dark)Appearance.DARK else Appearance.LIGHT,false).onBackground
            for (stop in amethystStops(dark)) for (text in listOf(ink,body))
                assertTrue("$text on $stop",contrast(text,stop)>=4.5f)
            for (stop in activePillStops(dark)) assertTrue("pill ${activePillInk(dark)} on $stop",contrast(activePillInk(dark),stop)>=4.5f)
        }
    }

    @Test fun accentButtonSheenStaysAtBuild67Values() {
        // build68 review: the accent buttons (add/edit) must keep the exact build67 sheen.
        assertEquals(.10f,accentSheen(true))
        assertEquals(.38f,accentSheen(false))
        // The amethyst hero card keeps its own build68 sheen.
        assertEquals(.14f,amethystSheen(true))
        assertEquals(.32f,amethystSheen(false))
    }

    @Test fun secondaryGlassUsesHeroHuesAtLowerOpacity() {
        for(dark in listOf(true,false)) {
            val stops=neutralStops(dark)
            assertEquals(amethystStops(dark),stops.map {it.copy(alpha=1f)})
            assertTrue(stops.all {it.alpha>0f && it.alpha<amethystSheet(dark)})
        }
    }

    @Test fun selectedNeutralGlassKeepsRedStatusesReadableInEveryTheme() {
        for(mode in listOf(Appearance.DARK,Appearance.OLED,Appearance.LIGHT)) {
            val dark=mode!=Appearance.LIGHT
            val scheme=appearanceScheme(mode,dark)
            val canvas=canvasColor(dark,mode==Appearance.OLED)
            val selection=selectionFill(dark,scheme.primaryContainer)
            val inks=listOf(scheme.error,scheme.tertiary,statusAmber(dark),scheme.onSurfaceVariant,scheme.primary)
            // Check all stop pairs and both endpoints of the selection animation.
            for(sheet in neutralStops(dark)) for(wash in neutralWash(dark)) for(step in 0..20) {
                val alpha=step/20f
                val base=selection.copy(alpha=alpha).compositeOver(sheet.compositeOver(canvas))
                val bg=wash.copy(alpha=wash.alpha*(1f-alpha)).compositeOver(base)
                if(step==20)assertEquals(selection,bg)
                for(ink in inks) {
                    val a=ink.luminance()+.05f
                    val b=bg.luminance()+.05f
                    val ratio=maxOf(a,b)/minOf(a,b)
                    assertTrue("$mode $ink on $bg at $alpha has contrast $ratio",ratio>=4.5f)
                }
            }
        }
    }

    @Test fun build69DetailTextAndWhiteAddIconKeepContrast() {
        fun check(ink:Color,bg:Color) {
            val a=ink.luminance()+.05f
            val b=bg.luminance()+.05f
            assertTrue("$ink on $bg",maxOf(a,b)/minOf(a,b)>=4.5f)
        }
        for(mode in listOf(Appearance.DARK,Appearance.OLED,Appearance.LIGHT)) {
            val dark=mode!=Appearance.LIGHT
            val scheme=appearanceScheme(mode,dark)
            val page=canvasColor(dark,mode==Appearance.OLED)
            val label=if(dark)Color(0xFFF0EAFD) else Color(0xFF382855)
            val online=if(dark)Color(0xFF77F4C7) else Color(0xFF005D44)
            val badge=if(dark)Color(0x99211735) else Color(0xB3FFFFFF)
            for(sheet in neutralStops(dark)) for(wash in neutralWash(dark)) {
                val bg=wash.compositeOver(sheet.compositeOver(page))
                for(ink in listOf(label,online,scheme.onSurface,scheme.onBackground)) check(ink,bg)
                for(ink in listOf(scheme.error,scheme.tertiary,statusAmber(dark),scheme.onSurfaceVariant))
                    check(ink,badge.compositeOver(bg))
            }
            // The brightest point of the neutral button's interior.
            val backing=if(dark)scheme.background else appearanceScheme(Appearance.DARK,true).background
            check(Color.White,Color(0x2AF9F9FF).compositeOver(backing))
        }
    }

    @Test fun build68GlassIsTranslucentAndKeepsInkReadableInEveryTheme() {
        fun contrast(a:Color,b:Color):Float {
            val left=a.luminance()+.05f
            val right=b.luminance()+.05f
            return maxOf(left,right)/minOf(left,right)
        }
        for (dark in listOf(false,true)) {
            val sheet=amethystSheet(dark)
            // The approved amethyst tone stays, but the body must stop being an almost solid fill.
            assertTrue("sheet dark=$dark is $sheet",sheet in .60f..0.85f)
            assertTrue("sheet dark=$dark is $sheet",sheet<.96f)
            val ink=if(dark)Color(0xFFF0EAFD) else Color(0xFF382855)
            val body=appearanceScheme(if(dark)Appearance.DARK else Appearance.LIGHT,false).onBackground
            // Dark is checked on graphite #151319 and OLED true black; light only on its own canvas.
            val backgrounds = if(dark) listOf(canvasColor(true,false),canvasColor(true,true)) else listOf(canvasColor(false,false))
            for (bg in backgrounds) {
                for (stop in amethystStops(dark)) {
                    val base=blendOver(stop,sheet,bg)
                    assertTrue("$ink on base $dark",contrast(ink,base)>=4.5f)
                    assertTrue("$body on base $dark",contrast(body,base)>=4.5f)
                    // Worst-case internal light: lit core plus the top sheen, still readable.
                    val lit=blendOver(amethystCore(dark),if(dark).26f else .45f,base)
                    val sheen=blendOver(Color.White,if(dark).14f else .32f,lit)
                    assertTrue("$ink on lit $dark",contrast(ink,sheen)>=4.5f)
                    assertTrue("$body on lit $dark",contrast(body,sheen)>=4.5f)
                }
            }
        }
    }
}
