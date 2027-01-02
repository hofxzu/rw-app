package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

class NotificationDevicesTest {
    private val now=Instant.parse("2028-04-15T12:00:00Z")
    private val group=UUID(0,7).toString()
    private val calls=mutableListOf<String>()
    private var devices=listOf(device(1,"fixture-a"))
    private var users=listOf(user(1,2))
    private var global=true
    private var overrideEnabled:Boolean?=null
    private var denied=emptySet<String>()
    private var partial=false
    private var moreThanBudget=false
    private var deviceRequests=0
    private var onDeviceRequest:((Int)->Unit)?=null
    private val config=AlertSettings(true,setOf(AlertTopic.NEW_DEVICE,AlertTopic.DEVICE_LIMIT))
    private fun user(id:Int,limit:Int?,squad:String?=null)=buildJsonObject {
        put("id",id);put("username","fixture");put("expireAt","2028-12-01T10:00:00Z")
        put("status","ACTIVE");put("userTraffic",buildJsonObject {})
        put("hwidDeviceLimit",limit?.let { JsonPrimitive(it) } ?: JsonNull)
        put("externalSquadUuid",squad?.let { JsonPrimitive(it) } ?: JsonNull)
    }
    private fun device(user:Int,code:String)=buildJsonObject {
        put("userId",user);put("hwid",code);put("requestIp","fixture-address")
        put("createdAt",now.toString());put("updatedAt",now.toString())
    }
    private fun hwid(flag:Boolean?)=flag?.let { buildJsonObject { put("enabled",it) } } ?: JsonNull
    private val api=object:Gateway {
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            check(method=="GET" && body==null)
            calls+=path
            if(path in denied)throw Problem(Fault.FORBIDDEN)
            return buildJsonObject {
                when(path) {
                    "users" -> {
                        assertEquals(UserFilter(desc=false).query(ALERT_PAGE_SIZE),query)
                        put("users",JsonArray(users));put("total",users.size)
                    }
                    "subscription-settings" -> put("hwidSettings",hwid(global))
                    "external-squads" -> {
                        put("total",1)
                        put("externalSquads",buildJsonArray { add(buildJsonObject {
                            put("uuid",group);put("hwidSettings",hwid(overrideEnabled))
                        }) })
                    }
                    "hwid/devices" -> {
                        val start=query.getValue("start").toInt()
                        assertEquals(alertDeviceQuery(start),query)
                        onDeviceRequest?.invoke(deviceRequests++)
                        put("total",if(moreThanBudget)ALERT_DEVICE_LIMIT+1 else devices.size)
                        put("devices",JsonArray(devices.drop(start).take(ALERT_DEVICE_PAGE_SIZE-(if(partial)1 else 0))))
                    }
                    else -> error("Unexpected route")
                }
            }
        }
    }

    @Test fun onlyNewFingerprintsFromACompleteSnapshotCount()=runTest {
        val selected=config.copy(topics=setOf(AlertTopic.NEW_DEVICE),targets=AlertTargets(users=setOf("1")))
        suspend fun snapshot()=checkNotNull(api.pollAlerts(selected,0,now).devices)
        devices=emptyList()
        val empty=snapshot()
        assertTrue(empty.additions(null).isEmpty())
        devices=listOf(device(1,"fixture-a"),device(2,"fixture-b"))
        val first=snapshot()
        assertTrue(first.additions(null).isEmpty())
        assertEquals(listOf("1"),first.additions(empty.owners.keys))
        assertTrue(first.owners.keys.all { it.length==44 && !it.contains("fixture") })
        devices=listOf(device(1,"fixture-a").withFields("requestIp" to JsonPrimitive("updated")))
        assertTrue(snapshot().additions(first.owners.keys).isEmpty())
        devices=listOf(device(1,"fixture-c"))
        assertEquals(listOf("1"),snapshot().additions(first.owners.keys))
        assertTrue(calls.all { it=="hwid/devices" })
    }

    @Test fun limitAndNewDeviceUseOneListAndNeverTreatUnknownAsRemoved()=runTest {
        val first=api.pollAlerts(config,0,now)
        val below=first.samples.single().mark
        assertEquals(0,below?.level)
        assertEquals(listOf("users","subscription-settings","hwid/devices","hwid/devices"),calls)
        val a=checkNotNull(first.devices)
        devices=listOf(device(1,"fixture-a"),device(1,"fixture-b"))
        val next=api.pollAlerts(config,0,now)
        val reached=next.samples.single()
        assertEquals(1,reached.crossing(below))
        assertNull(reached.crossing(reached.mark))
        val b=checkNotNull(next.devices)
        assertEquals(listOf("1"),b.additions(a.owners.keys))
        devices=listOf(device(1,"fixture-a"),device(1,"fixture-a"))
        val duplicate=api.pollAlerts(config,0,now)
        assertEquals(Fault.FORMAT,duplicate.fault)
        assertNull(duplicate.devices)
        assertTrue(duplicate.samples.isEmpty())
        devices=listOf(device(1,"fixture-b"),device(1,"fixture-a"))
        assertTrue(checkNotNull(api.pollAlerts(config,0,now).devices).additions(b.owners.keys).isEmpty())
    }

    @Test fun incompleteAndOversizedScansCannotPublishOrPrune()=runTest {
        devices=(1..ALERT_DEVICE_PAGE_SIZE+1).map { device(1,"synthetic-$it") }
        val completed=api.pollAlerts(config,0,now)
        assertEquals(2*ALERT_DEVICE_PASSES,calls.count { it=="hwid/devices" })
        assertEquals(devices.size,completed.devices?.owners?.size)
        for(overflow in listOf(false,true)) {
            calls.clear()
            moreThanBudget=overflow
            partial=!overflow
            val poll=api.pollAlerts(config,0,now)
            assertEquals(overflow,poll.oversized)
            assertEquals(1,calls.count { it=="hwid/devices" })
            assertNull(poll.devices)
            assertTrue(poll.samples.isEmpty())
        }
        val pages=DevicePages(AlertTargets())
        pages.append(buildJsonObject {
            put("total",devices.size);put("devices",JsonArray(devices.take(ALERT_DEVICE_PAGE_SIZE)))
        })
        assertEquals(Fault.COUNT_CHANGED,assertThrows(Problem::class.java) {
            pages.append(buildJsonObject { put("total",2);put("devices",JsonArray(emptyList())) })
        }.fault)
        assertThrows(IllegalStateException::class.java) { pages.snapshot() }
    }

    @Test fun globalAndSquadSwitchesAndOnlyExplicitPositiveLimitsAreHonored()=runTest {
        val limitOnly=config.copy(topics=setOf(AlertTopic.DEVICE_LIMIT))
        users=listOf(user(1,0),user(2,null),user(3,2),user(4,1,group))
        devices=listOf(device(3,"a"),device(3,"b"),device(4,"a"))
        global=false
        overrideEnabled=true
        suspend fun levels()=api.pollAlerts(limitOnly,0,now).samples.associate { it.id to it.mark?.level }
        assertEquals(mapOf("1" to null,"2" to null,"3" to null,"4" to 1),levels())
        assertEquals(ALERT_DEVICE_PASSES,calls.count { it=="hwid/devices" })
        global=true
        overrideEnabled=false
        assertEquals(mapOf("1" to null,"2" to null,"3" to 1,"4" to null),levels())
        overrideEnabled=null
        assertEquals(mapOf("1" to null,"2" to null,"3" to 1,"4" to 1),levels())
        calls.clear()
        global=false
        assertEquals(mapOf("1" to null,"2" to null,"3" to null,"4" to null),levels())
        assertFalse("hwid/devices" in calls)
        calls.clear()
        users=users.take(2)
        assertEquals(mapOf("1" to null,"2" to null),levels())
        assertEquals(listOf("users"),calls)
    }

    @Test fun deniedScopesAreIsolatedAndNotPolledAgainInTheBackground()=runTest {
        users=listOf(user(1,1,group),user(2,2))
        denied=setOf("external-squads")
        val partial=api.pollAlerts(config,0,now)
        assertEquals(setOf(AlertSource.SQUADS),partial.denied)
        assertEquals("2",partial.samples.single().id)
        assertNotNull(partial.devices)
        calls.clear()
        val second=api.pollAlerts(config,0,now,paused=partial.denied)
        assertEquals("2",second.samples.single().id)
        assertFalse("external-squads" in calls)
        denied=setOf("users")
        val independent=api.pollAlerts(config,0,now)
        assertTrue(independent.samples.isEmpty())
        assertNotNull(independent.devices)
        assertEquals(setOf(AlertSource.USERS),independent.denied)
        denied=setOf("subscription-settings")
        val unavailable=api.pollAlerts(config,0,now)
        assertTrue(unavailable.samples.isEmpty())
        assertNotNull(unavailable.devices)
    }

    @Test fun replacedDeviceBetweenPagesNeverPublishesAMixedSnapshot()=runTest {
        users=listOf(user(1,1))
        devices=(1..ALERT_DEVICE_PAGE_SIZE+1).map { device(1,"fixture-$it") }
        val baseline=api.pollAlerts(config,0,now)
        val previous=checkNotNull(baseline.devices)
        assertEquals(devices.size,previous.owners.size)
        assertEquals(1,baseline.samples.single().mark?.level)
        calls.clear()
        deviceRequests=0
        // Equal total: an old device is removed and a new one appended between
        // the first and second page of the first pass. The first pass mixes
        // two states; the repeated pass differs and must not be published.
        onDeviceRequest={ index ->
            if(index==1)devices=devices.toMutableList().also {
                it.removeAt(10)
                it+=device(1,"fixture-replacement")
            }
        }
        val mixed=api.pollAlerts(config,0,now)
        assertNull(mixed.fault)
        assertNull(mixed.devices)
        assertTrue(mixed.samples.isEmpty())
        assertTrue(AlertSource.DEVICES in mixed.incomplete)
        assertEquals(2*ALERT_DEVICE_PASSES,calls.count { it=="hwid/devices" })
        onDeviceRequest=null
        // A stable list continues to work and reports only the real replacement.
        val stable=api.pollAlerts(config,0,now)
        val snapshot=checkNotNull(stable.devices)
        assertEquals(devices.size,snapshot.owners.size)
        assertEquals(listOf("1"),snapshot.additions(previous.owners.keys))
        assertEquals(1,stable.samples.single().mark?.level)
    }
}
