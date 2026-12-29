package dev.rw.console

import kotlinx.serialization.json.*

/** Fictional singleton used only by the offline gateway. */
internal fun demoGlobalSubscription():JsonObject=buildJsonObject {
    put("uuid","00000000-0000-4000-8000-000000000099")
    put("serveJsonAtBaseSubscription",false);put("isShowCustomRemarks",true);put("randomizeHosts",false)
    put("customRemarks",buildJsonObject {
        put("expiredUsers",jsonIds(listOf("Demo: expired")));put("limitedUsers",jsonIds(listOf("Demo: traffic limit")))
        put("disabledUsers",jsonIds(listOf("Demo: disabled")));put("emptyHosts",jsonIds(listOf("Demo: no hosts")))
        put("HWIDMaxDevicesExceeded",jsonIds(listOf("Demo: device limit")));put("HWIDNotSupported",jsonIds(listOf("Demo: HWID unavailable")))
    })
    put("customResponseHeaders",buildJsonObject {put("X-Demo","1")})
    put("hwidSettings",buildJsonObject {put("enabled",false);put("fallbackDeviceLimit",999);put("maxDevicesAnnounce",JsonNull)})
    put("responseRules",buildJsonObject {
        put("version","1")
        put("settings",buildJsonObject {put("disableSubscriptionAccessByPath",false)})
        put("rules",buildJsonArray {
            add(buildJsonObject {
                put("name","Demo client");put("enabled",true);put("operator","AND");put("responseType","XRAY_JSON")
                put("conditions",buildJsonArray {add(buildJsonObject {put("headerName","user-agent");put("operator","CONTAINS");put("value","DemoClient")})})
            })
            add(buildJsonObject {put("name","Demo fallback");put("enabled",true);put("operator","AND");put("conditions",JsonArray(emptyList()));put("responseType","XRAY_BASE64")})
        })
    })
    put("createdAt","2026-12-23T12:00:00Z");put("updatedAt","2026-12-23T12:00:00Z")
}
