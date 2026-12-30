package dev.rw.console

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

// Real preferences, SQLite and coroutine cancellation in a private fixture.
// The Android scheduler and the panel are both replaced, including the clock.
@RunWith(AndroidJUnit4::class)
class NotificationLifecycleTest {
    private class Fixture(val context:Context):NotificationSystem,Gateway {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val posted=mutableListOf<Pair<AlertBatch,String>>()
        var granted=true
        var interactive=true
        var scheduled:Int?=null
        var time=Instant.parse("2026-12-01T10:00:00Z").toEpochMilli()
        val calls=AtomicInteger()
        val started=CompletableDeferred<Unit>()
        val finished=CompletableDeferred<Unit>()
        @Volatile var hold=false
        @Volatile var online=true
        @Volatile var failure:Fault?=null
        val nodeId="00000000-0000-4000-8000-000000000001"
        val options=AlertSettings(enabled=true,topics=setOf(AlertTopic.NODES),minutes=15)
        var manager=create()
        fun create()=PanelNotifications(context,scope,{this},{false},this) { error("Unexpected $it") }
        val preferences=context.getSharedPreferences("notifications",0)
        override fun now()=time
        override fun allowed()=granted
        override fun unlocked()=interactive
        override fun channels(russian:Boolean) {}
        override fun available(topics:Set<AlertTopic>)=topics
        override fun schedule(minutes:Int):Boolean { scheduled=minutes;return true }
        override fun stop() { scheduled=null }
        override fun dismiss(topic:AlertTopic) { posted.removeAll { it.first.topic==topic } }
        override fun post(batch:AlertBatch,action:String,days:Int,russian:Boolean) {
            posted.add(batch to action)
        }
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            check(method=="GET" && path=="nodes" && body==null)
            calls.incrementAndGet()
            failure?.let { throw Problem(it) }
            if(hold)try {
                started.complete(Unit)
                awaitCancellation()
            } finally { finished.complete(Unit) }
            return buildJsonArray {
                add(buildJsonObject {
                    put("name","Fixture node")
                    put("uuid",nodeId)
                    put("isConnected",online)
                    put("isDisabled",false)
                    put("isConnecting",false)
                })
            }
        }
        suspend fun idle() { while(manager.checking)delay(10) }
        suspend fun tick() {
            time+=900_000
            manager.check(scheduled=true)?.join()
            idle()
        }
        fun restore(stamp:String) {
            manager.detach()
            manager=create()
            manager.attach(stamp)
        }
    }

    private fun exercise(block:suspend Fixture.()->Unit) = runBlocking {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val id="notification-fixture-"+UUID.randomUUID()
        val dir=File(app.cacheDir,id).apply { check(mkdir()) }
        val context=object:ContextWrapper(app) {
            override fun getNoBackupFilesDir()=dir
            override fun getSharedPreferences(name:String,mode:Int)=app.getSharedPreferences(id,mode)
        }
        val fixture=Fixture(context)
        try {
            withContext(Dispatchers.Main.immediate) { withTimeout(15_000) { fixture.block() } }
        } finally {
            withContext(Dispatchers.Main.immediate) {
                fixture.manager.detach(forget=true)
                fixture.scope.cancel()
            }
            withTimeout(5_000) { while(File(dir,"notifications.db").exists())delay(10) }
            app.deleteSharedPreferences(id)
            dir.deleteRecursively()
        }
    }

    @Test fun deniedRevokedAndDisabledNeverPollOrAutoEnable()=exercise {
        granted=false
        manager.attach("first")
        manager.configure(options)
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
        assertEquals(0,calls.get())
        granted=true
        manager.refresh()
        assertFalse(manager.settings.enabled)
        manager.configure(options)
        idle()
        assertEquals(15,scheduled)
        assertEquals(1,calls.get())
        assertNull(manager.check(manual=true))
        manager.configure(options.copy(minutes=60))
        assertEquals(60,scheduled)
        granted=false
        tick()
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
        assertTrue(preferences.all.isEmpty())
        granted=true
        manager.refresh()
        assertEquals(1,calls.get())
        manager.configure(options)
        idle()
        manager.configure(options.copy(enabled=false))
        tick()
        assertEquals(2,calls.get())
        assertNull(scheduled)
        assertTrue(preferences.all.isEmpty())
    }

    @Test fun restartRetainsBaselineButNeverRestoresCredentialsOrAnOldPanel()=exercise {
        manager.attach("first")
        manager.configure(options)
        idle()
        assertTrue(posted.isEmpty())
        restore("first")
        assertEquals(options,manager.settings)
        assertEquals(1,calls.get())
        interactive=false
        online=false
        tick()
        assertEquals(1,calls.get())
        interactive=true
        failure=Fault.NETWORK
        tick()
        assertEquals(Fault.NETWORK,manager.fault)
        assertTrue(posted.isEmpty())
        failure=null
        tick()
        val (message,action)=posted.single()
        assertEquals(mapOf(1 to 1),message.counts)
        assertEquals(nodeId,message.singleId)
        assertFalse(preferences.all.toString().contains(nodeId))
        restore("first")
        tick()
        assertEquals(1,posted.size)
        assertNull(manager.consume(UUID.randomUUID().toString()))
        assertEquals(AlertTarget(AlertTopic.NODES,null),manager.consume(action))
        assertNull(manager.consume(action))
        online=true
        tick()
        val restored=posted.single()
        assertEquals(mapOf(0 to 1),restored.first.counts)
        assertEquals(AlertTarget(AlertTopic.NODES,nodeId),manager.consume(restored.second))
        online=false
        tick()
        val stale=posted.single().second
        restore("second")
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
        assertTrue(posted.isEmpty())
        assertTrue(preferences.all.isEmpty())
        manager.configure(options)
        idle()
        assertNull(manager.consume(stale))
        assertTrue(posted.isEmpty())
    }

    @Test fun categoryOffResetsItsBaselineAndTransientLoginDiesWithItsOwner()=exercise {
        manager.attach(null)
        manager.configure(options)
        idle()
        manager.configure(options.copy(topics=emptySet()))
        assertNull(scheduled)
        online=false
        tick()
        assertEquals(1,calls.get())
        manager.configure(options)
        idle()
        assertTrue(posted.isEmpty())
        online=true
        tick()
        assertEquals(1,posted.size)
        assertTrue(preferences.all.isEmpty())
        assertFalse(File(context.noBackupFilesDir,"notifications.db").exists())
        manager.detach()
        assertTrue(posted.isEmpty())
        assertNull(scheduled)
    }

    @Test fun logoutCancelsInFlightReadsAndForgetsSchedulingAndHistory()=exercise {
        manager.attach("first")
        manager.configure(options)
        idle()
        time+=900_000
        hold=true
        val pending=checkNotNull(manager.check(scheduled=true))
        started.await()
        assertNull(manager.check(scheduled=true))
        manager.detach(forget=true)
        finished.await()
        pending.join()
        assertTrue(pending.isCancelled)
        assertTrue(preferences.all.isEmpty())
        assertNull(scheduled)
        assertTrue(posted.isEmpty())
        restore("first")
        assertFalse(manager.settings.enabled)
    }

    @Test fun coldStartDoesNotTrustALeftoverJobOrRemovedPermission()=exercise {
        manager.attach("first")
        manager.configure(options)
        idle()
        manager.detach()
        scheduled=15
        manager=create()
        manager.signedOut(stored=true)
        assertNull(scheduled)
        assertTrue(preferences.contains("owner"))
        assertEquals(1,calls.get())
        granted=false
        manager.signedOut(stored=true)
        assertTrue(preferences.all.isEmpty())
        granted=true
        manager.attach("first")
        assertFalse(manager.settings.enabled)
        assertEquals(1,calls.get())
    }

    @Test fun interruptedBatchRollsBackTheCursorAndMarksTogether()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"checkpoint.db")
            fun batch(level:Int,offset:Int)=AlertPoll((1..800).map {
                AlertSample(AlertTopic.TRAFFIC,it.toString(),AlertMark(level))
            },offset,false,null)
            NotificationHistory(file,"first").use { history ->
                assertTrue(history.record(batch(0,80)) {}.isEmpty())
                var checks=0
                assertThrows(CancellationException::class.java) {
                    history.record(batch(80,160)) { if(++checks==600)throw CancellationException() }
                }
            }
            NotificationHistory(file,"first").use { history ->
                assertEquals(80,history.offset())
                val message=history.record(batch(80,160)) {}.single()
                assertEquals(mapOf(80 to 800),message.counts)
                assertNull(message.singleId)
                assertTrue(history.record(batch(80,160)) {}.isEmpty())
            }
            NotificationHistory(file,"second").use { history ->
                assertEquals(0,history.offset())
                assertTrue(history.record(batch(100,80)) {}.isEmpty())
            }
        }
    }
}
