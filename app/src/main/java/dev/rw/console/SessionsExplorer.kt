package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.Instant
import kotlin.coroutines.coroutineContext

internal class ExplorerNode(val uuid:String,val name:String,val country:String)
internal class ExplorerNodeResult(val node:ExplorerNode,val rows:List<ConnectionRow>)
internal class ExplorerUserNode(val node:ExplorerNode,val rows:List<ConnectionRow>)
internal class ExplorerUser(val id:Long,val nodes:List<ExplorerUserNode>,val name:String) {
    val totalIps=nodes.sumOf { it.rows.size }
    val uniqueIps=nodes.flatMap { it.rows.map(ConnectionRow::ip) }.toSet().size
}
internal class ExplorerResult(val users:List<ExplorerUser>,val totalIps:Int,val uniqueIps:Int,val scanned:Int,val failed:Int)

internal fun aggregateSessions(results:List<ExplorerNodeResult>,failed:Int):ExplorerResult {
    val users=mutableMapOf<Long,MutableList<ExplorerUserNode>>()
    for(result in results) {
        result.rows.groupBy { it.userId ?: throw Problem(Fault.FORMAT) }.forEach { (id,rows) ->
            users.getOrPut(id) {mutableListOf()}.add(ExplorerUserNode(result.node,rows))
        }
    }
    val rows=results.flatMap {it.rows}
    return ExplorerResult(users.map { (id,nodes) ->
        val sorted=nodes.sortedBy {it.node.name}
        ExplorerUser(id,sorted,sorted.first().rows.first().owner)
    }.sortedWith(compareByDescending<ExplorerUser>{it.uniqueIps}.thenBy {it.id}),
        rows.size,rows.map {it.ip}.toSet().size,results.size,failed)
}

/** The model retains only the current screen's ephemeral result. All requests are cancelled by the
 * PanelModel task when the screen, identity or foreground changes. A refresh never starts a scan. */
internal class SessionExplorerState {
    var nodes by mutableStateOf<List<ExplorerNode>?>(null); private set
    var result by mutableStateOf<ExplorerResult?>(null); private set
    var scanning by mutableStateOf(false); private set
    var scanned by mutableIntStateOf(0); private set
    var failed by mutableIntStateOf(0); private set
    var total by mutableIntStateOf(0); private set
    var failedReasons by mutableStateOf<Set<Fault>>(emptySet()); private set
    var active by mutableStateOf<List<String>>(emptyList()); private set
    private var generation=0L
    fun clearResults() {
        generation++
        result=null;scanning=false;scanned=0;failed=0;total=0
        active=emptyList();failedReasons=emptySet()
    }
    fun reset() {clearResults();nodes=null}

    suspend fun loadNodes(api:Gateway) {
        val snapshot=api.get("nodes").arr().map {it.obj().checkedNode()}
        val online=snapshot.filter {it.flag("isConnected") && !it.flag("isDisabled")}.map {
            val uuid=it.required("uuid")
            if(!uuidPattern.matches(uuid))throw Problem(Fault.FORMAT)
            ExplorerNode(uuid,it.required("name"),it.required("countryCode"))
        }
        if(online.map {it.uuid}.distinct().size!=online.size)throw Problem(Fault.FORMAT)
        coroutineContext.ensureActive()
        nodes=online
    }

