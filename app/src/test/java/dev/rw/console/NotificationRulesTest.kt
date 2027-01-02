package dev.rw.console

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit.DAYS

class NotificationRulesTest {
    private val now=Instant.parse("2026-12-01T10:00:00Z")
    private val settings=AlertSettings(enabled=true)
    private val usersOnly=settings.copy(topics=settings.topics-AlertTopic.NODES)
    private val nodesOnly=settings.copy(topics=setOf(AlertTopic.NODES))
    private val fixture=Json.parseToJsonElement(File("src/main/assets/demo.json").readText()).obj()
    private val user=fixture.items("users").first()
    private val node=fixture.items("nodes").first()
    private var users=listOf(user)
    private var nodes=listOf(node)
    private val offsets=mutableListOf<Int>()
    private var nodeFault:Fault?=null
    private var failAt:Int?=null
    private var pageFault=Fault.SERVER
    private var serverPageSize=ALERT_PAGE_SIZE
    private val api=object:Gateway {
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            check(method=="GET" && body==null)
            if(path=="nodes") {
                check(query.isEmpty())
                nodeFault?.let { throw Problem(it) }
                return JsonArray(nodes)
            }
            check(path=="users")
            val start=query.getValue("start").toInt()
            check(query==UserFilter(start=start,desc=false).query(size=100))
            offsets+=start
            if(start==failAt)throw Problem(pageFault)
            return buildJsonObject {
                put("users",JsonArray(users.drop(start).take(serverPageSize)))
                put("total",users.size)
            }
        }
    }

    private val marks=mutableMapOf<Pair<AlertTopic,String>,AlertMark?>()
    private suspend fun events(config:AlertSettings,at:Instant=now):List<Int> =
        api.pollAlerts(config,0,at).samples.mapNotNull { sample ->
            val key=sample.topic to sample.id
            val previous=marks[key]
            marks[key]=sample.updated(previous)
            sample.crossing(previous)
        }

    @Test fun onlyARetryOfTheSameVisibleActionSuppressesTheAlert() {
        val topic=AlertTopic.TRAFFIC
        val a=AlertBatch(topic,mapOf(90 to 1),null)
        val b=AlertBatch(topic,mapOf(100 to 1),null)
        val slot=topic.channel to 0
        val visible=mutableMapOf(slot to a.action)
        fun quiet(batch:AlertBatch)=batch.isVisibleRetry(batch.action) { tag,id -> visible[tag to id] }

        assertFalse(b.isVisibleRetry(b.action) { _,_ -> error("Fresh posts need no lookup") })
        val pending=b.copy(retry=true)
        assertFalse(quiet(pending)) // Failed or cancelled before notify(), A is still visible.
        visible[slot]=String(b.action.toCharArray()) // Same operation, different object after restore.
        assertTrue(quiet(pending)) // Interrupted after notify(), before acknowledgement.
        val next=AlertChanges(topic,pending).apply { add(100,"42") }.batch()
        assertFalse(quiet(next.copy(retry=true)))
        visible.remove(slot)
        assertFalse(quiet(pending))
        visible[AlertTopic.NODES.channel to 0]=b.action
        visible[topic.channel to 1]=b.action
        assertFalse(quiet(pending))
    }

    @Test fun pendingCountsMergeWithoutReusingOldActionsOrDetailDestinations() {
        val topic=AlertTopic.TRAFFIC
        val first=AlertChanges(topic).apply { add(80,"42") }.batch()
        assertEquals("42",first.singleId)
        val retry=first.copy(singleId=null,retry=true)
        val merged=AlertChanges(topic,retry).apply {
            add(80,"43")
            add(100,"44")
        }.batch()
        assertEquals(mapOf(80 to 1),retry.counts)
        assertEquals(mapOf(80 to 2,100 to 1),merged.counts)
        assertNotEquals(retry.action,merged.action)
        assertNull(merged.singleId)
        assertFalse(merged.retry)
        assertThrows(IllegalArgumentException::class.java) { AlertChanges(AlertTopic.NODES,retry) }
    }

    @Test fun mergedTransitionsNeverOverflowOrExposeASingleRecord() {
        val topic=AlertTopic.NODES
        val prior=AlertBatch(topic,mapOf(1 to Int.MAX_VALUE),null)
        val changes=AlertChanges(topic,prior)
        changes.add(1,"node")
        val capped=changes.batch()
        assertEquals(Int.MAX_VALUE,capped.counts.getValue(1))
        assertNull(capped.singleId)
        val fresh=AlertChanges(topic).apply { add(0,"one");add(0,"two") }.batch()
        assertEquals(mapOf(0 to 2),fresh.counts)
        assertNull(fresh.singleId)
    }

    @Test fun explicitOptInAndCategorySelectionControlEveryRead()=runTest {
        assertFalse(AlertSettings().enabled)
        assertTrue(AlertSettings.intervals.all { it>=15 })
        assertThrows(IllegalArgumentException::class.java) { settings.copy(minutes=1) }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(percentages=emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { settings.copy(days=-1) }
        nodeFault=Fault.NETWORK
        assertTrue(events(AlertSettings()).isEmpty())
        assertTrue(events(settings.copy(topics=emptySet())).isEmpty())
        assertTrue(offsets.isEmpty())
        assertEquals(listOf(AlertTopic.TRAFFIC),api.pollAlerts(
            settings.copy(topics=setOf(AlertTopic.TRAFFIC)),0,now).samples.map { it.topic })
        assertEquals(listOf(0),offsets)
    }

    @Test fun firstOfflineIsSilentAndOnlyConfirmedChangesNotify()=runTest {
        val down=node.withFields("isConnected" to JsonPrimitive(false))
        nodes=listOf(down)
        assertTrue(events(nodesOnly).isEmpty())
        nodes=listOf(node)
        assertEquals(listOf(0),events(nodesOnly))
        nodeFault=Fault.NETWORK
        val failed=api.pollAlerts(nodesOnly,0,now)
        assertEquals(Fault.NETWORK,failed.fault)
        assertTrue(failed.samples.isEmpty())
        nodeFault=null
        nodes=emptyList()
        assertTrue(events(nodesOnly).isEmpty())
        nodes=listOf(down.withFields("isConnecting" to JsonPrimitive(true)))
        assertTrue(events(nodesOnly).isEmpty())
        nodes=listOf(down)
        assertEquals(listOf(1),events(nodesOnly))
        assertTrue(events(nodesOnly).isEmpty())
        nodes=listOf(node,node)
        assertEquals(Fault.FORMAT,api.pollAlerts(nodesOnly,0,now).fault)
        assertTrue(events(nodesOnly).isEmpty())
        nodes=listOf(node)
        assertEquals(listOf(0),events(nodesOnly))
        nodes=listOf(down.withFields("isDisabled" to JsonPrimitive(true)))
        assertTrue(events(nodesOnly).isEmpty())
        nodes=listOf(down)
        assertTrue(events(nodesOnly).isEmpty())
        assertTrue(offsets.isEmpty())
    }

    @Test fun perUserExpiryTransitionRenewalAndClockReversal()=runTest {
        val config=settings.copy(topics=setOf(AlertTopic.EXPIRY))
        fun expires(day:Long,status:String="ACTIVE") {
            users=listOf(user.withFields("expireAt" to JsonPrimitive(now.plus(day,DAYS).toString()),
                "status" to JsonPrimitive(status)))
        }
        expires(4)
        assertTrue(events(config).isEmpty())
        assertTrue(events(config,now.plus(1,DAYS).minusMillis(1)).isEmpty())
        assertEquals(listOf(1),events(config,now.plus(1,DAYS)))
        assertTrue(events(config,now.plus(3,DAYS)).isEmpty())
        assertEquals(listOf(2),events(config,now.plus(4,DAYS)))
        assertTrue(events(config,now.plus(3,DAYS)).isEmpty())
        assertTrue(events(config,now.plus(5,DAYS)).isEmpty())
        expires(12)
        assertTrue(events(config,now.plus(5,DAYS)).isEmpty())
        assertEquals(listOf(1),events(config,now.plus(10,DAYS)))
        expires(12,"EXPIRED")
        assertEquals(listOf(2),events(config,now.plus(11,DAYS)))
        assertTrue(events(config,now.plus(12,DAYS)).isEmpty())
        expires(13,"DISABLED")
        assertTrue(events(config,now.plus(12,DAYS)).isEmpty())
        expires(13)
        assertTrue(events(config,now.plus(12,DAYS)).isEmpty())
    }

    @Test fun limitedTrafficOnlyUsesCurrentCounterAndRearmsOnReset()=runTest {
        val config=settings.copy(topics=setOf(AlertTopic.TRAFFIC))
        fun usage(used:JsonPrimitive,limit:JsonPrimitive=JsonPrimitive(100L),reset:Instant?=null) {
            users=listOf(user.withFields("trafficLimitBytes" to limit,
                "lastTrafficResetAt" to (reset?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
                "userTraffic" to buildJsonObject {
                    put("usedTrafficBytes",used)
                    put("lifetimeUsedTrafficBytes",Long.MAX_VALUE)
                }))
        }
        usage(JsonPrimitive(79))
        assertTrue(events(config).isEmpty())
        for(invalid in listOf(JsonPrimitive("80"),JsonPrimitive(-1),JsonNull,JsonPrimitive(80.5))) {
            usage(invalid)
            assertTrue(events(config).isEmpty())
        }
        usage(JsonPrimitive(80))
        assertEquals(listOf(80),events(config))
        assertTrue(events(config).isEmpty())
        usage(JsonPrimitive(100))
        assertEquals(listOf(100),events(config))
        usage(JsonPrimitive(101),reset=now)
        assertEquals(listOf(100),events(config))
        assertTrue(events(config).isEmpty())
        usage(JsonPrimitive(0),reset=now.minus(1,DAYS))
        assertTrue(events(config).isEmpty())
        usage(JsonPrimitive(101),reset=now)
        assertTrue(events(config).isEmpty())
        usage(JsonPrimitive(0),reset=now)
        assertTrue(events(config).isEmpty())
        usage(JsonPrimitive(115),reset=now)
        assertEquals(listOf(100),events(config))
        usage(JsonPrimitive(1_000),JsonPrimitive(0L))
        assertTrue(events(config).isEmpty())
        assertTrue(events(config).isEmpty())
        usage(JsonPrimitive(0))
        assertTrue(events(config).isEmpty())
        usage(JsonPrimitive(91))
        assertEquals(listOf(80),events(config))
    }

    @Test fun thresholdsUseExactBytesWithoutOverflowOrRounding() {
        val levels=setOf(50,80,100)
        assertEquals(0,trafficLevel(Long.MAX_VALUE/2,Long.MAX_VALUE,levels))
        assertEquals(50,trafficLevel(Long.MAX_VALUE/2+1,Long.MAX_VALUE,levels))
        assertEquals(80,trafficLevel(Long.MAX_VALUE-1,Long.MAX_VALUE,levels))
        assertEquals(100,trafficLevel(Long.MAX_VALUE,Long.MAX_VALUE,levels))
        assertEquals(50,trafficLevel(80,101,levels))
        assertEquals(80,trafficLevel(81,101,levels))
    }

    @Test fun rotatingBudgetHandlesLargeShortAndFlakyPages()=runTest {
        users=(1..2043).map { user.withFields("id" to JsonPrimitive(9000000000L+it)) }
        val first=api.pollAlerts(usersOnly,0,now)
        assertFalse(first.usersComplete)
        assertEquals(ALERT_PAGES,offsets.size)
        assertEquals(ALERT_PAGE_SIZE*ALERT_PAGES,first.nextStart)
        failAt=first.nextStart+200
        val second=api.pollAlerts(usersOnly,first.nextStart,now)
        assertEquals(Fault.SERVER,second.fault)
        assertEquals(failAt,second.nextStart)
        assertFalse(second.usersComplete)
        failAt=null
        val third=api.pollAlerts(usersOnly,second.nextStart,now)
        serverPageSize=37
        val fourth=api.pollAlerts(usersOnly,third.nextStart,now)
        assertTrue(fourth.usersComplete)
        assertEquals(0,fourth.nextStart)
        assertEquals(users.map { it.text("id") },listOf(first,second,third,fourth)
            .flatMap { poll -> poll.samples.filter { it.topic==AlertTopic.EXPIRY }.map { it.id } })
        users=emptyList()
        val shrunk=api.pollAlerts(usersOnly,second.nextStart,now)
        assertFalse(shrunk.usersComplete)
        assertEquals(0,shrunk.nextStart)
    }

    @Test fun aSelectedSubsetStopsAtTheLastRelevantPageWithoutPerUserRequests()=runTest {
        users=(1..2043).map { user.withFields("id" to JsonPrimitive(it)) }
        val ids=setOf("1","35","149","182")
        val selected=usersOnly.copy(targets=AlertTargets(users=ids))
        val result=api.pollAlerts(selected,0,now)
        assertEquals(listOf(0,100),offsets)
        assertEquals(ids,result.samples.map { it.id }.toSet())
        assertTrue(result.usersComplete)
        assertEquals(0,result.nextStart)
        assertTrue(selected.resetSince(usersOnly).containsAll(AlertTopic.entries.filter { it.forUser }))
    }

    @Test fun errorsNeverFabricateTransitionsOrRetryInALoop()=runTest {
        nodeFault=Fault.MISSING
        val partial=api.pollAlerts(settings,0,now)
        assertEquals(Fault.MISSING,partial.fault)
        assertTrue(partial.samples.all { it.topic!=AlertTopic.NODES })
        offsets.clear()
        nodeFault=Fault.RATE_LIMIT
        assertEquals(Fault.RATE_LIMIT,api.pollAlerts(settings,0,now).fault)
        for(fault in listOf(Fault.UNAUTHORIZED,Fault.SESSION_EXPIRED,Fault.CERTIFICATE)) {
            nodeFault=fault
            assertEquals(fault,(runCatching { events(settings) }.exceptionOrNull() as Problem).fault)
        }
        assertTrue(offsets.isEmpty())
        nodeFault=Fault.FORBIDDEN
        val isolated=api.pollAlerts(settings,0,now)
        assertEquals(setOf(AlertSource.NODES),isolated.denied)
        assertTrue(isolated.usersComplete)
        assertFalse(isolated.contactFailed)
        assertEquals(listOf(0),offsets)
        offsets.clear()
        users=listOf(user,user)
        assertEquals(Fault.FORMAT,api.pollAlerts(usersOnly,0,now).fault)
        serverPageSize=0
        assertEquals(Fault.FORMAT,api.pollAlerts(usersOnly,0,now).fault)
        assertEquals(listOf(0,0),offsets)
        assertTrue(runCatching {
            api.pollAlerts(usersOnly,0,now) { throw CancellationException() }
        }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(0,0),offsets)
    }

    @Test fun deniedSecondPageStopsEvenIfAnEarlierRouteWasMalformed()=runTest {
        nodeFault=Fault.FORMAT
        users=(1..200).map { user.withFields("id" to JsonPrimitive(it)) }
        failAt=100
        pageFault=Fault.FORBIDDEN
        val error=runCatching { api.pollAlerts(settings,0,now) }.exceptionOrNull() as Problem
        assertEquals(Fault.FORBIDDEN,error.fault)
        assertTrue(error.fault.stopsMonitoring)
        assertEquals(listOf(0,100),offsets)
    }
}
