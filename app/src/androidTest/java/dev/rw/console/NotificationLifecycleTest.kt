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
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal fun notificationToken(id:Long):String {
    val uuid=UUID(0,id)
    val payload="""{"uuid":"$uuid","username":null,"role":"API","iat":1000,"exp":4102444800}"""
    val part=Base64.getUrlEncoder().withoutPadding().encodeToString(payload.encodeToByteArray())
    return "fixture.$part.synthetic"
}

// Real Keystore, noBackup envelope, preferences and SQLite in an isolated
// fixture. Only the clock, Android scheduler, permission and panel are fakes.
@RunWith(AndroidJUnit4::class)
class NotificationLifecycleTest {
    private class Fixture(val context:Context,val suffix:String):NotificationSystem,Gateway {
        private var scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val posted=mutableListOf<Pair<AlertBatch,String>>()
        var granted=true
        var interactive=true
        var firstUnlock=true
        var scheduled:Int?=null
        var time=Instant.parse("2026-12-01T10:00:00Z").toEpochMilli()
        val calls=AtomicInteger()
        val started=CompletableDeferred<Unit>()
        val finished=CompletableDeferred<Unit>()
        val resume=CompletableDeferred<Unit>()
        @Volatile var hold=false
        @Volatile var online=true
        @Volatile var failure:Fault?=null
        val nodeId="00000000-0000-4000-8000-000000000001"
        val options=AlertSettings(enabled=true,topics=setOf(AlertTopic.NODES),minutes=15)
        val address="https://panel.example/"
        val primary=notificationToken(1)
        val secondary=notificationToken(2)
        val account=accountFor(address)
        fun accountFor(origin:String)=checkNotNull(AlertAccount.from(Profile.create(origin,primary)))
        val preferences=context.getSharedPreferences("notifications",0)
        val envelope=File(context.noBackupFilesDir,"notifications.v1")
        val database=File(context.noBackupFilesDir,"notifications.db")
        val vault get()=NotificationVault(context,suffix)
        lateinit var manager:PanelNotifications
        fun restart() {
            scope.cancel()
            scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
            // No attach(), Activity, main token or restored UI permission.
            manager=PanelNotifications(context,this,vault,scope) { key ->
                check(key.profile.token==secondary && key.profile.origin.toString()==address)
                this
            }
        }
        fun close() {
            manager.detach(forget=true)
            scope.cancel()
        }
        override fun now()=time
        override fun ready()=firstUnlock
        override fun allowed()=granted
        override fun unlocked()=interactive
        override fun channels(russian:Boolean) {}
        override fun available(topics:Set<AlertTopic>)=topics
        override fun schedule(minutes:Int):Boolean { scheduled=minutes;return true }
        override fun stop() { scheduled=null }
        override fun dismiss(topic:AlertTopic) { posted.removeAll { it.first.topic==topic } }
        override fun post(batch:AlertBatch,action:String,days:Int,russian:Boolean) {
            check(batch.singleId==null)
            posted.add(batch to action)
        }
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            check(method=="GET" && path=="nodes" && body==null)
            calls.incrementAndGet()
            failure?.let { throw Problem(it) }
            if(hold)try {
                started.complete(Unit)
                resume.await()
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
        suspend fun erased() { while(envelope.exists() || database.exists())delay(10) }
        suspend fun tick() {
            time+=900_000
            manager.check(scheduled=true)?.join()
            idle()
        }
        suspend fun enable() {
            manager.attach(account)
            manager.configure(account,options.copy(enabled=false))
            manager.enable(account,secondary,true)
            idle()
        }
    }

    private fun exercise(block:suspend Fixture.()->Unit) = runBlocking {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val id="notification-fixture-"+UUID.randomUUID()
        val dir=File(app.cacheDir,id).apply { check(mkdir()) }
        val context=object:ContextWrapper(app) {
            override fun getNoBackupFilesDir()=dir
            override fun getSharedPreferences(name:String,mode:Int)=app.getSharedPreferences(id+name,mode)
        }
        val fixture=Fixture(context,id)
        try {
            withContext(Dispatchers.Main.immediate) {
                fixture.restart()
                withTimeout(30_000) { fixture.block() }
            }
        } finally {
            withContext(Dispatchers.Main.immediate) { fixture.close() }
            withTimeout(5_000) { fixture.erased() }
            app.deleteSharedPreferences(id+"notifications")
            app.deleteSharedPreferences(id+"appearance")
            dir.deleteRecursively()
        }
    }

