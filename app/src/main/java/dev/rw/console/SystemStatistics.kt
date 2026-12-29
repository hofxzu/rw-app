package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate

internal val statisticPaths=setOf("system/stats/nodes","system/nodes/metrics","system/stats/http")
internal data class StatsSection<T>(val data:T?=null,val fault:Fault?=null)
internal data class NodeDay(val name:String,val day:LocalDate,val traffic:BigInteger)
internal data class TrafficMetric(val tag:String,val upload:String,val download:String)
internal data class NodeMetrics(val uuid:String,val name:String,val country:String,val provider:String,
    val online:Long,val inbounds:List<TrafficMetric>,val outbounds:List<TrafficMetric>)
internal data class RouteCount(val method:String,val route:String,val count:Int)
internal data class HttpCounts(val total:Int,val routes:List<RouteCount>)
internal data class SystemStatistics(val days:StatsSection<List<NodeDay>>,val metrics:StatsSection<List<NodeMetrics>>,
    val http:StatsSection<HttpCounts>)

private fun JsonObject.string(key:String):String =
    (get(key) as? JsonPrimitive)?.takeIf {it.isString}?.content ?: throw Problem(Fault.FORMAT)
private fun JsonObject.count(key:String):Long =
    (get(key) as? JsonPrimitive)?.takeUnless {it.isString}?.longOrNull?.takeIf {it>=0} ?: throw Problem(Fault.FORMAT)
private fun JsonObject.rows(key:String)=getValueOrFault(key).arr().map {it.obj()}
private fun calendarDay(value:String):LocalDate = try {
    if(value.length==10)LocalDate.parse(value)
    else Instant.parse(value).atOffset(java.time.ZoneOffset.UTC).toLocalDate()
} catch(_:java.time.DateTimeException) {throw Problem(Fault.FORMAT)}
internal fun checkedNodeDays(value:JsonObject)=value.rows("lastSevenDays").map { row ->
    val traffic=row.string("totalBytes").takeIf {it.length in 1..100 && it.all {c->c in '0'..'9'}}?.toBigIntegerOrNull()
        ?: throw Problem(Fault.FORMAT)
    NodeDay(row.string("nodeName"),calendarDay(row.string("date")),traffic)
}
private fun JsonObject.metrics(key:String)=rows(key).map { row ->
    TrafficMetric(row.string("tag"),row.string("upload"),row.string("download"))
}
internal fun checkedNodeMetrics(value:JsonObject)=value.rows("nodes").map { row ->
    val id=row.string("nodeUuid").takeIf {uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT)
    NodeMetrics(id,row.string("nodeName"),row.string("countryEmoji"),row.string("providerName"),
        row.count("usersOnline"),row.metrics("inboundsStats"),row.metrics("outboundsStats"))
}
internal fun checkedHttpCounts(value:JsonObject):HttpCounts {
    fun JsonObject.intCount(key:String)=count(key).takeIf {it<=Int.MAX_VALUE}?.toInt() ?: throw Problem(Fault.FORMAT)
    return HttpCounts(value.intCount("total"),value.rows("routes").map {row ->
        RouteCount(row.string("method"),row.string("route"),row.intCount("count"))
    }.sortedByDescending {it.count})
}
internal suspend fun <T> section(read:suspend ()->T):StatsSection<T> = try {
    StatsSection(data=read())
} catch(e:Problem) {
    if(e.fault in setOf(Fault.UNAUTHORIZED,Fault.ADMIN_RESTRICTED,Fault.SESSION_EXPIRED))throw e
    StatsSection(fault=e.fault)
}
internal suspend fun Gateway.systemStatistics():SystemStatistics=coroutineScope {
    val days=async {section {checkedNodeDays(get("system/stats/nodes").obj())}}
    val metrics=async {section {checkedNodeMetrics(get("system/nodes/metrics").obj())}}
    val http=async {section {checkedHttpCounts(get("system/stats/http").obj())}}
    SystemStatistics(days.await(),metrics.await(),http.await())
}
internal fun statsBytes(amount:BigInteger)=if(amount<=BigInteger.valueOf(Long.MAX_VALUE))bytes(amount.toLong()) else "$amount B"