    /** At most ten node jobs at once (as in the panel). Start exactly one POST per selected node and
     * only poll GET using the returned job ID. No jobs are retried automatically, including failures. */
    suspend fun scan(api:Gateway) {
        val targets=nodes.orEmpty()
        if(targets.isEmpty() || scanning)return
        clearResults()
        val run=generation
        scanning=true;total=targets.size
        val results=mutableListOf<ExplorerNodeResult>()
        try {
            for(batch in targets.chunked(10)) {
                coroutineContext.ensureActive()
                if(run!=generation)return
                active=batch.map {it.name}
                coroutineScope {
                    batch.map {node -> async {
                        try {
                            val rows=ConnectionRead(Connections.NODE,node.uuid).fetch(api) {}
                            coroutineContext.ensureActive()
                            if(run==generation) {results+=ExplorerNodeResult(node,rows);scanned++}
                        } catch(e:Problem) {
                            if(e.fault in setOf(Fault.UNAUTHORIZED,Fault.ADMIN_RESTRICTED,Fault.SESSION_EXPIRED))throw e
                            if(run==generation) {failed++;failedReasons=failedReasons+e.fault}
                        } finally {
                            if(run==generation) {
                                val names=active.toMutableList()
                                names.remove(node.name)
                                active=names
                            }
                        }
                    }}.awaitAll()
                }
                // Do not continue emitting jobs when the panel has denied the scope or rate limited this scan.
                if(failedReasons.any {it in setOf(Fault.FORBIDDEN,Fault.RATE_LIMIT)})break
            }
            coroutineContext.ensureActive()
            if(run!=generation)return
            result=aggregateSessions(results,failed)
            val rows=results.flatMap {it.rows}
            if(rows.isNotEmpty()) {
                // Optional lookups use only IDs returned by the scan and are never persisted.
                val names=mutableMapOf<Long,String>()
                resolveConnectionNames(api,rows.distinctBy {it.userId}) {named ->
                    named.forEach {row->row.userId?.let {names[it]=row.owner}}
                }
                coroutineContext.ensureActive()
                if(run==generation && names.isNotEmpty())result=aggregateSessions(results.map {nr ->
                    ExplorerNodeResult(nr.node,nr.rows.map {old ->
                        ConnectionRow(old.userId?.let {names[it]} ?: old.owner,old.ip,old.lastSeen,old.userId)
                    })
                },failed)
            }
        } finally {
            if(run==generation) {scanning=false;active=emptyList()}
        }
    }
}

/** Disconnect only the stated user on the named node, not an IP shared between unrelated users.
 * The confirmation warns about the scope and the existing model refuses unknown writes to replay. */
internal fun sessionsDropForm(user:ExplorerUser,node:ExplorerNode):ActionForm {
    require(user.id>0 && uuidPattern.matches(node.uuid))
    return ActionForm(
        Label("Разорвать сессии","Disconnect sessions"),"${user.name} · ${node.name}",
        Label("Будут разорваны все соединения этого пользователя на выбранной ноде. Клиент может подключиться заново.",
            "All connections of this user on the selected node will be disconnected. The client can reconnect."),
        checkFresh={
            get("nodes").arr().map {it.obj().checkedNode()}.any {
                it.text("uuid")==node.uuid && it.text("name")==node.name && it.flag("isConnected") && !it.flag("isDisabled")
            }
        }) {
        Change("POST","connections/drop",buildJsonObject {
            put("dropBy",buildJsonObject {put("by","userIds");put("userIds",buildJsonArray {add(user.id)})})
            put("targetNodes",buildJsonObject {
                put("target","specificNodes");put("nodeUuids",buildJsonArray {add(node.uuid)})
            })
        })
    }
}

