package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*

internal val hwidFilterFields=listOf("userId","requestIp","hwid","platform","osVersion","deviceModel","userAgent")
internal val hwidSortFields=hwidFilterFields+listOf("createdAt","updatedAt")
internal val hwidPageSizes=listOf(10,25,50,100)
internal val hwidLeaderSizes=listOf(5,10,25,50,100)

/** Only documented filter columns and explicit, bounded server-side pages. */
data class HwidFilter(
    val filters:Map<String,String> = emptyMap(),
    val order:String="createdAt",val desc:Boolean=true,
    val start:Int=0,val size:Int=25,
    val leaderStart:Int=0,val leaderSize:Int=5
) {
    fun withFilter(field:String,value:String):HwidFilter {
        require(field in hwidFilterFields)
        val clean=value.trim()
        require(validHwidTerm(field,clean))
        return copy(filters=if(clean.isEmpty())filters-field else filters+(field to clean),start=0)
    }
    fun query():Map<String,String> = buildMap {
        require(start>=0 && this@HwidFilter.size in hwidPageSizes && order in hwidSortFields)
        require(filters.all { (key,value)->key in hwidFilterFields && value.isNotBlank() && validHwidTerm(key,value) })
        put("start",start.toString());put("size",this@HwidFilter.size.toString())
        if(filters.isNotEmpty()) {
            put("filters",buildJsonArray {
                for((field,value) in filters) add(buildJsonObject {put("id",field);put("value",value)})
            }.toString())
            put("filterModes",buildJsonObject {
                for(field in filters.keys) put(field,if(field=="userId")"equals" else "contains")
            }.toString())
        }
        put("sorting",buildJsonArray {
            add(buildJsonObject {put("id",order);put("desc",desc)})
        }.toString())
    }
    fun leaderQuery():Map<String,String> {
        require(leaderStart>=0 && leaderSize in hwidLeaderSizes)
        return mapOf("start" to leaderStart.toString(),"size" to leaderSize.toString())
    }
}
internal fun validHwidTerm(field:String,term:String):Boolean =
    term.length<=512 && (field!="userId" || term.isEmpty() || (term.all {it in '0'..'9'} && (term.toLongOrNull()?:0)>0))

data class HwidPage(val rows:List<JsonObject>,val total:Int,val start:Int,val size:Int) {
    val hasNext get()=rows.isNotEmpty() && start.toLong()+size<total
    fun nextOffset()=if(hasNext)start+size else start
    fun previousOffset()=(start-size).coerceAtLeast(0)
    fun range()=if(rows.isEmpty())"0 / $total" else "${start+1}–${start+rows.size} / $total"
}
data class HwidSection<T>(val data:T?=null,val fault:Fault?=null)
data class HwidInspectorData(val devices:HwidSection<HwidPage>,val stats:HwidSection<JsonObject>,val leaders:HwidSection<HwidPage>)

private fun JsonObject.hwidCount(field:String):Int = required(field).toIntOrNull()?.takeIf{it>=0} ?: throw Problem(Fault.FORMAT)

private fun JsonObject.hwidUserId(key:String):String =
    required(key).takeIf { id -> id.all {it in '0'..'9'} && (id.toLongOrNull()?:0)>0 } ?: throw Problem(Fault.FORMAT)

private fun JsonObject.hwidPage(key:String,start:Int,size:Int,check:(JsonObject)->Unit):HwidPage {
    val rows=getValueOrFault(key).arr().map { it.obj().also(check) }
    val total=hwidCount("total")
    if(rows.size>size || rows.isNotEmpty() && start.toLong()+rows.size>total)throw Problem(Fault.FORMAT)
    return HwidPage(rows,total,start,size)
}
private suspend fun <T> hwidSection(read:suspend ()->T):HwidSection<T> = try {
    HwidSection(data=read())
} catch(e:Problem) {
    if(e.fault in setOf(Fault.UNAUTHORIZED,Fault.ADMIN_RESTRICTED,Fault.SESSION_EXPIRED))throw e
    HwidSection(fault=e.fault)
}

/** The three independently scoped GET endpoints remain usable when one scope is forbidden. */
suspend fun Gateway.hwidInspector(filter:HwidFilter):HwidInspectorData = coroutineScope {
    val devices=async {hwidSection {
        get("hwid/devices",filter.query()).obj().hwidPage("devices",filter.start,filter.size){ row->
            row.hwidUserId("userId");row.getValueOrFault("hwid").let { if(it !is JsonPrimitive || !it.isString)throw Problem(Fault.FORMAT) }
            row.required("createdAt");row.required("updatedAt")
        }
    }}
    val stats=async {hwidSection {
        get("hwid/devices/stats").obj().also { row ->
            val summary=row.getValueOrFault("stats").obj()
            summary.hwidCount("totalUniqueDevices")
            summary.hwidCount("totalHwidDevices")
            val average=summary.required("averageHwidDevicesPerUser").toDoubleOrNull()
            if(average==null || !average.isFinite() || average<0)throw Problem(Fault.FORMAT)
            row.getValueOrFault("byPlatform").arr().forEach { platform->
                platform.obj().hwidCount("count")
                platform.obj().getValueOrFault("platform")
                platform.obj().getValueOrFault("byApp").arr().forEach { app ->
                    app.obj().getValueOrFault("app");app.obj().hwidCount("count")
                }
            }
        }
    }}
    val leaders=async {hwidSection {
        get("hwid/devices/top-users",filter.leaderQuery()).obj().hwidPage("users",filter.leaderStart,filter.leaderSize){ row ->
            row.hwidUserId("id");row.required("username");row.hwidCount("devicesCount")
        }
    }}
    HwidInspectorData(devices.await(),stats.await(),leaders.await())
}

