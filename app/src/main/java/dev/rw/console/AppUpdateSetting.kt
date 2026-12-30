package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable internal fun AppUpdateSetting(model:AppUpdateModel) {
    Group {
        ActionLine(tr("Проверить обновления на GitHub","Check for updates on GitHub"),Icons.Outlined.Refresh,
            note=model.label,tag="app-update-check",onClick=model::check)
    }
}

// Keep the dialog outside the lazy row so that a scroll reset on return from Settings cannot hide it.
@Composable internal fun AppUpdateDialog(model:AppUpdateModel,actions:ApkActions?=null,active:()->Boolean={true}) {
    if(!model.visible)return
    val context=LocalContext.current
    val installer=actions ?: remember(context) { AndroidApkActions(context) }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(model,lifecycle,installer) {
        val observer=LifecycleEventObserver { _,event->
            when(event) {
                Lifecycle.Event.ON_PAUSE -> model.interrupt()
                Lifecycle.Event.ON_RESUME -> model.refreshPermission(installer)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            model.interrupt()
        }
    }

    val links=LocalUriHandler.current
    val state=model.result
    val release=state as? AppUpdate.Available
    val step=model.step
    val busy=state==null || step is ApkStep.Downloading || step==ApkStep.Rechecking
    val issue=(step as? ApkStep.Error)?.issue
    val retry=issue!=null && issue !in setOf(ApkIssue.PACKAGE,ApkIssue.SIGNATURE,ApkIssue.VERSION,ApkIssue.SOURCE,ApkIssue.LIMITED)
    var openFailed by remember(step) { mutableStateOf(false) }
    val openRelease:@Composable ()->Unit={
        if(release!=null)TextButton(onClick={
            try {
                links.openUri(release.version.releasePage)
                model.close()
            } catch(_:RuntimeException) { openFailed=true }
        },modifier=Modifier.testTag("app-update-open")) { Text(tr("Открыть на GitHub","Open on GitHub")) }
    }
    fun proceed()=model.proceed(installer) { active() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    AlertDialog(onDismissRequest=model::close,title={Text(model.label)},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(gap)) {
            if(step is ApkStep.Downloading) {
                LinearProgressIndicator(progress={step.received.toFloat()/step.size},
                    modifier=Modifier.fillMaxWidth().testTag("app-update-progress"))
            } else if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(updateMessage(state,step),Modifier.testTag("app-update-status").semantics {
                if(step !is ApkStep.Downloading)liveRegion=LiveRegionMode.Polite
            })
            if(retry)openRelease()
            if(openFailed)Text(tr("Не удалось открыть GitHub. Проверьте, установлен ли браузер.",
                "Could not open GitHub. Check that a browser is installed."),
                Modifier.semantics { liveRegion=LiveRegionMode.Polite },color=palette.error)
        }
    },dismissButton={
        TextButton({if(busy)model.interrupt() else model.close()},Modifier.testTag("app-update-close")) {
            Text(if(busy)tr("Отмена","Cancel") else tr("Закрыть","Close"))
        }
    },confirmButton={
        when {
            busy -> Unit
            state==AppUpdate.Offline || state==AppUpdate.Timeout || state==AppUpdate.Failed ->
                TextButton(model::check,Modifier.testTag("app-update-retry")) { Text(tr("Повторить","Retry")) }
            step is ApkStep.Permission -> TextButton(::proceed,Modifier.testTag("app-update-install")) {
                Text(if(step.granted)tr("Установить","Install") else tr("Открыть настройки","Open settings"))
            }
            retry -> TextButton(::proceed,Modifier.testTag("app-update-retry")) { Text(tr("Повторить","Retry")) }
            issue!=null || release?.apk==null -> openRelease()
            else -> TextButton(::proceed,Modifier.testTag("app-update-download")) { Text(tr("Скачать APK","Download APK")) }
        }
    })
}

