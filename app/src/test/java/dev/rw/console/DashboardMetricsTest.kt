package dev.rw.console

import kotlinx.serialization.json.*
import java.math.BigInteger
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class DashboardMetricsTest {
    private fun row(key:String,value:JsonElement?)=buildJsonObject{value?.let{put(key,it)}}
    @Test fun lifetimeUsesContractDecimalStringNotMissingZero() {
        fun lifetime(value:JsonElement?)=dashboardLifetimeBytes(row("totalBytesLifetime",value))
        assertEquals(BigInteger.ZERO,lifetime(JsonPrimitive("0")))
        assertEquals(BigInteger("1073741824"),lifetime(JsonPrimitive("1073741824")))
        val large=BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)
        assertEquals(large,lifetime(JsonPrimitive(large.toString())))
        listOf(null,JsonNull,JsonPrimitive(0),JsonPrimitive(""),JsonPrimitive("-1"),JsonPrimitive("1.5"),JsonPrimitive("bad")).forEach{assertNull(lifetime(it))}
    }
    @Test fun memoryCapacityNeverImpliesUnlimited() {
        fun total(value:JsonElement?)=dashboardMemoryTotal(row("total",value))
        assertEquals(1024L,total(JsonPrimitive(1024)))
        listOf(null,JsonNull,JsonPrimitive(0),JsonPrimitive(-1),JsonPrimitive("1024"),JsonPrimitive(0.5)).forEach{assertNull(total(it))}
    }
    @Test fun processSumRequiresAllValuesAndCannotOverflow() {
        fun rows(vararg values:JsonElement?)=values.map{row("rss",it)}
        assertEquals(BigInteger.ZERO,dashboardMetricTotal(rows(JsonPrimitive(0)),"rss"))
        assertEquals(BigInteger("9223372036854775808"),dashboardMetricTotal(rows(JsonPrimitive(Long.MAX_VALUE),JsonPrimitive(1)),"rss"))
        listOf(null,JsonNull,JsonPrimitive("0"),JsonPrimitive(-1),JsonPrimitive(0.5)).forEach{
            assertNull(dashboardMetricTotal(rows(JsonPrimitive(100),it),"rss"))
        }
        assertNull(dashboardRuntimeMetrics(buildJsonObject{put("runtimeMetrics",buildJsonArray{add(row("rss",JsonPrimitive(42)));add(JsonNull)})}))
        val valid=rows(JsonPrimitive(42))
        assertEquals(valid,dashboardRuntimeMetrics(buildJsonObject{put("runtimeMetrics",JsonArray(valid))}))
    }
    @Test fun statusDistributionRequiresEveryCountAndLoadCannotBeNegative() {
        val known=buildJsonObject{statuses.forEachIndexed{i,status->put(status,i)}}
        assertEquals(listOf(0L,1L,2L,3L),dashboardStatusCounts(known))
        assertNull(dashboardStatusCounts(JsonObject(known-"EXPIRED")))
        assertNull(dashboardStatusCounts(JsonObject(known+("EXPIRED" to JsonPrimitive("0")))))
        assertEquals("—",formatLoad("-1",Locale.ENGLISH))
    }
}
