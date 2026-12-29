package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BillingProviderTest {
    private val node=buildJsonObject {
        put("uuid","a0000000-0000-4000-8000-000000000001");put("name","Fixture node");put("countryCode","DE")
    }
    private fun demo()=object:Gateway {
        val store=DemoBillingStore(listOf(node))
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?)=store.exchange(method,path,query,body)
    }
    @Test fun createPatchDeleteAndFreshness()=runTest {
        val api=demo()
        val create=createBillingProvider()
        val request=create.prepare(create.initial+mapOf("name" to "New demo","loginUrl" to "https://example.invalid/account")).request
        assertEquals("POST",request.method);assertEquals(BILLING_PROVIDERS,request.path)
        assertFalse("faviconLink" in request.body!!)
        val row=request.send(api).obj()
        assertTrue(row.text("uuid").isNotEmpty())
        assertEquals(row,api.billingProvider(row.text("uuid")))
        val edit=editBillingProvider(row)
        assertTrue(edit.checkFresh!!.invoke(api))
        val patch=edit.prepare(edit.initial+mapOf("name" to "Renamed demo","loginUrl" to "")).request
        assertEquals(buildJsonObject {put("uuid",row.text("uuid"));put("name","Renamed demo");put("loginUrl",JsonNull)},patch.body)
        val renamed=patch.send(api).obj()
        assertFalse(edit.checkFresh!!.invoke(api))
        assertEquals(renamed,api.billingProvider(row.text("uuid")))
        val remove=removeBillingProvider(renamed)
        assertTrue(remove.checkFresh!!.invoke(api))
        assertTrue(remove.prepare(remove.initial).request.send(api).jsonPrimitive.boolean)
        assertEquals(1,api.billingOverview().providers.data!!.size)
    }
    @Test fun deleteProviderWarnsAboutHistoryAndCascade()=runTest {
        val api=demo()
        val row=api.billingOverview().providers.data!!.single()
        val remove=removeBillingProvider(row)
        assertTrue(remove.warning!!.en.contains("31 records"))
        assertTrue(remove.warning!!.en.contains("billing node records (2)"))
        val request=remove.prepare(emptyMap()).request
        assertEquals("DELETE",request.method);assertTrue(remove.checkFresh!!.invoke(api))
        request.send(api)
        val after=api.billingOverview()
        assertTrue(after.providers.data!!.isEmpty());assertTrue(after.nodes.data!!.rows.isEmpty())
        assertEquals(1,after.nodes.data!!.available.size);assertEquals(0,after.history.data!!.total)
    }
    @Test fun invalidNameAndUnsafeUrlsNeverPrepareARequest() {
        val form=createBillingProvider()
        for((field,value) in listOf("name" to "x","name" to "A".repeat(31),
            "loginUrl" to "javascript:alert(1)","faviconLink" to "https://user:pass@example.invalid/")) {
            try {
                form.prepare(form.initial+mapOf("name" to "Valid demo",field to value))
                fail(field)
            } catch(e:FieldError){assertEquals(field,e.field)}
        }
    }
    @Test fun rejectsMismatchedProviderIdentity()=runTest {
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method)
                return demoBilling("infra-billing/providers",emptyMap(),listOf(node)).items("providers").single()
            }
        }
        try {api.billingProvider("a0000000-0000-4000-8000-000000000001");fail("identity")}
        catch(e:Problem){assertEquals(Fault.FORMAT,e.fault)}
    }
}
