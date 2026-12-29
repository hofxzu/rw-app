package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

internal data class RecapData(val monthUsers:Long,val monthTraffic:BigInteger,
    val users:Long,val nodes:Long,val traffic:BigInteger,val ram:BigInteger,val cores:Long,
    val countries:Long,val version:String,val initDate:String)
internal data class DigestData(val created:Long,val expired:Long,val traffic:BigInteger,
    val newUsersTraffic:BigInteger,val devices:Long)
internal data class RecapOverview(val recap:StatsSection<RecapData>,val digest:StatsSection<DigestData>)
private fun JsonObject.string(key:String)=(get(key) as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.FORMAT)
private fun JsonObject.count(key:String)=(get(key) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull?.takeIf{it>=0} ?: throw Problem(Fault.FORMAT)
private fun JsonObject.byteCount(key:String)=string(key).takeIf{it.length in 1..100 && it.all{c->c in '0'..'9'}}?.toBigIntegerOrNull() ?: throw Problem(Fault.FORMAT)

internal fun checkedRecap(row:JsonObject):RecapData {
    val month=row.getValueOrFault("thisMonth").obj()
    val total=row.getValueOrFault("total").obj()
    val raw=row.string("initDate")
    val date=runCatching{OffsetDateTime.parse(raw).toLocalDate()}
        .recoverCatching{LocalDateTime.parse(raw).toLocalDate()}.getOrElse{throw Problem(Fault.FORMAT)}
    return RecapData(month.count("users"),month.byteCount("traffic"),total.count("users"),total.count("nodes"),
        total.byteCount("traffic"),total.byteCount("nodesRam"),total.count("nodesCpuCores"),
        total.count("distinctCountries"),row.string("version"),date.toString())
}
internal fun checkedDigest(row:JsonObject):DigestData {
    val users=row.getValueOrFault("users").obj()
    val traffic=row.getValueOrFault("traffic").obj()
    return DigestData(users.count("createdCount"),users.count("expiredCount"),traffic.byteCount("totalBytes"),
        traffic.byteCount("byUsersCreatedInRangeBytes"),row.getValueOrFault("hwidDevices").obj().count("createdCount"))
}
internal fun UsageRange.digestQuery()=mapOf("start" to start.toString()+"T00:00:00Z",
    "end" to end.plusDays(1).toString()+"T00:00:00Z")
internal suspend fun Gateway.recapOverview(range:UsageRange):RecapOverview=coroutineScope {
    val recap=async {section {checkedRecap(get("system/stats/recap").obj())}}
    val digest=async {section {checkedDigest(get("system/stats/digest",range.digestQuery()).obj())}}
    RecapOverview(recap.await(),digest.await())
}
@Composable internal fun RecapPage(m:PanelModel,data:RecapOverview) {
    val range=m.recapRange
    val today=LocalDate.now(ZoneOffset.UTC)
    var from by remember(range){mutableStateOf(range.start.toString())}
    var till by remember(range){mutableStateOf(range.end.toString())}
    val next=remember(from,till){runCatching{UsageRange(LocalDate.parse(from),LocalDate.parse(till))}.getOrNull()}
    val mask=m.recapMask
    fun visible(value:Any)=if(mask)"•••" else value.toString()
    LazyColumn(Modifier.fillMaxSize().testTag("recap-page"),contentPadding=screenPadding(top=8.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {FocusPanel {
            SectionTitle(tr("Сводка панели","Panel recap"))
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text(tr("Скрыть показатели","Hide figures"),Modifier.weight(1f))
                Switch(mask,{m.recapMask=it},modifier=Modifier.testTag("recap-mask"))
            }
        }}
        data.recap.fault?.let {fault->item {StatisticsError(m,fault,"system:recap")}}
        data.recap.data?.let {row->
            item {Panel(Modifier.testTag("recap-total")) {
                Heading(tr("За всё время","All time"))
                Value(tr("Пользователи","Users"),visible(row.users))
                Value(tr("Ноды","Nodes"),visible(row.nodes))
                Value(tr("Трафик","Traffic"),visible(statsBytes(row.traffic)))
                Value(tr("Страны","Countries"),visible(row.countries))
                Value(tr("Ядра CPU","CPU cores"),visible(row.cores))
                Value("RAM",visible(statsBytes(row.ram)))
                Value(tr("Работает с","Since"),visible(row.initDate))
                Value(tr("Версия","Version"),visible(row.version))
            }}
            item {Panel {
                Heading(tr("Этот месяц","This month"))
                Value(tr("Новые пользователи","New users"),visible(row.monthUsers))
                Value(tr("Трафик","Traffic"),visible(statsBytes(row.monthTraffic)))
            }}
        }
        item {Panel {
            Heading(tr("Статистика за период","Period digest"))
            Small(tr("Даты UTC · обе включительно","UTC dates · both inclusive"))
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(days in listOf(7,30,90))GlassFilterChip(range==UsageRange.recent(days,today),
                    {m.changeRecapRange(UsageRange.recent(days,today))},{Text(days.toString()+" "+tr("дн.","days"))},
                    modifier=Modifier.weight(1f).testTag("recap-preset-$days"))
            }
            OutlinedTextField(from,{from=it.take(10)},label={Text(tr("Начало · ГГГГ-ММ-ДД","Start · YYYY-MM-DD"))},
                modifier=Modifier.fillMaxWidth(),singleLine=true)
            OutlinedTextField(till,{till=it.take(10)},label={Text(tr("Конец · ГГГГ-ММ-ДД","End · YYYY-MM-DD"))},
                modifier=Modifier.fillMaxWidth(),singleLine=true)
            if(next==null)Small(tr("Проверьте даты · до 366 дней","Check dates · up to 366 days"),color=palette.error)
            Button(onClick={next?.let(m::changeRecapRange)},enabled=next!=null && next!=range && !m.busy,
                shape=radius,modifier=Modifier.fillMaxWidth()){Text(tr("Показать","Show"))}
        }}
        data.digest.fault?.let {fault->item {StatisticsError(m,fault,"system:digest")}}
        data.digest.data?.let {row->item {Panel(Modifier.testTag("recap-digest")) {
            Heading(tr("Итоги периода","Period totals"))
            Value(tr("Создано пользователей","Users created"),visible(row.created))
            Value(tr("Истекло пользователей","Users expired"),visible(row.expired))
            Value(tr("Трафик всего","Total traffic"),visible(statsBytes(row.traffic)))
            Value(tr("Трафик новых пользователей","New users' traffic"),visible(statsBytes(row.newUsersTraffic)))
            Value(tr("Новые HWID-устройства","New HWID devices"),visible(row.devices))
            Small(tr("Трафик новых пользователей учитывается по полным суткам UTC.","New users' traffic is recorded by whole UTC days."))
        }}}
    }
}
internal fun demoRecap(path:String,query:Map<String,String>):JsonObject=when(path) {
    "system/stats/recap"->parseBoundedJson("""{"thisMonth":{"users":4,"traffic":"2147483648"},"total":{"users":32,"nodes":6,"traffic":"1099511627776","nodesRam":"17179869184","nodesCpuCores":16,"distinctCountries":4},"version":"3.4.11","initDate":"2026-01-01T00:00:00Z"}""").obj()
    "system/stats/digest"->{
        val start=OffsetDateTime.parse(query.getValue("start"))
        val end=OffsetDateTime.parse(query.getValue("end"))
        val days=java.time.Duration.between(start,end).toDays()
        if(days !in 1..366)throw Problem(Fault.FORMAT)
        buildJsonObject {
            put("users",buildJsonObject {put("createdCount",days);put("expiredCount",days/2)})
            put("traffic",buildJsonObject {put("totalBytes",(days*1073741824L).toString());put("byUsersCreatedInRangeBytes",(days*268435456L).toString())})
            put("hwidDevices",buildJsonObject {put("createdCount",days*2)})
        }
    }
    else->throw Problem(Fault.UNSUPPORTED)
}
