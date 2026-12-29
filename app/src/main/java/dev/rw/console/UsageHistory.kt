package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal val usageScreens=setOf(Screen.USER_USAGE,Screen.NODE_USAGE,Screen.ALL_USAGE)
internal data class UsageRange(val start:LocalDate,val end:LocalDate) {
    init { require(ChronoUnit.DAYS.between(start,end) in 0..365) }
    fun query(node:Boolean)=mapOf("start" to start.toString(),"end" to end.toString(),
        (if(node)"topUsersLimit" else "topNodesLimit") to (if(node)"100" else "20"))
    companion object {
        fun recent(days:Int,today:LocalDate=LocalDate.now())=UsageRange(today.minusDays(days-1L),today)
    }
}
internal data class UsagePoint(val day:String,val total:BigInteger)
internal data class UsageRank(val label:String,val total:BigInteger,val points:List<UsagePoint> = emptyList())
internal data class UsageData(val daily:List<UsagePoint>,val ranking:List<UsageRank>,val series:List<UsageRank>)
internal fun JsonElement.asBytes():BigInteger {
    val number=(this as? JsonPrimitive)?.takeUnless {it.isString}?.contentOrNull
        ?.takeIf {it.length<=100}?.toBigDecimalOrNull()
        ?.takeIf {it.signum()>=0 && it.precision()<=40 && it.scale() in -40..40} ?: throw Problem(Fault.FORMAT)
    return try {number.toBigIntegerExact()} catch(_:ArithmeticException){throw Problem(Fault.FORMAT)}
}
private fun JsonObject.stringValue(field:String)=(get(field) as? JsonPrimitive)?.takeIf {it.isString}?.content ?: throw Problem(Fault.FORMAT)
internal fun checkedUsage(row:JsonObject,node:Boolean):UsageData {
    val categories=row.getValueOrFault("categories").arr().map {v->
        (v as? JsonPrimitive)?.takeIf {it.isString}?.content ?: throw Problem(Fault.FORMAT)
    }
    fun points(value:JsonElement):List<UsagePoint> {
        val totals=value.arr().map {it.asBytes()}
        if(totals.size!=categories.size)throw Problem(Fault.FORMAT)
        return categories.zip(totals,::UsagePoint)
    }
    fun rank(values:JsonElement,series:Boolean)=values.arr().map {v ->
        val item=v.obj()
        val name=item.stringValue(if(node)"username" else "name")
        if(!node) {
            item.stringValue("uuid").takeIf {uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT)
            item.stringValue("countryCode");item.stringValue("color")
        } else item.stringValue("color")
        UsageRank(name,item.getValueOrFault("total").asBytes(),if(series)points(item.getValueOrFault("data")) else emptyList())
    }.sortedByDescending {it.total}
    return UsageData(points(row.getValueOrFault("sparklineData")),
        rank(row.getValueOrFault(if(node)"topUsers" else "topNodes"),false),
        if(node)emptyList() else rank(row.getValueOrFault("series"),true))
}
internal suspend fun Gateway.readUsage(screen:Screen,id:String,range:UsageRange):UsageData {
    val path=when(screen) {
        Screen.USER_USAGE -> "bandwidth-stats/users/"+(id.toLongOrNull()?.takeIf{it>0} ?: throw Problem(Fault.FORMAT))
        Screen.NODE_USAGE -> "bandwidth-stats/nodes/"+(id.takeIf{uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT))+"/users"
        Screen.ALL_USAGE -> "bandwidth-stats/nodes"
        else -> throw Problem(Fault.FORMAT)
    }
    return checkedUsage(get(path,range.query(screen==Screen.NODE_USAGE)).obj(),screen==Screen.NODE_USAGE).also {data ->
        val dates=(0..ChronoUnit.DAYS.between(range.start,range.end).toInt()).map {range.start.plusDays(it.toLong()).toString()}
        if(data.daily.map{it.day}!=dates)throw Problem(Fault.FORMAT)
    }
}
@Composable internal fun UsagePage(m:PanelModel,data:UsageData) {
    val range=m.usageSelection
    var from by remember(range){mutableStateOf(range.start.toString())}
    var till by remember(range){mutableStateOf(range.end.toString())}
    val next=remember(from,till){runCatching {UsageRange(LocalDate.parse(from),LocalDate.parse(till))}.getOrNull()}
    val node=m.screen==Screen.NODE_USAGE
    val tabState=rememberLazyListState()
    LazyColumn(Modifier.fillMaxSize().testTag("usage-page"),state=tabState,contentPadding=screenPadding(top=8.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {FocusPanel {
            SectionTitle(when(m.screen) {
                Screen.USER_USAGE->tr("Трафик пользователя","User traffic")
                Screen.NODE_USAGE->tr("Трафик пользователей ноды","Node users' traffic")
                else->tr("Трафик всех нод","All nodes traffic")
            })
            Small(tr("Даты UTC · включительно","UTC dates · inclusive"))
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                for(days in listOf(7,30,90))GlassFilterChip(range==UsageRange.recent(days),{m.changeUsageRange(UsageRange.recent(days))},
                    {Text(days.toString()+" "+tr("дн.","days"))},modifier=Modifier.weight(1f).testTag("usage-preset-$days"))
            }
            OutlinedTextField(from,{from=it.take(10)},label={Text(tr("Начало · ГГГГ-ММ-ДД","Start · YYYY-MM-DD"))},
                modifier=Modifier.fillMaxWidth().testTag("usage-start"),singleLine=true)
            OutlinedTextField(till,{till=it.take(10)},label={Text(tr("Конец · ГГГГ-ММ-ДД","End · YYYY-MM-DD"))},
                modifier=Modifier.fillMaxWidth().testTag("usage-end"),singleLine=true)
            if(next==null)Small(tr("Проверьте даты · не более 366 дней","Check dates · up to 366 days"),color=palette.error)
            Button(onClick={next?.let(m::changeUsageRange)},enabled=next!=null && next!=range && !m.busy,
                shape=radius,modifier=Modifier.fillMaxWidth().testTag("usage-apply")){Text(tr("Показать","Show"))}
            Value(tr("Всего за период","Period total"),statsBytes(data.daily.fold(BigInteger.ZERO){a,b->a+b.total}))
        }}
        item {Heading(tr("По дням","By day"))}
        if(data.daily.isEmpty())item {EmptyResults()}
        items(data.daily) {point->Panel(Modifier.testTag("usage-day")){Value(point.day,statsBytes(point.total))}}
        item {Heading(if(node)tr("Топ пользователей","Top users") else tr("Топ нод","Top nodes"))}
        if(data.ranking.isEmpty())item {EmptyResults()}
        items(data.ranking) {rank->Panel(Modifier.testTag("usage-rank")){Value(rank.label,statsBytes(rank.total))}}
        if(data.series.isNotEmpty())item {Heading(tr("По нодам и дням","By node and day"))}
        items(data.series) {rank->
            var expanded by remember(rank.label){mutableStateOf(false)}
            Panel {
                Value(rank.label,statsBytes(rank.total))
                TextButton(onClick={expanded=!expanded}){Text(if(expanded)tr("Свернуть","Collapse") else tr("По дням","By day"))}
                if(expanded)rank.points.forEach {point->Value(point.day,statsBytes(point.total))}
            }
        }
    }
}
internal fun demoUsage(path:String,query:Map<String,String>,nodes:List<JsonObject>,users:List<JsonObject>):JsonObject {
    val range=UsageRange(LocalDate.parse(query.getValue("start")),LocalDate.parse(query.getValue("end")))
    val days=ChronoUnit.DAYS.between(range.start,range.end).toInt()+1
    val node=path.endsWith("/users")
    return buildJsonObject {
        put("categories",buildJsonArray {repeat(days){add(range.start.plusDays(it.toLong()).toString())}})
        put("sparklineData",buildJsonArray {repeat(days){add(2147483648L)}})
        if(node)put("topUsers",buildJsonArray {users.take(2).forEach {user->
            add(buildJsonObject {put("username",user.text("username"));put("color","#9956F5");put("total",days*1073741824L)})
        }}) else {
            fun buildRows(series:Boolean)=buildJsonArray {nodes.take(2).forEach {n->
                add(buildJsonObject {
                    put("uuid",n.text("uuid"));put("name",n.text("name"));put("color","#9956F5");put("countryCode",n.text("countryCode"))
                    put("total",days*1073741824L)
                    if(series)put("data",buildJsonArray {repeat(days){add(1073741824L)}})
                })
            }}
            put("topNodes",buildRows(false));put("series",buildRows(true))
        }
    }
}