@Composable private fun hwidFieldName(field:String):String = when(field) {
    "userId" -> tr("ID пользователя","User ID")
    "requestIp" -> "IP"
    "hwid" -> "HWID"
    "platform" -> tr("Платформа","Platform")
    "osVersion" -> tr("Версия ОС","OS version")
    "deviceModel" -> tr("Модель устройства","Device model")
    "userAgent" -> "User-Agent"
    "createdAt" -> tr("Дата создания","Created")
    "updatedAt" -> tr("Последнее обновление","Updated")
    else -> field
}

@Composable private fun HwidSectionError(fault:Fault,scope:String,m:PanelModel) {
    Panel {
        Notice(fault,if(fault==Fault.FORBIDDEN)null else m::reload)
        if(fault==Fault.FORBIDDEN) Small(tr("Требуется право ","Required scope ")+scope)
    }
}

@Composable private fun HwidPager(page:HwidPage,enabled:Boolean,tag:String,select:(Int)->Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
        OutlinedIconButton(onClick={select(page.previousOffset())},enabled=enabled&&page.start>0,modifier=Modifier.testTag("$tag-prev")) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft,tr("Предыдущая страница","Previous page"))
        }
        Small(page.range())
        OutlinedIconButton(onClick={select(page.nextOffset())},enabled=enabled&&page.hasNext,modifier=Modifier.testTag("$tag-next")) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight,tr("Следующая страница","Next page"))
        }
    }
}

@Composable private fun HwidFilterPanel(m:PanelModel) {
    val f=m.hwidFilter
    var field by remember { mutableStateOf("userId") }
    var term by remember(f.filters,field) { mutableStateOf(f.filters[field].orEmpty()) }
    val focus=LocalFocusManager.current
    val valid=validHwidTerm(field,term.trim())
    fun apply() { if(valid){focus.clearFocus();m.searchHwid(f.withFilter(field,term))} }
    Panel {
        Heading(tr("Устройства HWID","HWID devices"))
        Choose(tr("Фильтр по полю","Filter by field"),hwidFilterFields,field,{field=it},{hwidFieldName(it)})
        OutlinedTextField(term,{term=it},Modifier.fillMaxWidth().testTag("hwid-filter-term"),shape=radius,singleLine=true,isError=!valid,
            label={Text(hwidFieldName(field))},
            keyboardOptions=KeyboardOptions(keyboardType=if(field=="userId")KeyboardType.Number else KeyboardType.Text,imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={apply()}))
        if(!valid)Small(tr("Проверьте значение фильтра.","Check the filter value."),color=palette.error)
        Button(onClick={apply()},enabled=valid && !m.busy,modifier=Modifier.fillMaxWidth().testTag("hwid-filter-apply"),shape=radius) {
            Text(tr("Применить фильтр","Apply filter"))
        }
        f.filters.forEach { (key,value)->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(hwidFieldName(key)+": "+value,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                IconButton(onClick={m.searchHwid(f.withFilter(key,""))},enabled=!m.busy,modifier=Modifier.testTag("hwid-remove-$key")) {
                    Icon(Icons.Outlined.Close,tr("Убрать фильтр","Remove filter"))
                }
            }
        }
        if(f.filters.isNotEmpty())TextButton(onClick={m.searchHwid(f.copy(filters=emptyMap(),start=0))},enabled=!m.busy) {Text(tr("Сбросить фильтры","Clear filters"))}
        Choose(tr("Сортировка","Sort by"),hwidSortFields,f.order,{m.searchHwid(f.copy(order=it,start=0))},{hwidFieldName(it)})
        Choose(tr("Порядок","Order"),listOf("desc","asc"),if(f.desc)"desc" else "asc",
            {m.searchHwid(f.copy(desc=it=="desc",start=0))},
            {if(it=="asc")tr("По возрастанию","Ascending")else tr("По убыванию","Descending")})
        Choose(tr("На странице","Per page"),hwidPageSizes.map{it.toString()},f.size.toString(),
            {m.searchHwid(f.copy(size=it.toInt(),start=0))})
    }
}

