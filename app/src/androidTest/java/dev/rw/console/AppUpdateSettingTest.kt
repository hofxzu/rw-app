package dev.rw.console

import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.*
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdateSettingTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private fun tag(name:String)=ui.onNodeWithTag("app-update-"+name)

    @Composable private fun Setting(actions:ApkActions?=null,check:suspend (AppVersion)->AppUpdate) {
        val model=viewModel { AppUpdateModel(check) }
        AppUpdateSetting(model)
        AppUpdateDialog(model,actions)
    }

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
                    Setting { requests++;answer.await() }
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
                    Setting { AppUpdate.Available(checkNotNull(AppVersion.parse("v2.0.0"))) }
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
                Setting {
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

    private class FakeInstaller:ApkActions {
        var permission=true
        var downloads=0
        var rechecks=0
        var settingsOpened=0
        var installs=0
        var cancelled=false
        var waitForCancel=false
        var reject=false
        var installerMissing=false
        override suspend fun download(release:ReleaseApk,progress:(Long)->Unit):CheckedApk {
            downloads++
            progress(release.asset.size/2)
            if(waitForCancel)try { awaitCancellation() } finally { cancelled=true }
            if(reject)throw ApkFailure(ApkIssue.SIGNATURE)
            return CheckedApk(release,File("unused.apk"),"fixture")
        }
        override suspend fun recheck(apk:CheckedApk) { rechecks++ }
        override fun allowed()=permission
        override fun settings() { settingsOpened++ }
        override fun install(apk:CheckedApk) {
            if(installerMissing)throw android.content.ActivityNotFoundException()
            check(permission)
            installs++
        }
    }

    private fun offer(installer:FakeInstaller) {
        val version=checkNotNull(AppVersion.parse("v2.0.0"))
        val file="RW-App-2.0.0.apk"
        val assets=buildJsonArray {
            addJsonObject {
                put("name",file);put("browser_download_url",version.downloadBase+file)
                put("size",100);put("state","uploaded")
            }
        }
        val release=checkNotNull(ReleaseApk.select(version,assets))
        ui.setContent { PanelTheme(Appearance.DARK,false) { Setting(installer) { AppUpdate.Available(version,release) } } }
        tag("check").performClick()
        ui.runOnIdle { check(installer.downloads==0 && installer.installs==0) }
        tag("download").performClick()
    }

    private fun backgroundAndReturn() {
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test fun progressCanBeCancelledAndOnlyAnExplicitRetryDownloadsAgain() {
        val actions=FakeInstaller().apply { waitForCancel=true }
        offer(actions)
        tag("progress").assertExists()
        tag("status").assertTextContains("50%",substring=true)
        tag("close").performClick()
        ui.runOnIdle { check(actions.cancelled && actions.installs==0);actions.waitForCancel=false }
        tag("retry").performClick()
        ui.runOnIdle { check(actions.downloads==2 && actions.installs==1) }
        tag("status").assertDoesNotExist()
    }

    @Test fun leavingTheForegroundCancelsWithoutAutoResume() {
        val actions=FakeInstaller().apply { waitForCancel=true }
        offer(actions)
        tag("progress").assertExists()
        backgroundAndReturn()
        tag("status").assertTextEquals("Download cancelled.")
        ui.runOnIdle { check(actions.cancelled && actions.downloads==1 && actions.installs==0) }
    }

    @Test fun sourceApprovalRequiresReturningAndRecheckingTheSameApk() {
        val actions=FakeInstaller().apply { permission=false }
        offer(actions)
        tag("install").assertTextEquals("Open settings").performClick()
        backgroundAndReturn()
        tag("install").assertTextEquals("Open settings")
        ui.runOnIdle { check(actions.settingsOpened==1 && actions.installs==0);actions.permission=true }
        backgroundAndReturn()
        tag("install").assertTextEquals("Install")
        ui.runOnIdle { check(actions.installs==0) }
        tag("install").performClick()
        ui.runOnIdle { check(actions.downloads==1 && actions.rechecks==1 && actions.installs==1) }
    }

    @Test fun signatureFailureDoesNotOpenSettingsOrInstaller() {
        val actions=FakeInstaller().apply { reject=true }
        offer(actions)
        tag("status").assertTextContains("signing certificate",substring=true)
        tag("install").assertDoesNotExist()
        tag("open").assertExists()
        ui.runOnIdle { check(actions.installs==0 && actions.settingsOpened==0) }
    }

    @Test fun retryingAnUnavailableInstallerRevalidatesWithoutDownloadingAgain() {
        val actions=FakeInstaller().apply { installerMissing=true }
        offer(actions)
        tag("status").assertTextContains("installer",substring=true)
        tag("open").assertExists()
        ui.runOnIdle { check(actions.installs==0);actions.installerMissing=false }
        tag("retry").performClick()
        ui.runOnIdle { check(actions.downloads==1 && actions.rechecks==1 && actions.installs==1) }
    }

    @Suppress("DEPRECATION")
    @Test fun installerGrantIsReadOnlyAndExcludesTheStagingArea() {
        val app=ui.activity
        val settings=sourceSettings(app.packageName)
        check(settings.action==Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES && settings.dataString=="package:"+app.packageName)
        val root=File(app.cacheDir,"app-updates")
        val intent=installerIntent(app,File(root,"ready/test.apk"))
        check(intent.action==Intent.ACTION_INSTALL_PACKAGE && intent.type=="application/vnd.android.package-archive")
        check(intent.data?.scheme=="content" && intent.data?.authority==app.packageName+".updates")
        check(intent.flags==Intent.FLAG_GRANT_READ_URI_PERMISSION)
        check(runCatching { installerIntent(app,File(root,"test.part.apk")) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun installedTestBuildAndItsArchiveExposeTheSameCurrentSigners() {
        val app=ui.activity
        val installed=app.updateIdentity()
        val archive=app.updateIdentity(File(app.applicationInfo.sourceDir))
        check(installed.id==app.packageName && archive.id==installed.id)
        check(installed.signers.isNotEmpty() && installed.signers==archive.signers)
        check(installed.code==archive.code && installed.name==archive.name)
    }
}
