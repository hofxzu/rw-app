package dev.rw.console

import kotlinx.serialization.json.*

/** An in-memory data source. No origin, token, HTTP client, storage or browser. */
class DemoGateway(source: String) : Gateway {
    private val data = parseBoundedJson(source).obj()
    private val users = data.items("users").toMutableList()
    private val recentlySeen=setOf(1001L,1002L,1004L,1006L,1008L,1009L,1010L,1012L,1014L,1016L,1017L,1020L,1024L,1032L)
    private fun demoConnections(method:String,path:String):JsonObject {
        val byUser=path.startsWith("connections/by-user/")
        val id=path.substringAfterLast('/')
        if(method=="POST")return buildJsonObject {put("jobId","demo-"+id)}
        if(method!="GET" || !id.startsWith("demo-"))throw Problem(Fault.MISSING)
        val key=id.removePrefix("demo-")
        val ips=buildJsonArray {
            listOf("192.0.2.68","2001:db8::8").forEachIndexed {index,ip ->
                add(buildJsonObject {
                    put("ip",ip)
                    put("lastSeen",java.time.Instant.now().minusSeconds(13L+index).toString())
                })
            }
        }
        return buildJsonObject {
            put("isCompleted",true)
            put("isFailed",false)
            put("result",buildJsonObject {
                put("success",true)
                if(byUser) {
                    put("userId",key.toLong())
                    put("nodes",buildJsonArray {
                        if(key.toLong() in recentlySeen)nodes.firstOrNull()?.let { node ->
                            add(buildJsonObject {
                                put("nodeUuid",node.required("uuid"))
                                put("nodeName",node.required("name"))
                                put("countryCode",node.required("countryCode"))
                                put("ips",ips)
                            })
                        }
                    })
                } else {
                    put("nodeUuid",key)
                    put("users",buildJsonArray {
                        if(nodes.firstOrNull()?.text("uuid")==key && users.any { it.number("id")==1001L })
                            add(buildJsonObject {put("userId",1001);put("ips",ips)})
                    })
                }
            })
        }
    }
    private fun sample(user:JsonObject):JsonObject {
        val id=user.number("id")
        if(id !in 1001L..1032L)return user
        val seen=when {
            id==1031L -> JsonNull
            id in recentlySeen -> JsonPrimitive(java.time.Instant.now().minusSeconds(8).toString())
            else -> JsonPrimitive(java.time.Instant.now().minusSeconds(3600+id).toString())
        }
        return user.withFields("userTraffic" to user.child("userTraffic").withFields("onlineAt" to seen))
    }
    private val nodes = data.items("nodes").toMutableList()
    private val demoAreas=mapOf(
        Area.INTERNAL to data.items("internalSquads").toMutableList(),
        Area.EXTERNAL to data.items("externalSquads").toMutableList(),
        Area.PROFILE to data.items("profiles").toMutableList(),
        Area.SNIPPET to data.items("snippets").toMutableList(),
        Area.HOST to data.items("hosts").toMutableList(),
        Area.TEMPLATE to data.items("templates").toMutableList(),
        Area.PAGE to data.items("configs").toMutableList()
    )
    private var globalSubscription=demoGlobalSubscription()
    private val billingDemo=DemoBillingStore(nodes)
    override suspend fun exchange(method: String, path: String, query: Map<String,String>, body: JsonElement?): JsonElement {
        if(path=="subscription-settings") {
            if(method=="GET")return globalSubscription
            if(method!="PATCH")throw Problem(Fault.UNSUPPORTED)
            val patch=body?.obj() ?: throw Problem(Fault.FORMAT)
            if(patch.text("uuid")!=globalSubscription.text("uuid") ||
                patch.keys.any { it !in setOf("uuid","serveJsonAtBaseSubscription","randomizeHosts","isShowCustomRemarks","customRemarks","customResponseHeaders","hwidSettings","responseRules") })throw Problem(Fault.VALIDATION)
            patch["responseRules"]?.obj()?.let {validateRuleConfig(it,dev=true)}
            globalSubscription=JsonObject(globalSubscription+patch).withFields("updatedAt" to JsonPrimitive(java.time.Instant.now().toString())).checkedGlobalSettings()
            return globalSubscription
        }
        if(method=="GET" && path.startsWith("internal-squads/") && path.endsWith("/accessible-nodes"))
            return demoSquadNodes(path,demoAreas.getValue(Area.INTERNAL),nodes,demoAreas.getValue(Area.PROFILE))
        if(method=="GET" && path==systemConfigPath)return demoSystemConfiguration()
        if(method=="GET" && path in KeyTool.entries.map{it.path})return demoGeneratedKeys(KeyTool.entries.single{it.path==path})
        if(method=="GET" && path.startsWith("config-profiles/") && path.endsWith("/computed-config")) {
            val id=path.substringAfter('/').substringBefore('/')
            if(path!=computedProfilePath(id))throw Problem(Fault.FORMAT)
            return demoAreas.getValue(Area.PROFILE).singleOrNull{it.text("uuid")==id} ?: throw Problem(Fault.MISSING)
        }
        if(method=="GET" && path.startsWith("metadata/"))
            return demoMetadata(path,nodes,users)
        if(isGroupUsageRead(method,path))return demoGroupUsage(path,query,body,nodes,users)
        if(method=="GET" && path.startsWith("bandwidth-stats/internal-squads/"))return demoSquadUsage(path,query,demoAreas.getValue(Area.INTERNAL),nodes,users)
        if(method=="GET" && path in setOf(torrentPath,"$torrentPath/stats"))return demoTorrent(path,query)
        if(method=="GET" && path.startsWith("bandwidth-stats/"))return demoUsage(path,query,nodes,users)
        if(path.startsWith("infra-billing/"))return billingDemo.exchange(method,path,query,body)
        if(method=="POST" && path==srrTestPath) {
            val config=body?.obj()?.getValueOrFault("responseRules")?.obj() ?: throw Problem(Fault.FORMAT)
            validateRuleConfig(config,dev=true)
            return buildJsonObject {put("matched",false);put("inputHeaders",buildJsonObject{put("authorization","fixture-never-display")});put("outputHeaders",JsonArray(emptyList()))}
        }
        if(geoScope(method,path)!=null)return demoGeocheck(method,path,body,nodes)
        if(path=="connections/drop")throw Problem(Fault.UNSUPPORTED)
        if(path.startsWith("connections/"))return demoConnections(method,path)
        if(method=="GET" && path.startsWith("hwid/devices/") && path.substringAfterLast('/').toLongOrNull()!=null)
            return demoUserDevices(path.substringAfterLast('/'),users)
        if(method=="GET" && path.startsWith("subscriptions/by-id/"))return demoSubscription(path.substringAfterLast('/'),users)
        if(method=="GET" && path.startsWith("subscriptions/connection-keys/"))
            return demoConnectionKeys(path.substringAfterLast('/'),users)
        if(method=="GET" && path.startsWith("users/")) {
            val parts=path.split('/')
            if(parts.size==3 && parts[2]=="accessible-nodes")return demoUserNodes(parts[1],users,nodes)
            if(parts.size==3 && parts[2]=="subscription-request-history")return demoUserHistory(parts[1],users)
        }
        if(method=="GET" && (path.startsWith("hwid/devices") || path.startsWith("subscription-request-history")))
            return demoInspector(path,query,users)
        if(method=="POST" && path=="users/resolve") {
            val id=body?.obj()?.number("id") ?: throw Problem(Fault.FORMAT)
            return users.singleOrNull {it.number("id")==id}?.keep("id","username","shortUuid") ?: throw Problem(Fault.MISSING)
        }
        val section=path.substringBefore('/')
        demoAreas.keys.firstOrNull { it.path==section }?.let { area ->
            return demoRecord(area,method,path.substringAfter('/',""),body as? JsonObject ?: JsonObject(emptyMap()))
        }
        if (method!="GET") {
            val input=body as? JsonObject ?: JsonObject(emptyMap())
            return if(path=="nodes") editNode(method,input) else editUser(method,path,input)
        }
        return when {
            path=="system/stats" -> data.child("stats").withFields("users" to buildJsonObject {
                put("totalUsers",users.size)
                put("statusCounts",buildJsonObject { statuses.forEach { status -> put(status,users.count { it.text("status")==status }) } })
            })
            path=="system/stats/recap" || path=="system/stats/digest" -> demoRecap(path,query)
            path in statisticPaths -> demoStatistics(path,nodes)
            path=="system/stats/bandwidth" -> data.getValue("bandwidth")
            path=="system/health" -> data.getValue("health")
            path=="users" -> listUsers(query)
            path=="nodes" -> JsonArray(nodes)
            path=="node-plugins" -> buildJsonObject { put("nodePlugins",JsonArray(emptyList())) }
            path=="node-integrations" -> buildJsonObject { put("nodeIntegrations",JsonArray(emptyList())) }
            path.startsWith("users/") -> users.firstOrNull { it.text("id")==path.substringAfter('/') }?.let(::sample) ?: throw Problem(Fault.MISSING)
            path.startsWith("nodes/") -> nodes.firstOrNull { it.text("uuid")==path.substringAfter('/') } ?: throw Problem(Fault.MISSING)
            else -> throw Problem(Fault.UNSUPPORTED)
        }
    }

