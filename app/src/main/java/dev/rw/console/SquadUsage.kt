package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

private const val SQUAD_PAGE_SIZE=25
private const val MAX_MIB=1_000_000_000L
internal data class SquadUsageFilter(val range:UsageRange=UsageRange.recent(7,LocalDate.now(ZoneOffset.UTC)),val minimumMiB:Long=0) {
    init {require(minimumMiB in 0..MAX_MIB)}
    fun query(cursor:Long?)=buildMap {
        put("start",range.start.toString());put("end",range.end.toString())
        put("limit",SQUAD_PAGE_SIZE.toString());put("minTotalBytes",(minimumMiB*1048576L).toString())
        cursor?.let{put("cursor",it.toString())}
    }
}
internal data class SquadUsageUser(val id:Long,val total:BigInteger)
internal data class SquadUsagePage(val users:List<SquadUsageUser>,val nextCursor:Long?)
internal data class SquadNodeDay(val uuid:String,val total:BigInteger)
internal data class SquadDay(val day:String,val nodes:List<SquadNodeDay>) {
    val total get()=nodes.fold(BigInteger.ZERO){a,b->a+b.total}
}
private fun JsonObject.strictText(key:String)=(get(key) as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.FORMAT)
private fun JsonObject.strictId(key:String)=(get(key) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull?.takeIf{it in 1..9007199254740991L} ?: throw Problem(Fault.FORMAT)
private fun checkedUuid(value:String)=value.takeIf{uuidPattern.matches(it)} ?: throw Problem(Fault.FORMAT)
internal fun checkedSquadUsage(row:JsonObject,squad:String,cursor:Long?):SquadUsagePage {
    if(checkedUuid(row.strictText("squadUuid"))!=squad)throw Problem(Fault.FORMAT)
    val users=row.getValueOrFault("users").arr().map {element->
        val user=element.obj()
        SquadUsageUser(user.strictId("id"),user.getValueOrFault("totalBytes").asBytes())
    }
    if(users.size>SQUAD_PAGE_SIZE || users.zipWithNext().any{(a,b)->a.id>=b.id} ||
        (cursor!=null && users.any{it.id<=cursor}))throw Problem(Fault.FORMAT)
    val more=(row["hasMore"] as? JsonPrimitive)?.takeUnless{it.isString}?.booleanOrNull ?: throw Problem(Fault.FORMAT)
    val next=if(more) {
        row.strictText("nextCursor").takeIf{it.all {c->c in '0'..'9'}}?.toLongOrNull()
            ?.takeIf{it==users.lastOrNull()?.id && users.size==SQUAD_PAGE_SIZE} ?: throw Problem(Fault.FORMAT)
    } else {
        if(row["nextCursor"]!=JsonNull)throw Problem(Fault.FORMAT)
        null
    }
    return SquadUsagePage(users,next)
}
internal fun checkedSquadDaily(row:JsonObject,range:UsageRange):List<SquadDay> {
    val days=row.getValueOrFault("days").arr().map {element->
        val day=element.obj()
        // The API returns raw per-node records. Aggregate repeated UUIDs instead of discarding traffic.
        val nodes=day.getValueOrFault("nodes").arr().map {value->
            val n=value.obj()
            SquadNodeDay(checkedUuid(n.strictText("uuid")),n.getValueOrFault("totalBytes").asBytes())
        }.groupBy{it.uuid}.map{(id,rows)->SquadNodeDay(id,rows.fold(BigInteger.ZERO){a,b->a+b.total})}
        SquadDay(day.strictText("date"),nodes.sortedByDescending{it.total})
    }
    val expected=(0..ChronoUnit.DAYS.between(range.start,range.end).toInt()).map{range.start.plusDays(it.toLong()).toString()}
    if(days.map{it.day}!=expected)throw Problem(Fault.FORMAT)
    return days
}
internal suspend fun Gateway.readSquadUsage(squad:String,filter:SquadUsageFilter,cursor:Long?):SquadUsagePage=
    checkedSquadUsage(get("bandwidth-stats/internal-squads/${checkedUuid(squad)}/usage",filter.query(cursor)).obj(),squad,cursor)
internal suspend fun Gateway.readSquadDaily(squad:String,id:Long,range:UsageRange):List<SquadDay> {
    if(id !in 1..9007199254740991L)throw Problem(Fault.FORMAT)
    return checkedSquadDaily(get("bandwidth-stats/internal-squads/${checkedUuid(squad)}/users/$id/usage",
        mapOf("start" to range.start.toString(),"end" to range.end.toString())).obj(),range)
}
@Composable internal fun SquadUsageScreen(m:PanelModel) {
    val filter=m.squadFilter
    val current=m.squadUser
    val state=rememberLazyListState()
    LaunchedEffect(filter,m.squadPageNumber,current){state.scrollToItem(0)}
    LazyColumn(Modifier.fillMaxSize().testTag("squad-usage-page"),state=state,
        contentPadding=screenPadding(top=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        if(current==null) {
            val page=m.squadUsage
            item {FocusPanel {
                SectionTitle(m.squadName)
                Small(tr("Трафик текущих участников на доступных скваду нодах, включая их трафик через другие инбаунды этих нод.",
                    "Current members' traffic on nodes accessible to the squad, including their other inbounds on those nodes."))
                val today=LocalDate.now(ZoneOffset.UTC)
                var from by remember(filter){mutableStateOf(filter.range.start.toString())}
                var till by remember(filter){mutableStateOf(filter.range.end.toString())}
                var min by remember(filter){mutableStateOf(filter.minimumMiB.toString())}
                val next=remember(from,till,min){runCatching {
                    SquadUsageFilter(UsageRange(LocalDate.parse(from),LocalDate.parse(till)),min.toLong())
                }.getOrNull()}
                Small(tr("Даты UTC · включительно","UTC dates · inclusive"))
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    for(days in listOf(7,30,90))GlassFilterChip(filter.range==UsageRange.recent(days,today),
                        {next?.let{m.changeSquadFilter(it.copy(range=UsageRange.recent(days,today)))}},
                        {Text(days.toString()+" "+tr("дн.","days"))},modifier=Modifier.weight(1f).testTag("squad-days-$days"))
                }
                OutlinedTextField(from,{from=it.take(10)},label={Text(tr("Начало · ГГГГ-ММ-ДД","Start · YYYY-MM-DD"))},
                    modifier=Modifier.fillMaxWidth(),singleLine=true)
                OutlinedTextField(till,{till=it.take(10)},label={Text(tr("Конец · ГГГГ-ММ-ДД","End · YYYY-MM-DD"))},
                    modifier=Modifier.fillMaxWidth(),singleLine=true)
                OutlinedTextField(min,{min=it.take(10)},label={Text(tr("Минимум трафика · MiB","Minimum traffic · MiB"))},
                    modifier=Modifier.fillMaxWidth().testTag("squad-minimum"),singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
                if(next==null)Small(tr("Проверьте даты (до 366 дней) и порог","Check dates (up to 366 days) and threshold"),color=palette.error)
                Button(onClick={next?.let(m::changeSquadFilter)},enabled=next!=null && next!=filter && !m.busy,
                    modifier=Modifier.fillMaxWidth().testTag("squad-apply"),shape=radius){Text(tr("Показать","Show"))}
                if(page!=null) {
                    Value(tr("Страница","Page"),m.squadPageNumber.toString())
                    Value(tr("Пользователей на странице","Users on page"),page.users.size.toString())
                    Value(tr("Трафик на странице","Traffic on page"),statsBytes(page.users.fold(BigInteger.ZERO){a,b->a+b.total}))
                }
            }}
            if(page!=null) {
                if(page.users.isEmpty())item {EmptyResults()}
                items(page.users,key={it.id}) {user->Panel {
                    Value("ID",user.id.toString())
                    Value(tr("Трафик за период","Period traffic"),statsBytes(user.total))
                    OutlinedButton(onClick={m.chooseSquadUser(user.id)},enabled=!m.busy,
                        modifier=Modifier.fillMaxWidth().testTag("squad-user-${user.id}"),shape=radius){Text(tr("По дням и нодам","By day and node"))}
                }}
                item {Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick={m.squadPage(false)},enabled=m.squadPageNumber>1 && !m.busy,
                        modifier=Modifier.weight(1f).testTag("squad-previous"),shape=radius){Text(tr("Назад","Previous"))}
                    OutlinedButton(onClick={m.squadPage(true)},enabled=page.nextCursor!=null && !m.busy,
                        modifier=Modifier.weight(1f).testTag("squad-next"),shape=radius){Text(tr("Далее","Next"))}
                }}
            }
        } else {
            val days=m.squadDaily
            item {FocusPanel {
                SectionTitle(m.squadName)
                Value(tr("Пользователь","User"),"ID $current")
                Small(filter.range.start.toString()+" – "+filter.range.end.toString()+" · UTC")
                if(days!=null)Value(tr("Всего за период","Period total"),statsBytes(days.fold(BigInteger.ZERO){a,b->a+b.total}))
                OutlinedButton(onClick=m::back,modifier=Modifier.fillMaxWidth().testTag("squad-users-back"),shape=radius){Text(tr("К списку","Back to list"))}
            }}
            if(days!=null)items(days,key={it.day}) {day->Panel(Modifier.testTag("squad-day")){
                Value(day.day,statsBytes(day.total))
                day.nodes.forEach {node->
                    Small(node.uuid,color=palette.primary)
                    Value(tr("Трафик ноды","Node traffic"),statsBytes(node.total))
                }
            }}
        }
    }
}
internal fun demoSquadUsage(path:String,query:Map<String,String>,squads:List<JsonObject>,nodes:List<JsonObject>,users:List<JsonObject>):JsonObject {
    val bits=path.split("/")
    val squad=bits.getOrNull(2) ?: throw Problem(Fault.FORMAT)
    if(squads.none{it.text("uuid")==squad})throw Problem(Fault.MISSING)
    val range=UsageRange(LocalDate.parse(query.getValue("start")),LocalDate.parse(query.getValue("end")))
    val days=ChronoUnit.DAYS.between(range.start,range.end)+1
    val members=users.filter{user->user.items("activeInternalSquads").any{it.text("uuid")==squad}}.sortedBy {it.number("id")}
    val linked=nodes.take(2)
    if(bits.size==4)return buildJsonObject {
        val cursor=query["cursor"]?.toLongOrNull() ?: 0L
        val min=query.getValue("minTotalBytes").toLong()
        val limit=query.getValue("limit").toInt()
        val eligible=members.filter{it.number("id")>cursor && days*linked.size*1048576L>=min}
        val page=eligible.take(limit)
        val more=eligible.size>limit
        put("squadUuid",squad);put("hasMore",more)
        put("nextCursor",if(more)JsonPrimitive(page.last().number("id").toString()) else JsonNull)
        put("users",buildJsonArray {page.forEach{user->add(buildJsonObject{
            put("id",user.number("id"));put("totalBytes",days*linked.size*1048576L)
        })}})
    }
    if(bits.size!=6 || members.none{it.number("id")==bits[4].toLongOrNull()})throw Problem(Fault.MISSING)
    return buildJsonObject {put("days",buildJsonArray {repeat(days.toInt()){i->add(buildJsonObject {
        put("date",range.start.plusDays(i.toLong()).toString())
        put("nodes",buildJsonArray {linked.forEach{n->add(buildJsonObject {put("uuid",n.text("uuid"));put("totalBytes",1048576L)})}})
    })}})}
}
