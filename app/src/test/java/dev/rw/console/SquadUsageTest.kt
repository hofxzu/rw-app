package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.time.LocalDate

class SquadUsageTest {
    private val squad="a0000000-0000-4000-8000-000000000001"
    private val node="a0000000-0000-4000-8000-000000000002"
    private val range=UsageRange(LocalDate.of(2026,1,1),LocalDate.of(2026,1,2))
    private fun page(ids:List<Long>,next:Long?=null)=buildJsonObject {
        put("squadUuid",squad);put("nextCursor",next?.let{JsonPrimitive(it.toString())} ?: JsonNull);put("hasMore",next!=null)
        put("users",buildJsonArray {ids.forEach{add(buildJsonObject {put("id",it);put("totalBytes",1048576L)})}})
    }
    private fun daily()=Json.parseToJsonElement("""{"days":[{"date":"2026-01-01","nodes":[{"uuid":"$node","totalBytes":9223372036854775808},{"uuid":"$node","totalBytes":1}]},{"date":"2026-01-02","nodes":[]}]}""").obj()
    @Test fun endpointsThresholdAndCursor()=runTest {
        val calls=mutableListOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertNull(body);calls+=path
                return when(path) {
                    "bandwidth-stats/internal-squads/$squad/usage"->{
                        assertEquals(mapOf("start" to "2026-01-01","end" to "2026-01-02","minTotalBytes" to "2097152","limit" to "25","cursor" to "25"),query)
                        page(listOf(26L))
                    }
                    "bandwidth-stats/internal-squads/$squad/users/26/usage"->{
                        assertEquals(mapOf("start" to "2026-01-01","end" to "2026-01-02"),query);daily()
                    }
                    else->error(path)
                }
            }
        }
        val filter=SquadUsageFilter(range,2)
        assertFalse(filter.query(null).containsKey("cursor"))
        assertEquals(26L,api.readSquadUsage(squad,filter,25L).users.single().id)
        val days=api.readSquadDaily(squad,26,range)
        assertEquals(2,calls.size)
        assertEquals(BigInteger("9223372036854775809"),days.first().total)
        assertEquals(BigInteger.ZERO,days.last().total)
    }
    @Test fun serverKeysetPaginationBoundaries() {
        val data=checkedSquadUsage(page((1L..25L).toList(),25),squad,null)
        assertEquals(25L,data.nextCursor)
        assertNull(checkedSquadUsage(page(listOf(26)),squad,25).nextCursor)
        for(bad in listOf(page(listOf(1,1)),page((1L..25L).toList(),24),page(listOf(24)))) {
            assertEquals(Fault.FORMAT,(runCatching{checkedSquadUsage(bad,squad,25)}.exceptionOrNull() as Problem).fault)
        }
    }
    @Test fun identityAndDatesMustMatch() {
        assertEquals(Fault.FORMAT,(runCatching{checkedSquadUsage(page(listOf(1)),node,null)}.exceptionOrNull() as Problem).fault)
        val wrong=UsageRange(range.start,range.start)
        assertEquals(Fault.FORMAT,(runCatching{checkedSquadDaily(daily(),wrong)}.exceptionOrNull() as Problem).fault)
    }
}