@Composable private fun updateMessage(state:AppUpdate?,step:ApkStep):String {
    when(step) {
        is ApkStep.Error -> return apkError(step.issue)
        is ApkStep.Downloading -> {
            val percent=step.received*100/step.size
            if(percent<100)return tr("Загрузка APK · $percent%","Downloading APK · $percent%")+
                "\n${bytes(step.received)} / ${bytes(step.size)}"
        }
        is ApkStep.Permission -> return if(step.granted)tr("APK проверен. Подтвердите установку в окне Android.",
            "APK verified. Confirm installation in the Android dialog.") else tr(
            "APK проверен. В настройках Android разрешите установку из этого источника для RW App и вернитесь в приложение.",
            "APK verified. Allow installs from this source for RW App in Android settings, then return to the app.")
        ApkStep.Offer -> return when(state) {
            null -> tr("Проверяем обновления…","Checking for updates…")
            AppUpdate.Current -> tr("У вас актуальная версия.","Your app is up to date.")
            is AppUpdate.Available -> {
                val name="RW App ${state.version.number}"
                if(state.apk==null)tr("Доступна версия $name. Подходящий APK не найден. Откройте страницу релиза.",
                    "$name is available. No matching APK was found. Open the release page.")
                else {
                    val size=bytes(state.apk.asset.size)
                    tr("Доступна версия $name ($size). Оставьте приложение открытым до конца загрузки. Установку нужно подтвердить в Android.",
                        "$name is available ($size). Keep the app open during the download. Android will ask you to confirm installation.")
                }
            }
            AppUpdate.NoRelease -> tr("Стабильных релизов пока нет.","No stable releases are available yet.")
            AppUpdate.Restricted -> tr("GitHub ограничил доступ. Повторите попытку позже.","GitHub has limited access. Try again later.")
            AppUpdate.RateLimited -> apkError(ApkIssue.LIMITED)
            AppUpdate.Offline -> tr("Не удалось подключиться к GitHub. Проверьте подключение к интернету.",
                "Could not reach GitHub. Check your internet connection.")
            AppUpdate.Timeout -> tr("GitHub не ответил вовремя. Повторите попытку.","GitHub took too long to respond. Try again.")
            AppUpdate.Failed -> tr("Не удалось проверить обновления. Повторите попытку позже.","Could not check for updates. Try again later.")
        }
        ApkStep.Rechecking -> Unit
    }
    return tr("Проверяем APK…","Verifying APK…")
}

@Composable private fun apkError(issue:ApkIssue)=when(issue) {
    ApkIssue.CANCELLED -> tr("Загрузка отменена.","Download cancelled.")
    ApkIssue.NETWORK -> tr("Не удалось скачать обновление. Проверьте подключение к интернету.",
        "Could not download the update. Check your internet connection.")
    ApkIssue.LIMITED -> tr("GitHub ограничил запросы. Повторите попытку позже.","GitHub rate limit reached. Try again later.")
    ApkIssue.SOURCE -> tr("Адрес загрузки не прошёл проверку.","The download address could not be verified.")
    ApkIssue.SIZE -> tr("Размер файла не совпадает с указанным в релизе.","The file size does not match the release.")
    ApkIssue.HASH -> tr("Контрольная сумма SHA-256 не совпадает. Установка отменена.",
        "SHA-256 verification failed. Installation cancelled.")
    ApkIssue.STORAGE -> tr("Не удалось сохранить APK. Проверьте свободное место.","Could not save the APK. Check available storage.")
    ApkIssue.PACKAGE -> tr("APK повреждён или предназначен для другого приложения. Публичный APK не обновляет тестовую сборку.",
        "The APK is invalid or for another app. A public APK cannot update a test build.")
    ApkIssue.VERSION -> tr("Версия APK не совпадает с релизом или не новее установленной.",
        "The APK version does not match the release or is not newer than the installed version.")
    ApkIssue.SIGNATURE -> tr("Подпись APK не совпадает с подписью установленного приложения. Установка отменена.",
        "The APK signing certificate does not match the installed app. Installation cancelled.")
    ApkIssue.INSTALLER -> tr("Не удалось открыть настройки или установщик Android.","Could not open Android settings or the installer.")
}
