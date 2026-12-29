package dev.rw.console

import kotlinx.serialization.json.*
import java.util.Base64

// Offline fixtures for the user resource screens. Every value is invented and cannot reach a panel.
private fun demoUser(userId:String,users:List<JsonObject>):JsonObject =
    users.firstOrNull { it.text("id")==userId } ?: throw Problem(Fault.MISSING)

internal fun demoSubscription(userId:String,users:List<JsonObject>):JsonObject {
    val user=demoUser(userId,users)
    val id=user.number("id")
    // One demo user keeps the "not found" state of the panel.
    return buildJsonObject {
        put("isFound",id!=1031L)
        put("user",buildJsonObject {
            put("shortUuid","demo-sub-$id")
            put("username",user.text("username"))
            put("daysLeft",12)
            put("expiresAt","2027-01-05T12:00:00Z")
            put("userStatus",user.text("status"))
            put("trafficUsedBytes","1073741824")
            put("trafficLimitBytes","10737418240")
        })
        put("subscriptionUrl","rw-demo-subscription-$id.invalid")
        put("links",JsonArray(listOf(JsonPrimitive("rw-demo-connection-a-$id.invalid"),
            JsonPrimitive("rw-demo-connection-b-$id.invalid"))))
        put("ssConfLinks",buildJsonObject { put("Demo Shadowsocks","rw-demo-ss-$id.invalid") })
    }
}

internal fun demoConnectionKeys(userId:String,users:List<JsonObject>):JsonObject {
    val id=demoUser(userId,users).number("id")
    fun key(name:String)=JsonPrimitive(Base64.getEncoder().encodeToString("rw-demo-key-$name-$id".encodeToByteArray()))
    return buildJsonObject {
        put("enabledKeys",JsonArray(listOf(key("first"),key("second"))))
        put("hiddenKeys",JsonArray(emptyList()))
        put("disabledKeys",JsonArray(listOf(key("retired"))))
    }
}

internal fun demoUserHistory(userId:String,users:List<JsonObject>):JsonObject {
    demoUser(userId,users)
    val records=List(3) { n -> buildJsonObject {
        put("requestAt","2026-12-23T12:0$n:00Z")
        put("requestIp",if(n==0)"192.0.2.42" else "2001:db8::8")
        put("userAgent",if(n==0)"DemoApp/1.0" else "DemoClient/2.0")
        put("srrRuleName",if(n==0)JsonNull else JsonPrimitive("Demo rule"))
        put("srrResponseType",if(n==0)"XRAY_JSON" else "MIHOMO")
    } }
    return buildJsonObject { put("total",records.size); put("records",JsonArray(records)) }
}

internal fun demoUserNodes(userId:String,users:List<JsonObject>,nodes:List<JsonObject>):JsonObject {
    demoUser(userId,users)
    return buildJsonObject {
        put("activeNodes",buildJsonArray {
            nodes.take(2).forEach { node -> add(buildJsonObject {
                put("countryCode",node.text("countryCode"))
                put("nodeName",node.text("name"))
                put("configProfileName","Demo profile")
                put("activeSquads",buildJsonArray { add(buildJsonObject {
                    put("squadName","Demo squad")
                    put("activeInbounds",JsonArray(listOf(JsonPrimitive("demo-inbound"))))
                }) })
            }) }
        })
    }
}

internal fun demoUserDevices(userId:String,users:List<JsonObject>):JsonObject {
    val id=demoUser(userId,users).number("id")
    val devices=List(2) { n -> buildJsonObject {
        put("hwid","demo-device-$id-$n")
        put("deviceModel",if(n==0)"Demo phone" else "Demo PC")
        put("platform",if(n==0)"Android" else "Windows")
        put("osVersion",if(n==0)"14" else "11")
        put("requestIp",if(n==0)"192.0.2.42" else "2001:db8::8")
        put("userAgent",if(n==0)"DemoApp/1.0" else "DemoClient/2.0")
        put("createdAt","2026-12-23T12:00:00Z")
    } }
    return buildJsonObject { put("total",devices.size); put("devices",JsonArray(devices)) }
}
