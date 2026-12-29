package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class HwidInspectorTest {
    @Test fun serverFiltersPaginationAndLeaderOrdering() {
        val filter=HwidFilter(start=75,leaderStart=10,leaderSize=10).withFilter("userId","1001")
            .withFilter("deviceModel","Demo Phone").copy(start=25,order="updatedAt",desc=false)
        val query=filter.query()
        assertEquals("25",query["start"])
        assertEquals("25",query["size"])
        assertEquals("""[{"id":"userId","value":"1001"},{"id":"deviceModel","value":"Demo Phone"}]""",query["filters"])
        assertEquals("""{"userId":"equals","deviceModel":"contains"}""",query["filterModes"])
        assertEquals("""[{"id":"updatedAt","desc":false}]""",query["sorting"])
        assertEquals(mapOf("start" to "10","size" to "10"),filter.leaderQuery())
        assertFalse(validHwidTerm("userId","1001x"))
        assertFalse(validHwidTerm("userId","0"))
        assertFalse(validHwidTerm("userId","99999999999999999999999999"))
        assertTrue(validHwidTerm("requestIp","2001:db8::8"))
        assertEquals(0,filter.withFilter("userId","").start)
        assertFalse(filter.withFilter("userId","").filters.containsKey("userId"))
    }

    @Test fun scopeFailureDoesNotHidePermittedSections()=runTest {
        val gateway=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                assertEquals("GET",method);assertNull(body)
                return when(path) {
                    "hwid/devices" -> throw Problem(Fault.FORBIDDEN)
                    "hwid/devices/stats" -> Json.parseToJsonElement("""{"stats":{"totalUniqueDevices":3,"totalHwidDevices":4,"averageHwidDevicesPerUser":1.33},"byPlatform":[{"platform":"Android","count":4,"byApp":[{"app":"Fixture","count":4}]}]}""")
                    "hwid/devices/top-users" -> Json.parseToJsonElement("""{"users":[{"id":1001,"username":"fixture","devicesCount":4}],"total":1}""")
                    else -> error("unexpected")
                }
            }
        }
        val result=gateway.hwidInspector(HwidFilter())
        assertEquals(Fault.FORBIDDEN,result.devices.fault)
        assertNull(result.devices.data)
        assertEquals("1.33",result.stats.data!!.child("stats").text("averageHwidDevicesPerUser"))
        assertEquals("fixture",result.leaders.data!!.rows.single().text("username"))
        assertFalse(result.leaders.data!!.hasNext)
    }

    @Test fun strictDeviceIdAndPaginationMalformedResponse()=runTest {
        val gateway=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                return when(path) {
                    "hwid/devices" -> Json.parseToJsonElement("""{"devices":[{"userId":"bad","hwid":"fixture","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}],"total":1}""")
                    "hwid/devices/stats" -> Json.parseToJsonElement("""{"stats":{"totalUniqueDevices":0,"totalHwidDevices":0,"averageHwidDevicesPerUser":0},"byPlatform":[]}""")
                    "hwid/devices/top-users" -> Json.parseToJsonElement("""{"users":[],"total":0}""")
                    else -> error("unexpected")
                }
            }
        }
        assertEquals(Fault.FORMAT,gateway.hwidInspector(HwidFilter()).devices.fault)
        val rows=List(25){JsonObject(emptyMap())}
        val page=HwidPage(rows,72,25,25)
        assertTrue(page.hasNext);assertEquals(50,page.nextOffset());assertEquals(0,page.previousOffset())
        assertFalse(HwidPage(rows.take(22),72,50,25).hasNext)
    }
}