@Composable
internal fun SessionsExplorer(m:PanelModel,onStart:()->Unit,onClear:()->Unit) {
    val state=m.sessionsExplorer
    var search by remember { mutableStateOf("") }
    val result=state.result
    val query=search.trim()
    val users=remember(result,query) {
        result?.users.orEmpty().filter {user -> query.isEmpty() ||
            user.name.contains(query,ignoreCase=true) ||
            user.id.toString().contains(query) ||
            user.nodes.any {it.rows.any {row->row.ip.contains(query,ignoreCase=true)}} }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("sessions-explorer"),contentPadding=screenPadding(),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item {
            FocusPanel {
                SectionTitle(tr("Обозреватель сессий","Sessions explorer"))
                Value(tr("Доступных нод","Online nodes"),state.nodes?.size?.toString() ?: "—")
                Small(tr("Снимок IP-подключений с доступных нод. Это не гарантия активности пользователя.",
                    "IP connection snapshot from reachable nodes. It does not establish user activity."))
                if(state.scanning) {
                    Value(tr("Проверено","Scanned"),"${state.scanned+state.failed}/${state.total}")
                    LinearProgressIndicator(progress={if(state.total>0)(state.scanned+state.failed).toFloat()/state.total else 0f},
                        modifier=Modifier.fillMaxWidth())
                    if(state.active.isNotEmpty())Small(state.active.joinToString(", "))
                    OutlinedButton(onClick={search="";onClear()},modifier=Modifier.fillMaxWidth().testTag("sessions-cancel")) {
                        Text(tr("Отменить ожидание","Cancel waiting"))
                    }
                } else {
                    Button(onClick={search="";onStart()},modifier=Modifier.fillMaxWidth().testTag("sessions-start"),
                        enabled=!m.busy && !state.nodes.isNullOrEmpty()) {
                        Text(if(result==null)tr("Начать проверку","Start scan") else tr("Проверить заново","Scan again"))
                    }
                    if(result!=null)OutlinedButton(onClick={search="";onClear()},enabled=!m.busy,modifier=Modifier.fillMaxWidth()) {
                        Text(tr("Очистить результаты","Clear results"))
                    }
                }
            }
        }
        if(result!=null) {
            item {
                Panel {
                    Heading(tr("Результаты","Results"))
                    Value(tr("IP всего","Total IPs"),result.totalIps.toString())
                    Value(tr("Уникальных IP","Unique IPs"),result.uniqueIps.toString())
                    Value(tr("Пользователей","Users"),result.users.size.toString())
                    Value(tr("Нод проверено","Nodes explored"),result.scanned.toString())
                    Value(tr("Не ответили","Failed nodes"),result.failed.toString())
                    val skipped=(state.total-result.scanned-result.failed).coerceAtLeast(0)
                    if(skipped>0 && !state.scanning)Value(tr("Пропущено нод","Nodes skipped"),skipped.toString())
                    if(result.failed>0)Small(tr("Результаты неполные; часть нод не ответила или запретила запрос.",
                        "Results are incomplete; some nodes did not respond or denied the request."),color=palette.error)
                    state.failedReasons.forEach { fault -> Notice(fault) }
                    if(Fault.FORBIDDEN in state.failedReasons)Small("connections:by-node · connections:by-node-result")
                    if(result.users.isEmpty())Small(tr("Адреса не получены","No addresses returned"))
                }
            }
            if(result.users.isNotEmpty())item {
                OutlinedTextField(search,{search=it},Modifier.fillMaxWidth().testTag("sessions-search"),
                    label={Text(tr("Поиск по IP или пользователю","Search by IP or user"))},singleLine=true)
            }
            if(users.isEmpty() && result.users.isNotEmpty())item {
                Panel { Small(tr("Совпадений нет","No matches")) }
            }
            items(users,key={it.id}) { user ->
                var expanded by remember(user.id) {mutableStateOf(false)}
                Panel(Modifier.testTag("sessions-user")) {
                    Heading(user.name)
                    if(user.name!="ID "+user.id)Small("ID "+user.id)
                    Value(tr("Уникальных IP","Unique IPs"),user.uniqueIps.toString())
                    Value(tr("IP всего","Total IPs"),user.totalIps.toString())
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick={expanded=!expanded},modifier=Modifier.weight(1f)) {
                            Text(if(expanded)tr("Свернуть","Collapse") else tr("Ноды и IP","Nodes and IPs"))
                        }
                        TextButton(onClick={m.openInspectorUser(user.id.toString())},enabled=!m.busy,
                            modifier=Modifier.weight(1f)) {
                            Text(tr("Пользователь","User"))
                        }
                    }
                    val ipMatches=query.isNotEmpty() && user.nodes.any {it.rows.any {row->row.ip.contains(query,ignoreCase=true)}}
                    if(expanded || ipMatches) for(group in user.nodes) {
                        val shown=if(expanded)group.rows else group.rows.filter {it.ip.contains(query,ignoreCase=true)}
                        if(shown.isEmpty())continue
                        SectionRule()
                        Heading(group.node.name+" · "+group.node.country)
                        Value(tr("Адресов","Addresses"),group.rows.size.toString())
                        shown.forEach {row ->
                            val match=query.isNotEmpty() && row.ip.contains(query,ignoreCase=true)
                            Text(row.ip,style=MaterialTheme.typography.bodyMedium,fontFamily=mono,color=if(match)palette.primary else palette.onSurface)
                            Value(tr("Последняя активность","Last seen"),row.lastSeen?.let {date(it.toString(),true)} ?: "—")
                        }
                        if(!m.demo)OutlinedButton(
                            onClick={m.edit { sessionsDropForm(user,group.node) }},
                            enabled=!m.busy && m.access(Change("POST","connections/drop"))!=Access.DENIED,
                            modifier=Modifier.fillMaxWidth().testTag("sessions-drop-node")) {
                            Text(tr("Разорвать сессии на ноде","Disconnect sessions on node"),color=palette.error)
                        }
                    }
                }
            }
        }
    }
}
