package dev.rw.console

import kotlinx.serialization.json.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

fun JsonElement.obj() = this as? JsonObject ?: throw Problem(Fault.FORMAT)
fun JsonElement.arr() = this as? JsonArray ?: throw Problem(Fault.FORMAT)
fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.number(name: String) = text(name).toLongOrNull() ?: 0L
fun JsonObject.flag(name: String) = (get(name) as? JsonPrimitive)?.booleanOrNull == true
fun JsonObject.child(name: String) = get(name) as? JsonObject ?: JsonObject(emptyMap())
fun JsonObject.items(name: String) = (get(name) as? JsonArray)?.map { it.obj() }.orEmpty()
fun JsonObject.required(name: String) = text(name).takeIf { it.isNotBlank() } ?: throw Problem(Fault.FORMAT)

val statuses = listOf("ACTIVE","DISABLED","LIMITED","EXPIRED")
val userSorts = listOf("id","username","expireAt","userTraffic.usedTrafficBytes","createdAt")
val searchFields = listOf("username","id","tag","email","telegramId","description")
const val PAGE_SIZE = 25

data class UserFilter(
    val term: String = "", val field: String = "username", val status: String = "",
    val order: String = "id", val desc: Boolean = true, val start: Int = 0
) {
    fun query(size:Int=PAGE_SIZE): Map<String,String> = buildMap {
        require(size in 1..100)
        require(field in searchFields && order in userSorts && (status.isEmpty() || status in statuses) && start >= 0)
        put("start",start.toString())
        put("size",size.toString())
        val filters = buildJsonArray {
            if (term.isNotBlank()) add(buildJsonObject { put("id",field); put("value",term.trim()) })
            if (status.isNotEmpty()) add(buildJsonObject { put("id","status"); put("value",status) })
        }
        if (filters.isNotEmpty()) {
            put("filters",filters.toString())
            put("filterModes",buildJsonObject {
                if (term.isNotBlank()) put(field,if(field=="id") "equals" else "contains")
                if (status.isNotEmpty()) put("status","equals")
            }.toString())
        }
        put("sorting",buildJsonArray {
            add(buildJsonObject { put("id",order); put("desc",desc) })
            if (order!="id") add(buildJsonObject { put("id","id"); put("desc",true) })
        }.toString())
    }
}
data class UserPage(val rows: List<JsonObject>,val total: Int,val start: Int) {
    val hasNext get() = rows.isNotEmpty() && start+rows.size<total
    fun nextOffset() = if (hasNext) start+rows.size else start
}
suspend fun Gateway.users(filter: UserFilter,size:Int=PAGE_SIZE): UserPage {
    val data = get("users",filter.query(size)).obj()
    val rows = data.getValueOrFault("users").arr().map { it.obj().checkedUser() }
    val total = data.required("total").toIntOrNull()?.takeIf { it>=0 } ?: throw Problem(Fault.FORMAT)
    return UserPage(rows,total,filter.start)
}
fun JsonObject.getValueOrFault(key: String) = get(key) ?: throw Problem(Fault.FORMAT)
internal fun JsonObject.trafficBytes(name:String):Long? =
    (get(name) as? JsonPrimitive)?.takeUnless{it.isString}?.contentOrNull?.toBigDecimalOrNull()
        ?.takeIf{it.signum()>=0}?.let{runCatching{it.longValueExact()}.getOrNull()}
fun JsonObject.checkedUser(expectedId:String?=null): JsonObject {
    val id=(get("id") as? JsonPrimitive)?.takeUnless{it.isString}?.longOrNull
        ?.takeIf{it in 1..9007199254740991L} ?: throw Problem(Fault.FORMAT)
    if (expectedId!=null && expectedId!=id.toString() || text("status") !in statuses) throw Problem(Fault.FORMAT)
    required("username")
    required("expireAt")
    getValueOrFault("userTraffic").obj()
    return this
}
fun JsonObject.checkedNode(expectedUuid:String?=null): JsonObject {
    val uuid=required("uuid")
    if (!uuidPattern.matches(uuid) || expectedUuid!=null && uuid!=expectedUuid) throw Problem(Fault.FORMAT)
    required("name")
    if (listOf("isConnected","isDisabled","isConnecting").any { (get(it) as? JsonPrimitive)?.booleanOrNull==null }) throw Problem(Fault.FORMAT)
    return this
}
val JsonObject.nodeState get() = when {
    flag("isDisabled") -> "DISABLED"
    flag("isConnecting") -> "CONNECTING"
    flag("isConnected") -> "ONLINE"
    else -> "OFFLINE"
}
data class Summary(val stats: JsonObject,val traffic: JsonObject?,val health: JsonObject?,val partial: List<Fault>)
suspend fun Gateway.summary(): Summary {
    val stats = get("system/stats").obj()
    stats.child("users").required("totalUsers")
    stats.child("onlineStats").required("onlineNow")
    suspend fun extra(path:String):Pair<JsonObject?,Fault?> = try {
        get(path).obj() to null
    } catch(e:Problem) {
        if(e.fault==Fault.UNAUTHORIZED)throw e
        null to e.fault
    }
    return coroutineScope {
        val traffic=async {extra("system/stats/bandwidth")}
        val health=async {extra("system/health")}
        val (bandwidth,bandwidthFault)=traffic.await()
        val (metrics,healthFault)=health.await()
        Summary(stats,bandwidth,metrics,listOfNotNull(bandwidthFault,healthFault))
    }
}
