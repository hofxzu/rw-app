package dev.rw.console

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Captures the isolated demo for the accent task only. Run on the dedicated AVD. */
@RunWith(AndroidJUnit4::class)
class AccentScreensTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private fun tag(name:String)=ui.onNodeWithTag(name)
    private fun waitFor(name:String) {
        ui.waitUntil(20000) { ui.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun tap(name:String) {
        tag(name).performScrollTo()
        tag(name).performSemanticsAction(SemanticsActions.OnClick)
    }
    private fun moreItem(name:String) {
        tag("more").performScrollToNode(hasTestTag(name))
        tap(name)
    }
    private fun openMore() {
        tag("tab-MORE").performClick()
        waitFor("more")
    }
    private fun home() {
        tag("tab-HOME").performClick()
        waitFor("dashboard")
    }
    private fun save(name:String,bitmap:Bitmap) {
        val inst=InstrumentationRegistry.getInstrumentation()
        File(inst.targetContext.cacheDir,"accent-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
        }
    }
    private fun capture(name:String) {
        ui.waitForIdle()
        check(ui.onAllNodes(hasText("ДЕМО") or hasText("DEMO"),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty())
        save(name,ui.onRoot().captureToImage().asAndroidBitmap())
    }
    private fun dialogNode()=ui.onNode(isDialog())
    private fun captureDialog(name:String) {
        ui.waitForIdle()
        check(ui.onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty()) { "accent dialog is not shown" }
        save(name,dialogNode().captureToImage().asAndroidBitmap())
    }
    private fun confirmDefault() {
        tag("accent-default").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        tag("accent-apply").performClick()
        ui.waitForIdle()
    }
    private fun enterDemo() {
        tap("demo")
        waitFor("dashboard")
    }

    @Test fun themeScreensAndAccentPicker() {
        val app=ui.activity.application
        val prefs=app.getSharedPreferences("appearance",0)
        val previousAccent=prefs.all[ACCENT_KEY] as? Int
        val previousTheme=prefs.getString("theme",null)
        val previousRu=prefs.all["ru"] as? Boolean
        try {
            enterDemo()
            openMore()
            // Deterministic start: Russian, default violet accent, Dark theme.
            moreItem("ru")
            moreItem("accent-open")
            confirmDefault()
            moreItem("theme-DARK")
            home()
            capture("home-dark-default")

            openMore(); moreItem("theme-OLED"); home()
            capture("home-oled-default")

            openMore(); moreItem("theme-LIGHT"); home()
            capture("home-light-default")

            openMore(); moreItem("theme-DARK")
            moreItem("accent-open")
            captureDialog("picker-wheel")
            // Accessibility: every slider is labelled in Russian.
            tag("accent-hue").assert(hasContentDescription("Тон"))
            tag("accent-saturation").assert(hasContentDescription("Насыщенность"))
            tag("accent-brightness").assert(hasContentDescription("Яркость"))
            tag("accent-hex").performScrollTo().performTextReplacement("#1E88E5")
            captureDialog("picker-custom")
            tag("accent-apply").performClick()
            ui.waitForIdle()
            check(PanelModel(app).accentRgb==0x1E88E5) { "applied accent was not saved" }
            home()
            capture("home-dark-custom")

            // Reset through the dialog: Default then Apply restores the original violet.
            openMore()
            moreItem("accent-open")
            confirmDefault()
            check(!prefs.contains(ACCENT_KEY) && PanelModel(app).accentRgb==null) { "default did not clear the accent" }
            home()
            capture("home-dark-reset")
        } finally {
            if(previousAccent==null)prefs.edit().remove(ACCENT_KEY).apply()
            else prefs.edit().putInt(ACCENT_KEY,previousAccent).apply()
            prefs.edit().putString("theme",previousTheme ?: "DARK").apply()
            if(previousRu!=null)prefs.edit().putBoolean("ru",previousRu).apply()
        }
    }

    @Test fun applyCustomAccentAndLeaveIt() {
        val app=ui.activity.application
        val prefs=app.getSharedPreferences("appearance",0)
        enterDemo()
        openMore()
        moreItem("ru")
        moreItem("accent-open")
        tag("accent-hex").performScrollTo().performTextReplacement("#1E88E5")
        tag("accent-apply").performClick()
        ui.waitForIdle()
        check(PanelModel(app).accentRgb==0x1E88E5 && prefs.getInt(ACCENT_KEY,-1)==0x1E88E5) { "accent was not persisted" }
        home()
    }

    @Test fun appliedAccentIsReadByAFreshProcessAndReset() {
        // The host force-stopped the app between this method and the previous one.
        val app=ui.activity.application
        val prefs=app.getSharedPreferences("appearance",0)
        check(prefs.getInt(ACCENT_KEY,-1)==0x1E88E5) { "accent did not survive a process restart" }
        check(PanelModel(app).accentRgb==0x1E88E5) { "cold start did not read the accent" }
        enterDemo()
        openMore()
        moreItem("accent-open")
        ui.waitUntil(5000) { ui.onAllNodesWithText("#1E88E5").fetchSemanticsNodes().isNotEmpty() }
        confirmDefault()
        check(!prefs.contains(ACCENT_KEY) && PanelModel(app).accentRgb==null) { "default did not clear the accent" }
        moreItem("theme-DARK")
    }

    @Test fun systemThemeBarsAndWindowBackground() {
        val app=ui.activity.application
        val prefs=app.getSharedPreferences("appearance",0)
        val previousTheme=prefs.getString("theme",null)
        try {
            val attrs=ui.activity.obtainStyledAttributes(intArrayOf(
                android.R.attr.windowBackground,android.R.attr.statusBarColor,android.R.attr.navigationBarColor))
            try {
                check(attrs.getColor(0,0)==0xFF151319.toInt()) { "splash/windowBackground "+Integer.toHexString(attrs.getColor(0,0)) }
                check(attrs.getColor(1,0)==0xFF151319.toInt()) { "theme statusBarColor" }
                check(attrs.getColor(2,0)==0xFF151319.toInt()) { "theme navigationBarColor" }
            } finally { attrs.recycle() }

            enterDemo()
            openMore(); moreItem("theme-SYSTEM"); home()
            val night=ui.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            val expected=if(night)0xFF151319.toInt() else 0xFFF5F0FA.toInt()
            ui.waitUntil(5000) {
                (ui.activity.window.decorView.background as? ColorDrawable)?.color==expected
            }
            val window=ui.activity.window
            check(window.statusBarColor==0) { "status bar is not transparent" }
            check(window.navigationBarColor==0) { "navigation bar is not transparent" }
            val controller=WindowCompat.getInsetsController(window,window.decorView)
            check(controller.isAppearanceLightStatusBars==!night) { "status bar icons do not follow the canvas" }
            check(controller.isAppearanceLightNavigationBars==!night) { "navigation bar icons do not follow the canvas" }
            if(android.os.Build.VERSION.SDK_INT>=29) {
                check(!window.isStatusBarContrastEnforced) { "status bar contrast scrim is enabled" }
                check(!window.isNavigationBarContrastEnforced) { "navigation bar contrast scrim is enabled" }
            }
            capture(if(night) "home-system-dark" else "home-system-light")
            openMore(); moreItem("theme-DARK")
        } finally {
            prefs.edit().putString("theme",previousTheme ?: "DARK").apply()
        }
    }
}