    @Test fun deniedRevokedAndDisabledNeverPollOrAutoEnable()=exercise {
        granted=false
        enable()
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
        assertEquals(0,calls.get())
        granted=true
        manager.refresh()
        manager.configure(account,options) // the switch alone is not consent
        assertFalse(manager.settings.enabled)
        enable()
        assertEquals(15,scheduled)
        assertEquals(1,calls.get())
        assertNull(manager.check(manual=true))
        manager.configure(account,options.copy(minutes=60))
        assertEquals(60,scheduled)
        granted=false
        tick()
        erased()
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
        assertTrue(preferences.all.isEmpty())
        granted=true
        manager.refresh()
        assertEquals(1,calls.get())
        enable()
        manager.disable()
        tick()
        erased()
        assertEquals(2,calls.get())
        assertNull(scheduled)
        assertTrue(preferences.all.isEmpty())
    }

    @Test fun invalidUnconfirmedAndForbiddenKeysNeverCreateAnActiveMonitor()=exercise {
        manager.attach(account)
        manager.configure(account,options.copy(enabled=false))
        manager.enable(account,primary,true)
        assertEquals(Fault.TOKEN,manager.fault)
        manager.enable(account,secondary,false)
        manager.enable(account,"invalid",true)
        assertFalse(manager.settings.enabled)
        assertEquals(0,calls.get())
        failure=Fault.FORBIDDEN
        manager.enable(account,secondary,true)
        idle()
        assertEquals(1,calls.get())
        assertFalse(envelope.exists())
        assertNull(scheduled)
        restart()
        manager.attach(account)
        assertEquals(Fault.FORBIDDEN,manager.fault)
        failure=null
        tick()
        assertEquals(1,calls.get())
        enable()
        assertTrue(manager.settings.enabled)
    }

    @Test fun coldAndRelockedScansUseOnlyTheSecondaryKeyAndKeepTheBaseline()=exercise {
        enable()
        assertTrue(posted.isEmpty())
        manager.detach()
        restart()
        assertEquals(options,manager.settings)
        assertEquals(1,calls.get())
        firstUnlock=false
        interactive=false
        online=false
        tick()
        assertEquals(1,calls.get())
        firstUnlock=true
        failure=Fault.NETWORK
        tick()
        assertEquals(2,calls.get())
        assertEquals(Fault.NETWORK,manager.fault)
        assertTrue(posted.isEmpty())
        failure=null
        tick()
        val (message,action)=posted.single()
        assertEquals(mapOf(1 to 1),message.counts)
        assertNull(manager.consume(account,action))
        restart()
        tick()
        assertEquals(1,posted.size)
        interactive=true
        assertNull(manager.consume(account,action))
        manager.attach(account)
        assertNull(manager.consume(account,UUID.randomUUID().toString()))
        assertEquals(AlertTarget(AlertTopic.NODES,null),manager.consume(account,action))
        assertNull(manager.consume(account,action))
        online=true
        tick()
        val restored=posted.single()
        assertEquals(mapOf(0 to 1),restored.first.counts)
        assertEquals(AlertTarget(AlertTopic.NODES,nodeId),manager.consume(account,restored.second))
    }

    @Test fun changedPanelForgetsTheKeyHistoryAndPendingDestinationBeforeSignIn()=exercise {
        enable()
        online=false
        tick()
        val stale=posted.single().second
        restart()
        assertFalse(manager.select(accountFor("https://another.example/")))
        erased()
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
        assertTrue(posted.isEmpty())
        assertTrue(preferences.all.isEmpty())
        enable()
        assertNull(manager.consume(account,stale))
        assertTrue(posted.isEmpty())
    }

    @Test fun anotherUiSessionCannotReuseARecordIdOrControlTheNewSession()=exercise {
        enable()
        online=false
        tick()
        val action=posted.single().second
        val samePanel=accountFor(address)
        manager.attach(samePanel)
        assertFalse(manager.owns(account))
        assertTrue(manager.owns(samePanel))
        assertNull(manager.consume(account,action))
        assertEquals(AlertTarget(AlertTopic.NODES,null),manager.consume(samePanel,action))
        val other=checkNotNull(AlertAccount.from(Profile.create(address,notificationToken(3))))
        manager.attach(other)
        assertFalse(manager.owns(samePanel))
        val before=calls.get()
        manager.configure(samePanel,options.copy(enabled=false))
        manager.enable(samePanel,secondary,true)
        idle()
        assertEquals(before,calls.get())
        assertEquals(AlertSettings(),manager.settings)
        assertFalse(manager.settings.enabled)
        erased()
        assertNull(scheduled)
    }

    @Test fun permissionLostWhileAwaitingResponseCannotCommitOrPost()=exercise {
        enable()
        time+=900_000
        hold=true
        online=false
        val job=checkNotNull(manager.check(scheduled=true))
        started.await()
        granted=false
        resume.complete(Unit)
        job.join()
        erased()
        assertFalse(manager.settings.enabled)
        assertTrue(posted.isEmpty())
        assertTrue(preferences.all.isEmpty())
        assertNull(scheduled)
    }