    private fun demoRecord(area:Area,method:String,part:String,body:JsonObject):JsonElement {
        val items=demoAreas.getValue(area)
        fun all():JsonElement=if(area.listKey==null)JsonArray(items) else buildJsonObject {
            put("total",items.size)
            put(area.listKey,JsonArray(items))
        }
        if(method=="GET")return if(part.isEmpty())all() else items.singleOrNull { area.key(it)==part } ?: throw Problem(Fault.MISSING)
        if(method=="POST" && part=="actions/reorder") {
            val order=body.items(if(area==Area.HOST)"hosts" else "items").associate {it.required("uuid") to it.number("viewPosition")}
            items.replaceAll { row->order[row.required("uuid")]?.let { row.withFields("viewPosition" to JsonPrimitive(it)) } ?: row }
            return all()
        }
        val create=method=="POST" && part.isEmpty()
        val old=if(create)buildJsonObject {
            put("uuid",java.util.UUID.randomUUID().toString())
            put("viewPosition",items.size)
            put("tags",JsonArray(emptyList()))
            put("info",buildJsonObject {put("membersCount",0)})
        } else items.singleOrNull { area.key(it)==area.key(body) } ?: throw Problem(Fault.MISSING)
        if(method=="DELETE" && area==Area.SNIPPET){items.remove(old);return all()}
        var result=JsonObject(old+body)
        if(area!=Area.HOST && items.any {it!=old && it["name"]==result["name"] &&
                (area!=Area.TEMPLATE || it["templateType"]==result["templateType"])})throw Problem(Fault.VALIDATION)
        if(create && area==Area.TEMPLATE) {
            val base=items.first { it["templateType"]==body["templateType"] }
            result=JsonObject(result+base.keep("templateJson","encodedTemplateYaml"))
        }
        if(create && area==Area.PAGE)result=result.withFields("config" to items.first().getValue("config"))
        if(area==Area.PAGE && "config" in body)result=result.withFields("config" to pageNormalization(result.child("config")).result)
        if(area==Area.INTERNAL && "inbounds" in body) {
            val selected=body.getValue("inbounds").arr()
            val linked=demoAreas.getValue(Area.PROFILE).flatMap {it.items("inbounds")}.filter {it["uuid"] in selected}
            result=result.withFields("inbounds" to JsonArray(linked),
                "info" to old.child("info").withFields("inboundsCount" to JsonPrimitive(linked.size)))
        }
        if(area==Area.PROFILE && "config" in body) {
            val linked=body.child("config").items("inbounds").map { inbound ->
                val previous=old.items("inbounds").firstOrNull {it["tag"]==inbound["tag"]}
                inbound.keep("tag","port").withFields("type" to JsonPrimitive(inbound.text("protocol")),
                    "uuid" to (previous?.get("uuid") ?: JsonPrimitive(java.util.UUID.randomUUID().toString())))
            }
            result=result.withFields("inbounds" to JsonArray(linked))
        }
        if(create)items.add(result) else items[items.indexOf(old)]=result
        return if(area==Area.SNIPPET)all()else result
    }