@Composable fun HwidInspector(m:PanelModel) {
    val data=m.hwidInspector
    val f=m.hwidFilter
    var overview by remember { mutableStateOf(true) }
    LazyColumn(Modifier.fillMaxSize().testTag("hwid-inspector"),contentPadding=screenPadding(),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item {
            FocusPanel {
                SectionTitle(tr("Инспектор HWID","HWID inspector"))
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    GlassFilterChip(overview,{overview=true},{Text(tr("Статистика","Overview"))},modifier=Modifier.testTag("hwid-overview"))
                    GlassFilterChip(!overview,{overview=false},{Text(tr("Устройства","Devices"))},modifier=Modifier.testTag("hwid-devices"))
                }
                Small(tr("Только чтение · данные панели","Read only · panel data"))
            }
        }
        if(data==null && m.busy) item { Panel { LinearProgressIndicator(Modifier.fillMaxWidth());Small(tr("Загрузка данных","Loading data")) } }
        if(overview) {
            data?.stats?.fault?.let {fault->item {HwidSectionError(fault,"hwid-user-devices:stats",m)}}
            data?.stats?.data?.let { stats ->
                item {
                    Panel {
                        Heading(tr("Обзор","Overview"))
                        val values=stats.child("stats")
                        Value(tr("Уникальные устройства","Unique devices"),values.text("totalUniqueDevices"))
                        Value(tr("Всего HWID","Total HWID"),values.text("totalHwidDevices"))
                        Value(tr("Среднее на пользователя","Average per user"),values.text("averageHwidDevicesPerUser"))
                    }
                }
                item { Heading(tr("Платформы и приложения","Platforms and apps")) }
                val platforms=stats.items("byPlatform")
                if(platforms.isEmpty())item { Panel {Small(tr("Нет данных по платформам","No platform data"))} }
                items(platforms) { platform ->
                    Panel {
                        Value(platform.text("platform").ifBlank{tr("Неизвестно","Unknown")},platform.text("count"))
                        platform.items("byApp").forEach {app ->
                            Value(app.text("app").ifBlank{tr("Неизвестно","Unknown")},app.text("count"))
                        }
                    }
                }
            }
            item {
                Panel {
                    Heading(tr("Топ пользователей по устройствам","Top users by devices"))
                    Choose(tr("На странице","Per page"),hwidLeaderSizes.map{it.toString()},f.leaderSize.toString(),
                        {m.searchHwid(f.copy(leaderSize=it.toInt(),leaderStart=0))})
                }
            }
            data?.leaders?.fault?.let {fault->item {HwidSectionError(fault,"hwid-user-devices:top-users",m)}}
            data?.leaders?.data?.let {page->
                if(page.rows.isEmpty())item { EmptyResults() }
                items(page.rows) {user ->
                    Panel {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(user.text("username"),style=MaterialTheme.typography.titleMedium)
                                Small("#"+user.text("id"))
                            }
                            Text(user.text("devicesCount"),style=MaterialTheme.typography.titleLarge)
                        }
                        OutlinedButton(onClick={m.openInspectorUser(user.text("id"))},modifier=Modifier.fillMaxWidth(),shape=radius,
                            enabled=!m.busy){Text(tr("Открыть пользователя","Open user"))}
                    }
                }
                item { HwidPager(page,!m.busy,"hwid-top"){m.searchHwid(f.copy(leaderStart=it))} }
            }
        } else {
            item { HwidFilterPanel(m) }
            data?.devices?.fault?.let {fault->item {HwidSectionError(fault,"hwid-user-devices:list",m)}}
            data?.devices?.data?.let {page->
                if(page.rows.isEmpty())item { EmptyResults() }
                item { Small(page.range(),Modifier.testTag("hwid-device-range")) }
                items(page.rows) {row ->
                    Panel(Modifier.testTag("hwid-device-row")) {
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            Tile(Marks.Chip)
                            Column(Modifier.weight(1f)) {
                                Text(row.text("deviceModel").ifBlank{tr("Устройство","Device")},style=MaterialTheme.typography.titleMedium)
                                Small("#"+row.text("userId"))
                            }
                            if(row.text("platform").isNotBlank())Tag(row.text("platform"))
                        }
                        Value("HWID",row.text("hwid"))
                        Value("IP",row.text("requestIp"))
                        Value(tr("Версия ОС","OS version"),row.text("osVersion"))
                        Value("User-Agent",row.text("userAgent"))
                        Value(tr("Создано","Created"),date(row.text("createdAt"),true))
                        Value(tr("Обновлено","Updated"),date(row.text("updatedAt"),true))
                        OutlinedButton(onClick={m.openInspectorUser(row.text("userId"))},modifier=Modifier.fillMaxWidth(),shape=radius,
                            enabled=!m.busy){Text(tr("Открыть пользователя","Open user"))}
                    }
                }
                item { HwidPager(page,!m.busy,"hwid-page"){m.searchHwid(f.copy(start=it))} }
            }
        }
    }
}
