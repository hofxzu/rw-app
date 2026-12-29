package dev.rw.console

import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Offline-only synthetic infrastructure billing fixtures. No payment or provider access. */
internal fun demoBilling(path:String,q:Map<String,String>,nodes:List<JsonObject>):JsonObject =
    DemoBillingStore(nodes).exchange("GET",path,q,null).obj()

internal class DemoBillingStore(private val nodes:List<JsonObject>) {
    private val providerId="c0000000-0000-4000-8000-000000000001"
    private val stamp="2026-12-01T12:00:00Z"
    private val providers=mutableListOf(buildJsonObject {
        put("uuid",providerId);put("name","Demo Cloud");put("faviconLink",JsonNull);put("loginUrl",JsonNull)
        put("createdAt",stamp);put("updatedAt",stamp)
    })
    private val tracked=buildList {
        nodes.firstOrNull()?.let {node->add(buildJsonObject {
            put("uuid","c0000000-0000-4000-8000-000000000003")
            put("providerUuid",providerId);put("nodeUuid",node.required("uuid"));put("name",JsonNull)
            put("nextBillingAt","2026-12-28T00:00:00Z");put("createdAt",stamp);put("updatedAt",stamp)
        })}
        add(buildJsonObject {
            put("uuid","c0000000-0000-4000-8000-000000000002")
            put("providerUuid",providerId);put("nodeUuid",JsonNull);put("name","Demo backup server")
            put("nextBillingAt","2027-01-05T00:00:00Z");put("createdAt",stamp);put("updatedAt",stamp)
        })
    }.toMutableList()
    private val paid=List(31){i -> buildJsonObject {
        put("uuid","d0000000-0000-4000-8000-"+(i+1).toString().padStart(12,'0'))
        put("providerUuid",providerId);put("amount",12.5)
        put("billedAt",Instant.parse("2026-12-22T12:00:00Z").minusSeconds(86400L*i).toString())
    }}.toMutableList()
    private fun find(id:String)=providers.singleOrNull {it.text("uuid")==id} ?: throw Problem(Fault.MISSING)
    private fun nodeRef(id:String)=nodes.singleOrNull {it.text("uuid")==id}?.keep("uuid","name","countryCode")
    private fun trackedRows()=tracked.mapNotNull {row->
        val node=nodeRef(row.text("nodeUuid"))
        if(row.text("nodeUuid").isNotBlank() && node==null)null
        else row.withFields("provider" to find(row.required("providerUuid")).keep("uuid","name","faviconLink","loginUrl"),
            "node" to (node ?: JsonNull))
    }.sortedBy {Instant.parse(it.required("nextBillingAt"))}
    private fun fullProvider(row:JsonObject):JsonObject {
        val key=row.required("uuid")
        val history=paid.filter {it.text("providerUuid")==key}
        val attached=trackedRows().filter {it.text("providerUuid")==key}
        return row.withFields(
            "billingHistory" to buildJsonObject {put("totalAmount",total(history));put("totalBills",history.size)},
            "billingNodes" to buildJsonArray {
                for(item in attached)add(buildJsonObject {
                    val node=item.child("node")
                    put("name",billingNodeName(item))
                    put("details",if(node.isEmpty())JsonNull else buildJsonObject {
                        put("nodeUuid",node.required("uuid"));put("countryCode",node.required("countryCode"))
                    })
                })
            })
    }
    private fun total(rows:List<JsonObject>)=rows.fold(BigDecimal.ZERO){sum,row->sum+row.required("amount").toBigDecimal()}
    private fun nodesResponse():JsonObject {
        val rows=trackedRows()
        val known=rows.map{it.text("nodeUuid")}.toSet()
        val available=nodes.filterNot {it.text("uuid") in known}.map {it.keep("uuid","name","countryCode")}
        val today=LocalDate.now(ZoneOffset.UTC)
        val month=today.withDayOfMonth(1)
        val nextMonth=month.plusMonths(1)
        return buildJsonObject {
            put("totalBillingNodes",rows.size);put("billingNodes",JsonArray(rows))
            put("totalAvailableBillingNodes",available.size);put("availableBillingNodes",JsonArray(available))
            put("stats",buildJsonObject {
                put("upcomingNodesCount",rows.count {val day=Instant.parse(it.required("nextBillingAt")).atOffset(ZoneOffset.UTC).toLocalDate();day>=today && day<nextMonth})
                put("currentMonthPayments",total(paid.filter {val day=Instant.parse(it.required("billedAt")).atOffset(ZoneOffset.UTC).toLocalDate();day>=month && day<nextMonth}))
                put("totalSpent",total(paid))
            })
        }
    }
    private fun historyResponse(q:Map<String,String>):JsonObject {
        val start=q["start"]?.toIntOrNull() ?: 0
        val size=q["size"]?.toIntOrNull() ?: 50
        if(start<0 || size !in 1..500)throw Problem(Fault.VALIDATION)
        val rows=paid.sortedByDescending {Instant.parse(it.required("billedAt"))}.drop(start).take(size).map {row->
            row.withFields("provider" to find(row.required("providerUuid")).keep("uuid","name","faviconLink"))
        }
        return buildJsonObject {put("total",paid.size);put("records",JsonArray(rows))}
    }
    fun exchange(method:String,path:String,q:Map<String,String>,body:JsonElement?):JsonElement {
        if(method=="GET")return when {
            path==BILLING_PROVIDERS->buildJsonObject {put("total",providers.size);put("providers",JsonArray(providers.map(::fullProvider)))}
            path.startsWith("$BILLING_PROVIDERS/")->fullProvider(find(path.removePrefix("$BILLING_PROVIDERS/")))
            path==BILLING_NODES->nodesResponse()
            path==BILLING_HISTORY->historyResponse(q)
            else->throw Problem(Fault.UNSUPPORTED)
        }
        val input=body?.obj() ?: JsonObject(emptyMap())
        val now=Instant.now().toString()
        return when {
            method=="POST" && path==BILLING_PROVIDERS -> {
                val values=validatedProviderBody(input,true)
                if(providers.any {it.text("name")==values.text("name")})throw Problem(Fault.VALIDATION)
                val row=buildJsonObject {
                    put("uuid",UUID.randomUUID().toString());put("name",values.getValueOrFault("name"))
                    put("faviconLink",values["faviconLink"] ?: JsonNull);put("loginUrl",values["loginUrl"] ?: JsonNull)
                    put("createdAt",now);put("updatedAt",now)
                }
                providers.add(row);fullProvider(row)
            }
            method=="PATCH" && path==BILLING_PROVIDERS -> {
                val row=find(input.required("uuid"))
                val values=validatedProviderBody(input.exclude("uuid"),false)
                if(values.isEmpty() || "name" in values && providers.any {it!=row && it.text("name")==values.text("name")})throw Problem(Fault.VALIDATION)
                val updated=JsonObject(row+values).withFields("updatedAt" to JsonPrimitive(now))
                providers[providers.indexOf(row)]=updated;fullProvider(updated)
            }
            method=="DELETE" && path.startsWith("$BILLING_PROVIDERS/")->{
                val row=find(path.removePrefix("$BILLING_PROVIDERS/"))
                providers.remove(row)
                tracked.removeAll {it.text("providerUuid")==row.text("uuid")}
                paid.removeAll {it.text("providerUuid")==row.text("uuid")}
                JsonPrimitive(true)
            }
            method=="POST" && path==BILLING_NODES -> {
                find(input.required("providerUuid"))
                if(input.keys!=setOf("providerUuid","nodeUuid","name","nextBillingAt"))throw Problem(Fault.VALIDATION)
                val node=input.text("nodeUuid")
                val name=input.text("name")
                if(node.isBlank()==name.isBlank() || name.length>255 ||
                    node.isNotBlank() && nodesResponse().items("availableBillingNodes").none {it.text("uuid")==node})throw Problem(Fault.VALIDATION)
                Instant.parse(input.required("nextBillingAt"))
                tracked.add(input.withFields("uuid" to JsonPrimitive(UUID.randomUUID().toString()),
                    "createdAt" to JsonPrimitive(now),"updatedAt" to JsonPrimitive(now)))
                nodesResponse()
            }
            method=="PATCH" && path==BILLING_NODES -> {
                val ids=input.strings("uuids")
                if(input.keys!=setOf("uuids","nextBillingAt") || ids.isEmpty() || ids.distinct().size!=ids.size ||
                    ids.any {id->tracked.none {it.text("uuid")==id}})throw Problem(Fault.VALIDATION)
                Instant.parse(input.required("nextBillingAt"))
                for(i in tracked.indices)if(tracked[i].text("uuid") in ids)tracked[i]=tracked[i].withFields(
                    "nextBillingAt" to input.getValueOrFault("nextBillingAt"),"updatedAt" to JsonPrimitive(now))
                nodesResponse()
            }
            method=="DELETE" && path.startsWith("$BILLING_NODES/")->{
                if(!tracked.removeAll{it.text("uuid")==path.removePrefix("$BILLING_NODES/")})throw Problem(Fault.MISSING)
                nodesResponse()
            }
            method=="POST" && path==BILLING_HISTORY -> {
                find(input.required("providerUuid"))
                if(input.keys!=setOf("providerUuid","amount","billedAt") || input.required("amount").toBigDecimal().signum()<0)
                    throw Problem(Fault.VALIDATION)
                Instant.parse(input.required("billedAt"))
                paid.add(input.withFields("uuid" to JsonPrimitive(UUID.randomUUID().toString())))
                historyResponse(emptyMap())
            }
            method=="DELETE" && path.startsWith("$BILLING_HISTORY/")->{
                if(!paid.removeAll{it.text("uuid")==path.removePrefix("$BILLING_HISTORY/")})throw Problem(Fault.MISSING)
                JsonPrimitive(true)
            }
            else->throw Problem(Fault.UNSUPPORTED)
        }
    }
}
