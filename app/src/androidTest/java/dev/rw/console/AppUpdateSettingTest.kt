package dev.rw.console

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdateSettingTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private fun tag(name:String)=ui.onNodeWithTag("app-update-"+name)

    @Test fun onlyAnExplicitConfirmationOpensTheRelease() {
        val answer=CompletableDeferred<AppUpdate>()
        val opened=mutableListOf<String>()
        val browser=object:UriHandler {
            override fun openUri(uri:String) { opened.add(uri) }
        }
        var requests=0
        var russian by mutableStateOf(true)
        ui.setContent {
            PanelTheme(Appearance.DARK,russian) {
                CompositionLocalProvider(LocalUriHandler provides browser) {
                    AppUpdateSetting { requests++;answer.await() }
                }
            }
        }
        tag("check").assertTextContains("RW App "+BuildConfig.VERSION_NAME.substringBefore('-').substringBefore('+'))
        ui.runOnIdle { check(requests==0) }
        tag("check").performClick()
        tag("status").assertTextEquals("Проверяем обновления…")
        tag("open").assertDoesNotExist()
        ui.runOnIdle {
            check(requests==1)
            answer.complete(AppUpdate.Available(checkNotNull(AppVersion.parse("v2.0.0"))))
        }
        tag("status").assertTextContains("RW App 2.0.0",substring=true)
        tag("close").performClick()
        ui.runOnIdle { check(opened.isEmpty());russian=false }
        tag("check").performClick()
        tag("open").assertTextEquals("Open on GitHub").performClick()
        ui.runOnIdle {
            check(requests==2)
            check(opened==listOf("https://github.com/hofxzu/rw-app/releases/tag/v2.0.0"))
        }
        tag("status").assertDoesNotExist()
    }

    @Test fun missingBrowserKeepsTheDialogDismissible() {
        val unavailable=object:UriHandler {
            override fun openUri(uri:String) { throw IllegalArgumentException("fixture") }
        }
        ui.setContent {
            PanelTheme(Appearance.OLED,false) {
                CompositionLocalProvider(LocalUriHandler provides unavailable) {
                    AppUpdateSetting { AppUpdate.Available(checkNotNull(AppVersion.parse("v2.0.0"))) }
                }
            }
        }
        tag("check").performClick()
        tag("open").performClick()
        ui.onNodeWithText("Could not open GitHub.",substring=true).assertExists()
        tag("close").performClick()
        tag("status").assertDoesNotExist()
    }

    @Test fun closingCancelsTheCheckAndRetryIsManual() {
        var requests=0
        var cancelled=false
        ui.setContent {
            PanelTheme(Appearance.LIGHT,false) {
                AppUpdateSetting {
                    when(++requests) {
                        1 -> try { awaitCancellation() } finally { cancelled=true }
                        2 -> AppUpdate.Offline
                        else -> AppUpdate.Current
                    }
                }
            }
        }
        tag("check").performClick()
        tag("close").assertTextEquals("Cancel").performClick()
        ui.runOnIdle { check(cancelled && requests==1) }
        tag("check").performClick()
        tag("status").assertTextContains("internet connection",substring=true)
        tag("open").assertDoesNotExist()
        ui.runOnIdle { check(requests==2) }
        tag("retry").performClick()
        tag("status").assertTextEquals("Your app is up to date.")
        tag("open").assertDoesNotExist()
        ui.runOnIdle { check(requests==3) }
    }
}
