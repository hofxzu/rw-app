package dev.rw.console

import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

enum class Connections(val route:String) {
    USER("by-user"), NODE("by-node");
    val base get()="connections/$route"
    fun scope(result:Boolean)="connections:"+route+if(result)"-result" else ""
}

// No result objects are serializable, logged or retained by the gateway.
class ConnectionRow(val owner:String,val ip:String,val lastSeen:Instant?,val userId:Long?=null)
class ConnectionRead(val target:Connections,val id:String) {
    init {
        val valid=if(target==Connections.USER)(id.toLongOrNull() ?: 0L)>0 && id.all {it in '0'..'9'}
            else uuidPattern.matches(id)
        if(!valid)throw Problem(Fault.FORMAT)
    }
    suspend fun fetch(api:Gateway,onProgress:(Int?)->Unit):List<ConnectionRow> {
        val base=target.base
        if(api is ObservedGateway && api.access("GET",base)==Access.DENIED) {
            onProgress(null)
            throw Problem(Fault.FORBIDDEN)
        }
        val job=api.exchange("POST","$base/$id").obj().required("jobId")
        if(!job.matches(jobIdPattern))throw Problem(Fault.FORMAT)
        onProgress(null)
        return withTimeoutOrNull(45_000L) {
            repeat(45) {
                val body=try {api.get("$base/$job").obj()} catch(e:Problem) {
                    if(e.fault==Fault.MISSING)throw Problem(Fault.JOB_MISSING)
                    throw e
                }
                if(body.boolean("isFailed"))throw Problem(Fault.JOB_FAILED)
                if(body.boolean("isCompleted"))return@withTimeoutOrNull rows(body)
                if(target==Connections.USER)onProgress(body.child("progress").text("percent").toIntOrNull()?.takeIf { it in 0..100 })
                delay(1_000)
            }
            throw Problem(Fault.TIMEOUT)
        } ?: throw Problem(Fault.TIMEOUT)
    }
    private fun rows(body:JsonObject):List<ConnectionRow> {
        val result=body["result"] as? JsonObject ?: throw Problem(Fault.JOB_FAILED)
        if(!result.boolean("success"))throw Problem(Fault.JOB_FAILED)
        val byUser=target==Connections.USER
        if(result.required(if(byUser)"userId" else "nodeUuid")!=id)throw Problem(Fault.FORMAT)
        return result.getValueOrFault(if(byUser)"nodes" else "users").arr().flatMap { entry ->
            val group=entry.obj()
            val title=if(byUser) {
                if(!uuidPattern.matches(group.required("nodeUuid")))throw Problem(Fault.FORMAT)
                group.required("nodeName")+" · "+group.required("countryCode")
            } else {
                if(group.number("userId")<=0)throw Problem(Fault.FORMAT)
                "ID "+group.required("userId")
            }
            group.getValueOrFault("ips").arr().map {
                val ip=it.obj().required("ip")
                if(!isLiteral(ip))throw Problem(Fault.FORMAT)
                val iso=it.obj().required("lastSeen")
                val seen=runCatching { Instant.parse(iso) }.getOrElse {
                    runCatching { LocalDateTime.parse(iso).atZone(ZoneId.systemDefault()).toInstant() }
                        .getOrNull() ?: throw Problem(Fault.FORMAT)
                }
                ConnectionRow(title,ip,seen.takeUnless {it==Instant.EPOCH},if(byUser)null else group.required("userId").toLong())
            }
        }
    }
    private fun JsonObject.boolean(name:String)=(get(name) as? JsonPrimitive)?.booleanOrNull ?: throw Problem(Fault.FORMAT)
    companion object {
        private fun isLiteral(ip:String):Boolean {
            if(ip.length !in 2..45 || !ip.all { it in "0123456789abcdefABCDEF:." })return false
            if(':' in ip)return runCatching { okhttp3.HttpUrl.Builder().host(ip) }.isSuccess
            val parts=ip.split('.')
            return parts.size==4 && parts.all {it.length in 1..3 && it.toIntOrNull() in 0..255}
        }
    }
}

fun connectionScope(method:String,path:String):String? {
    if(method!="GET" && method!="POST")return null
    geoScope(method,path)?.let{return it}
    return Connections.entries.firstOrNull {path==it.base || path.startsWith(it.base+"/")}
        ?.scope(method=="GET")
}

/** Resolve only distinct numeric IDs from the current node result. No persistent cache or external lookup. */
internal suspend fun resolveConnectionNames(api:Gateway,rows:List<ConnectionRow>,update:(List<ConnectionRow>)->Unit) {
    val ids=rows.mapNotNull {it.userId}.distinct()
    if(ids.isEmpty())return
    val names=mutableMapOf<Long,String>()
    fun mapped()=rows.map {row->names[row.userId]?.let {ConnectionRow(it,row.ip,row.lastSeen,row.userId)} ?: row}
    fun checked(id:Long,result:JsonObject):String?=result.text("username").takeIf {result.number("id")==id && it.isNotBlank()}
    suspend fun ask(id:Long,resolve:Boolean):Pair<String?,Fault?> = try {
        val row=if(resolve)api.exchange("POST","users/resolve",body=buildJsonObject {put("id",id)}).obj()
            else api.get("users/$id").obj()
        checked(id,row) to null
    } catch(e:Problem) {
        if(e.fault in setOf(Fault.UNAUTHORIZED,Fault.SESSION_EXPIRED))throw e
        null to e.fault
    }
    withTimeoutOrNull(12_000) {
        val first=ids.first()
        var minimal=api !is ObservedGateway || api.access("POST","users/resolve")!=Access.DENIED
        var result=ask(first,minimal)
        // The resolver is a read operation with minimal response; older limited tokens may allow only the user detail GET.
        if(minimal && result.second in setOf(Fault.FORBIDDEN,Fault.ADMIN_RESTRICTED,Fault.UNSUPPORTED)) {
            minimal=false;result=ask(first,false)
        }
        result.first?.let {names[first]=it;update(mapped())}
        if(result.second in setOf(Fault.FORBIDDEN,Fault.ADMIN_RESTRICTED,Fault.UNSUPPORTED,Fault.RATE_LIMIT))return@withTimeoutOrNull
        for(batch in ids.drop(1).chunked(4)) {
            coroutineContext.ensureActive()
            val answers=coroutineScope {batch.map {id->async {id to ask(id,minimal)}}.awaitAll()}
            answers.forEach { (id,answer)->answer.first?.let {names[id]=it} }
            update(mapped())
            if(answers.any {it.second.second in setOf(Fault.FORBIDDEN,Fault.ADMIN_RESTRICTED,Fault.RATE_LIMIT)})break
        }
    }
}
