package dev.rw.console

import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.Base64

// A complete device list is one observation. Never persist an incomplete
// membership or infer a removal from an unobserved page. Only the encrypted
// set of fingerprints survives a scan, not its temporary user mapping.
internal class AlertDevices(val owners:Map<String,String>) {
    fun additions(previous:Set<String>?):List<String> =
        if(previous==null)emptyList() else owners.filterKeys { it !in previous }.values.toList()
}

private fun JsonObject.totalCount()=(get("total") as? JsonPrimitive)?.takeUnless { it.isString }
    ?.intOrNull?.takeIf { it>=0 } ?: throw Problem(Fault.FORMAT)

internal class DevicePages(private val targets:AlertTargets) {
    private val digest=MessageDigest.getInstance("SHA-256")
    private val seen=hashSetOf<String>()
    private val owners=mutableMapOf<String,String>()
    private var lastUser=0L
    private var total:Int?=null
    val oversized get()=(total ?: 0)>ALERT_DEVICE_LIMIT
    val complete get()=total==seen.size

    fun append(page:JsonObject) {
        val count=page.totalCount()
        if(total!=null && total!=count)throw Problem(Fault.COUNT_CHANGED)
        val rows=page.getValueOrFault("devices").arr()
        if(rows.size!=minOf(count-seen.size,ALERT_DEVICE_PAGE_SIZE))throw Problem(Fault.FORMAT)
        total=count
        if(oversized)return
        for(item in rows) {
            val row=item.obj()
            val id=(row["userId"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                ?.takeIf { it in 1..9007199254740991L && it>=lastUser } ?: throw Problem(Fault.FORMAT)
            lastUser=id
            val hwid=(row["hwid"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.isNotBlank() && it.length<=4096 } ?: throw Problem(Fault.FORMAT)
            if(row.text("createdAt").instantOrNull()==null || row.text("updatedAt").instantOrNull()==null)
                throw Problem(Fault.FORMAT)
            val key=Base64.getEncoder().encodeToString(digest.digest("$id/$hwid".encodeToByteArray()))
            if(!seen.add(key))throw Problem(Fault.FORMAT)
            if(targets.user(id.toString()))owners[key]=id.toString()
        }
    }

    // Order-independent normalized membership. Duplicate rows were already
    // rejected during append(), and the selected owners are derived from it.
    fun membership():Set<String> {
        check(complete && !oversized)
        return seen.toSet()
    }

    fun snapshot():AlertDevices {
        check(complete && !oversized)
        return AlertDevices(owners.toMap())
    }
}

internal data class DeviceLimit(val user:String,val limit:Int,val squad:String?) {
    fun sample(count:Int?)=AlertSample(AlertTopic.DEVICE_LIMIT,user,
        if(count==null || limit<=0)null else AlertMark(if(count>=limit)1 else 0))
}

internal fun JsonObject.individualLimit():DeviceLimit? {
    val id=required("id")
    val limit=get("hwidDeviceLimit")
    if(text("status")=="DISABLED" || limit==JsonNull)return DeviceLimit(id,0,null)
    val number=(limit as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
    if(number<=0)return DeviceLimit(id,0,null)
    val squad=when(get("externalSquadUuid")) {
        JsonNull -> null
        else -> text("externalSquadUuid").lowercase().takeIf(uuidPattern::matches) ?: return null
    }
    return DeviceLimit(id,number,squad)
}

// 3.4.11 applies a non-null external squad override before the global
// setting. A missing squad or failed read is unknown, never "enabled".
internal fun JsonObject.hwidEnabled():Boolean? {
    val hwid=getValueOrFault("hwidSettings")
    if(hwid==JsonNull)return null
    return (hwid.obj()["enabled"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        ?: throw Problem(Fault.FORMAT)
}

internal fun JsonObject.hwidOverrides():Map<String,Boolean?> {
    val squads=getValueOrFault("externalSquads").arr()
    if(squads.size!=totalCount())throw Problem(Fault.FORMAT)
    return buildMap {
        for(value in squads) {
            val row=value.obj()
            val id=row.required("uuid").lowercase()
            if(!uuidPattern.matches(id) || containsKey(id))throw Problem(Fault.FORMAT)
            put(id,row.hwidEnabled())
        }
    }
}
