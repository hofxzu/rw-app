package dev.rw.console

import kotlinx.serialization.json.*

internal const val systemConfigPath="system/configuration"
internal fun computedProfilePath(id:String):String {
    if(!uuidPattern.matches(id))throw Problem(Fault.FORMAT)
    return "config-profiles/$id/computed-config"
}
internal fun checkedComputedProfile(row:JsonObject,id:String):JsonObject {
    if(!uuidPattern.matches(id) || (row["uuid"] as? JsonPrimitive)?.takeIf{it.isString}?.content!=id)
        throw Problem(Fault.FORMAT)
    return row.getValueOrFault("config").obj()
}
internal fun checkedSystemConfiguration(row:JsonObject):JsonObject {
    fun JsonObject.boolean(key:String):JsonElement=getValueOrFault(key).also {
        if(it !is JsonPrimitive || it.isString || it.booleanOrNull==null)throw Problem(Fault.FORMAT)
    }
    fun JsonElement.number():JsonElement=this.also {
        if(it !is JsonPrimitive || it.isString || it.doubleOrNull?.isFinite()!=true)throw Problem(Fault.FORMAT)
    }
    fun JsonObject.numbers(key:String):JsonElement=getValueOrFault(key).also {
        if(it!=JsonNull)it.arr().forEach{n->n.number()}
    }
    val notifications=row.getValueOrFault("notifications").obj()
    val service=row.getValueOrFault("service").obj()
    val misc=row.getValueOrFault("misc").obj()
    val domain=misc.getValueOrFault("subPublicDomain").let{it as? JsonPrimitive ?: throw Problem(Fault.FORMAT)}
    if(!domain.isString)throw Problem(Fault.FORMAT)
    return buildJsonObject {
        put("notifications",buildJsonObject {
            put("webhook",notifications.boolean("webhook"))
            listOf("bandwidthUsage","notConnectedAfter","expirationNotifications").forEach{put(it,notifications.numbers(it))}
        })
        put("service",buildJsonObject{listOf("cleanUsageHistory","disableUserUsageRecords","disableSrhRecords","exportToRedisStream").forEach{put(it,service.boolean(it))}})
        put("misc",buildJsonObject {
            put("shortUuidLength",misc.getValueOrFault("shortUuidLength").number())
            put("subPublicDomain",domain)
            put("userUsageIgnoreBelowBytes",misc.getValueOrFault("userUsageIgnoreBelowBytes").number())
        })
    }
}
internal suspend fun Gateway.computedProfile(id:String)=MetadataResult(checkedComputedProfile(get(computedProfilePath(id)).obj(),id))
internal suspend fun Gateway.systemConfiguration()=MetadataResult(checkedSystemConfiguration(get(systemConfigPath).obj()))
internal fun demoSystemConfiguration()=parseBoundedJson("""{"notifications":{"webhook":false,"bandwidthUsage":[80,95],"notConnectedAfter":null,"expirationNotifications":[7,1]},"service":{"cleanUsageHistory":true,"disableUserUsageRecords":false,"disableSrhRecords":false,"exportToRedisStream":false},"misc":{"shortUuidLength":16,"subPublicDomain":"demo.invalid","userUsageIgnoreBelowBytes":0}}""").obj()