    private fun editNode(method:String,body:JsonObject):JsonObject {
        val creating=method=="POST"
        val old=if(creating)buildJsonObject {
            put("id",(nodes.maxOfOrNull { it.number("id") } ?: 0)+1)
            put("uuid",java.util.UUID.randomUUID().toString())
            put("isConnected",false)
            put("isConnecting",false)
            put("isDisabled",false)
            put("isTrafficTrackingActive",false)
            put("createdAt",java.time.Instant.now().toString())
        } else nodes.singleOrNull { it.text("uuid")==body.text("uuid") } ?: throw Problem(Fault.MISSING)
        var updated=JsonObject(old+body)
        if(nodes.any { it.text("name")==updated.text("name") && it["uuid"]!=old["uuid"] })
            throw Problem(Fault.VALIDATION)
        if("configProfile" in body) {
            val config=body.child("configProfile")
            val profile=demoAreas.getValue(Area.PROFILE).single { it["uuid"]==config["activeConfigProfileUuid"] }
            val selected=config.getValue("activeInbounds").arr()
            val inbounds=profile.items("inbounds").filter { it["uuid"] in selected }
            updated=updated.withFields("configProfile" to config.withFields("activeInbounds" to JsonArray(inbounds)))
        }
        if(creating) nodes.add(updated) else nodes[nodes.indexOf(old)]=updated
        return updated
    }

