package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.time.LocalDate

class SystemStatisticsTest {
    private val node=buildJsonObject {
        put("uuid","a0000000-0000-4000-8000-000000000001");put("name","Fixture node")
    }
    private fun gateway(block:(String)->JsonElement)=object:Gateway {
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            assertEquals("GET",method);assertTrue(query.isEmpty());assertNull(body)
            return block(path)
        }
    }
    @Test fun exactReadOnlyEndpointsAndServerValues()=runTest {
        val calls=mutableSetOf<String>()
        val data=gateway {path->calls+=path;demoStatistics(path,listOf(node))}.systemStatistics()
        assertEquals(statisticPaths,calls)
        assertEquals(7,data.days.data!!.size)
        assertEquals(BigInteger("1073741824"),data.days.data!!.first().traffic)
        assertEquals("Fixture node",data.metrics.data!!.single().name)
        assertEquals("2 GiB",data.metrics.data!!.single().inbounds.first().upload)
        assertEquals(42,data.http.data!!.total)
        assertEquals(30,data.http.data!!.routes.first().count)
    }
    @Test fun partialPermissionsAndMalformedAreNotZero()=runTest {
        val data=gateway {path->when(path) {
            "system/stats/nodes"->throw Problem(Fault.FORBIDDEN)
            "system/nodes/metrics"->buildJsonObject {put("nodes",JsonArray(listOf(buildJsonObject {put("nodeUuid","bad")})))}
            else->demoStatistics(path,listOf(node))
        }}.systemStatistics()
        assertEquals(Fault.FORBIDDEN,data.days.fault);assertNull(data.days.data)
        assertEquals(Fault.FORMAT,data.metrics.fault);assertNull(data.metrics.data)
        assertEquals(42,data.http.data!!.total)
    }
    @Test fun dateAndArbitraryByteCountKeepMeaning() {
        val row=buildJsonObject {
            put("nodeName","Fixture");put("date","2026-01-02T00:00:00.000Z");put("totalBytes","9223372036854775808")
        }
        val stats=checkedNodeDays(buildJsonObject {put("lastSevenDays",JsonArray(listOf(row)))})
        assertEquals(LocalDate.of(2026,1,2),stats.single().day)
        assertEquals("9223372036854775808 B",statsBytes(stats.single().traffic))
    }
    @Test fun rejectsNegativeAndWrongJsonTypes() {
        for(value in listOf(JsonPrimitive(-1),JsonPrimitive("1"),JsonNull)) {
            val result=runCatching {checkedHttpCounts(buildJsonObject {put("total",value);put("routes",JsonArray(emptyList()))})}
            assertEquals(Fault.FORMAT,(result.exceptionOrNull() as Problem).fault)
        }
    }
}
