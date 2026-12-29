package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SrhInspectorTest {
    private val page=Json.parseToJsonElement("""{"total":52,"records":[{"id":26,"userId":1001,"requestAt":"2026-12-23T12:00:00Z","requestIp":"192.0.2.42","userAgent":null,"srrResponseType":"XRAY_JSON","srrRuleName":null}]}""")
    private val stats=Json.parseToJsonElement("""{"byParsedApp":[{"app":"Demo","count":1}],"hourlyRequestStats":[{"dateTime":"2026-12-23T12:00:00Z","requestCount":1}]}""")

    @Test fun queriesExactDevContractAndValidatesFilters() {
        val filter=SrhFilter(start=25).apply("userId"," 1001 ").apply("requestIp","192.0.2")
            .copy(order="requestAt",desc=true,start=25)
        val query=filter.query()
        assertEquals("25",query["start"])
        assertEquals("25",query["size"])
        assertEquals(Json.parseToJsonElement("""[{"id":"userId","value":"1001"},{"id":"requestIp","value":"192.0.2"}]"""),Json.parseToJsonElement(query.getValue("filters")))
        assertEquals(Json.parseToJsonElement("""{"userId":"equals","requestIp":"contains"}"""),Json.parseToJsonElement(query.getValue("filterModes")))
        assertEquals(Json.parseToJsonElement("""[{"id":"requestAt","desc":true},{"id":"id","desc":true}]"""),Json.parseToJsonElement(query.getValue("sorting")))
        assertEquals(0,filter.apply("requestIp","").start)
        assertFalse(filter.apply("requestIp","").filters.containsKey("requestIp"))
        assertFalse(validSrhFilter("userId","abc"))
        assertFalse(validSrhFilter("userId","0"))
        assertFalse(validSrhFilter("username","test"))
        assertFalse(validSrhFilter("userAgent","a".repeat(513)))
    }

    private fun gateway(list:JsonElement=page,listFault:Fault?=null,statsFault:Fault?=null)=object:Gateway {
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            assertEquals("GET",method);assertNull(body)
            return when(path) {
                "subscription-request-history" -> {
                    assertEquals("25",query["size"])
                    listFault?.let {throw Problem(it)}
                    list
                }
                "subscription-request-history/stats" -> {
                    assertTrue(query.isEmpty())
                    statsFault?.let {throw Problem(it)}
                    stats
                }
                else -> throw AssertionError("Unexpected endpoint")
            }
        }
    }
    @Test fun independentScopesAndPagination()=runTest {
        val filter=SrhFilter(start=25)
        val complete=gateway().srhInspector(filter)
        assertEquals(52L,complete.page?.total)
        assertEquals(50,complete.page?.nextOffset())
        assertNull(complete.pageFault);assertNull(complete.statsFault)
        assertEquals("Demo",complete.stats?.apps?.single()?.text("app"))
        val partial=gateway(statsFault=Fault.FORBIDDEN).srhInspector(filter)
        assertNotNull(partial.page);assertNull(partial.stats);assertEquals(Fault.FORBIDDEN,partial.statsFault)
        val metrics=gateway(listFault=Fault.FORBIDDEN).srhInspector(filter)
        assertNotNull(metrics.stats);assertNull(metrics.page);assertEquals(Fault.FORBIDDEN,metrics.pageFault)
    }
    @Test fun malformedRecordsAndAuthFailureAreNotReportedAsEmptyHistory()=runTest {
        val malformed=gateway(list=Json.parseToJsonElement("""{"total":1,"records":[{"id":1}]}""")).srhInspector(SrhFilter())
        assertNull(malformed.page);assertNotNull(malformed.stats);assertEquals(Fault.FORMAT,malformed.pageFault)
        val failure=runCatching {gateway(listFault=Fault.UNAUTHORIZED).srhInspector(SrhFilter())}.exceptionOrNull()
        assertEquals(Fault.UNAUTHORIZED,(failure as? Problem)?.fault)
    }
}
