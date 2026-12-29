package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class UsageHistoryTest {
    private val id="a0000000-0000-4000-8000-000000000001"
    private val node=buildJsonObject {put("uuid",id);put("name","Fixture");put("countryCode","DE")}
    private val user=buildJsonObject {put("username","Fixture user")}
    private val range=UsageRange.recent(7,LocalDate.of(2026,1,7))
    private fun gateway(expected:String,params:Map<String,String>,block:()->JsonElement)=object:Gateway {
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            assertEquals("GET",method);assertEquals(expected,path);assertEquals(params,query);assertNull(body)
            return block()
        }
    }
    @Test fun exactReadOnlyPathsAndDateRange()=runTest {
        for((screen,key,path) in listOf(
            Triple(Screen.USER_USAGE,"1001","bandwidth-stats/users/1001"),
            Triple(Screen.NODE_USAGE,id,"bandwidth-stats/nodes/$id/users"),
            Triple(Screen.ALL_USAGE,"","bandwidth-stats/nodes"))) {
            val params=range.query(screen==Screen.NODE_USAGE)
            assertEquals("2026-01-01",params["start"]);assertEquals("2026-01-07",params["end"])
            val data=gateway(path,params){demoUsage(path,params,listOf(node),listOf(user))}.readUsage(screen,key,range)
            assertEquals(7,data.daily.size);assertEquals("2 GiB",statsBytes(data.daily.first().total))
            assertEquals(if(screen==Screen.NODE_USAGE)"Fixture user" else "Fixture",data.ranking.single().label)
            assertEquals(if(screen==Screen.NODE_USAGE)0 else 7,data.series.firstOrNull()?.points?.size ?: 0)
        }
    }
    @Test fun invalidDatesDoNotReachServer() {
        assertTrue(runCatching {UsageRange(LocalDate.of(2026,1,8),LocalDate.of(2026,1,7))}.isFailure)
        assertTrue(runCatching {UsageRange(LocalDate.of(2024,1,1),LocalDate.of(2026,1,7))}.isFailure)
    }
    @Test fun malformedByteSeriesDoesNotLookLikeZero() {
        val path="bandwidth-stats/nodes"
        val fixture=demoUsage(path,range.query(false),listOf(node),listOf(user))
        for(value in listOf(JsonArray(emptyList()),JsonArray(List(7){JsonPrimitive(-1)}),JsonArray(List(7){JsonPrimitive("1")}))) {
            val fault=runCatching {checkedUsage(fixture.withFields("sparklineData" to value),false)}.exceptionOrNull() as Problem
            assertEquals(Fault.FORMAT,fault.fault)
        }
    }
}
