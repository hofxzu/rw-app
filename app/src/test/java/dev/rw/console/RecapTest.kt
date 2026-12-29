package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.time.LocalDate

class RecapTest {
    private val range=UsageRange(LocalDate.of(2026,1,1),LocalDate.of(2026,1,7))
    @Test fun exactUtcHalfOpenQueryAndEndpoints()=runTest {
        val calls=mutableSetOf<String>()
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertNull(body)
                calls+=path
                when(path) {
                    "system/stats/recap"->assertTrue(query.isEmpty())
                    "system/stats/digest"->assertEquals(mapOf("start" to "2026-01-01T00:00:00Z","end" to "2026-01-08T00:00:00Z"),query)
                    else->fail(path)
                }
                return demoRecap(path,query)
            }
        }
        val result=api.recapOverview(range)
        assertEquals(setOf("system/stats/recap","system/stats/digest"),calls)
        assertEquals(32L,result.recap.data!!.users)
        assertEquals(7L,result.digest.data!!.created)
        assertEquals(BigInteger("7516192768"),result.digest.data!!.traffic)
    }
    @Test fun malformedAndForbiddenAreSeparateFromZero()=runTest {
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                if(path.endsWith("recap"))throw Problem(Fault.FORBIDDEN)
                return JsonObject(emptyMap())
            }
        }
        val result=api.recapOverview(range)
        assertEquals(Fault.FORBIDDEN,result.recap.fault)
        assertEquals(Fault.FORMAT,result.digest.fault)
        assertNull(result.recap.data);assertNull(result.digest.data)
    }
    @Test fun byteCountNoSilentOverflowOrWrongType() {
        val fixture=demoRecap("system/stats/digest",range.digestQuery())
        val traffic=fixture.getValue("traffic").obj()
        fun withValue(value:JsonElement)=JsonObject(fixture+("traffic" to JsonObject(traffic+("totalBytes" to value))))
        assertEquals(BigInteger("9223372036854775808"),checkedDigest(withValue(JsonPrimitive("9223372036854775808"))).traffic)
        listOf(JsonPrimitive(-1),JsonPrimitive("-1"),JsonPrimitive("1.2"),JsonNull).forEach {
            assertEquals(Fault.FORMAT,(runCatching{checkedDigest(withValue(it))}.exceptionOrNull() as Problem).fault)
        }
    }
}