    @Test fun revokedKeysStopUntilManualReconfigurationAndNeverResumeOnRestart()=exercise {
        for(problem in listOf(Fault.UNAUTHORIZED,Fault.FORBIDDEN,Fault.SESSION_EXPIRED)) {
            enable()
            val before=calls.get()
            failure=problem
            tick()
            erased()
            assertFalse(manager.settings.enabled)
            assertNull(scheduled)
            failure=null
            restart()
            manager.attach(account)
            assertEquals(problem,manager.fault)
            tick()
            assertEquals(before+1,calls.get())
            assertTrue(posted.isEmpty())
        }
    }

    @Test fun backgroundRemovalAndRevokedPermissionSurviveProcessDeath()=exercise {
        enable()
        granted=false
        restart()
        tick()
        erased()
        assertTrue(preferences.all.isEmpty())
        assertNull(scheduled)
        granted=true
        manager.refresh()
        assertFalse(manager.settings.enabled)
        enable()
        vault.delete()
        restart()
        tick()
        assertFalse(manager.settings.enabled)
        assertEquals(Fault.STORAGE,manager.fault)
        assertNull(scheduled)
        assertEquals(2,calls.get())
    }

    @Test fun categoryOffResetsItsBaselineEvenAcrossProcessDeath()=exercise {
        enable()
        manager.configure(account,options.copy(topics=emptySet()))
        assertNull(scheduled)
        online=false
        tick()
        assertEquals(1,calls.get())
        restart()
        manager.attach(account)
        manager.configure(account,options)
        idle()
        assertTrue(posted.isEmpty())
        online=true
        tick()
        assertEquals(1,posted.size)
        manager.configure(account,options.copy(enabled=false))
        erased()
        assertTrue(posted.isEmpty())
        assertNull(scheduled)
    }

    @Test fun logoutCancelsInFlightReadsAndForgetsSchedulingAndHistory()=exercise {
        enable()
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
        erased()
        restart()
        assertFalse(manager.settings.enabled)
    }

    @Test fun leavingDuringVerificationCannotCommitAnOldTokenAfterANewLogin()=exercise {
        manager.attach(account)
        manager.configure(account,options.copy(enabled=false))
        hold=true
        manager.enable(account,secondary,true)
        started.await()
        assertTrue(manager.provisioning)
        assertFalse(manager.settings.enabled)
        manager.detach()
        manager.attach(accountFor("https://another.example/"))
        finished.await()
        tick()
        assertFalse(manager.settings.enabled)
        assertFalse(envelope.exists())
        assertTrue(preferences.all.isEmpty())
        assertNull(scheduled)
    }

    @Test fun noPlainIdentifiersAndCorruptOrSwappedCiphertextNeverAuthorizesReads()=exercise {
        enable()
        val forbidden=listOf(address,"panel.example",primary,secondary,nodeId,"Fixture node")
        val stored=listOf(preferences.all.toString(),envelope.readBytes().decodeToString(),
            database.readBytes().decodeToString())
        assertTrue(stored.all { text -> forbidden.none { it in text } })
        val owner=checkNotNull(preferences.getString("owner",null))
        val wrong=AlertBinding(owner,accountFor("https://another.example/").stamp(owner))
        assertThrows(Exception::class.java) { vault.load(wrong).close() }
        val bytes=envelope.readBytes()
        bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
        envelope.writeBytes(bytes)
        restart()
        tick()
        erased()
        assertEquals(1,calls.get())
        assertEquals(Fault.STORAGE,manager.fault)
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
    }

    @Test fun interruptedBatchRollsBackTheCursorAndMarksTogether()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"checkpoint.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            fun batch(level:Int,offset:Int)=AlertPoll((1..800).map {
                AlertSample(AlertTopic.TRAFFIC,it.toString(),AlertMark(level))
            },offset,false,null)
            NotificationHistory(file,"first",keys).use { history ->
                assertTrue(history.record(batch(0,80)) {}.isEmpty())
                var checks=0
                assertThrows(CancellationException::class.java) {
                    history.record(batch(80,160)) { if(++checks==600)throw CancellationException() }
                }
            }
            NotificationHistory(file,"first",keys).use { history ->
                assertEquals(80,history.offset())
                val message=history.record(batch(80,160)) {}.single()
                assertEquals(mapOf(80 to 800),message.counts)
                assertNull(message.singleId)
                assertTrue(history.record(batch(80,160)) {}.isEmpty())
            }
            NotificationHistory(file,"second",keys).use { history ->
                assertEquals(0,history.offset())
                assertTrue(history.record(batch(100,80)) {}.isEmpty())
            }
        }
    }
}
