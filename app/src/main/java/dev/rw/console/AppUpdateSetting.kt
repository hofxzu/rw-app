package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*

@Composable internal fun AppUpdateSetting(check:suspend (AppVersion)->AppUpdate={AppReleases.check(it)}) {
    val current=remember { AppVersion.installed(BuildConfig.VERSION_NAME) }
    val label=current?.let { "RW App ${it.number}" } ?: "RW App"
    var show by remember { mutableStateOf(false) }
    Group {
        ActionLine(tr("Проверить обновления на GitHub","Check for updates on GitHub"),Icons.Outlined.Refresh,
            note=label,tag="app-update-check") { show=true }
    }
    if(!show)return

    val close={show=false}
    val links=LocalUriHandler.current
    var result by remember { mutableStateOf<AppUpdate?>(null) }
    var openFailed by remember { mutableStateOf(false) }
    val state=result
    if(state==null)LaunchedEffect(Unit) {
        result=if(current==null)AppUpdate.Failed else check(current)
    }
    AlertDialog(onDismissRequest=close,title={Text(label)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(gap)) {
            if(state==null)LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(updateMessage(state),Modifier.testTag("app-update-status").semantics { liveRegion=LiveRegionMode.Polite })
            if(openFailed)Text(tr("Не удалось открыть GitHub. Проверьте, установлен ли браузер.",
                "Could not open GitHub. Check that a browser is installed."),
                Modifier.semantics { liveRegion=LiveRegionMode.Polite },color=palette.error)
        }
    },dismissButton={
        TextButton(close,Modifier.testTag("app-update-close")) {
            Text(if(state==null)tr("Отмена","Cancel") else tr("Закрыть","Close"))
        }
    },confirmButton={
        when(state) {
            is AppUpdate.Available -> TextButton(onClick={
                try {
                    links.openUri(state.version.releasePage)
                    close()
                } catch(_:RuntimeException) { openFailed=true }
            },modifier=Modifier.testTag("app-update-open")) { Text(tr("Открыть на GitHub","Open on GitHub")) }
            AppUpdate.Offline,AppUpdate.Timeout,AppUpdate.Failed ->
                TextButton({result=null},Modifier.testTag("app-update-retry")) { Text(tr("Повторить","Retry")) }
            else -> Unit
        }
    })
}

@Composable private fun updateMessage(state:AppUpdate?)=when(state) {
    null -> tr("Проверяем обновления…","Checking for updates…")
    AppUpdate.Current -> tr("У вас актуальная версия.","Your app is up to date.")
    is AppUpdate.Available -> tr(
        "Доступно обновление до RW App ${state.version.number}. Скачайте APK со страницы релиза на GitHub и подтвердите установку в Android.",
        "RW App ${state.version.number} is available. Download the APK from the GitHub release page and confirm installation in Android.")
    AppUpdate.NoRelease -> tr("Стабильных релизов пока нет.","No stable releases are available yet.")
    AppUpdate.Restricted -> tr("GitHub ограничил доступ. Повторите попытку позже.","GitHub has limited access. Try again later.")
    AppUpdate.RateLimited -> tr("Достигнут лимит запросов к GitHub. Повторите попытку позже.",
        "GitHub rate limit reached. Try again later.")
    AppUpdate.Offline -> tr("Не удалось подключиться к GitHub. Проверьте подключение к интернету.",
        "Could not reach GitHub. Check your internet connection.")
    AppUpdate.Timeout -> tr("GitHub не ответил вовремя. Повторите попытку.","GitHub took too long to respond. Try again.")
    AppUpdate.Failed -> tr("Не удалось проверить обновления. Повторите попытку позже.","Could not check for updates. Try again later.")
}
