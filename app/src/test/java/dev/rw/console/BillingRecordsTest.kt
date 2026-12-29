package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class BillingRecordsTest {
    private val first="a0000000-0000-4000-8000-000000000001"
    private val second="a0000000-0000-4000-8000-000000000002"
    private val nodeList=listOf(first,second).mapIndexed {i,id->buildJsonObject {
        put("uuid",id);put("name","Fixture node ${i+1}");put("countryCode","DE")
    }}
    private fun demo()=object:Gateway {
        val store=DemoBillingStore(nodeList)
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?)=store.exchange(method,path,query,body)
    }
    @Test fun createLinkedAndStandaloneWithUtcDate()=runTest {
        val api=demo();val providers=api.billingProviders();val provider=providers.single().required("uuid")
        val form=createBillingNode(providers,api.billingNodes())
        val linked=form.prepare(form.initial+mapOf("providerUuid" to provider,"mode" to "node","nodeUuid" to second,"nextBillingAt" to "2027-01-03")).request
        assertEquals(buildJsonObject {put("providerUuid",provider);put("nodeUuid",second);put("name",JsonNull);put("nextBillingAt","2027-01-03T00:00:00Z")},linked.body)
        assertTrue(form.checkFresh!!.invoke(api));linked.send(api);assertFalse(form.checkFresh!!.invoke(api))
        assertTrue(api.billingNodes().available.isEmpty())
        val standalone=createBillingNode(providers,api.billingNodes())
        val request=standalone.prepare(standalone.initial+mapOf("providerUuid" to provider,"mode" to "name","name" to "Fixture VPS","nextBillingAt" to "2027-01-04")).request
        assertEquals(JsonNull,request.body!!["nodeUuid"]);assertEquals("Fixture VPS",request.body!!.text("name"))
        request.send(api);assertEquals(4,api.billingNodes().rows.size)
    }
    @Test fun dateUpdateFreshnessAndRemovalDoesNotDeleteActualNode()=runTest {
        val api=demo()
        val rows=api.billingNodes().rows
        val form=updateBillingDates(rows)
        val request=form.prepare(form.initial+("nextBillingAt" to "2027-04-04")).request
        assertEquals(2,form.count);assertEquals("PATCH",request.method)
        assertEquals(rows.map{it.required("uuid")},request.body!!.strings("uuids"))
        assertTrue(form.checkFresh!!.invoke(api));request.send(api);assertFalse(form.checkFresh!!.invoke(api))
        assertTrue(api.billingNodes().rows.all {it.text("nextBillingAt")=="2027-04-04T00:00:00Z"})
        val linked=api.billingNodes().rows.single {it.text("nodeUuid")==first}
        val remove=removeBillingNode(linked)
        assertTrue(remove.checkFresh!!.invoke(api));remove.prepare(emptyMap()).request.send(api)
        assertEquals(1,api.billingNodes().rows.size)
        assertEquals(setOf(first,second),api.billingNodes().available.map{it.text("uuid")}.toSet())
        assertEquals(31,api.billingHistory(0).total)
    }
    @Test fun historyAmountAndDeleteOnlyAccountingRecord()=runTest {
        val api=demo();val providers=api.billingProviders()
        val form=createBillingHistory(providers)
        val request=form.prepare(form.initial+mapOf("providerUuid" to providers.single().required("uuid"),"amount" to "12,34","billedAt" to "2027-01-01")).request
        assertEquals("POST",request.method);assertEquals("12.34",request.body!!.text("amount"));assertEquals("2027-01-01T00:00:00Z",request.body!!.text("billedAt"))
        request.send(api)
        val page=api.billingHistory(0);assertEquals(32,page.total)
        val row=page.records.first();assertEquals("12.34",row.text("amount"))
        val remove=removeBillingHistory(row,0)
        assertTrue(remove.checkFresh!!.invoke(api))
        remove.prepare(emptyMap()).request.send(api)
        assertFalse(remove.checkFresh!!.invoke(api));assertEquals(31,api.billingHistory(0).total)
        assertEquals(2,api.billingNodes().rows.size)
    }
    @Test fun billingDateNotLocalTimeAndRejectsBadDay() {
        val field=Field("date",Label("Date"),Input.DATE,required=true)
        assertEquals("2027-02-01T00:00:00Z",field.parse("2027-02-01",zone=ZoneId.of("Europe/Moscow")).jsonPrimitive.content)
        assertEquals("2027-02-01",field.format(JsonPrimitive(Instant.parse("2027-02-01T00:00:00Z").toString())))
        try {field.parse("2027-02-29");fail("invalid date")}catch(e:FieldError){assertEquals("date",e.field)}
    }
}
