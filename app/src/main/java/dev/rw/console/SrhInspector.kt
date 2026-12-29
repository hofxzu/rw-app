package dev.rw.console

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import java.time.Instant

private const val SRH_PATH = "subscription-request-history"
private val srhFields = listOf("userId","requestIp","userAgent","srrResponseType","srrRuleName","id")
private val srhSorts = listOf("id","requestAt","userId","requestIp","userAgent","srrResponseType","srrRuleName")
private val srhPageSizes = listOf(25,50,100)

data class SrhFilter(
    val filters:Map<String,String> = emptyMap(), val order:String="id", val desc:Boolean=true,
    val start:Int=0, val size:Int=25
) {
    fun query():Map<String,String> = buildMap {
        require(order in srhSorts && start>=0 && this@SrhFilter.size in srhPageSizes)
        require(filters.all { (key,value)-> validSrhFilter(key,value) })
        put("start",start.toString());put("size",this@SrhFilter.size.toString())
        val applied=filters.filterValues {it.isNotBlank()}
        if(applied.isNotEmpty()) {
            put("filters",buildJsonArray {
                for((key,value) in applied) add(buildJsonObject {put("id",key);put("value",value.trim())})
            }.toString())
            put("filterModes",buildJsonObject {
                for(key in applied.keys)put(key,if(key=="userId")"equals" else "contains")
            }.toString())
        }
        put("sorting",buildJsonArray {
            add(buildJsonObject {put("id",order);put("desc",desc)})
            if(order!="id")add(buildJsonObject {put("id","id");put("desc",true)})
        }.toString())
    }
    fun apply(field:String,term:String):SrhFilter {
        require(validSrhFilter(field,term))
        val value=term.trim()
        return copy(filters=if(value.isEmpty())filters-field else filters+(field to value),start=0)
    }
}

internal fun validSrhFilter(field:String,value:String):Boolean {
    if(field !in srhFields || value.length>512)return false
    val term=value.trim()
    return term.isEmpty() || field !in setOf("id","userId") ||
        term.all(Char::isDigit) && (term.toLongOrNull() ?: 0L)>0L
}

data class SrhPage(val rows:List<JsonObject>,val total:Long,val start:Int,val size:Int) {
    val hasNext get() = rows.isNotEmpty() && start.toLong()+rows.size<total && start<=Int.MAX_VALUE-size
    fun nextOffset() = if(hasNext)start+size else start
}

data class SrhStats(val apps:List<JsonObject>,val hourly:List<JsonObject>)
data class SrhInspectorData(
    val page:SrhPage?,val stats:SrhStats?,val pageFault:Fault?,val statsFault:Fault?
)

private fun JsonObject.srhNumber(key:String,min:Long=0):Long {
    val value=get(key) as? JsonPrimitive ?: throw Problem(Fault.FORMAT)
    return value.longOrNull?.takeIf {!value.isString && it>=min} ?: throw Problem(Fault.FORMAT)
}
private fun JsonObject.srhText(key:String,nullable:Boolean=false):String {
    val value=get(key) as? JsonPrimitive ?: throw Problem(Fault.FORMAT)
    if(value==JsonNull && nullable)return ""
    if(!value.isString)throw Problem(Fault.FORMAT)
    return value.content
}
private fun JsonObject.srhDate(key:String):Instant =
    runCatching {Instant.parse(srhText(key))}.getOrElse {throw Problem(Fault.FORMAT)}

private suspend fun Gateway.srhPage(filter:SrhFilter):SrhPage {
    val result=get(SRH_PATH,filter.query()).obj()
    val rows=result.getValueOrFault("records").arr().map {record->
        record.obj().apply {
            srhNumber("id",1);srhNumber("userId",1)
            srhText("srrResponseType")
            srhText("srrRuleName",true);srhText("requestIp",true);srhText("userAgent",true)
            srhDate("requestAt")
        }
    }
    if(rows.size>filter.size || rows.map {it.number("id")}.toSet().size!=rows.size)
        throw Problem(Fault.FORMAT)
    return SrhPage(rows,result.srhNumber("total"),filter.start,filter.size)
}
private suspend fun Gateway.srhStats():SrhStats {
    val result=get("$SRH_PATH/stats").obj()
    val apps=result.getValueOrFault("byParsedApp").arr().map {
        it.obj().apply {srhText("app");srhNumber("count")}
    }
    val hourly=result.getValueOrFault("hourlyRequestStats").arr().map {
        it.obj().apply {srhDate("dateTime");srhNumber("requestCount")}
    }.sortedBy {it.srhDate("dateTime")}
    return SrhStats(apps,hourly)
}

