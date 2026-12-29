package dev.rw.console

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupTest {
    @Test fun optionalDashboardReadsOverlapAndRetainFailureOrder()=runTest {
        val gateway=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                check(method=="GET")
                return when(path) {
                    "system/stats" -> buildJsonObject {
                        put("users",buildJsonObject {put("totalUsers",32)})
                        put("onlineStats",buildJsonObject {put("onlineNow",14)})
                    }
                    "system/stats/bandwidth" -> {delay(100);throw Problem(Fault.FORBIDDEN)}
                    "system/health" -> {delay(50);throw Problem(Fault.MISSING)}
                    else -> error("unexpected")
                }
            }
        }
        val start=testScheduler.currentTime
        val summary=gateway.summary()
        assertEquals(100L,testScheduler.currentTime-start)
        assertEquals(listOf(Fault.FORBIDDEN,Fault.MISSING),summary.partial)
        assertEquals(32L,summary.stats.child("users").number("totalUsers"))
    }
}
