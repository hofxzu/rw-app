package dev.rw.console

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import java.time.Instant

@Composable private fun AlertSwitch(title:String,tag:String,checked:Boolean,change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).testTag(tag)
        .toggleable(checked,role=Role.Switch,onValueChange=change),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        Switch(checked,onCheckedChange=null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun AlertChoices(values:List<Int>,selected:Set<Int>,suffix:String,tag:String,choose:(Int)->Unit) {
    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        values.forEach { value ->
            GlassFilterChip(value in selected,{ choose(value) },{ Text("$value$suffix") },
                Modifier.testTag("notify-$tag-$value"))
        }
    }
}

@Composable private fun BackgroundKey(alerts:PanelNotifications,account:AlertAccount,cancel:()->Unit) {
    // Never put this draft or its confirmation in saved state, the ViewModel
    // or an ActivityResult request. The native password editor clears on release.
    var secret by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        secret=""
        confirmed=false
        cancel()
    }
    SectionRule()
    Heading(tr("Отдельный токен для чтения","Separate read-only token"))
    Small(tr("Создайте в панели API-токен только с правами nodes:list для нод и users:list для подписок и трафика. Оставьте только нужные права.",
        "Create an API token in the panel with only nodes:list for nodes and users:list for subscriptions and traffic. Grant only the permissions you need."))
    Small(tr("Панель позволяет проверить чтение, но не показывает приложению все права токена. Сверьте их в панели.",
        "The panel lets the app verify read access but does not report all token permissions. Check them in the panel."),color=amber)
    Small(tr("Адрес и этот токен сохранятся на устройстве в зашифрованном виде. После первой разблокировки приложение сможет проверять панель без биометрии, даже при заблокированном экране.",
        "The address and this token will be encrypted on this device. After the first unlock, the app can check the panel without biometrics, even while the screen is locked."))
    ProtectedSecretField(secret,{secret=it},tr("Фоновый API-токен","Background API token"),
        modifier=Modifier.fillMaxWidth().testTag("notify-token"),enabled=!alerts.provisioning)
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("notify-confirm")
        .toggleable(confirmed,enabled=!alerts.provisioning,role=Role.Checkbox) { confirmed=it },
        verticalAlignment=Alignment.CenterVertically) {
        Checkbox(checked=confirmed,onCheckedChange=null,enabled=!alerts.provisioning)
        Spacer(Modifier.width(10.dp))
        Text(tr("Подтверждаю, что это отдельный токен только для чтения. Разрешаю фоновые проверки.",
            "I confirm this is a separate read-only token and allow background checks."),style=MaterialTheme.typography.bodyMedium)
    }
    Button(onClick={
        alerts.enable(account,secret,confirmed)
        secret=""
        confirmed=false
    },enabled=!alerts.provisioning && confirmed && secret.isNotBlank() && alerts.settings.topics.isNotEmpty(),
        modifier=Modifier.fillMaxWidth().testTag("notify-save"),shape=radius) {
        Text(if(alerts.provisioning)tr("Проверяем…","Checking…") else tr("Проверить и включить","Verify and enable"))
    }
    TextButton(onClick=cancel,modifier=Modifier.testTag("notify-cancel")) { Text(tr("Отмена","Cancel")) }
}

