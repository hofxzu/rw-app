package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.math.BigInteger

class GroupUsageTest {
    private val first="a0000000-0000-4000-8000-000000000001"
    private val second="a0000000-0000-4000-8000-000000000002"
    private val filter=GroupUsageFilter(setOf(first,second),UsageRange(LocalDate.of(2026,1,1),LocalDate.of(2026,1,2)),3)
    @Test fun exactReadBodiesAndIndependentScopes()=runTest {
        val calls=mutableSetOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("POST",method);calls+=path;assertEquals(filter.body(),body)
                return when(path) {
                    "bandwidth-stats/nodes/users"->{
                        assertEquals(mapOf("start" to "2026-01-01","end" to "2026-01-02","topUsersLimit" to "100"),query)
                        Json.parseToJsonElement("""{"categories":["2026-01-01","2026-01-02"],"sparklineData":[10,20],"topUsers":[{"username":"fixture","color":"#000000","total":30}]}""")
                    }
                    "bandwidth-stats/nodes/usage"->{
                        assertEquals(mapOf("start" to "2026-01-01","end" to "2026-01-02","minTotalBytes" to "3145728"),query)
                        throw Problem(Fault.FORBIDDEN)
                    }
                    else->error(path)
                }
            }
        }
        val result=api.readGroupUsage(filter)
        assertEquals(2,calls.size)
        assertEquals(BigInteger("20"),result.summary.data!!.daily.last().total)
        assertEquals("fixture",result.summary.data!!.ranking.single().label)
        assertEquals(Fault.FORBIDDEN,result.detail.fault);assertNull(result.detail.data)
    }
    @Test fun absentGroupsAndForeignRows() {
        fun row(uuid:String,users:String)=Json.parseToJsonElement("""{"nodes":[{"uuid":"$uuid","users":$users}]}""").obj()
        assertTrue(checkedGroupDetail(Json.parseToJsonElement("""{"nodes":[]}""").obj(),filter.ids).isEmpty())
        val ok=checkedGroupDetail(row(first,"""[{"id":1,"totalBytes":9223372036854775808}]"""),filter.ids)
        assertEquals(BigInteger("9223372036854775808"),ok.single().users.single().total)
        for(bad in listOf(row("a0000000-0000-4000-8000-000000000003","[]"),row(first,"""[{"id":1,"totalBytes":4},{"id":1,"totalBytes":3}]"""))) {
            assertEquals(Fault.FORMAT,(runCatching {checkedGroupDetail(bad,filter.ids)}.exceptionOrNull() as Problem).fault)
        }
    }
    @Test fun selectionAndThresholdBounded() {
        assertThrows(IllegalArgumentException::class.java){filter.copy(ids=emptySet())}
        assertThrows(IllegalArgumentException::class.java){filter.copy(minimumMiB=-1)}
        assertThrows(IllegalArgumentException::class.java){filter.copy(ids=setOf("not-a-uuid"))}
    }
}
