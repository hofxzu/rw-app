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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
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

private fun Set<AlertSource>.scopeList()=sortedBy { it.scope }.joinToString("\n") { it.scope }

@Composable private fun ReadPermissions(settings:AlertSettings) {
    if(settings.sources.isEmpty())return
    Small(tr("Нужные права отдельного токена","Required permissions for the separate token"))
    Text(settings.sources.scopeList(),style=MaterialTheme.typography.bodyMedium,fontFamily=mono)
    if(AlertSource.SQUADS in settings.sources)Small(tr(
        "Для личных лимитов проверяются настройки HWID. Список внешних групп нужен только при наличии пользователей в таких группах.",
        "Personal limits require HWID settings. The external squad list is used only for users in those squads."))
}

@Composable private fun OnlineThreshold(settings:AlertSettings,update:(AlertSettings)->Unit) {
    var draft by remember(settings.onlineLimit) { mutableStateOf(settings.onlineLimit.toString()) }
    val number=draft.toIntOrNull()?.takeIf { it in 1..1_000_000 }
    OutlinedTextField(draft,{ value -> if(value.length<=7 && value.all { it in '0'..'9' })draft=value },
        Modifier.fillMaxWidth().testTag("notify-load-limit"),shape=radius,singleLine=true,isError=number==null,
        label={Text(tr("Порог онлайн · 1–1 000 000","Online threshold · 1–1,000,000"))},
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
    if(draft!=settings.onlineLimit.toString())OutlinedButton(onClick={
        if(number!=null) {
            draft=number.toString()
            update(settings.copy(onlineLimit=number))
        }
    },enabled=number!=null,shape=radius,modifier=Modifier.testTag("notify-load-apply")) {
        Text(tr("Сохранить порог","Save threshold"))
    }
}

@Composable private fun TopicSettings(topic:AlertTopic,settings:AlertSettings,update:(AlertSettings)->Unit) {
    val active=topic in settings.topics
    AlertSwitch(topic.title.show(),"notify-${topic.channel}",active) { checked ->
        update(settings.copy(topics=if(checked)settings.topics+topic else settings.topics-topic))
    }
    if(!active)return
    when(topic) {
        AlertTopic.PANEL -> Small(tr("Две проверки подряд не смогли связаться с панелью при подтверждённой сети. После успешного ответа придёт одно уведомление о восстановлении.",
            "Two consecutive checks fail to reach the panel on a validated network. A successful response sends one recovery notice."))
        AlertTopic.ACCESS -> Small(tr("Сообщить об отказе в доступе или истечении токена. При частичном отказе остальные проверки продолжатся.",
            "Report denied access or token expiry. Other checks continue if only some permissions are missing."))
        AlertTopic.NODES -> Small(tr("Нода недоступна или снова в сети. Отключённые вручную ноды пропускаются.",
            "A node goes offline or comes back online. Disabled nodes are skipped."))
        AlertTopic.NODE_TRAFFIC -> {
            Small(tr("При 100% уведомляем всегда. Выберите дополнительные пороги. Учитываются только включённые ноды с учётом трафика и лимитом.",
                "Always notify at 100%. Choose earlier warnings. Only enabled nodes with tracking and a traffic limit are included."))
            AlertChoices(AlertSettings.nodeThresholds,settings.nodePercentages,"%","node-percent") { value ->
                val old=settings.nodePercentages
                update(settings.copy(nodePercentages=if(value in old)old-value else old+value))
            }
        }
        AlertTopic.LOAD -> {
            Small(tr("Два замера подряд на уровне порога или выше. Для восстановления нужны два замера не выше 90% порога.",
                "Two readings at or above the threshold. Recovery requires two readings at or below 90% of the threshold."))
            OnlineThreshold(settings,update)
        }
        AlertTopic.XRAY -> Small(tr("Время работы Xray уменьшилось при непрерывной связи с нодой. Причина перезапуска неизвестна.",
            "Xray uptime decreased while the node stayed online. The reason for a restart is unknown."))
        AlertTopic.BILLING -> {
            Small(tr("За выбранное число дней и при просрочке. День оплаты заканчивается в полночь по UTC.",
                "Warn this many days ahead and when overdue. The payment day ends at midnight UTC."))
            AlertChoices(AlertSettings.warnings,setOf(settings.billingDays),tr(" дн."," d"),"billing-days") {
                update(settings.copy(billingDays=it))
            }
        }
        AlertTopic.EXPIRY -> {
            Small(tr("За выбранное число дней до окончания подписки и после истечения срока.",
                "When a subscription expires and this many days before it expires."))
            AlertChoices(AlertSettings.warnings,setOf(settings.days),tr(" дн."," d"),"days") {
                update(settings.copy(days=it))
            }
        }
        AlertTopic.TRAFFIC -> {
            Small(tr("Выберите один или несколько порогов. Безлимитные подписки пропускаются.",
                "Choose one or more thresholds. Unlimited plans are skipped."))
            AlertChoices(AlertSettings.thresholds,settings.percentages,"%","percent") { value ->
                val old=settings.percentages
                val next=if(value in old)old-value else old+value
                if(next.isNotEmpty())update(settings.copy(percentages=next))
            }
        }
        AlertTopic.FIRST_CONNECTION -> Small(tr("Панель впервые зарегистрировала подключение после начала наблюдения.",
            "The panel recorded a first connection after monitoring began."))
        AlertTopic.NEW_DEVICE -> Small(tr("Новое устройство по сравнению с предыдущим полным списком HWID.",
            "A device was added since the previous complete HWID list."))
        AlertTopic.DEVICE_LIMIT -> Small(tr("Число устройств достигло явно заданного личного лимита при включённом HWID. Общий лимит не используется.",
            "The device count reached an explicit personal limit while HWID was enabled. The fallback limit is ignored."))
    }
}

@Composable private fun AlertFilter(users:Boolean,settings:AlertSettings,choose:()->Unit) {
    val ids=if(users)settings.targets.users else settings.targets.nodes
    OutlinedButton(onClick=choose,shape=radius,modifier=Modifier.fillMaxWidth()
        .testTag(if(users)"notify-select-users" else "notify-select-nodes")) {
        Text(when {
            users && ids.isEmpty() -> tr("Все пользователи · Выбрать","All users · Choose")
            ids.isEmpty() -> tr("Все ноды · Выбрать","All nodes · Choose")
            users -> tr("Выбрано пользователей","Selected users")+" · "+ids.size
            else -> tr("Выбрано нод","Selected nodes")+" · "+ids.size
        })
    }
    if(!users && ids.isNotEmpty() && AlertTopic.BILLING in settings.topics)
        Small(tr("Платежи без привязки к выбранным нодам пропускаются.",
            "Bills without a link to a selected node are skipped."))
}

@Composable private fun BackgroundKey(alerts:PanelNotifications,account:AlertAccount,cancel:()->Unit) {
    // Never put this draft or its confirmation in saved state, the ViewModel
    // or an ActivityResult request. The native password editor clears on release.
    var secret by remember { mutableStateOf("") }
    var confirmed by remember(alerts.settings.sources) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        secret=""
        confirmed=false
        cancel()
    }
    SectionRule()
    Heading(tr("Отдельный токен для чтения","Separate read-only token"))
    Small(tr("Создайте отдельный API-токен только для чтения. Исключите полный доступ и права на запись.",
        "Create a separate read-only API token. Exclude full access and write permissions."))
    ReadPermissions(alerts.settings)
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
    var review by remember(account,settings.enabled) { mutableStateOf<AlertSettings?>(null) }
    var log by remember(account,settings.enabled) { mutableStateOf(false) }
    var pickUsers by remember(account,settings.enabled) { mutableStateOf<Boolean?>(null) }
    fun update(next:AlertSettings) {
        if(alerts.additionalReads(next).isNotEmpty())review=next
        else alerts.configure(account,next)
    }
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
    if(alerts.loadingTargets) {
        Panel { Small(tr("Загрузка настроек…","Loading settings…")) }
        return
    }
    if(log && settings.enabled) {
        NotificationLog(alerts,account) { log=false }
        return
    }
    val users=pickUsers
    if(users!=null) {
        val targets=settings.targets
        NotificationPicker(m,users,if(users)targets.users else targets.nodes,{pickUsers=null}) { ids ->
            val filter=if(users)targets.copy(users=ids) else targets.copy(nodes=ids)
            update(settings.copy(targets=filter))
            pickUsers=null
        }
        return
    }
    review?.let { next ->
        AlertDialog(onDismissRequest={review=null},title={Text(tr("Дополнительные права","Additional permissions"))},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(tr("Для этих проверок отдельному токену нужны права чтения. Приложение не изменяет права токена.",
                    "These checks require additional read permissions on the separate token. The app cannot change its permissions."))
                Text(alerts.additionalReads(next).scopeList(),fontFamily=mono)
                Text(tr("Если доступ запрещён, откройте нужные права в панели и повторите проверку.",
                    "If access is denied, grant the required permissions in the panel and check again."))
            }},confirmButton={TextButton(onClick={
                review=null
                alerts.configure(account,next,confirmReads=true)
            },modifier=Modifier.testTag("notify-consent")) { Text(tr("Разрешить проверки","Allow checks")) }},
            dismissButton={TextButton(onClick={review=null},modifier=Modifier.testTag("notify-consent-cancel")) {
                Text(tr("Отмена","Cancel"))
            }})
    }
    LazyColumn(Modifier.fillMaxSize().testTag("notification-settings"),contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item { SettingsPanel {
            AlertSwitch(tr("Уведомления панели","Panel notifications"),"notify-enabled",settings.enabled,::enable)
            Small(tr("Первая успешная проверка каждого источника запоминает состояние без уведомлений. После смены порога или фильтра наблюдение за затронутыми событиями начнётся заново.",
                "The first successful check of each source is silent. Changing a threshold or filter starts a fresh baseline for affected events."))
            if(settings.enabled) {
                OutlinedButton(onClick={log=true},shape=radius,modifier=Modifier.fillMaxWidth().testTag("notify-history")) {
                    Text(tr("История уведомлений","Notification history"))
                }
                Small(tr("Фоновые проверки могут идти при заблокированном экране. При выключении токен и история уведомлений удалятся с устройства.",
                    "Background checks can run while the screen is locked. Turning them off removes the token and notification history from this device."))
                TextButton(onClick={enable(false)},modifier=Modifier.testTag("notify-remove")) {
                    Text(tr("Выключить и удалить токен","Turn off and remove token"),color=palette.error)
                }
            } else {
                if(entering && alerts.granted)key(account) { BackgroundKey(alerts,account,::cancel) }
                alerts.fault?.let { problem ->
                    Small(when {
                        problem==Fault.TOKEN -> tr("Нужен другой действительный API-токен только для чтения. Основной токен использовать нельзя.",
                            "Use a different, valid read-only API token. The main token cannot be used.")
                        alerts.unverifiedNetwork -> tr("Устройство не подтвердило доступ к сети. Проверьте подключение.",
                            "The device has no validated network. Check its connection.")
                        problem.stopsMonitoring -> AlertTopic.ACCESS.event(when(problem) {
                            Fault.UNAUTHORIZED -> 401
                            Fault.SESSION_EXPIRED -> 2
                            else -> 403
                        }).show()+". "+tr("Проверки выключены. Настройте фоновый токен заново.",
                            "Checks are off. Configure the background token again.")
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
            if(alerts.denied.isNotEmpty()) {
                Small(tr("Доступ к части данных запрещён. Проверьте права фонового токена и нажмите «Проверить сейчас».",
                    "Some data is unavailable. Check the background token permissions and tap Check now."),
                    Modifier.testTag("notify-denied"),color=amber)
                Text(alerts.denied.scopeList(),fontFamily=mono,color=amber)
            }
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
                update(settings.copy(minutes=it))
            }
            Small(tr("После перезагрузки разблокируйте устройство один раз. После принудительной остановки снова откройте приложение.",
                "Unlock the device once after a reboot. Open the app again after a force stop."))
            Small(tr("Время приблизительное. Режим Doze и ограничения фоновой работы, в том числе на Huawei, могут задерживать проверки.",
                "Timing is approximate. Doze and background restrictions, including those on Huawei devices, can delay checks."))
        } }
        item { SettingsPanel {
            Heading(tr("Панель и доступ","Panel and access"))
            TopicSettings(AlertTopic.PANEL,settings,::update)
            SectionRule()
            TopicSettings(AlertTopic.ACCESS,settings,::update)
        } }
        item { SettingsPanel {
            Heading(tr("Ноды и оплата","Nodes and billing"))
            AlertFilter(false,settings) { if(!alerts.provisioning) { entering=false;pickUsers=false } }
            for(topic in AlertTopic.entries.filter { it.forNode }) {
                SectionRule()
                TopicSettings(topic,settings,::update)
            }
        } }
        item { SettingsPanel {
            Heading(tr("Пользователи","Users"))
            AlertFilter(true,settings) { if(!alerts.provisioning) { entering=false;pickUsers=true } }
            for(topic in AlertTopic.entries.filter { it.forUser }) {
                SectionRule()
                TopicSettings(topic,settings,::update)
            }
            if(AlertSource.DEVICES in settings.sources)Small(tr(
                "Сравниваются только полные списки до $ALERT_DEVICE_LIMIT устройств на панели. Фильтр применяется на устройстве.",
                "Only complete panel lists of up to $ALERT_DEVICE_LIMIT devices are compared. Filtering happens on this device."))
        } }
        if(!entering)item { SettingsPanel {
            if(settings.topics.isEmpty())Small(tr("Выберите события, чтобы возобновить проверки.",
                "Select events to resume checks."),color=amber)
            else ReadPermissions(settings)
        } }
        if(settings.enabled || alerts.scheduleFailed)item { SettingsPanel {
            if(alerts.scheduleFailed)Small(tr("Android не запланировал фоновые проверки. Проверьте настройки приложения.",
                "Android could not schedule background checks. Check app settings."),color=amber)
            if(alerts.incomplete.isNotEmpty()) {
                Small(tr("Панель ответила. Не удалось завершить проверки для следующих источников.",
                    "The panel responded. Checks for the following sources could not finish."),
                    Modifier.testTag("notify-incomplete"),color=amber)
                Text(alerts.incomplete.scopeList(),fontFamily=mono,color=amber)
                if(alerts.fault==Fault.RATE_LIMIT)Small(describe(Fault.RATE_LIMIT),color=amber)
            }
            else if(alerts.unverifiedNetwork)Small(tr("Сеть устройства не подтверждена. Сбой не засчитан как недоступность панели.",
                "No validated device network. This check does not count towards a panel outage."),color=amber)
            else alerts.fault?.let { Small(describe(it),color=palette.error) }
            if(alerts.oversized)Small(tr("На панели больше $ALERT_DEVICE_LIMIT устройств. Сравнение HWID приостановлено до полного снимка.",
                "The panel has over $ALERT_DEVICE_LIMIT devices. HWID checks are paused until a complete snapshot is available."),color=amber)
            if(alerts.lastAttempt>0)Small(tr("Последняя попытка","Last attempt")+" · "+
                minuteString(Instant.ofEpochMilli(alerts.lastAttempt)))
            if(alerts.more)Small(tr("Большой список проверяется по частям. Следующая проверка продолжит обход.",
                "Large lists are checked in batches. The next check will continue where this one left off."))
            if(settings.enabled && settings.topics.any { it !in alerts.blocked }) {
                val wait=alerts.waitMillis(manual=true)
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