@Composable internal fun NotificationSettings(m:PanelModel) {
    if(!m.canConfigureAlerts)return
    val account=m.alertAccount ?: return
    val alerts=m.notifications
    val settings=alerts.settings
    val context=LocalContext.current
    var requestEpoch by rememberSaveable { mutableIntStateOf(-1) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var entering by remember(account) { mutableStateOf(false) }
    fun cancel() {
        entering=false
        if(alerts.owns(account) && alerts.provisioning)alerts.disable()
    }
    BackHandler(enabled=entering, onBack=::cancel)
    DisposableEffect(account) {
        onDispose { if(alerts.owns(account) && alerts.provisioning)alerts.disable() }
    }
    LaunchedEffect(settings.enabled,alerts.granted) {
        if(settings.enabled || !alerts.granted)entering=false
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if(requestEpoch==m.signInEpoch && alerts.owns(account) && m.canConfigureAlerts && m.screen==Screen.NOTIFICATIONS) {
            alerts.refresh()
            denied=!allowed || !alerts.granted
            entering=!denied
        }
        requestEpoch=-1
    }
    fun enable(on:Boolean) {
        if(!alerts.owns(account))return
        if(!on) {
            entering=false
            alerts.disable()
        } else if(Build.VERSION.SDK_INT>=33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestEpoch=m.signInEpoch
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            alerts.refresh()
            denied=!alerts.granted
            entering=!denied
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("notification-settings"),contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item { SettingsPanel {
            AlertSwitch(tr("Уведомления панели","Panel notifications"),"notify-enabled",settings.enabled,::enable)
            Small(tr("Первая проверка запоминает текущее состояние. Уведомления приходят только при изменениях.",
                "The first check records the current state. Only changes trigger notifications."))
            if(settings.enabled) {
                Small(tr("Фоновые проверки могут идти при заблокированном экране. При выключении токен и история проверок удалятся с устройства.",
                    "Background checks can run while the screen is locked. Turning them off removes the token and check history from this device."))
                TextButton(onClick={enable(false)},modifier=Modifier.testTag("notify-remove")) {
                    Text(tr("Выключить и удалить токен","Turn off and remove token"),color=palette.error)
                }
            } else {
                if(entering && alerts.granted)key(account) { BackgroundKey(alerts,account,::cancel) }
                alerts.fault?.let { problem ->
                    Small(when {
                        problem==Fault.TOKEN -> tr("Нужен другой действительный API-токен только для чтения. Основной токен использовать нельзя.",
                            "Use a different, valid read-only API token. The main token cannot be used.")
                        problem.stopsMonitoring -> tr("Фоновый токен отклонён, истёк или не имеет нужных прав. Проверки выключены. Настройте токен заново.",
                            "The background token was rejected, expired or lacks permissions. Checks are off. Set up a token again.")
                        problem==Fault.STORAGE -> tr("Не удалось открыть хранилище фонового токена. Настройте его заново.",
                            "Could not access background token storage. Set up the token again.")
                        else -> describe(problem)
                    },Modifier.testTag("notify-error"),color=palette.error)
                }
            }
            if(!alerts.granted)Small(
                if(denied)tr("Android не разрешил уведомления. Проверки выключены.",
                    "Android denied notifications. Checks are off.")
                else tr("Для включения разрешите уведомления в Android.",
                    "Allow notifications in Android to enable checks."),
                Modifier.testTag("notify-permission"),color=amber)
            if(alerts.blocked.isNotEmpty())
                Small(tr("Отключено в Android","Blocked by Android")+" · "+
                    alerts.blocked.joinToString { it.title.value(m.russian) },color=amber)
            if(!alerts.granted || settings.enabled || alerts.blocked.isNotEmpty())TextButton(onClick={
                try {
                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))
                } catch(_:RuntimeException) {
                    m.notice=Label("Не удалось открыть настройки Android","Could not open Android settings")
                }
            },modifier=Modifier.testTag("notify-system")) { Text(tr("Настройки Android","Android settings")) }
        } }
        item { SettingsPanel {
            Heading(tr("Интервал проверки","Check interval"))
            AlertChoices(AlertSettings.intervals,setOf(settings.minutes),tr(" мин"," min"),"minutes") {
                alerts.configure(account,settings.copy(minutes=it))
            }
            Small(tr("После перезагрузки разблокируйте устройство один раз. После принудительной остановки снова откройте приложение.",
                "Unlock the device once after a reboot. Open the app again after a force stop."))
            Small(tr("Время приблизительное. Режим Doze и ограничения фоновой работы, в том числе на Huawei, могут задерживать проверки.",
                "Timing is approximate. Doze and background restrictions, including those on Huawei devices, can delay checks."))
        } }
        item { SettingsPanel {
            Heading(tr("События","Events"))
            for(topic in legacyTopics) {
                val active=topic in settings.topics
                SectionRule()
                AlertSwitch(topic.title.show(),"notify-${topic.channel}",active) { checked ->
                    alerts.configure(account,settings.copy(topics=if(checked)settings.topics+topic else settings.topics-topic))
                }
                if(active)when(topic) {
                    AlertTopic.NODES -> Small(tr("Нода недоступна или снова в сети. Отключённые вручную ноды пропускаются.",
                        "A node goes offline or comes back online. Disabled nodes are skipped."))
                    AlertTopic.EXPIRY -> {
                        Small(tr("За выбранное число дней до окончания подписки и после истечения срока.",
                            "When a subscription expires and this many days before it expires."))
                        AlertChoices(AlertSettings.warnings,setOf(settings.days),tr(" дн."," d"),"days") {
                            alerts.configure(account,settings.copy(days=it))
                        }
                    }
                    AlertTopic.TRAFFIC -> {
                        Small(tr("Выберите один или несколько порогов. Безлимитные подписки пропускаются.",
                            "Choose one or more thresholds. Unlimited plans are skipped."))
                        AlertChoices(AlertSettings.thresholds,settings.percentages,"%","percent") { value ->
                            val old=settings.percentages
                            val next=if(value in old)old-value else old+value
                            if(next.isNotEmpty())alerts.configure(account,settings.copy(percentages=next))
                        }
                    }
                    else -> Unit
                }
            }
            if(settings.topics.isEmpty())Small(tr("Выберите события, чтобы возобновить проверки.",
                "Select events to resume checks."),color=amber)
        } }
        if(settings.enabled || alerts.scheduleFailed)item { SettingsPanel {
            if(alerts.scheduleFailed)Small(tr("Android не запланировал фоновые проверки. Проверьте настройки приложения.",
                "Android could not schedule background checks. Check app settings."),color=amber)
            alerts.fault?.let { Small(describe(it),color=palette.error) }
            if(alerts.lastAttempt>0)Small(tr("Последняя попытка","Last attempt")+" · "+
                minuteString(Instant.ofEpochMilli(alerts.lastAttempt)))
            if(alerts.more)Small(tr("Большой список проверяется по частям. Следующая проверка продолжит обход.",
                "Large lists are checked in batches. The next check will continue where this one left off."))
            if(settings.enabled && settings.topics.any { it !in alerts.blocked }) {
                val wait=if(alerts.fault==Fault.RATE_LIMIT)settings.minutes*60_000L else 60_000L
                val ready by produceState(false,alerts.lastAttempt,wait) {
                    val left=alerts.lastAttempt+wait-System.currentTimeMillis()
                    if(left in 1..wait) {
                        value=false
                        delay(left)
                    }
                    value=true
                }
                OutlinedButton(onClick={if(alerts.owns(account))alerts.check(manual=true)},enabled=ready && !alerts.checking,
                    modifier=Modifier.fillMaxWidth().testTag("notify-check"),shape=radius) {
                    Text(when {
                        alerts.checking -> tr("Проверяем…","Checking…")
                        !ready -> tr("Повторить позже","Try again later")
                        else -> tr("Проверить сейчас","Check now")
                    })
                }
            }
        } }
    }
}
