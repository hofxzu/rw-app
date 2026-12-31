package dev.rw.console

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.serialization.json.*

@Composable fun ActionLine(title: String, icon: ImageVector, tint: Color=violet,
                           note: String?=null, tag:String="", enabled:Boolean=true, onClick: ()->Unit) {
    Row(Modifier.fillMaxWidth().then(if(tag.isEmpty())Modifier else Modifier.testTag(tag)).clickable(enabled=enabled,role=Role.Button,onClick=onClick)
        .heightIn(min=50.dp).padding(vertical=10.dp,horizontal=2.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Tile(icon,if(enabled)tint else muted.copy(alpha=.55f))
        Column(Modifier.weight(1f)) {
            Text(title,style=MaterialTheme.typography.bodyMedium,color=when {
                !enabled -> muted
                tint==palette.error -> tint
                else -> palette.onSurface
            })
            if(note!=null) Small(note)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,null,tint=muted,modifier=Modifier.size(19.dp))
    }
}
@Composable fun More(m: PanelModel,state:LazyListState,logout:()->Unit) {
    val perf=LocalDockPerf.current
    val context=LocalContext.current
    val updates=viewModel { AppUpdateModel() }
    LazyColumn(Modifier.fillMaxSize().testTag("more"),state=state,contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item { Column {
            SectionTitle(tr("Управление","Management"),Modifier.padding(bottom=8.dp))
            Group {
                Area.entries.forEachIndexed { i,area ->
                    if(i>0)SectionRule(Modifier.padding(start=34.dp))
                    ActionLine(area.title.show(),when(area){
                        Area.INTERNAL,Area.EXTERNAL -> Marks.People
                        Area.PROFILE -> Marks.Grid
                        Area.SNIPPET -> Icons.Outlined.Edit
                        Area.HOST -> Marks.Nodes
                        Area.TEMPLATE -> Icons.AutoMirrored.Outlined.List
                        Area.PAGE -> Marks.Globe
                    },tag="area-"+area.name) { m.browse(area) }
                }
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Настройки подписки","Subscription settings"),Marks.Shield,tag="tool-subscription-settings") {m.go(Screen.SUBSCRIPTION_SETTINGS)}
            }
        } }
        item { Column {
            SectionTitle(tr("Диагностика","Diagnostics"),Modifier.padding(top=10.dp,bottom=8.dp))
            Group {
                ActionLine(tr("Инспектор HWID","HWID inspector"),Marks.Shield,tag="tool-hwid") {m.go(Screen.HWID_INSPECTOR)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Инспектор SRH","SRH inspector"),Marks.Clock,tag="tool-srh") {m.go(Screen.SRH_INSPECTOR)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Torrent Blocker","Torrent Blocker"),Marks.Shield,tag="tool-torrent") {m.go(Screen.TORRENT_REPORTS)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Обозреватель сессий","Sessions explorer"),Marks.Pulse,tag="tool-sessions") {m.go(Screen.SESSIONS_EXPLORER)}
            }
        } }
        item { Column {
            SectionTitle(tr("Система и статистика","System and statistics"),Modifier.padding(top=10.dp,bottom=8.dp))
            Group {
                ActionLine(tr("Инфра-биллинг","Infra billing"),Marks.Clock,tag="tool-infra-billing") {m.go(Screen.INFRA_BILLING)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Статистика","Statistics"),Marks.Pulse,tag="tool-statistics") {m.go(Screen.SYSTEM_STATISTICS)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Конфигурация панели","Panel configuration"),Marks.Grid,tag="tool-system-config") {m.go(Screen.SYSTEM_CONFIGURATION)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Генерация ключей","Key generation"),Marks.Shield,tag="tool-keygen") {m.go(Screen.KEY_TOOLS)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("История трафика","Traffic history"),Marks.Transfer,tag="tool-usage") {m.go(Screen.ALL_USAGE)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Трафик группы нод","Node group traffic"),Marks.Pulse,tag="tool-group-usage") {m.go(Screen.GROUP_USAGE)}
                SectionRule(Modifier.padding(start=34.dp))
                ActionLine(tr("Сводка","Recap"),Marks.Pulse,tag="tool-recap") {m.go(Screen.RECAP)}
            }
        } }
        item { SettingsPanel {
            Heading(if(m.demo)tr("Автономное демо","Offline demo") else tr("Подключение","Connection"))
            Small(if(m.demo) tr("Синтетические данные · без сети","Fictional data · offline") else "HTTPS · ${m.panelVersionLabel}")
            ActionLine(tr("Уведомления","Notifications"),Icons.Outlined.Notifications,tag="notifications",
                enabled=m.canConfigureAlerts,note=when {
                    m.demo -> tr("Недоступны в демо","Unavailable in demo")
                    !m.canConfigureAlerts -> tr("Нужен вход с API-токеном","Sign in with an API token")
                    m.notifications.fault?.stopsMonitoring==true -> tr("Проверьте фоновый токен","Check the background token")
                    m.notifications.settings.enabled -> tr("Включены","On")
                    else -> tr("Выключены","Off")
                }) { m.go(Screen.NOTIFICATIONS) }
            if(!m.demo && m.stored) ActionLine(tr("Заблокировать","Lock"),Icons.Outlined.Lock,onClick=m::lock)
            ActionLine(logoutLabel(m),Icons.AutoMirrored.Outlined.ExitToApp,palette.error,tag="profile-logout",onClick=logout)
        } }
        item { Panel {
            SectionTitle(tr("Оформление","Appearance"))
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                GlassFilterChip(m.russian,{m.language(true)},{Text("Русский")},modifier=Modifier.testTag("ru"))
                GlassFilterChip(!m.russian,{m.language(false)},{Text("English")},modifier=Modifier.testTag("en"))
            }
            SectionRule()
            AccentSetting(m.accentRgb,m::applyAccent)
            SectionRule()
            Appearance.entries.forEach { a ->
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable { m.theme(a) }.testTag("theme-$a"),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    RadioButton(m.appearance==a,onClick=null)
                    Text(when(a){
                        Appearance.SYSTEM->tr("Как на устройстве","Use device theme")
                        Appearance.DARK->tr("Тёмная","Dark")
                        Appearance.OLED->tr("OLED · чёрная","OLED · black")
                        Appearance.LIGHT->tr("Светлая","Light")
                    },style=MaterialTheme.typography.bodyMedium)
                }
            }
        } }
        item { Panel {
            Heading(tr("Качество жидкого стекла","Liquid glass quality"))
            Small(tr("Стандартное — матовое стекло без живого размытия. Максимум — полные эффекты. Нет — непрозрачная панель.","Standard uses a frosted material without live blur. Maximum uses full effects. Off uses a solid dock."))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                DockRenderMode.entries.forEach {mode->
                    FilterChip(selected=m.dockRenderMode==mode,enabled=perf?.active!=true,onClick={m.dockRenderMode(mode)},shape=radius,
                        label={Text(when(mode) {
                            DockRenderMode.STANDARD->tr("Стандартное","Standard")
                            DockRenderMode.MAXIMUM->tr("Максимум","Maximum")
                            DockRenderMode.OFF->tr("Нет","Off")
                        })},modifier=Modifier.testTag("dock-mode-${mode.wire}"))
                }
            }
        } }
        if(!m.demo)item { Panel {
            Heading(tr("Экспериментальные функции","Experimental features"))
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).testTag("node-integrations")
                .toggleable(m.nodeIntegrations,role=Role.Switch,onValueChange=m::showIntegrations),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(tr("Интеграции нод","Node integrations"),Modifier.weight(1f))
                Switch(m.nodeIntegrations,onCheckedChange=null)
            }
            Small(tr("Показывает связанные поля на этом устройстве. Права проверяет панель.",
                "Show related fields on this device. The panel controls access."))
        } }
        if(perf!=null)item {Panel {
            Heading(tr("Диагностика анимации","Animation diagnostics"))
            Small(tr("Только время кадров при касаниях вкладок. Без адресов, токенов, аккаунтов или отправки по сети.","Only frame timings during tab presses. No addresses, tokens, accounts or network transmission."))
            OutlinedButton(onClick={
                if(perf.active) {
                    val report=perf.stop()
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Dock timings",report))
                    m.notice=Label("Время кадров скопировано","Frame timings copied")
                } else if(!perf.start(m.dockRenderMode))m.notice=Label("Диагностика недоступна","Diagnostics unavailable")
            },modifier=Modifier.fillMaxWidth().testTag("dock-perf"),shape=radius) {
                Text(if(perf.active)tr("Остановить и скопировать","Stop and copy") else tr("Начать замер","Start recording"))
            }
            if(perf.report.isNotEmpty())SelectionContainer {Text(perf.report,Modifier.testTag("dock-perf-report"),style=MaterialTheme.typography.bodySmall)}
        } }
        item { AppUpdateSetting(updates) }
    }
    if(m.screen==Screen.MORE)AppUpdateDialog(updates) { m.connected && !m.covered && m.screen==Screen.MORE }
}
