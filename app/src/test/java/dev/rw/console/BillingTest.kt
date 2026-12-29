package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class BillingTest {
    private val node=buildJsonObject {
        put("uuid","a0000000-0000-4000-8000-000000000001");put("name","Fixture node");put("countryCode","DE")
    }
    private fun gateway(block:(String,Map<String,String>)->JsonElement)=object:Gateway {
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            assertEquals("GET",method);assertNull(body)
            return block(path,query)
        }
    }
    @Test fun documentedEndpointsAndPagination()=runTest {
        val calls=mutableSetOf<String>()
        val api=gateway {path,q ->
            calls+=path
            if(path=="infra-billing/history")assertEquals(mapOf("start" to "25","size" to "25"),q)
            else assertTrue(q.isEmpty())
            demoBilling(path,q,listOf(node))
        }
        val data=api.billingOverview(25)
        assertEquals(setOf("infra-billing/providers","infra-billing/nodes","infra-billing/history"),calls)
        val providers=data.providers.data!!
        assertEquals("Demo Cloud",providers.single().text("name"))
        assertEquals("$387.50",billingMoney(providers.single().child("billingHistory"),"totalAmount"))
        assertEquals(2,data.nodes.data!!.rows.size)
        assertEquals("Fixture node",data.nodes.data!!.rows.first().child("node").text("name"))
        val page=data.history.data!!
        assertEquals(6,page.records.size);assertEquals(31,page.total)
        assertEquals("26–31 / 31",page.range());assertFalse(page.hasNext);assertEquals(0,page.previous())
    }
    @Test fun limitedTokenCanReadOtherSections()=runTest {
        val api=gateway {path,q ->
            if(path=="infra-billing/providers")throw Problem(Fault.FORBIDDEN)
            demoBilling(path,q,listOf(node))
        }
        val result=api.billingOverview()
        assertEquals(Fault.FORBIDDEN,result.providers.fault)
        assertNotNull(result.nodes.data);assertTrue(result.history.data!!.hasNext)
        assertEquals(25,result.history.data!!.next())
    }
    @Test fun malformedCountsAndMoneyDoNotLookLikeZero()=runTest {
        val api=gateway {path,q ->
            val fixture=demoBilling(path,q,listOf(node))
            when(path) {
                "infra-billing/providers"->fixture.withFields("total" to JsonPrimitive(2))
                "infra-billing/nodes"->fixture.withFields("stats" to fixture.child("stats").withFields("totalSpent" to JsonPrimitive("bad")))
                else->fixture
            }
        }
        val result=api.billingOverview()
        assertEquals(Fault.FORMAT,result.providers.fault)
        assertEquals(Fault.FORMAT,result.nodes.fault)
        assertNotNull(result.history.data)
    }
    @Test fun dateUsesUtcDayAndMoneyKeepsDecimal() {
        assertTrue(billingOverdue("2026-12-22T23:59:59Z",LocalDate.of(2026,12,23)))
        assertFalse(billingOverdue("2026-12-23T00:00:00Z",LocalDate.of(2026,12,23)))
        assertEquals("$0.10",billingMoney(buildJsonObject {put("amount",0.1)},"amount"))
        assertEquals("$1.01",billingMoney(buildJsonObject {put("amount",1.005)},"amount"))
    }
}
