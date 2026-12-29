package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class InspectorDemoTest {
    @Test fun demoPagesAreBoundedAndExactFiltersWork()=runTest {
        val users=listOf(buildJsonObject {put("id",1001);put("username","demo")},buildJsonObject {put("id",1002);put("username","fixture")})
        val all=demoInspector("hwid/devices",mapOf("size" to "2"),users)
        assertEquals(4,all.number("total").toInt());assertEquals(2,all.items("devices").size)
        val query=HwidFilter().withFilter("userId","1002").query()
        val filtered=demoInspector("hwid/devices",query,users)
        assertEquals(1,filtered.number("total").toInt())
        assertEquals(1002L,filtered.items("devices").single().number("userId"))
        val stats=demoInspector("hwid/devices/stats",emptyMap(),users).child("stats")
        assertEquals(4L,stats.number("totalUniqueDevices"))
        val history=demoInspector("subscription-request-history",mapOf("start" to "3","size" to "2"),users)
        assertEquals(6L,history.number("total"));assertEquals(2,history.items("records").size)
        assertEquals(1002L,history.items("records").first().number("userId"))
    }
}
