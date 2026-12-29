package dev.rw.console

import kotlinx.serialization.json.*

/** Synthetic examples confined to the offline gateway. */
internal fun demoInspector(path:String,q:Map<String,String>,users:List<JsonObject>):JsonObject {
    val now="2026-12-23T12:00:00Z"
    val names=users.take(4).map {it.number("id") to it.text("username")}
    val devices=names.flatMapIndexed { index,(id,_) ->
        List(if(index==0)3 else 1) { n -> buildJsonObject {
            put("hwid","demo-device-$index-$n")
            put("userId",id)
            put("platform",if(index%2==0)"Android" else "Windows")
            put("osVersion",if(index%2==0)"14" else "11")
            put("deviceModel",if(index%2==0)"Demo phone" else "Demo PC")
            put("userAgent",if(index%2==0)"DemoApp/1.0" else "DemoClient/2.0")
            put("requestIp",if(n==0)"192.0.2.42" else "2001:db8::8")
            put("createdAt",now)
            put("updatedAt",now)
        } }
    }
    val records=names.flatMapIndexed { index,(id,_) ->
        List(3) { n -> buildJsonObject {
            put("id",index*3+n+1)
            put("userId",id)
            put("srrResponseType",if(n==0)"XRAY_JSON" else "MIHOMO")
            put("srrRuleName",if(n==0)JsonNull else JsonPrimitive("Demo rule"))
            put("requestIp",if(n==0)"192.0.2.42" else "2001:db8::8")
            put("userAgent",if(n==0)"DemoApp/1.0" else "DemoClient/2.0")
            put("requestAt",now)
        } }
    }
    fun page(rows:List<JsonObject>,key:String):JsonObject {
        val filters=parseBoundedJson(q["filters"] ?: "[]").arr().map {it.obj()}
        val modes=parseBoundedJson(q["filterModes"] ?: "{}").obj()
        val sorting=parseBoundedJson(q["sorting"] ?: "[]").arr().map {it.obj()}
        val filtered=rows.filter {row -> filters.all {f ->
            val field=f.text("id")
            val term=f.text("value")
            val value=row.text(field)
            when(modes.text(field)) {
                "equals"->value.equals(term,true)
                "startsWith"->value.startsWith(term,true)
                "endsWith"->value.endsWith(term,true)
                "notEquals"->!value.equals(term,true)
                else->value.contains(term,true)
            }
        }}
        val ordered=sorting.asReversed().fold(filtered) {items,s ->
            val field=s.text("id")
            val sorted=if(field in setOf("id","userId","devicesCount"))items.sortedBy {it.number(field)} else items.sortedBy {it.text(field)}
            if(s.flag("desc"))sorted.reversed() else sorted
        }
        val start=q["start"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val size=q["size"]?.toIntOrNull()?.coerceIn(1,1000) ?: 25
        return buildJsonObject {put("total",ordered.size);put(key,JsonArray(ordered.drop(start).take(size)))}
    }
    return when(path) {
        "hwid/devices" -> page(devices,"devices")
        "hwid/devices/stats" -> buildJsonObject {
            put("stats",buildJsonObject {
                put("totalUniqueDevices",devices.size);put("totalHwidDevices",devices.size)
                put("averageHwidDevicesPerUser",if(names.isEmpty())0.0 else devices.size.toDouble()/names.size)
            })
            put("byPlatform",buildJsonArray {
                devices.groupBy {it.text("platform")}.forEach { (platform,rows) ->
                    add(buildJsonObject {
                        put("platform",platform);put("count",rows.size)
                        put("byApp",buildJsonArray {add(buildJsonObject {
                            put("app",if(platform=="Android")"DemoApp" else "DemoClient");put("count",rows.size)
                        })})
                    })
                }
            })
        }
        "hwid/devices/top-users" -> page(names.map { (id,name) -> buildJsonObject {
            put("id",id);put("username",name);put("devicesCount",devices.count {it.number("userId")==id})
        } }.sortedByDescending {it.number("devicesCount")},"users")
        "subscription-request-history" -> page(records,"records")
        "subscription-request-history/stats" -> buildJsonObject {
            put("byParsedApp",buildJsonArray {
                records.groupBy {it.text("userAgent").substringBefore('/')}.forEach { (app,rows) ->
                    add(buildJsonObject {put("app",app);put("count",rows.size)})
                }
            })
            put("hourlyRequestStats",buildJsonArray {add(buildJsonObject {
                put("dateTime",now);put("requestCount",records.size)
            })})
        }
        else -> throw Problem(Fault.UNSUPPORTED)
    }
}
