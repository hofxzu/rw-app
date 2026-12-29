package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import java.time.Instant

internal const val torrentPath="node-plugins/torrent-blocker"
internal data class TorrentFilter(val start:Int=0,val size:Int=25,val user:String="") {
    fun query():Map<String,String> = buildMap {
        require(start>=0 && this@TorrentFilter.size in listOf(25,50,100) && validTorrentUser(user))
        put("start",start.toString());put("size",this@TorrentFilter.size.toString())
        if(user.isNotBlank()) {
            put("filters",buildJsonArray {add(buildJsonObject {put("id","userId");put("value",user)})}.toString())
            put("filterModes","{\"userId\":\"equals\"}")
        }
        put("sorting","[{\"id\":\"id\",\"desc\":true}]")
    }
}
internal fun validTorrentUser(value:String)=value.isEmpty() || value.all{it in '0'..'9'} && value.toLongOrNull()?.let{it in 1..9007199254740991L}==true
internal data class TorrentReport(val id:Long,val user:Long,val username:String,val node:String,val date:String,val blocked:Boolean,val report:JsonObject)
internal data class TorrentPage(val rows:List<TorrentReport>,val total:Long)
internal data class TorrentRank(val name:String,val count:Long)
internal data class TorrentStats(val reports:Long,val lastDay:Long,val users:Long,val nodes:Long,val topUsers:List<TorrentRank>,val topNodes:List<TorrentRank>)
internal data class TorrentOverview(val page:StatsSection<TorrentPage>,val stats:StatsSection<TorrentStats>)
private fun JsonObject.count(key:String,min:Long=0)=(get(key) as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull?.takeIf{it in min..9007199254740991L} ?: throw Problem(Fault.FORMAT)
private fun JsonObject.string(key:String)=(get(key) as? JsonPrimitive)?.takeIf{it.isString}?.content ?: throw Problem(Fault.FORMAT)
internal fun checkedTorrentPage(value:JsonObject,filter:TorrentFilter):TorrentPage {
    val rows=value.getValueOrFault("records").arr().map{entry->
        val row=entry.obj();val user=row.count("userId",1);row.count("nodeId",1)
        if(filter.user.isNotEmpty() && user!=filter.user.toLong())throw Problem(Fault.FORMAT)
        val node=row.getValueOrFault("node").obj()
        if(!uuidPattern.matches(node.string("uuid")))throw Problem(Fault.FORMAT)
        val report=row.getValueOrFault("report").obj();val action=report.getValueOrFault("actionReport").obj()
        val blocked=(action["blocked"] as? JsonPrimitive)?.takeUnless{it.isString}?.booleanOrNull ?: throw Problem(Fault.FORMAT)
        val date=row.string("createdAt");if(runCatching{Instant.parse(date)}.isFailure)throw Problem(Fault.FORMAT)
        report.getValueOrFault("xrayReport").obj()
        TorrentReport(row.count("id",1),user,row.getValueOrFault("user").obj().string("username"),node.string("name"),date,blocked,report)
    }
    val total=value.count("total")
    if(rows.size>filter.size || rows.size.toLong()>total || rows.distinctBy{it.id}.size!=rows.size)throw Problem(Fault.FORMAT)
    return TorrentPage(rows,total)
}
internal fun checkedTorrentStats(value:JsonObject):TorrentStats {
    val stats=value.getValueOrFault("stats").obj()
    val users=value.getValueOrFault("topUsers").arr().map{it.obj().let{row->row.count("userId",1);TorrentRank(row.string("username"),row.count("total"))}}
    val nodes=value.getValueOrFault("topNodes").arr().map{it.obj().let{row->if(!uuidPattern.matches(row.string("uuid")))throw Problem(Fault.FORMAT);TorrentRank(row.string("name"),row.count("total"))}}
    return TorrentStats(stats.count("totalReports"),stats.count("reportsLast24Hours"),stats.count("distinctUsers"),stats.count("distinctNodes"),users,nodes)
}
internal suspend fun Gateway.torrentOverview(filter:TorrentFilter):TorrentOverview=coroutineScope {
    val list=async{section{checkedTorrentPage(get(torrentPath,filter.query()).obj(),filter)}}
    val stats=async{section{checkedTorrentStats(get("$torrentPath/stats").obj())}}
    TorrentOverview(list.await(),stats.await())
}
internal fun demoTorrent(path:String,query:Map<String,String>):JsonObject {
    val fixture="""{"id":1,"userId":1001,"nodeId":1,"user":{"username":"aurora"},"node":{"uuid":"00000000-0000-4000-8000-000000000001","name":"Helsinki 01","countryCode":"FI"},"report":{"actionReport":{"blocked":true,"ip":"192.0.2.5","blockDuration":60,"willUnblockAt":"2026-01-01T10:01:00Z","userId":"1001","processedAt":"2026-01-01T10:00:00Z"},"xrayReport":{"email":null,"level":null,"protocol":"bittorrent","network":"tcp","source":null,"destination":"198.51.100.1:443","routeTarget":null,"originalTarget":null,"inboundTag":null,"inboundName":null,"inboundLocal":null,"outboundTag":null,"ts":1767261600}},"createdAt":"2026-01-01T10:00:00Z"}"""
    if(path=="$torrentPath/stats")return parseBoundedJson("""{"stats":{"distinctNodes":1,"distinctUsers":1,"totalReports":1,"reportsLast24Hours":0},"topUsers":[{"userId":1001,"color":"#AB89EF","username":"aurora","total":1}],"topNodes":[{"uuid":"00000000-0000-4000-8000-000000000001","countryCode":"FI","color":"#AB89EF","name":"Helsinki 01","total":1}]}""").obj()
    if(path!=torrentPath)throw Problem(Fault.UNSUPPORTED)
    val filter=query["filters"]?.let{parseBoundedJson(it).arr().first().obj().text("value")}.orEmpty()
    val found=filter.isEmpty() || filter.toLongOrNull()==1001L
    return buildJsonObject{put("total",if(found)1 else 0);put("records",buildJsonArray{if(found && query["start"]=="0")add(parseBoundedJson(fixture))})}
}
@Composable internal fun TorrentReportsPage(m:PanelModel) {
    val data=m.torrentOverview;val filter=m.torrentFilter
    var user by remember(filter.user){mutableStateOf(filter.user)}
    var selected by remember(data){mutableStateOf<TorrentReport?>(null)}
    LazyColumn(Modifier.fillMaxSize().testTag("torrent-reports"),contentPadding=screenPadding(),verticalArrangement=Arrangement.spacedBy(gap)) {
        item {FocusPanel {
            SectionTitle(tr("Отчёты Torrent Blocker","Torrent Blocker reports"))
            Small(tr("Только чтение · история блокировок","Read only · blocking history"))
            if(m.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(m.error!=null)Notice(m.error!!,m::reload)
        }}
        data?.stats?.fault?.let{fault->item{StatisticsError(m,fault,"node-plugins:torrent-blocker-stats")}}
        data?.stats?.data?.let{s->item{Panel {
            Heading(tr("Статистика","Statistics"))
            Value(tr("Всего отчётов","Total reports"),s.reports.toString())
            Value(tr("За 24 часа","Last 24 hours"),s.lastDay.toString())
            Value(tr("Пользователей","Users"),s.users.toString());Value(tr("Нод","Nodes"),s.nodes.toString())
            Heading(tr("Топ пользователей","Top users"));s.topUsers.forEach{Value(it.name,it.count.toString())}
            Heading(tr("Топ нод","Top nodes"));s.topNodes.forEach{Value(it.name,it.count.toString())}
        }}}
        item {Panel {
            OutlinedTextField(user,{user=it.take(16)},label={Text(tr("ID пользователя","User ID"))},singleLine=true,modifier=Modifier.fillMaxWidth().testTag("torrent-user-filter"))
            OutlinedButton(onClick={m.searchTorrent(filter.copy(start=0,user=user))},enabled=!m.busy && validTorrentUser(user),modifier=Modifier.fillMaxWidth().testTag("torrent-apply")){Text(tr("Применить","Apply"))}
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf(25,50,100).forEach{size->GlassFilterChip(filter.size==size,{m.searchTorrent(filter.copy(start=0,size=size))},{Text(size.toString())},modifier=Modifier.weight(1f))}}
        }}
        data?.page?.fault?.let{fault->item{StatisticsError(m,fault,"node-plugins:torrent-blocker-reports")}}
        data?.page?.data?.let{page->
            item{Panel {
                Value(tr("Найдено","Found"),page.total.toString())
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedButton({m.searchTorrent(filter.copy(start=(filter.start-filter.size).coerceAtLeast(0)))},enabled=!m.busy && filter.start>0,modifier=Modifier.weight(1f)){Text(tr("Назад","Previous"))}
                    OutlinedButton({m.searchTorrent(filter.copy(start=filter.start+filter.size))},enabled=!m.busy && page.rows.isNotEmpty() && filter.start.toLong()+page.rows.size<page.total && filter.start<=Int.MAX_VALUE-filter.size,modifier=Modifier.weight(1f)){Text(tr("Далее","Next"))}
                }
            }}
            if(page.rows.isEmpty())item {EmptyResults()}
            items(page.rows,key={it.id}){row->Panel(Modifier.testTag("torrent-row-${row.id}")){
                Heading(row.username);Value(tr("Нода","Node"),row.node);Value(tr("Дата","Date"),date(row.date,true))
                Small(if(row.blocked)tr("Заблокирован","Blocked")else tr("Не заблокирован","Not blocked"))
                OutlinedButton({selected=row},modifier=Modifier.fillMaxWidth().testTag("torrent-details-${row.id}")){Text(tr("Детали отчёта","Report details"))}
                OutlinedButton({m.openInspectorUser(row.user.toString())},enabled=!m.busy,modifier=Modifier.fillMaxWidth()){Text(tr("Открыть пользователя","Open user"))}
            }}
        }
    }
    selected?.let {row->Dialog(onDismissRequest={selected=null},properties=DialogProperties(securePolicy=if(m.demo)SecureFlagPolicy.Inherit else SecureFlagPolicy.SecureOn)){
        Surface(shape=radius,color=palette.surface){Column(Modifier.padding(16.dp).heightIn(max=550.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Heading(tr("Детали отчёта","Report details"))
            Text(metadataPreview(row.report)?:tr("Отчёт слишком большой","Report is too large"),Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()).testTag("torrent-details-json"))
            OutlinedButton({selected=null},modifier=Modifier.fillMaxWidth()){Text(tr("Закрыть","Close"))}
        }}
    }}
}