// Independent list/stats rights: a denied optional read must never hide data
// returned by the other scope. Authentication failures still reset the model.
private suspend fun <T> srhPart(read:suspend ()->T):Pair<T?,Fault?> = try {
    read() to null
} catch(e:Problem) {
    if(e.fault in setOf(Fault.UNAUTHORIZED,Fault.ADMIN_RESTRICTED,Fault.SESSION_EXPIRED))throw e
    null to e.fault
}
suspend fun Gateway.srhInspector(filter:SrhFilter):SrhInspectorData = coroutineScope {
    val page=async {srhPart {srhPage(filter)}}
    val stats=async {srhPart {srhStats()}}
    val (history,historyFault)=page.await()
    val (metrics,metricsFault)=stats.await()
    SrhInspectorData(history,metrics,historyFault,metricsFault)
}

@Composable private fun srhFieldName(field:String):String = when(field) {
    "userId" -> tr("ID пользователя","User ID")
    "requestIp" -> tr("IP запроса","Request IP")
    "userAgent" -> "User-Agent"
    "requestAt" -> tr("Время запроса","Request time")
    "srrResponseType" -> tr("Тип ответа","Response type")
    "srrRuleName" -> tr("Имя правила","Rule name")
    else -> "ID"
}

@Composable fun SrhInspector(m:PanelModel) {
    val data=m.srhInspector
    val filter=m.srhFilter
    val page=data?.page
    val state=rememberLazyListState()
    LaunchedEffect(page?.start) {if(page!=null)state.scrollToItem(0)}
    LazyColumn(Modifier.fillMaxSize().testTag("srh-inspector"),state=state,
        contentPadding=screenPadding(),verticalArrangement=Arrangement.spacedBy(gap)) {
        item {
            FocusPanel {
                SectionTitle(tr("История запросов подписок","Subscription request history"))
                Small(tr("Только чтение · фильтры применяются вручную","Read only · filters are applied manually"))
                if(m.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(m.error!=null)Notice(m.error!!,m::reload)
            }
        }
        data?.statsFault?.let {fault->
            item {
                Panel {
                    Heading(tr("Статистика","Statistics"))
                    Notice(fault,if(fault==Fault.FORBIDDEN)null else m::reload)
                    if(fault==Fault.FORBIDDEN)Small("subscription-request-history:stats")
                }
            }
        }
        data?.stats?.let {stats->
            item { SrhAppStats(stats.apps) }
            item { SrhHourlyStats(stats.hourly) }
        }
        item {SrhFilters(filter,m.busy,m::searchSrh)}
        data?.pageFault?.let {fault->
            item {
                Panel {
                    Heading(tr("Запросы","Requests"))
                    Notice(fault,if(fault==Fault.FORBIDDEN)null else m::reload)
                    if(fault==Fault.FORBIDDEN)Small("subscription-request-history:list")
                }
            }
        }
        if(page!=null) {
            item {
                SrhPager(page,filter,m.busy,m::searchSrh)
            }
            if(page.rows.isEmpty())item {EmptyResults()}
            items(page.rows,key={it.text("id")}) {row->
                Panel(Modifier.testTag("srh-row-"+row.text("id"))) {
                    Heading(row.text("requestIp").ifBlank {tr("IP не указан","No IP recorded")})
                    Value("ID",row.text("id"))
                    Value(tr("Пользователь","User"),"#"+row.text("userId"))
                    Value(tr("Время запроса","Request time"),date(row.text("requestAt"),true))
                    Value(tr("Тип ответа","Response type"),row.text("srrResponseType"))
                    Value(tr("Имя правила","Rule name"),row.text("srrRuleName"))
                    Small("User-Agent")
                    Text(row.text("userAgent").ifBlank {"—"},style=MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick={m.openInspectorUser(row.text("userId"))},
                        enabled=!m.busy,shape=radius,modifier=Modifier.fillMaxWidth().testTag("srh-user-"+row.text("id"))) {
                        Text(tr("Открыть пользователя","Open user"))
                    }
                }
            }
            if(page.rows.isNotEmpty())item {SrhPager(page,filter,m.busy,m::searchSrh)}
        }
    }
}

@Composable private fun SrhFilters(filter:SrhFilter,busy:Boolean,apply:(SrhFilter)->Unit) {
    var field by remember { mutableStateOf(srhFields.first()) }
    var term by remember(field,filter.filters) {mutableStateOf(filter.filters[field].orEmpty())}
    var expanded by remember {mutableStateOf(false)}
    val focus=LocalFocusManager.current
    val valid=validSrhFilter(field,term)
    fun submit() {
        if(busy || !valid)return
        focus.clearFocus();apply(filter.apply(field,term))
    }
    Panel {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            Heading(tr("Фильтры и сортировка","Filters and sorting"),Modifier.weight(1f))
            TextButton(onClick={expanded=!expanded}) {Text(if(expanded)tr("Скрыть","Hide")else tr("Настроить","Configure"))}
        }
        if(expanded) {
            Choose(tr("Фильтр по полю","Filter by"),srhFields,field,{field=it}){srhFieldName(it)}
            OutlinedTextField(term,{if(it.length<=512)term=it},Modifier.fillMaxWidth().testTag("srh-filter-value"),
                singleLine=true,isError=!valid,shape=radius,label={Text(srhFieldName(field))},
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={submit()}))
            if(!valid)Small(tr("Введите положительное целое число.","Enter a positive integer."),color=palette.error)
            Button(onClick=::submit,enabled=valid && !busy,modifier=Modifier.fillMaxWidth().testTag("srh-filter-apply")) {
                Text(tr("Применить фильтр","Apply filter"))
            }
            Choose(tr("Сортировка","Sort by"),srhSorts,filter.order,{if(!busy)apply(filter.copy(order=it,start=0))}){srhFieldName(it)}
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick={apply(filter.copy(desc=!filter.desc,start=0))},enabled=!busy) {
                    Text(if(filter.desc)tr("↓ По убыванию","↓ Descending")else tr("↑ По возрастанию","↑ Ascending"))
                }
                TextButton(onClick={term="";apply(SrhFilter(size=filter.size))},enabled=!busy) {Text(tr("Сброс","Reset"))}
            }
        }
        filter.filters.forEach { (key,value)->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Small(srhFieldName(key)+": "+value,Modifier.weight(1f))
                TextButton(onClick={apply(filter.apply(key,""))},enabled=!busy){Text(tr("Убрать","Remove"))}
            }
        }
        Choose(tr("На странице","Per page"),srhPageSizes.map(Int::toString),filter.size.toString(),
            {if(!busy)apply(filter.copy(size=it.toInt(),start=0))})
    }
}

