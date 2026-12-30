package dev.rw.console

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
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

@Composable internal fun NotificationSettings(m:PanelModel) {
    if(m.demo || m.session!=SessionKind.API)return
    val alerts=m.notifications
    val settings=alerts.settings
    val context=LocalContext.current
    var requestEpoch by rememberSaveable { mutableIntStateOf(-1) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if(requestEpoch==m.signInEpoch && m.connected && !m.covered && m.screen==Screen.NOTIFICATIONS) {
            denied=!allowed
            alerts.configure(alerts.settings.copy(enabled=allowed))
        }
        requestEpoch=-1
    }
    fun enable(on:Boolean) {
        if(on && Build.VERSION.SDK_INT>=33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestEpoch=m.signInEpoch
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            alerts.configure(settings.copy(enabled=on))
            denied=on && !alerts.granted
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("notification-settings"),contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item { SettingsPanel {
            AlertSwitch(tr("Уведомления панели","Panel notifications"),"notify-enabled",settings.enabled,::enable)
            Small(tr("Первая проверка запоминает текущее состояние. Уведомления приходят только при изменениях.",
                "The first check records the current state. Only changes trigger notifications."))
            if(!alerts.granted)Small(
                if(denied)tr("Android не разрешил уведомления. Проверки выключены.",
                    "Android denied notifications. Checks are off.")
                else tr("Для включения разрешите уведомления в Android.",
                    "Allow notifications in Android to enable checks."),
                Modifier.testTag("notify-permission"),color=amber)
            if(alerts.blocked.isNotEmpty() && settings.enabled)
                Small(tr("Отключено в Android","Blocked by Android")+" · "+
                    alerts.blocked.joinToString { it.title.value(m.russian) },color=amber)
            if(!alerts.granted || settings.enabled)TextButton(onClick={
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
                alerts.configure(settings.copy(minutes=it))
            }
            Small(if(m.stored)tr(
                "Проверки возможны только после входа. В фоне сеанс действует до 5 минут. После блокировки или остановки приложения снова войдите в панель.",
                "Checks require sign-in. A session can stay active in the background for up to 5 minutes. Sign in again after locking or restarting the app.")
            else tr("Без сохранённого профиля проверки работают только в открытом приложении. При переходе в фон настройки сбросятся.",
                "Without a saved profile, checks run only while the app is open. Leaving the app clears these settings."))
            Small(tr("Время приблизительное. Режим Doze и ограничения фоновой работы, в том числе на Huawei, могут задерживать проверки.",
                "Timing is approximate. Doze and background restrictions, including those on Huawei devices, can delay checks."))
        } }
        item { SettingsPanel {
            Heading(tr("События","Events"))
            for(topic in AlertTopic.entries) {
                val active=topic in settings.topics
                SectionRule()
                AlertSwitch(topic.title.show(),"notify-${topic.channel}",active) { checked ->
                    alerts.configure(settings.copy(topics=if(checked)settings.topics+topic else settings.topics-topic))
                }
                if(active)when(topic) {
                    AlertTopic.NODES -> Small(tr("Нода недоступна или снова в сети. Отключённые вручную ноды пропускаются.",
                        "A node goes offline or comes back online. Disabled nodes are skipped."))
                    AlertTopic.EXPIRY -> {
                        Small(tr("За выбранное число дней до окончания подписки и после истечения срока.",
                            "When a subscription expires and this many days before it expires."))
                        AlertChoices(AlertSettings.warnings,setOf(settings.days),tr(" дн."," d"),"days") {
                            alerts.configure(settings.copy(days=it))
                        }
                    }
                    AlertTopic.TRAFFIC -> {
                        Small(tr("Выберите один или несколько порогов. Безлимитные подписки пропускаются.",
                            "Choose one or more thresholds. Unlimited plans are skipped."))
                        AlertChoices(AlertSettings.thresholds,settings.percentages,"%","percent") { value ->
                            val old=settings.percentages
                            val next=if(value in old)old-value else old+value
                            if(next.isNotEmpty())alerts.configure(settings.copy(percentages=next))
                        }
                    }
                }
            }
            if(settings.topics.isEmpty())Small(tr("Выберите события, чтобы возобновить проверки.",
                "Select events to resume checks."),color=amber)
        } }
        if(settings.enabled || alerts.fault!=null)item { SettingsPanel {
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
                OutlinedButton(onClick={alerts.check(manual=true)},enabled=ready && !alerts.checking,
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
