package dev.rw.console

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.*

@Composable
fun Detail(m: PanelModel,d: JsonObject) {
    val user=m.screen==Screen.USER
    val state=if(user)d.text("status") else d.nodeState
    val traffic=d.child("userTraffic")
    LazyColumn(Modifier.fillMaxSize().testTag("detail"),state=pageScroll(),contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        item {
            Box(Modifier.fillMaxWidth().neutralGlass(30.dp)) {
                Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    val ref=if(user)"#"+d.text("id")+d.text("tag").let {if(it.isBlank())"" else "   ·   $it"}
                        else d.text("countryCode")+" · "+d.text("address")
                    Identity(d.text(if(user)"username" else "name"),ref,state,big=true,node=!user)
                    if(user)PresenceLine(d,m.userSnapshot,onGlass=true)
                    HorizontalDivider(color=palette.onSurface.copy(alpha=.18f),thickness=.65.dp)
                    if(user) {
                        val used=traffic.trafficBytes("usedTrafficBytes")
                        val limit=d.trafficBytes("trafficLimitBytes")
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            MetricValue(tr("Израсходовано","Used"),used?.let(::bytes)?:"—",Modifier.weight(1f))
                            MetricValue(tr("Лимит","Limit"),when {
                                limit==null -> "—"
                                limit>0 -> bytes(limit)
                                else -> tr("Без лимита","Unlimited")
                            },Modifier.weight(1f))
                        }
                        if(used!=null && limit!=null && limit>0)
                            TrafficTrack((used.toDouble()/limit).coerceIn(0.0,1.0).toFloat(),4.dp)
                    } else {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            MetricValue(tr("Онлайн","Online"),d.text("usersOnline").ifBlank{"—"},Modifier.weight(1f))
                            MetricValue(tr("Время работы Xray","Xray uptime"),duration(uptimeSeconds(d["xrayUptime"])),Modifier.weight(1f))
                        }
                        if(d.flag("isTrafficTrackingActive"))Traffic(d.trafficBytes("trafficUsedBytes"),
                            d.trafficBytes("trafficLimitBytes"),tr("Трафик и лимиты","Traffic and limits"))
                    }
                }
            }
        }
        item { if(user)UserActions(m,d) else NodeActions(m,d) }
        item {
            Group {
                ActionLine(tr("IP-подключения","IP connections"),Marks.Pulse,tag="connections",enabled=!m.busy,onClick=m::showConnections)
                SectionRule(Modifier.padding(start=32.dp))
                ActionLine(tr("История трафика","Traffic history"),Marks.Transfer,tag="usage-history",enabled=!m.busy,onClick=m::openUsage)
                SectionRule(Modifier.padding(start=32.dp))
                ActionLine(tr("Метаданные","Metadata"),Marks.Chip,tag="metadata-open",enabled=!m.busy,onClick=m::openMetadata)
                if(user)UserResources(m)
                if(!user) {
                    SectionRule()
                    ActionLine(tr("Геопроверка","Geocheck"),Marks.Globe,tag="geocheck-open",
                        enabled=!m.busy && (m.demo || supportsGeocheck(d)),onClick=m::openGeocheck)
                    if(!m.demo)when(geocheckSupport(d)) {
                        false -> Small(tr("Требуется Remnawave Node 3.3.0+","Requires Remnawave Node 3.3.0+"))
                        null -> Small(tr("Версия ноды неизвестна. Проверьте подключение и обновите данные.","Node version unavailable. Check connectivity and refresh data."))
                        true -> Unit
                    }
                }
            }
        }
        if(user) {
            item { LowerSection {
                SectionTitle(tr("Подписка","Subscription"))
                Value(tr("Истекает","Expires"),date(d.text("expireAt"),true))
                Value(tr("Всего трафика","Lifetime traffic"),traffic.trafficBytes("lifetimeUsedTrafficBytes")?.let(::bytes) ?: "—")
                val strategy=d.text("trafficLimitStrategy")
                Value(tr("Сброс","Reset"),resetOptions.find { it.id==strategy }?.name?.show() ?: strategy)
            } }
            item { LowerSection {
                SectionTitle(tr("Настройки доступа","Access settings"))
                Value(tr("Внутренние сквады","Internal squads"),d.items("activeInternalSquads").joinToString { it.text("name") })
                Value(tr("Внешний сквад","External squad"),d.text("externalSquadUuid"))
                Value(tr("Лимит HWID","HWID limit"),d.text("hwidDeviceLimit"))
                Value(tr("Тег","Tag"),d.text("tag"))
            } }
            item { LowerSection {
                SectionTitle(tr("Активность","Activity"))
                Value(tr("Создан","Created"),date(d.text("createdAt"),true))
                Value(tr("Первый вход","First seen"),date(traffic.text("firstConnectedAt"),true))
                Value(tr("Последняя нода","Last node"),traffic.text("lastConnectedNodeUuid"))
                Value(tr("Сброс трафика","Traffic reset"),date(d.text("lastTrafficResetAt")))
            } }
            item { LowerSection {
                SectionTitle(tr("Контактные данные","Contact details"))
                Value("Email",d.text("email"))
                Value("Telegram ID",d.text("telegramId"))
                Value(tr("Описание","Description"),d.text("description"))
            } }
        } else {
            item { LowerSection {
                SectionTitle(tr("Подробности","Details"))
                Value(tr("Адрес","Address"),d.text("address"))
                Value(tr("Порт","Port"),d.text("port"))
                Value(tr("Страна","Country"),d.text("countryCode"))
                Value(tr("Теги","Tags"),(d["tags"] as? JsonArray)?.joinToString { it.jsonPrimitive.content }.orEmpty())
                Value(tr("Последнее изменение","Last change"),date(d.text("lastStatusChange"),true))
                Value(tr("Примечание","Note"),d.text("note"))
                Value("UUID",d.text("uuid"))
            } }
            item { LowerSection {
                SectionTitle(tr("Конфигурация ядра","Core configuration"))
                val profile=d.child("configProfile")
                Value(tr("UUID профиля","Profile UUID"),profile.text("activeConfigProfileUuid"))
                Value(tr("Инбаунды","Inbounds"),profile.items("activeInbounds").joinToString { it.text("tag") })
                Value("Xray",d.child("versions").text("xray"))
                Value("Remnawave Node",d.child("versions").text("node"))
                Value(tr("Провайдер","Provider"),d.child("provider").text("name"))
                Value(tr("День сброса","Reset day"),d.text("trafficResetDay"))
            } }
            val system=d.child("system")
            if(system.isNotEmpty()) item { LowerSection {
                SectionTitle(tr("Система","System"))
                val info=system.child("info")
                Value("CPU",info.text("cpuModel"))
                Value(tr("Архитектура","Architecture"),info.text("arch"))
                Value(tr("ОС","OS"),info.text("platform")+" "+info.text("release"))
                Traffic(system.child("stats").trafficBytes("memoryUsed"),info.trafficBytes("memoryTotal")?.takeIf{it>0},"RAM")
            } }
        }
    }
}