@Composable private fun SrhPager(page:SrhPage,filter:SrhFilter,busy:Boolean,apply:(SrhFilter)->Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
        OutlinedIconButton(onClick={apply(filter.copy(start=(page.start-page.size).coerceAtLeast(0)))},
            enabled=page.start>0 && !busy,modifier=Modifier.testTag("srh-previous")) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft,tr("Предыдущая страница","Previous page"))
        }
        Small("${if(page.rows.isEmpty())0 else page.start+1}–${if(page.rows.isEmpty())0 else page.start.toLong()+page.rows.size} / ${page.total}")
        OutlinedIconButton(onClick={apply(filter.copy(start=page.nextOffset()))},
            enabled=page.hasNext && !busy,modifier=Modifier.testTag("srh-next")) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,tr("Следующая страница","Next page"))
        }
    }
}

@Composable private fun SrhAppStats(apps:List<JsonObject>) {
    var shown by remember(apps) {mutableIntStateOf(6)}
    Panel(Modifier.testTag("srh-app-stats")) {
        Heading(tr("Приложения","Applications"))
        Small(tr("Общая статистика (без фильтров)","Overall statistics (unfiltered)"))
        val peak=apps.maxOfOrNull {it.number("count")}?.coerceAtLeast(1L) ?: 1L
        if(apps.isEmpty())Small(tr("Нет данных","No data"))
        apps.take(shown).forEach {
            Value(it.text("app").ifBlank {tr("Неизвестное","Unknown")},it.text("count"))
            LinearProgressIndicator(progress={((it.number("count").toDouble()/peak).coerceIn(0.0,1.0)).toFloat()},color=chartColor,
                modifier=Modifier.fillMaxWidth())
        }
        if(shown<apps.size)TextButton(onClick={shown+=6}) {Text(tr("Показать ещё","Show more"))}
    }
}
@Composable private fun SrhHourlyStats(hourly:List<JsonObject>) {
    var expanded by remember {mutableStateOf(false)}
    val color=chartColor
    Panel(Modifier.testTag("srh-hourly-stats")) {
        Heading(tr("Запросы за 48 часов","Requests over 48 hours"))
        if(hourly.isEmpty())Small(tr("Нет данных","No data"))
        else {
            val first=hourly.first().srhDate("dateTime").epochSecond
            val last=hourly.last().srhDate("dateTime").epochSecond
            val hours=((last-first)/3600+1).coerceAtLeast(1L)
            val peak=hourly.maxOf {it.number("requestCount")}.coerceAtLeast(1L)
            val chartLabel=tr("Почасовые запросы, подробности ниже","Hourly requests, details below")
            Canvas(Modifier.fillMaxWidth().height(100.dp).semantics {contentDescription=chartLabel}) {
                val slot=size.width/hours.toFloat()
                for(row in hourly) {
                    val offset=(row.srhDate("dateTime").epochSecond-first)/3600
                    val height=(row.number("requestCount").toDouble()/peak*size.height).toFloat()
                    drawRect(color,topLeft=Offset(slot*offset.toFloat()+slot*.1f,size.height-height),
                        size=Size(slot*.8f,height))
                }
            }
            Small(date(hourly.first().text("dateTime"),true)+" — "+date(hourly.last().text("dateTime"),true))
            TextButton(onClick={expanded=!expanded}) {Text(if(expanded)tr("Скрыть подробности","Hide details")else tr("По часам","By hour"))}
            if(expanded)hourly.forEach {Value(date(it.text("dateTime"),true),it.text("requestCount"))}
        }
    }
}