private enum class StatisticsTab { TRAFFIC, METRICS, HTTP }
@Composable private fun StatisticsTab.label()=when(this) {
    StatisticsTab.TRAFFIC->tr("Трафик","Traffic")
    StatisticsTab.METRICS->tr("Метрики","Metrics")
    StatisticsTab.HTTP->"HTTP"
}
@Composable internal fun StatisticsError(m:PanelModel,fault:Fault,scope:String) {
    Panel {
        Notice(fault,if(fault==Fault.FORBIDDEN)null else m::reload)
        if(fault==Fault.FORBIDDEN) {
            val permission=when(scope) {
                "system:nodes-statistics"->tr("просмотр статистики трафика нод","viewing node traffic statistics")
                "system:nodes-metrics"->tr("просмотр метрик нод","viewing node metrics")
                "system:http"->tr("просмотр статистики HTTP-запросов","viewing HTTP request statistics")
                "system:recap"->tr("просмотр сводки","viewing the recap")
                "system:digest"->tr("просмотр краткой сводки","viewing the digest")
                "node-plugins:torrent-blocker-stats"->tr("просмотр статистики Torrent Blocker","viewing Torrent Blocker statistics")
                "node-plugins:torrent-blocker-reports"->tr("просмотр отчётов Torrent Blocker","viewing Torrent Blocker reports")
                "bandwidth-stats:nodes-users-usage"->tr("просмотр трафика группы нод","viewing node group traffic")
                "bandwidth-stats:node-usage"->tr("просмотр истории трафика ноды","viewing node traffic history")
                else->tr("просмотр этих данных","viewing these data")
            }
            Small(tr("Нужно разрешение API-токена на ","An API-token permission is needed for ")+permission+" ($scope)")
        }
    }
}
@Composable internal fun SystemStatisticsPage(m:PanelModel,data:SystemStatistics) {
    var tab by remember { mutableStateOf(StatisticsTab.TRAFFIC) }
    var hideZero by remember { mutableStateOf(true) }
    val state=rememberLazyListState()
    LaunchedEffect(tab){state.scrollToItem(0)}
    LazyColumn(Modifier.fillMaxSize().testTag("statistics"),state=state,contentPadding=screenPadding(top=8.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            StatisticsTab.entries.forEach {value ->
                GlassFilterChip(tab==value,{tab=value},{Text(value.label(),maxLines=1,overflow=TextOverflow.Ellipsis)},modifier=Modifier.weight(1f).testTag("statistics-tab-${value.name}"))
            }
        }}
        when(tab) {
            StatisticsTab.TRAFFIC -> {
                data.days.fault?.let {fault->item {StatisticsError(m,fault,"system:nodes-statistics")}}
                data.days.data?.let {days ->
                    item {FocusPanel {
                        SectionTitle(tr("Трафик за 7 дней","Traffic for 7 days"))
                        Small(tr("Даты и данные панели · только существующие записи","Panel dates and data · existing records only"))
                        Value(tr("Всего по записям","Recorded total"),statsBytes(days.fold(BigInteger.ZERO){sum,row->sum+row.traffic}))
                    }}
                    if(days.isEmpty())item {EmptyResults()}
                    items(days.groupBy {it.day}.toSortedMap(reverseOrder()).entries.toList()) { (day,rows) ->
                        Panel(Modifier.testTag("statistics-day")) {
                            Heading(day.toString())
                            val total=rows.fold(BigInteger.ZERO){sum,row->sum+row.traffic}
                            Value(tr("Всего","Total"),statsBytes(total))
                            rows.sortedByDescending {it.traffic}.forEach {row->Value(row.name,statsBytes(row.traffic))}
                        }
                    }
                }
            }
            StatisticsTab.METRICS -> {
                data.metrics.fault?.let {fault->item {StatisticsError(m,fault,"system:nodes-metrics")}}
                data.metrics.data?.let {rows ->
                    item {FocusPanel {
                        SectionTitle(tr("Метрики нод","Node metrics"))
                        Small(tr("Снимок при обновлении · значения сервера","Snapshot on refresh · server values"))
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("statistics-hide-zero")
                            .toggleable(hideZero,role=Role.Switch) {hideZero=it},verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                            Text(tr("Скрыть нулевые значения","Hide zero values"),Modifier.weight(1f))
                            Switch(hideZero,onCheckedChange=null)
                        }
                    }}
                    if(rows.isEmpty())item {EmptyResults()}
                    items(rows) {node ->
                        Panel(Modifier.testTag("statistics-node")) {
                            Heading(node.country+" "+node.name)
                            if(node.provider!="unknown")Small(node.provider)
                            Value(tr("Онлайн","Online"),node.online.toString())
                            listOf(tr("Входящие","Inbound") to node.inbounds,tr("Исходящие","Outbound") to node.outbounds).forEach { (title,metrics) ->
                                val visible=metrics.filter {!hideZero || it.upload!="0" || it.download!="0"}
                                if(visible.isNotEmpty()) {
                                    Heading(title)
                                    visible.forEach {metric ->
                                        Small(metric.tag,color=palette.primary)
                                        Value(tr("Отправлено","Upload"),metric.upload)
                                        Value(tr("Получено","Download"),metric.download)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            StatisticsTab.HTTP -> {
                data.http.fault?.let {fault->item {StatisticsError(m,fault,"system:http")}}
                data.http.data?.let {http ->
                    item {FocusPanel {
                        SectionTitle(tr("HTTP-запросы","HTTP requests"))
                        Value(tr("Всего","Total"),http.total.toString())
                        Value(tr("Маршрутов","Routes"),http.routes.size.toString())
                    }}
                    if(http.routes.isEmpty())item {EmptyResults()}
                    items(http.routes) {route ->
                        Panel(Modifier.testTag("statistics-route")) {
                            Text(route.method,color=palette.primary)
                            Text(route.route)
                            Value(tr("Запросов","Requests"),route.count.toString())
                        }
                    }
                }
            }
        }
    }
}

internal fun demoStatistics(path:String,nodes:List<JsonObject>):JsonObject=when(path) {
    "system/stats/nodes"->buildJsonObject {
        put("lastSevenDays",buildJsonArray {
            repeat(7){day->nodes.take(3).forEachIndexed {index,node ->
                add(buildJsonObject {
                    put("nodeName",node.text("name"))
                    put("date",LocalDate.of(2026,1,7).minusDays(day.toLong()).toString())
                    put("totalBytes",((index+1L)*(day+1)*1073741824L).toString())
                })
            }}
        })
    }
    "system/nodes/metrics"->buildJsonObject {
        put("nodes",buildJsonArray {
            nodes.take(3).forEach {node->add(buildJsonObject {
                put("nodeUuid",node.text("uuid"));put("nodeName",node.text("name"))
                put("countryEmoji","");put("providerName","Demo Cloud");put("usersOnline",3)
                for(key in listOf("inboundsStats","outboundsStats"))put(key,buildJsonArray {
                    add(buildJsonObject {put("tag","demo");put("upload","2 GiB");put("download","3 GiB")})
                    add(buildJsonObject {put("tag","idle");put("upload","0");put("download","0")})
                })
            })}
        })
    }
    "system/stats/http"->buildJsonObject {
        put("total",42);put("routes",buildJsonArray {
            add(buildJsonObject {put("method","GET");put("route","/api/users");put("count",30)})
            add(buildJsonObject {put("method","GET");put("route","/api/nodes");put("count",12)})
        })
    }
    else->throw Problem(Fault.UNSUPPORTED)
}
