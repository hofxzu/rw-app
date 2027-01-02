package dev.rw.console

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class NotificationTransitionsTest {
    private val now=Instant.parse("2028-02-28T23:59:59Z")
    private val id=UUID(0,1).toString()
    private val settings=AlertSettings(enabled=true,topics=AlertTopic.entries.toSet())
    private val marks=mutableMapOf<Pair<AlertTopic,String>,AlertMark?>()
    private fun observe(sample:AlertSample?):Int? {
        if(sample==null)return null
        val key=sample.topic to sample.id
        val previous=marks[key]
        marks[key]=sample.updated(previous)
        return sample.crossing(previous)
    }
    private fun node(
        used:Long=0,limit:Long=100,online:Int=1,uptime:Long=1200,
        connected:Boolean=true,disabled:Boolean=false,tracking:Boolean=true,connecting:Boolean=false
    )=buildJsonObject {
        put("uuid",id);put("name","Fixture");put("isConnected",connected);put("isDisabled",disabled)
        put("isConnecting",connecting);put("usersOnline",online);put("xrayUptime",uptime)
        put("isTrafficTrackingActive",tracking);put("trafficUsedBytes",used);put("trafficLimitBytes",limit)
        put("trafficResetDay",31);put("lastStatusChange","2028-01-01T00:00:00Z")
    }
    private fun sample(topic:AlertTopic,row:JsonObject,at:Instant=now)=
        observe(row.nodeSamples(settings,at).single { it.topic==topic })

    @Test fun oldTopicsAreTheOnlyDefaultsAndResetsAreScoped() {
        val old=AlertSettings(enabled=true)
        assertEquals(setOf(AlertTopic.NODES,AlertTopic.EXPIRY,AlertTopic.TRAFFIC),old.topics)
        assertEquals(setOf(AlertSource.NODES,AlertSource.USERS),old.sources)
        assertEquals(setOf(AlertSource.METADATA),old.copy(topics=setOf(AlertTopic.PANEL)).sources)
        val devices=old.copy(topics=setOf(AlertTopic.DEVICE_LIMIT,AlertTopic.ACCESS))
        assertTrue(devices.availableSources(setOf(AlertSource.USERS)).isEmpty())
        assertTrue(devices.availableSources(setOf(AlertSource.DEVICES)).isEmpty())
        val both=devices.copy(topics=devices.topics+AlertTopic.NEW_DEVICE)
        assertEquals(setOf(AlertSource.DEVICES),both.availableSources(setOf(AlertSource.USERS)))
        assertEquals(old.sources,old.copy(topics=old.topics+AlertTopic.PANEL+AlertTopic.ACCESS).sources)
        assertEquals(setOf(AlertTopic.LOAD),settings.copy(onlineLimit=20).resetSince(settings))
        assertEquals(setOf(AlertTopic.NODE_TRAFFIC),settings.copy(nodePercentages=emptySet()).resetSince(settings))
        assertEquals(setOf(AlertTopic.BILLING),settings.copy(billingDays=14).resetSince(settings))
        assertTrue(settings.copy(minutes=15).resetSince(settings).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { settings.copy(onlineLimit=0) }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(billingDays=0) }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(nodePercentages=setOf(120)) }
        assertThrows(IllegalArgumentException::class.java) { AlertTargets(users=setOf("01")) }
        assertThrows(IllegalArgumentException::class.java) { AlertTargets(nodes=setOf("fixture")) }
        assertThrows(IllegalArgumentException::class.java) {
            AlertTargets(users=(1..ALERT_SELECTION_LIMIT+1).map { it.toString() }.toSet())
        }
        val nodes=settings.copy(targets=AlertTargets(nodes=setOf(UUID(0,2).toString())))
        assertEquals(AlertTopic.entries.filter { it.forNode }.toSet(),nodes.resetSince(settings))
        assertTrue(node().nodeSamples(nodes,now).isEmpty())
        assertFalse(nodes.toString().contains(UUID(0,2).toString()))
    }

    @Test fun nodeUsageDoesNotRearmOnCounterNoiseOrTheClockAlone() {
        fun use(used:Long,at:Instant=now)=sample(AlertTopic.NODE_TRAFFIC,node(used),at)
        assertNull(use(75))
        assertEquals(80,use(80))
        assertNull(use(79))
        assertNull(use(99))
        assertEquals(100,use(100))
        val leapDay=now.plusSeconds(1)
        assertNull(use(102,leapDay))
        assertNull(use(25,leapDay.plusSeconds(3600)))
        assertNull(use(100,now)) // old period
        assertEquals(80,use(90,leapDay.plusSeconds(7200)))
        assertEquals(100,use(121,leapDay.plusSeconds(8000)))
        assertNull(use(0,leapDay.plusSeconds(8100)))
        assertEquals(100,use(105,leapDay.plusSeconds(8200)))
        for(row in listOf(node(limit=0),node(disabled=true),node(tracking=false))) {
            assertNull(sample(AlertTopic.NODE_TRAFFIC,row))
            assertNull(use(120))
        }
        val config=settings.copy(nodePercentages=emptySet())
        val reached=node(100).nodeSamples(config,now).single { it.topic==AlertTopic.NODE_TRAFFIC }
        assertEquals(100,reached.mark?.level)
        assertNull(reached.crossing(null))
        marks.clear()
        assertNull(use(75))
        assertEquals(100,use(100))
        assertNull(use(110,leapDay))
        assertNull(use(120,leapDay.plusSeconds(86400)))
        assertNull(use(119,leapDay.plusSeconds(7*86400L)))
        assertNull(use(75,leapDay.plusSeconds(8*86400L)))
        assertNull(use(100,leapDay.plusSeconds(9*86400L)))
    }

    @Test fun resetDayChangesRecalculatePeriodInBothDirectionsWithoutDuplicates() {
        val at=Instant.parse("2028-03-05T10:00:00Z")
        fun use(used:Long,day:Int,time:Instant=at)=sample(AlertTopic.NODE_TRAFFIC,
            node(used=used).withFields("trafficResetDay" to JsonPrimitive(day)),time)
        assertNull(use(85,1))
        assertNull(use(90,1))
        assertNull(use(90,20)) // Anchor moves back to February without a reset.
        assertNull(use(90,20))
        assertEquals(100,use(100,20))
        assertNull(use(100,20))
        assertNull(use(100,1)) // Moving forward is not a scheduled reset either.
        assertNull(use(100,1))
        marks.clear()
        assertNull(use(50,1))
        assertNull(use(50,20))
        assertEquals(80,use(85,20))
        marks.clear()
        assertNull(use(50,20))
        assertNull(use(50,1))
        assertEquals(80,use(85,1))
    }

    @Test fun resetDayChangeNeverEmitsAScheduledReset() {
        val at=Instant.parse("2028-03-05T10:00:00Z")
        val feb=LocalDate.of(2028,2,1).toEpochDay()
        val mar=LocalDate.of(2028,3,1).toEpochDay()
        val key=AlertTopic.NODE_TRAFFIC to id
        fun use(used:Long,day:Int)=sample(AlertTopic.NODE_TRAFFIC,
            node(used=used).withFields("trafficResetDay" to JsonPrimitive(day)),at)
        marks[key]=AlertMark(100,feb,200,20)
        assertNull(use(90,1)) // A forward anchor move is not a reset.
        assertEquals(100,use(160,1))
        marks[key]=AlertMark(100,mar,200,1)
        assertNull(use(90,20)) // A backward anchor move is not a reset either.
        assertEquals(feb,marks[key]?.period)
        assertEquals(100,use(160,20))
    }

    @Test fun legacyMarksWithoutResetDayMigrateAndKeepRollbackGuard() {
        val mar=LocalDate.of(2028,3,1).toEpochDay()
        val feb=LocalDate.of(2028,2,1).toEpochDay()
        val key=AlertTopic.NODE_TRAFFIC to id
        fun use(used:Long,day:Int,time:Instant=Instant.parse("2028-03-05T10:00:00Z"))=
            sample(AlertTopic.NODE_TRAFFIC,node(used=used).withFields("trafficResetDay" to JsonPrimitive(day)),time)
        marks[key]=AlertMark(80,mar,90) // Old 12/20-byte mark has resetDay zero.
        assertNull(use(90,20))
        assertEquals(20,marks[key]?.resetDay)
        assertEquals(feb,marks[key]?.period)
        assertEquals(100,use(100,20))
        marks[key]=AlertMark(80,mar,90)
        assertEquals(100,use(100,1))
        assertEquals(1,marks[key]?.resetDay)
        marks[key]=AlertMark(80,mar,90)
        assertNull(use(50,20,Instant.parse("2028-01-05T10:00:00Z")))
        assertEquals(mar,marks[key]?.period)
    }

    @Test fun nodeResetDayDoesNotReopenThresholdsOnClockRollback() {
        val mar=LocalDate.of(2028,3,1).toEpochDay()
        val key=AlertTopic.NODE_TRAFFIC to id
        fun use(used:Long,day:Int,time:Instant)=sample(AlertTopic.NODE_TRAFFIC,
            node(used=used).withFields("trafficResetDay" to JsonPrimitive(day)),time)
        marks[key]=AlertMark(80,mar,90,1)
        assertNull(use(50,1,Instant.parse("2028-02-25T10:00:00Z")))
        assertEquals(AlertMark(80,mar,90,1),marks[key])
        marks[key]=AlertMark(80,mar,90,1)
        assertNull(use(50,20,Instant.parse("2028-01-05T10:00:00Z")))
        assertEquals(AlertMark(80,mar,90,1),marks[key])
        assertEquals(100,use(110,1,Instant.parse("2028-03-05T10:01:00Z")))
    }

    @Test fun nonzeroManualNodeCounterResetRearmsOnlyAfterASignificantDrop() {
        fun use(used:Long,at:Instant=now)=sample(AlertTopic.NODE_TRAFFIC,node(used),at)
        assertNull(use(100))
        assertNull(use(70)) // Small fluctuation keeps the reached level.
        assertNull(use(85))
        // Below half of the peak kept across the fluctuation: a new baseline.
        assertNull(use(45))
        assertEquals(80,use(85))
        assertEquals(100,use(100))
        // Manual reset to a small nonzero value inside the same period.
        assertNull(use(10))
        assertEquals(80,use(80))
        assertEquals(100,use(100))
        // Exactly half is not less than half and must not re-arm.
        marks.clear()
        assertNull(use(100))
        assertNull(use(50))
        assertNull(use(90))
        assertNull(use(49))
        assertEquals(80,use(85))
    }

    @Test fun highOnlineCountsAndRecoveryNeedTwoReadingsAndOfflineHasNoLoad() {
        fun online(count:Int)=sample(AlertTopic.LOAD,node(online=count))
        assertNull(online(99))
        assertNull(online(100))
        assertNull(online(95))
        assertNull(online(101))
        assertEquals(1,online(100))
        assertNull(online(110))
        assertNull(online(92))
        assertNull(online(90))
        assertNull(sample(AlertTopic.LOAD,node(online=0,uptime=0)))
        assertNull(online(89))
        assertEquals(0,online(90))
        assertNull(online(1))
        assertNull(online(102))
        assertNull(sample(AlertTopic.LOAD,node(connected=false)))
        assertNull(online(104))
        assertNull(online(105))
        assertNull(sample(AlertTopic.LOAD,node(disabled=true)))
        assertNull(online(1))
        assertNull(sample(AlertTopic.LOAD,node().withFields("usersOnline" to JsonPrimitive("110"))))
        assertNull(online(110))
    }

    @Test fun pendingPanelAlertFollowsTheLatestConfirmedState() {
        val topic=AlertTopic.PANEL
        val down=AlertChanges(topic).apply { add(1,"panel") }.batch()
        val recovered=AlertChanges(topic,down).apply { add(0,"panel") }.batch()
        assertEquals(mapOf(0 to 1),recovered.counts)
        assertNotEquals(down.action,recovered.action)
        assertNull(recovered.singleId)
    }

    @Test fun xrayRequiresAnUnbrokenOnlineEpochAndRealUptime() {
        fun uptime(value:Long)=sample(AlertTopic.XRAY,node(uptime=value))
        assertNull(uptime(100))
        assertNull(uptime(200))
        assertEquals(1,uptime(10))
        assertNull(uptime(10))
        assertNull(uptime(0))
        assertNull(uptime(4))
        for(row in listOf(node(connected=false),node(connecting=true),node(disabled=true))) {
            assertNull(uptime(500))
            assertNull(sample(AlertTopic.XRAY,row))
            assertNull(uptime(1))
        }
        assertNull(uptime(500))
        assertNull(sample(AlertTopic.XRAY,node(uptime=30).withFields(
            "lastStatusChange" to JsonPrimitive("2028-02-28T22:00:00Z"))))
    }

    @Test fun billingUsesEntireUtcDayAndRearmsOnAnotherDueDate() {
        fun due(whenDue:String,at:Instant,config:AlertSettings=settings):Int? {
            val bill=buildJsonObject {
                put("uuid",UUID(0,3).toString());put("nodeUuid",id)
                put("updatedAt","2028-01-01T00:00:00Z");put("nextBillingAt",whenDue)
            }
            return observe(bill.billingSample(config,at))
        }
        val march="2028-03-03T03:30:00+03:00"
        assertNull(due(march,now))
        assertEquals(1,due(march,now.plusSeconds(1)))
        assertNull(due(march,Instant.parse("2028-03-03T23:59:59Z")))
        val overdue=Instant.parse("2028-03-04T00:00:00Z")
        assertEquals(2,due(march,overdue))
        assertNull(due(march,now))
        assertNull(due(march,overdue))
        assertEquals(1,due("2028-03-06T23:00:00Z",overdue))
        assertNull(due("2028-03-06T10:00:00Z",overdue))
        val other=settings.copy(targets=AlertTargets(nodes=setOf(UUID(0,2).toString())))
        assertNull(due(march,overdue,other))
        marks.clear()
        assertNull(due(march,overdue))
        assertNull(due(march,overdue.plusSeconds(86400)))
    }

    @Test fun firstConnectionRequiresExplicitNullAndAnObservedTimestamp() {
        fun user(first:JsonElement?,userId:Int=1,at:Instant=now):Int? {
            val row=buildJsonObject {
                put("id",userId);put("status","ACTIVE")
                put("userTraffic",buildJsonObject {
                    put("onlineAt",at.toString());put("lastConnectedNodeUuid",id)
                    if(first!=null)put("firstConnectedAt",first)
                })
            }
            val config=settings.copy(topics=setOf(AlertTopic.FIRST_CONNECTION),targets=AlertTargets(users=setOf("1")))
            return observe(row.userSamples(config,at).singleOrNull())
        }
        assertNull(user(null))
        assertNull(user(JsonPrimitive(now.toString()))) // an existing connection
        marks.clear()
        assertNull(user(JsonNull))
        assertNull(user(JsonPrimitive("bad")))
        assertNull(user(JsonPrimitive(now.plusSeconds(60).toString())))
        assertNull(user(JsonPrimitive(now.toString()),2))
        assertEquals(1,user(JsonPrimitive(now.plusSeconds(20).toString()),at=now.plusSeconds(30)))
        assertNull(user(JsonNull))
        assertNull(user(JsonPrimitive(now.toString())))
        marks.clear()
        assertNull(user(JsonNull))
        assertNull(user(JsonPrimitive(now.minusSeconds(1).toString())))
    }

    @Test fun panelHealthCountsScansOnAValidatedNetworkAndIgnoresPartialFailures()=runTest {
        val config=settings.copy(topics=setOf(AlertTopic.NODES,AlertTopic.EXPIRY,AlertTopic.PANEL,AlertTopic.ACCESS))
        var fail:Fault?=null
        var oneWorks=false
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                if(path=="nodes" || !oneWorks)fail?.let { throw Problem(it) }
                return if(path=="nodes")JsonArray(listOf(node()))
                    else buildJsonObject { put("users",JsonArray(emptyList()));put("total",0) }
            }
        }
        suspend fun checkPanel(problem:Fault?=null,validated:Boolean=true):Int? {
            fail=problem
            val result=api.pollAlerts(config,0,now).withPanel(validated)
            return observe(result.samples.single { it.topic==AlertTopic.PANEL })
        }
        assertNull(checkPanel(Fault.SERVER))
        assertNull(checkPanel(Fault.NETWORK)) // no successful baseline yet
        assertNull(checkPanel())
        for(interruption in listOf(Fault.FORMAT,Fault.RATE_LIMIT,Fault.REDIRECT,Fault.MISSING)) {
            assertNull(checkPanel(Fault.SERVER))
            assertNull(checkPanel(interruption))
        }
        assertNull(checkPanel(Fault.TIMEOUT))
        assertNull(checkPanel(Fault.NETWORK,false))
        assertNull(checkPanel(Fault.NETWORK))
        oneWorks=true
        assertNull(checkPanel(Fault.SERVER))
        assertNull(checkPanel(Fault.FORBIDDEN))
        oneWorks=false
        assertNull(checkPanel(Fault.TIMEOUT))
        assertEquals(1,checkPanel(Fault.SERVER))
        assertNull(checkPanel(Fault.SERVER))
        assertNull(checkPanel(Fault.TIMEOUT,false))
        assertEquals(0,checkPanel())
        assertNull(checkPanel())
        val localTimeout=api.pollAlerts(config,0,now) { throw Problem(Fault.TIMEOUT) }
        assertFalse(localTimeout.contactFailed)
        var requests=0
        fail=Fault.TIMEOUT
        val realTimeout=api.pollAlerts(config,0,now) { if(++requests==2)throw Problem(Fault.TIMEOUT) }
        assertTrue(realTimeout.contactFailed)
    }

    @Test fun blockedNodeChannelKeepsApprovedDiagnosticsWithoutMetadata()=runTest {
        val config=settings.copy(topics=setOf(AlertTopic.NODES,AlertTopic.PANEL))
        val approved=setOf(AlertSource.NODES)
        assertEquals(setOf(AlertSource.NODES),config.scanSources(setOf(AlertTopic.PANEL),approved,emptySet()))
        assertEquals(setOf(AlertSource.NODES),config.scanSources(setOf(AlertTopic.NODES,AlertTopic.PANEL),approved,emptySet()))
        assertEquals(emptySet<AlertSource>(),config.scanSources(setOf(AlertTopic.PANEL),emptySet(),emptySet()))
        assertEquals(emptySet<AlertSource>(),config.scanSources(setOf(AlertTopic.PANEL),approved,setOf(AlertSource.NODES)))
        val standalone=config.copy(topics=setOf(AlertTopic.PANEL))
        assertEquals(setOf(AlertSource.METADATA),
            standalone.scanSources(setOf(AlertTopic.PANEL),setOf(AlertSource.METADATA),emptySet()))
        val calls=mutableListOf<String>()
        var fail:Fault?=null
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                check(method=="GET" && body==null && query.isEmpty())
                calls+=path
                fail?.let { throw Problem(it) }
                check(path=="nodes")
                return JsonArray(listOf(node()))
            }
        }
        val deliverable=config.copy(topics=setOf(AlertTopic.PANEL))
        val allowed=config.scanSources(deliverable.topics,approved,emptySet())
        val result=api.pollAlerts(deliverable,0,now,allowed=allowed)
        assertEquals(listOf("nodes"),calls)
        assertEquals(setOf(AlertSource.NODES),result.succeeded)
        assertTrue(result.samples.isEmpty())
        fail=Fault.NETWORK
        val offline=api.pollAlerts(deliverable,0,now,allowed=allowed)
        assertTrue(offline.succeeded.isEmpty())
        assertTrue(offline.contactFailed)
        val sample=offline.withPanel(validated=false).samples.single { it.topic==AlertTopic.PANEL }
        assertNull(sample.crossing(AlertMark(0)))
        assertEquals(0,sample.updated(AlertMark(0))?.level)
    }

    @Test fun billingNeedsOnlyItsReadScopeAndAMalformedReplyDoesNotPoisonOtherSources()=runTest {
        val calls=mutableListOf<String>()
        val fixture=node().withFields("countryCode" to JsonPrimitive("XX"))
        var incomplete=false
        val api=object:Gateway {
            override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
                check(method=="GET" && body==null && query.isEmpty())
                calls+=path
                if(path=="nodes")return JsonArray(listOf(fixture))
                check(path=="infra-billing/nodes")
                val data=demoBilling(path,query,listOf(fixture))
                return if(incomplete)data.withFields("totalBillingNodes" to JsonPrimitive(3)) else data
            }
        }
        val billing=settings.copy(topics=setOf(AlertTopic.BILLING))
        assertEquals(setOf(AlertSource.BILLING),billing.sources)
        val first=api.pollAlerts(billing,0,now)
        assertEquals(listOf("infra-billing/nodes"),calls)
        assertEquals(2,first.samples.size)
        assertTrue(first.samples.all { it.crossing(null)==null })
        val onlyOne=billing.copy(targets=AlertTargets(nodes=setOf(id)))
        assertEquals(1,api.pollAlerts(onlyOne,0,now).samples.size)
        incomplete=true
        val others=api.pollAlerts(billing.copy(topics=billing.topics+AlertTopic.NODES),0,now)
        assertEquals(Fault.FORMAT,others.fault)
        assertEquals(setOf(AlertSource.BILLING),others.incomplete)
        assertEquals(AlertTopic.NODES,others.samples.single().topic)
        assertFalse(others.contactFailed)
    }
}
