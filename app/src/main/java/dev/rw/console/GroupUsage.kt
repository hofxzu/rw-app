package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

private const val groupUsersPath="bandwidth-stats/nodes/users"
private const val groupDetailPath="bandwidth-stats/nodes/usage"
internal fun isGroupUsageRead(method:String,path:String)=method=="POST" && path in setOf(groupUsersPath,groupDetailPath)
internal const val GROUP_NODE_LIMIT=20
internal data class GroupNode(val uuid:String,val name:String,val country:String)
internal data class GroupUsageFilter(val ids:Set<String>,val range:UsageRange,val minimumMiB:Long=0) {
    init {require(ids.size in 1..GROUP_NODE_LIMIT && ids.all{uuidPattern.matches(it)} && minimumMiB in 0..1_000_000_000L)}
    fun body()=buildJsonObject {put("nodesUuids",buildJsonArray {ids.sorted().forEach{add(it)}})}
    fun detailQuery()=mapOf("start" to range.start.toString(),"end" to range.end.toString(),"minTotalBytes" to (minimumMiB*1048576L).toString())
}
internal data class NodeUsageUsers(val uuid:String,val users:List<SquadUsageUser>)
internal data class GroupUsageResult(val summary:StatsSection<UsageData>,val detail:StatsSection<List<NodeUsageUsers>>)
private fun JsonObject.strictText(key:String)=(get(key) as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.FORMAT)
internal suspend fun Gateway.readGroupNodes():List<GroupNode> = get("nodes").arr().map{value->
    val node=value.obj()
    GroupNode(node.strictText("uuid").takeIf{uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT),
        node.strictText("name"),node.strictText("countryCode"))
}.also{items->if(items.map{it.uuid}.distinct().size!=items.size)throw Problem(Fault.FORMAT)}
internal fun checkedGroupDetail(row:JsonObject,ids:Set<String>):List<NodeUsageUsers> {
    val items=row.getValueOrFault("nodes").arr().map{value->
        val node=value.obj()
        val uuid=node.strictText("uuid").takeIf{it in ids} ?: throw Problem(Fault.FORMAT)
        val users=node.getValueOrFault("users").arr().map{item->
            val user=item.obj()
            val id=(user["id"] as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull?.takeIf{it in 1..9007199254740991L} ?: throw Problem(Fault.FORMAT)
            SquadUsageUser(id,user.getValueOrFault("totalBytes").asBytes())
        }.sortedByDescending{it.total}
        if(users.map{it.id}.distinct().size!=users.size)throw Problem(Fault.FORMAT)
        NodeUsageUsers(uuid,users)
    }
    if(items.map{it.uuid}.distinct().size!=items.size)throw Problem(Fault.FORMAT)
    return items
}
internal suspend fun Gateway.readGroupUsage(filter:GroupUsageFilter):GroupUsageResult=coroutineScope {
    val body=filter.body()
    val summary=async {section {
        checkedUsage(exchange("POST",groupUsersPath,filter.range.query(true),body).obj(),true).also{data->
            val dates=(0..ChronoUnit.DAYS.between(filter.range.start,filter.range.end).toInt()).map{filter.range.start.plusDays(it.toLong()).toString()}
            if(data.daily.map{it.day}!=dates || data.ranking.size>100)throw Problem(Fault.FORMAT)
        }
    }}
    val detail=async {section {checkedGroupDetail(exchange("POST",groupDetailPath,filter.detailQuery(),body).obj(),filter.ids)}}
    GroupUsageResult(summary.await(),detail.await())
}
@Composable internal fun GroupUsageScreen(m:PanelModel) {
    val nodes=m.groupNodes.orEmpty()
    val requested=m.groupRequest
    val result=m.groupResult
    val today=LocalDate.now(ZoneOffset.UTC)
    val defaultRange=UsageRange.recent(7,today)
    var selected by remember(requested){mutableStateOf(requested?.ids ?: emptySet())}
    var from by remember(requested){mutableStateOf((requested?.range ?: defaultRange).start.toString())}
    var till by remember(requested){mutableStateOf((requested?.range ?: defaultRange).end.toString())}
    var min by remember(requested){mutableStateOf((requested?.minimumMiB ?: 0).toString())}
    var picker by remember(requested){mutableStateOf(requested==null)}
    var showDetail by remember(requested){mutableStateOf(false)}
    var nodeId by remember(requested){mutableStateOf(requested?.ids?.firstOrNull())}
    val next=remember(selected,from,till,min){runCatching{GroupUsageFilter(selected,UsageRange(LocalDate.parse(from),LocalDate.parse(till)),min.toLong())}.getOrNull()}
    LazyColumn(Modifier.fillMaxSize().testTag("group-usage-page"),contentPadding=screenPadding(top=8.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {FocusPanel {
            SectionTitle(tr("Выбор нод","Choose nodes"))
            Value(tr("Выбрано","Selected"),"${selected.size} / $GROUP_NODE_LIMIT")
            OutlinedButton(onClick={picker=!picker},shape=radius,modifier=Modifier.fillMaxWidth().testTag("group-picker")){
                Text(if(picker)tr("Свернуть список","Collapse list") else tr("Показать список","Show list"))
            }
        }}
        if(picker)items(nodes,key={it.uuid}){node->Panel{
            Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(node.uuid in selected,{checked->
                    selected=if(checked && selected.size<GROUP_NODE_LIMIT)selected+node.uuid else if(!checked)selected-node.uuid else selected
                },enabled=!m.busy && (node.uuid in selected || selected.size<GROUP_NODE_LIMIT),
                    modifier=Modifier.testTag("group-select-"+node.uuid))
                Column(Modifier.weight(1f)){Heading(node.name);Small(node.country)}
            }
        }}
        item {Panel {
            Heading(tr("Период · UTC","Period · UTC"))
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                for(days in listOf(7,30,90))GlassFilterChip(from==UsageRange.recent(days,today).start.toString()&&till==today.toString(),
                    {from=today.minusDays(days-1L).toString();till=today.toString()},{Text(days.toString()+" "+tr("дн.","days"))},
                    modifier=Modifier.weight(1f))
            }
            OutlinedTextField(from,{from=it.take(10)},label={Text(tr("Начало · ГГГГ-ММ-ДД","Start · YYYY-MM-DD"))},modifier=Modifier.fillMaxWidth(),singleLine=true)
            OutlinedTextField(till,{till=it.take(10)},label={Text(tr("Конец · ГГГГ-ММ-ДД","End · YYYY-MM-DD"))},modifier=Modifier.fillMaxWidth(),singleLine=true)
            OutlinedTextField(min,{min=it.take(10)},label={Text(tr("Минимум по каждой ноде · MiB","Minimum per node · MiB"))},modifier=Modifier.fillMaxWidth(),singleLine=true,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            Small(tr("Порог применяется только к разбивке по нодам. Итоговый трафик включает всех пользователей.","Threshold applies only to per-node detail. Summary includes all users."))
            Button(onClick={next?.let{picker=false;m.requestGroupUsage(it)}},enabled=next!=null && !m.busy,shape=radius,
                modifier=Modifier.fillMaxWidth().testTag("group-load")){Text(tr("Показать","Show"))}
        }}
        if(result!=null && requested!=null) {
            item {Panel {
                Small(tr("Результат по ${requested.ids.size} нодам","Result for ${requested.ids.size} nodes")+" · "+requested.range.start+" – "+requested.range.end)
                Small(nodes.filter{it.uuid in requested.ids}.joinToString(" · "){it.name})
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    GlassFilterChip(!showDetail,{showDetail=false},{Text(tr("Итого","Summary"))},modifier=Modifier.weight(1f).testTag("group-summary-tab"))
                    GlassFilterChip(showDetail,{showDetail=true},{Text(tr("По нодам","Per node"))},modifier=Modifier.weight(1f).testTag("group-detail-tab"))
                }
            }}
            if(!showDetail) {
                result.summary.fault?.let{fault->item{StatisticsError(m,fault,"bandwidth-stats:nodes-users-usage")}}
                result.summary.data?.let{data->
                    item{Panel(Modifier.testTag("group-summary")){Value(tr("Трафик всего","Total traffic"),statsBytes(data.daily.fold(BigInteger.ZERO){a,b->a+b.total}))}}
                    item{Heading(tr("По дням","By day"))}
                    items(data.daily){day->Panel{Value(day.day,statsBytes(day.total))}}
                    item{Heading(tr("Топ пользователей","Top users"))}
                    items(data.ranking){rank->Panel{Value(rank.label,statsBytes(rank.total))}}
                }
            }else{
                result.detail.fault?.let{fault->item{StatisticsError(m,fault,"bandwidth-stats:node-usage")}}
                result.detail.data?.let{detail->
                    val active=nodes.filter{it.uuid in requested.ids}
                    val chosen=active.firstOrNull{it.uuid==nodeId} ?: active.firstOrNull()
                    val rows=detail.firstOrNull{it.uuid==chosen?.uuid}?.users.orEmpty()
                    item{Panel{
                        Heading(tr("Разбивка по нодам","Per-node breakdown"))
                        MenuButton(chosen?.name ?: tr("Нода","Node"),"group-node-picker"){close->
                            active.forEach{n->MenuOption(n.name,"group-node-"+n.uuid){close();nodeId=n.uuid}}
                        }
                        Value(tr("Порог","Threshold"),"${requested.minimumMiB} MiB")
                        Value(tr("Подходящих пользователей","Matching users"),rows.size.toString())
                        Value(tr("Трафик подходящих","Matching traffic"),statsBytes(rows.fold(BigInteger.ZERO){a,b->a+b.total}))
                    }}
                    if(rows.isEmpty())item{EmptyResults()}
                    items(rows,key={it.id}){user->Panel(Modifier.testTag("group-detail-row")){Value("ID "+user.id,statsBytes(user.total))}}
                }
            }
        }
    }
}
internal fun demoGroupUsage(path:String,query:Map<String,String>,body:JsonElement?,nodes:List<JsonObject>,users:List<JsonObject>):JsonObject {
    val ids=body?.obj()?.getValueOrFault("nodesUuids")?.arr()?.map{(it as? JsonPrimitive)?.takeIf{v->v.isString}?.content ?: throw Problem(Fault.FORMAT)} ?: throw Problem(Fault.FORMAT)
    val selected=nodes.filter{it.text("uuid") in ids}
    if(selected.size!=ids.size || ids.isEmpty())throw Problem(Fault.FORMAT)
    val range=UsageRange(LocalDate.parse(query.getValue("start")),LocalDate.parse(query.getValue("end")))
    val days=ChronoUnit.DAYS.between(range.start,range.end).toInt()+1
    val demoUsers=users.take(2)
    if(path==groupUsersPath)return buildJsonObject {
        put("categories",buildJsonArray {repeat(days){add(range.start.plusDays(it.toLong()).toString())}})
        put("sparklineData",buildJsonArray {repeat(days){add(selected.size*demoUsers.size*1048576L)}})
        put("topUsers",buildJsonArray {demoUsers.forEach{u->add(buildJsonObject{
            put("username",u.text("username"));put("color","#9956F5");put("total",days*selected.size*1048576L)
        })}})
    }
    val min=query.getValue("minTotalBytes").toLong()
    return buildJsonObject{put("nodes",buildJsonArray{
        if(days*1048576L>=min)selected.forEach{n->add(buildJsonObject{
            put("uuid",n.text("uuid"));put("users",buildJsonArray{demoUsers.forEach{u->add(buildJsonObject{
                put("id",u.number("id"));put("totalBytes",days*1048576L)
            })}})
        })}
    })}
}