    private fun editUser(method:String,path:String,body:JsonObject):JsonElement {
        if(path.substringBefore('/')!="users")throw Problem(Fault.UNSUPPORTED)
        val now=java.time.Instant.now()
        val creating=path=="users" && method=="POST"
        val id=when {
            creating -> (users.maxOfOrNull { it.number("id") } ?: 1000L)+1
            path=="users" -> body.number("id")
            else -> path.split('/')[1].toLongOrNull() ?: throw Problem(Fault.UNSUPPORTED)
        }
        val index=users.indexOfFirst { it.number("id")==id }
        if(creating && users.any { it.text("username")==body.text("username") })throw Problem(Fault.VALIDATION)
        if(!creating && index<0)throw Problem(Fault.MISSING)
        if(method=="DELETE")return users.removeAt(index)
        val user=if(creating)buildJsonObject {
            put("id",id)
            put("createdAt",now.toString())
            put("userTraffic",buildJsonObject { put("usedTrafficBytes",0);put("lifetimeUsedTrafficBytes",0) })
            put("activeInternalSquads",JsonArray(emptyList()))
        } else users[index]
        val updated=when(path.substringAfterLast('/')) {
            "users" -> {
                val patch=JsonObject(user+body)
                if("activeInternalSquads" in body) {
                    val ids=body.getValue("activeInternalSquads").arr()
                    patch.withFields("activeInternalSquads" to JsonArray(demoAreas.getValue(Area.INTERNAL).filter { it["uuid"] in ids }.map {it.keep("uuid","name")}))
                } else patch
            }
            "disable" -> user.withFields("status" to JsonPrimitive("DISABLED"))
            "enable" -> user.withFields("status" to JsonPrimitive("ACTIVE"))
            "reset-traffic" -> user.withFields(
                "userTraffic" to user.child("userTraffic").withFields("usedTrafficBytes" to JsonPrimitive(0)),
                "lastTrafficResetAt" to JsonPrimitive(now.toString()))
            "extend" -> {
                val expired=user.text("status")=="EXPIRED"
                val time=if(expired)now else java.time.Instant.parse(user.required("expireAt"))
                user.withFields("status" to JsonPrimitive(if(expired)"ACTIVE" else user.text("status")),
                    "expireAt" to JsonPrimitive(time.plus(body.number("days"),java.time.temporal.ChronoUnit.DAYS).toString()))
            }
            else -> throw Problem(Fault.UNSUPPORTED)
        }
        if(creating)users.add(updated) else users[index]=updated
        return updated
    }

    private fun listUsers(q: Map<String,String>): JsonObject {
        val filters = parseBoundedJson(q["filters"] ?: "[]").arr().map { it.obj() }
        val visible = users.filter { u -> filters.all { f ->
            val id=f.text("id")
            val v=f.text("value")
            if(id=="status" || id=="id") u.text(id)==v else u.text(id).contains(v,true)
        }}
        val sort = parseBoundedJson(q.getValue("sorting")).arr().first().obj()
        val key = sort.text("id")
        val ordered = when(key) {
            "id" -> visible.sortedBy { it.number("id") }
            "userTraffic.usedTrafficBytes" -> visible.sortedBy { it.child("userTraffic").number("usedTrafficBytes") }
            else -> visible.sortedBy { it.text(key) }
        }.let { if(sort.flag("desc")) it.reversed() else it }
        return buildJsonObject {
            put("total",ordered.size)
            put("users",JsonArray(ordered.drop(q.getValue("start").toInt()).take(q.getValue("size").toInt()).map(::sample)))
        }
    }
}
