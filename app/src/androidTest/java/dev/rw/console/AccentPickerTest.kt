package dev.rw.console

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccentPickerTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()

    private fun tag(name:String)=ui.onNodeWithTag("accent-"+name)

    @Test fun moreAppliesOnlyConfirmedChangesAndRestoresTheExactDefault() {
        val app=ui.activity.application
        val prefs=app.getSharedPreferences("appearance",0)
        val previous=prefs.all[ACCENT_KEY] as? Int
        try {
            prefs.edit().remove(ACCENT_KEY).apply()
            val model=PanelModel(app)
            check(model.accentRgb==null)
            var primary=Color.Unspecified
            ui.setContent {
                PanelTheme(Appearance.DARK,true,model.accentRgb) {
                    val current=palette.primary
                    SideEffect { primary=current }
                    Surface { More(model,rememberLazyListState()) {} }
                }
            }
            ui.onNodeWithTag("more").performScrollToNode(hasTestTag("accent-open"))
            tag("open").performClick()
            tag("hex").performScrollTo().performTextReplacement("#12GG00")
            tag("apply").assertIsNotEnabled()
            tag("hex").performTextReplacement("#00AACC")
            tag("cancel").performClick()
            ui.runOnIdle { check(primary==Color(0xFFBA8AFE) && !prefs.contains(ACCENT_KEY)) }
            tag("open").performClick()
            tag("hex").performScrollTo().performTextReplacement("00aAcc")
            tag("apply").performClick()
            ui.runOnIdle {
                check(primary==AccentPalette(0x00aacc,true).primary)
                check(PanelModel(app).accentRgb==0x00aacc)
            }
            tag("open").performClick()
            tag("default").performScrollTo().assertTextEquals("По умолчанию").performClick()
            tag("cancel").performClick()
            ui.runOnIdle { check(PanelModel(app).accentRgb==0x00aacc) }
            tag("open").performClick()
            tag("default").performScrollTo().performClick()
            tag("apply").performClick()
            ui.runOnIdle {
                check(!prefs.contains(ACCENT_KEY) && PanelModel(app).accentRgb==null)
                check(primary==Color(0xFFBA8AFE))
            }
        } finally {
            if(previous==null)prefs.edit().remove(ACCENT_KEY).apply()
            else prefs.edit().putInt(ACCENT_KEY,previous).apply()
        }
    }

    @Test fun wheelBrightnessAndThreeThemesKeepTheDockBodyNeutral() {
        var rgb by mutableStateOf<Int?>(0xffffff)
        var mode by mutableStateOf(Appearance.LIGHT)
        var dockBase=Color.Unspecified
        var dockActive:List<Color> = emptyList()
        var page=Color.Unspecified
        ui.setContent {
            PanelTheme(mode,false,rgb) {
                val current=canvas
                DockTheme {
                    val base=palette.primary
                    val active=LocalAccent.current?.pill ?: activePillStops(Dark.current)
                    SideEffect { dockBase=base;dockActive=active;page=current }
                }
                Surface { AccentSetting(rgb) {rgb=it} }
            }
        }
        tag("open").performClick()
        tag("wheel").performScrollTo().performTouchInput { click(centerLeft) }
        tag("brightness").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) {it(0f)}
        tag("apply").performClick()
        ui.runOnIdle { check(rgb==0) }
        for(theme in listOf(Appearance.LIGHT,Appearance.DARK,Appearance.OLED)) {
            val dark=theme!=Appearance.LIGHT
            ui.runOnIdle { mode=theme }
            ui.runOnIdle {
                check(page==canvasColor(dark,theme==Appearance.OLED))
                check(dockBase==appearanceScheme(theme,dark).primary)
                check(dockActive==AccentPalette(0,dark).pill)
            }
        }
        tag("open").performClick()
        tag("default").performScrollTo().assertTextEquals("Default").performClick()
        tag("apply").performClick()
        ui.runOnIdle {check(rgb==null && dockActive==activePillStops(true))}
    }
}
