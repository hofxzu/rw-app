package dev.rw.console

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.time.LocalDate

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
        val attempts=mutableListOf<AlertBatch>()
        var publish:(AlertBatch)->Boolean={ true }
        var onAvailable:(()->Unit)?=null
        var blocked=emptySet<AlertTopic>()
        val dismissed=mutableSetOf<AlertTopic>()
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
        @Volatile var forbidden=emptySet<String>()
        var connectivity:AlertNetwork?=AlertNetwork(10,true)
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
        override fun network()=connectivity
        override fun ready()=firstUnlock
        override fun allowed()=granted
        override fun unlocked()=interactive
        override fun channels(russian:Boolean) {}
        override fun available(topics:Set<AlertTopic>):Set<AlertTopic> {
            onAvailable?.invoke()
            return topics-blocked
        }
        override fun schedule(minutes:Int):Boolean { scheduled=minutes;return true }
        override fun stop() { scheduled=null }
        override fun dismiss(topic:AlertTopic) {
            dismissed+=topic
            posted.removeAll { it.first.topic==topic }
        }
        override fun post(batch:AlertBatch,days:Int,russian:Boolean):Boolean {
            check(batch.singleId==null)
            attempts+=batch
            if(!publish(batch))return false
            posted.add(batch to batch.action)
            return true
        }
        override suspend fun exchange(method:String,path:String,query:Map<String,String>,body:JsonElement?):JsonElement {
            check(method=="GET" && body==null)
            calls.incrementAndGet()
            failure?.let { throw Problem(it) }
            if(path in forbidden)throw Problem(Fault.FORBIDDEN)
            if(path=="users") {
                check(query==UserFilter(desc=false).query(ALERT_PAGE_SIZE))
                return buildJsonObject {
                    put("total",1)
                    put("users",buildJsonArray {
                        add(buildJsonObject {
                            put("id",42)
                            put("username","fixture")
                            put("status","ACTIVE")
                            put("expireAt","2030-01-01T00:00:00Z")
                            put("trafficLimitBytes",100)
                            put("userTraffic",buildJsonObject { put("usedTrafficBytes",if(online)0 else 90) })
                        })
                    })
                }
            }
            check(path=="nodes" && query.isEmpty())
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
        suspend fun idle() { while(manager.checking || manager.loadingTargets)delay(10) }
        suspend fun erased() { while(envelope.exists() || database.exists())delay(10) }
        suspend fun pending()=withContext(Dispatchers.IO) {
            SQLiteDatabase.openDatabase(database.path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM pending",null).use { rows ->
                    check(rows.moveToFirst())
                    rows.getInt(0)
                }
            }
        }
        suspend fun tick() {
            time+=900_000
            manager.check(scheduled=true)?.join()
            idle()
        }
        suspend fun enable(topics:Set<AlertTopic> = options.topics) {
            manager.attach(account)
            manager.configure(account,options.copy(enabled=false,topics=topics))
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

    @Test fun panelOutagesNeedAStableDeviceNetworkAndTwoSeparateJobs()=exercise {
        enable(setOf(AlertTopic.NODES,AlertTopic.PANEL))
        assertTrue(posted.isEmpty())
        failure=Fault.SERVER
        tick()
        assertTrue(posted.isEmpty())
        val before=calls.get()
        connectivity=null
        tick()
        assertTrue(manager.unverifiedNetwork)
        assertEquals(before,calls.get())
        connectivity=AlertNetwork(10,false)
        failure=Fault.TIMEOUT
        repeat(2) { tick() }
        assertTrue(posted.isEmpty())
        connectivity=AlertNetwork(11,true)
        tick()
        assertTrue(posted.isEmpty())
        restart()
        failure=Fault.NETWORK
        tick()
        assertEquals(AlertTopic.PANEL,posted.single().first.topic)
        assertEquals(mapOf(1 to 1),posted.single().first.counts)
        assertNull(manager.check(manual=true))
        val failed=calls.get()
        tick()
        assertEquals(failed,calls.get()) // durable backoff without another scheduled job
        failure=null
        tick()
        assertEquals(mapOf(0 to 1),posted.last().first.counts)
        tick()
        assertEquals(2,attempts.size)
        assertTrue(posted.all { it.first.topic==AlertTopic.PANEL })
        online=false
        tick()
        assertEquals(AlertTopic.NODES,posted.last().first.topic)
    }

    @Test fun blockedNodeChannelKeepsApprovedDiagnosticsActive()=exercise {
        blocked=setOf(AlertTopic.NODES)
        enable(setOf(AlertTopic.NODES,AlertTopic.PANEL))
        assertTrue(posted.isEmpty())
        assertEquals(15,scheduled)
        assertEquals(1,calls.get())
        online=false
        failure=Fault.NETWORK
        tick()
        assertTrue(posted.isEmpty())
        tick()
        val (down,downAction)=posted.single()
        assertEquals(AlertTopic.PANEL,down.topic)
        assertEquals(mapOf(1 to 1),down.counts)
        assertTrue(attempts.none { it.topic==AlertTopic.NODES })
        failure=null
        time+=2_000_000
        manager.check(scheduled=true)?.join()
        idle()
        val (back,backAction)=posted.last()
        assertEquals(AlertTopic.PANEL,back.topic)
        assertEquals(mapOf(0 to 1),back.counts)
        assertNotEquals(downAction,backAction)
        assertEquals(2,posted.size)
        assertTrue(attempts.none { it.topic==AlertTopic.NODES })
        assertTrue(calls.get()>=4)
    }

    @Test fun oneForbiddenRouteDoesNotDisableTheTokenOrSpamDiagnostics()=exercise {
        enable(setOf(AlertTopic.ACCESS,AlertTopic.NODES,AlertTopic.TRAFFIC,AlertTopic.PANEL))
        forbidden=setOf("nodes")
        online=false
        tick()
        assertTrue(manager.settings.enabled)
        assertEquals(setOf(AlertSource.NODES),manager.denied)
        assertEquals(setOf(AlertTopic.TRAFFIC,AlertTopic.ACCESS),posted.map { it.first.topic }.toSet())
        val partial=calls.get()
        restart()
        tick()
        assertEquals(partial+1,calls.get())
        assertEquals(2,posted.size)
        time+=120_000L
        manager.check(manual=true)?.join()
        assertEquals(partial+3,calls.get())
        assertEquals(2,posted.size)
        forbidden=emptySet()
        time+=120_000L
        manager.check(manual=true)?.join()
        assertTrue(manager.denied.isEmpty())
        assertEquals(2,attempts.size) // first successful observation after re-enabling is silent
        assertEquals(AlertTopic.TRAFFIC,posted.single().first.topic)
        // A restarted process has no attached UI session until the screen reopens.
        assertNull(manager.history(account))
        manager.attach(account)
        assertEquals(2,checkNotNull(manager.history(account)).size)
        online=true
        tick()
        assertEquals(AlertTopic.NODES,posted.last().first.topic)
        assertEquals(mapOf(0 to 1),posted.last().first.counts)
    }

    @Test fun failedScopeWarningStaysQueuedOnlyWhileAccessIsDenied()=exercise {
        enable(setOf(AlertTopic.ACCESS,AlertTopic.NODES,AlertTopic.TRAFFIC))
        forbidden=setOf("users")
        publish={false}
        tick()
        assertEquals(AlertTopic.ACCESS,attempts.single().topic)
        assertEquals(1,pending())
        tick()
        assertEquals(2,attempts.size)
        assertEquals(attempts.first().action,attempts.last().action)
        assertTrue(attempts.last().retry)
        publish={true}
        forbidden=emptySet()
        time+=120_000L
        manager.check(manual=true)?.join()
        assertTrue(manager.denied.isEmpty())
        assertEquals(0,pending())
        assertTrue(posted.isEmpty())
        assertTrue(checkNotNull(manager.history(account)).isEmpty())
        forbidden=setOf("users")
        tick()
        assertEquals(AlertTopic.ACCESS,posted.single().first.topic)
        assertNotEquals(attempts.first().action,posted.single().second)
    }

    @Test fun addingAForbiddenSourceAfterConsentReportsOnceAndKeepsTheOldRead()=exercise {
        enable(setOf(AlertTopic.ACCESS,AlertTopic.NODES))
        val next=manager.settings.copy(topics=manager.settings.topics+AlertTopic.TRAFFIC)
        forbidden=setOf("users")
        manager.configure(account,next,confirmReads=true)
        tick()
        assertEquals(AlertTopic.ACCESS,posted.single().first.topic)
        time+=120_000L
        manager.check(manual=true)?.join()
        assertEquals(1,posted.size)
        online=false
        tick()
        assertEquals(AlertTopic.NODES,posted.last().first.topic)
        assertTrue(manager.settings.enabled)
    }

    @Test fun failedVerificationKeepsTheDraftButRemovingTheTokenNeverBroadensAFilter()=exercise {
        val draft=options.copy(enabled=false,targets=AlertTargets(nodes=setOf(nodeId)))
        manager.attach(account)
        manager.configure(account,draft)
        connectivity=null
        manager.enable(account,secondary,true)
        idle()
        assertTrue(manager.unverifiedNetwork)
        assertEquals(draft,manager.settings)
        assertEquals(0,calls.get())
        assertFalse(envelope.exists())
        connectivity=AlertNetwork(11,true)
        manager.enable(account,secondary,true)
        idle()
        assertEquals(draft.copy(enabled=true),manager.settings)
        manager.disable()
        erased()
        assertEquals(AlertTargets(),manager.settings.targets)
        assertFalse(AlertTopic.NODES in manager.settings.topics)
    }

    @Test fun terminalTokenEventsAreOptInOneShotAndBoundToTheProfile()=exercise {
        for((reason,level) in listOf(Fault.UNAUTHORIZED to 401,Fault.FORBIDDEN to 403,Fault.SESSION_EXPIRED to 2)) {
            failure=null
            enable(setOf(AlertTopic.ACCESS,AlertTopic.NODES))
            failure=reason
            tick()
            erased()
            assertFalse(manager.settings.enabled)
            assertNull(scheduled)
            val (notice,action)=posted.single()
            assertEquals(AlertTopic.ACCESS,notice.topic)
            assertEquals(mapOf(level to 1),notice.counts)
            val before=calls.get()
            restart()
            tick()
            assertEquals(before,calls.get())
            assertEquals(1,posted.size)
            assertNull(manager.consume(account,action))
            manager.attach(account)
            assertEquals(AlertTarget(AlertTopic.ACCESS,null),manager.consume(account,action))
            assertNull(manager.consume(account,action))
            assertTrue(posted.isEmpty())
        }
    }

    @Test fun encryptedSelectionIsRestoredBeforeAColdReadAndCannotCrossProfiles()=exercise {
        val other=UUID(0,7).toString()
        val targets=AlertTargets(nodes=setOf(other),users=setOf("9007199254740991"))
        val selected=options.copy(targets=targets)
        manager.attach(account)
        manager.configure(account,selected.copy(enabled=false))
        manager.enable(account,secondary,true)
        idle()
        val cipher=checkNotNull(preferences.getString("targets",null))
        for(value in listOf(other,"9007199254740991",nodeId,address,secondary))
            assertFalse(preferences.all.toString().contains(value))
        val owner=checkNotNull(preferences.getString("owner",null))
        val wrong=AlertBinding(owner,accountFor("https://another.example/").stamp(owner))
        assertThrows(Exception::class.java) { vault.openTargets(wrong,cipher) }
        restart()
        online=false
        tick()
        assertEquals(selected,manager.settings)
        assertTrue(posted.isEmpty())
        manager.attach(account)
        manager.configure(account,options.copy(targets=AlertTargets(nodes=setOf(nodeId))))
        idle()
        tick()
        assertTrue(posted.isEmpty())
        online=true
        tick()
        assertEquals(1,posted.size)
        check(preferences.edit().putString("targets","invalid-fixture").commit())
        val before=calls.get()
        restart()
        tick()
        erased()
        assertEquals(before,calls.get())
        assertFalse(manager.settings.enabled)
        assertEquals(Fault.STORAGE,manager.fault)
    }

    @Test fun coldStartDisableBeforeRestoreDropsBothTargetedTopicGroups()=exercise {
        val other=UUID(0,7).toString()
        val targets=AlertTargets(nodes=setOf(other),users=setOf("42"))
        val selected=options.copy(topics=setOf(AlertTopic.NODES,AlertTopic.TRAFFIC,AlertTopic.PANEL),targets=targets)
        manager.attach(account)
        manager.configure(account,selected.copy(enabled=false))
        manager.enable(account,secondary,true)
        idle()
        assertNotNull(preferences.getString("targets",null))
        restart()
        assertTrue(manager.loadingTargets)
        assertEquals(AlertTargets(),manager.settings.targets)
        manager.disable()
        assertEquals(AlertTargets(),manager.settings.targets)
        assertEquals(setOf(AlertTopic.PANEL),manager.settings.topics)
        assertFalse(manager.loadingTargets)
        erased()
        assertFalse(AlertTopic.NODES in manager.settings.topics)
        assertFalse(AlertTopic.TRAFFIC in manager.settings.topics)
    }

    @Test fun restoredKnownFiltersAreStillHonoredWhenDisabling()=exercise {
        val other=UUID(0,7).toString()
        val selected=options.copy(
            topics=setOf(AlertTopic.NODES,AlertTopic.TRAFFIC,AlertTopic.PANEL),
            targets=AlertTargets(nodes=setOf(other))
        )
        manager.attach(account)
        manager.configure(account,selected.copy(enabled=false))
        manager.enable(account,secondary,true)
        idle()
        restart()
        idle()
        assertFalse(manager.loadingTargets)
        assertEquals(selected,manager.settings)
        manager.disable()
        assertEquals(AlertTargets(),manager.settings.targets)
        assertEquals(setOf(AlertTopic.TRAFFIC,AlertTopic.PANEL),manager.settings.topics)
        erased()
    }

    @Test fun twentyByteNodeTrafficMarkMigratesAndStoresResetDay()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"legacy-node.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            val node="00000000-0000-4000-8000-000000000002"
            val hash=MessageDigest.getInstance("SHA-256")
            hash.update(keys,0,32)
            val key=Base64.getEncoder().encodeToString(hash.digest("node_traffic/$node".encodeToByteArray()))
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(keys,32,32,"AES"))
            cipher.updateAAD(key.encodeToByteArray())
            val mark=cipher.iv+cipher.doFinal(ByteBuffer.allocate(20).putInt(80)
                .putLong(LocalDate.of(2028,3,1).toEpochDay()).putLong(90).array())
            SQLiteDatabase.openOrCreateDatabase(file,null).use { db ->
                db.execSQL("CREATE TABLE progress(owner TEXT, start INTEGER, users INTEGER, nodes INTEGER)")
                db.execSQL("CREATE TABLE marks(id TEXT PRIMARY KEY, topic TEXT, mark BLOB, scan INTEGER)")
                db.execSQL("INSERT INTO progress VALUES('fixture',0,1,1)")
                db.execSQL("INSERT INTO marks VALUES(?, 'node_traffic', ?, 1)",arrayOf<Any>(key,mark))
            }
            val at=Instant.parse("2028-03-05T10:00:00Z").toEpochMilli()
            val row=buildJsonObject {
                put("uuid",node);put("name","Fixture");put("isConnected",true);put("isDisabled",false)
                put("isConnecting",false);put("usersOnline",1);put("xrayUptime",1200)
                put("isTrafficTrackingActive",true);put("trafficUsedBytes",90);put("trafficLimitBytes",100)
                put("trafficResetDay",20);put("lastStatusChange","2028-01-01T00:00:00Z")
            }
            val settings=AlertSettings(enabled=true,topics=setOf(AlertTopic.NODE_TRAFFIC))
            val sample=row.nodeSamples(settings,Instant.ofEpochMilli(at)).single()
            NotificationHistory(file,"fixture",keys).use { history ->
                assertTrue(history.record(AlertPoll(listOf(sample),0,true,null),now=at) {}.isEmpty())
                // The next scan reads the extended mark and must not re-arm.
                assertTrue(history.record(AlertPoll(listOf(sample),0,true,null),now=at+1) {}.isEmpty())
            }
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
                val blob=db.rawQuery("SELECT mark FROM marks WHERE topic='node_traffic'",null).use {
                    check(it.moveToFirst());it.getBlob(0)
                }
                val decrypt=Cipher.getInstance("AES/GCM/NoPadding")
                decrypt.init(Cipher.DECRYPT_MODE,SecretKeySpec(keys,32,32,"AES"),GCMParameterSpec(128,blob,0,12))
                decrypt.updateAAD(key.encodeToByteArray())
                val stored=ByteBuffer.wrap(decrypt.doFinal(blob,12,blob.size-12))
                assertEquals(24,stored.remaining())
                assertEquals(80,stored.int)
                assertEquals(LocalDate.of(2028,2,1).toEpochDay(),stored.long)
                assertEquals(90L,stored.long)
                assertEquals(20,stored.int)
            }
            assertTrue(SQLiteDatabase.deleteDatabase(file))
        }
    }

    @Test fun legacyPreferencesPreserveOnlyTheChosenTopicsAndExistingBaseline()=exercise {
        enable(setOf(AlertTopic.NODES,AlertTopic.TRAFFIC))
        check(preferences.edit().remove("consent").remove("nodePercentages").remove("billingDays").remove("onlineLimit")
            .remove("targets").remove("failures").remove("denied").remove("oversized").remove("unverified").commit())
        restart()
        assertEquals(options.copy(topics=setOf(AlertTopic.NODES,AlertTopic.TRAFFIC)),manager.settings)
        online=false
        tick()
        assertEquals(setOf(AlertTopic.NODES,AlertTopic.TRAFFIC),posted.map { it.first.topic }.toSet())
        assertEquals(4,calls.get())
        manager.attach(account)
        val next=manager.settings.copy(topics=manager.settings.topics+AlertTopic.BILLING)
        assertEquals(setOf(AlertSource.BILLING),manager.additionalReads(next))
        manager.configure(account,next)
        assertFalse(AlertTopic.BILLING in manager.settings.topics)
        manager.configure(account,next,confirmReads=true)
        assertTrue(AlertTopic.BILLING in manager.settings.topics)
        assertTrue(manager.additionalReads(next).isEmpty())
    }

    @Test fun aTwelveByteMarkAndCursorFromTheOriginalDatabaseAreMigratedInPlace()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"legacy.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            val hash=MessageDigest.getInstance("SHA-256")
            hash.update(keys,0,32)
            val key=Base64.getEncoder().encodeToString(hash.digest("node_status/$nodeId".encodeToByteArray()))
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(keys,32,32,"AES"))
            cipher.updateAAD(key.encodeToByteArray())
            val mark=cipher.iv+cipher.doFinal(ByteBuffer.allocate(12).putInt(0).putLong(0).array())
            SQLiteDatabase.openOrCreateDatabase(file,null).use { db ->
                db.execSQL("CREATE TABLE progress(owner TEXT, start INTEGER, users INTEGER, nodes INTEGER)")
                db.execSQL("CREATE TABLE marks(id TEXT PRIMARY KEY, topic TEXT, mark BLOB, scan INTEGER)")
                db.execSQL("INSERT INTO progress VALUES('fixture',300,1,2)")
                db.execSQL("INSERT INTO marks VALUES(?, 'node_status', ?, 1)",arrayOf<Any>(key,mark))
            }
            NotificationHistory(file,"fixture",keys).use { history ->
                assertEquals(300,history.offset())
                val down=AlertSample(AlertTopic.NODES,nodeId,AlertMark(1))
                val event=history.record(AlertPoll(listOf(down),300,false,null)) {}.single()
                assertEquals(mapOf(1 to 1),event.counts)
                assertTrue(history.recent(time).isEmpty())
            }
            assertTrue(SQLiteDatabase.deleteDatabase(file))
        }
    }

    @Test fun historyContainsOnlySuccessfulDeliveriesAndClearingNeverRearmsTheRules()=exercise {
        enable()
        online=false
        publish={false}
        tick()
        assertTrue(checkNotNull(manager.history(account)).isEmpty())
        publish={true}
        tick()
        val expected=listOf(DeliveredAlert(time,AlertTopic.NODES,mapOf(1 to 1)))
        assertEquals(expected,manager.history(account))
        tick()
        restart()
        assertNull(manager.history(account))
        manager.attach(account)
        assertEquals(expected,manager.history(account))
        interactive=false
        assertNull(manager.history(account,clear=true))
        interactive=true
        assertEquals(expected,manager.history(account))
        assertTrue(checkNotNull(manager.history(account,clear=true)).isEmpty())
        tick()
        assertEquals(1,posted.size)
        assertTrue(checkNotNull(manager.history(account)).isEmpty())
        online=true
        tick()
        assertEquals(listOf(DeliveredAlert(time,AlertTopic.NODES,mapOf(0 to 1))),manager.history(account))
        manager.disable()
        assertNull(manager.history(account))
        erased()
    }

    @Test fun fullDeviceSnapshotsAndDeliveryReceiptsAreTransactionalBoundedAndPrivate()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"history.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            val secretDevice="synthetic-device-code"
            val pages=DevicePages(AlertTargets())
            pages.append(buildJsonObject {
                put("total",1)
                put("devices",buildJsonArray { add(buildJsonObject {
                    put("userId",9007199254740991L);put("hwid",secretDevice)
                    put("createdAt","2026-11-01T10:00:00Z");put("updatedAt","2026-12-01T09:00:00Z")
                }) })
            })
            val full=pages.snapshot()
            val one=AlertPoll(emptyList(),0,true,null,devices=full)
            val empty=one.copy(devices=AlertDevices(emptyMap()))
            val partial=one.copy(devices=null,usersComplete=false,fault=Fault.TIMEOUT)
            NotificationHistory(file,"one",keys).use { history ->
                assertTrue(history.record(one,now=time) {}.isEmpty())
                repeat(3) { assertTrue(history.record(partial,now=time) {}.isEmpty()) }
                assertTrue(history.record(one,now=time) {}.isEmpty())
                assertTrue(history.record(empty,now=time) {}.isEmpty())
                assertThrows(CancellationException::class.java) {
                    history.record(one,now=time) { throw CancellationException() }
                }
                val event=history.record(one,now=time) {}.single()
                assertEquals(AlertTopic.NEW_DEVICE,event.topic)
                assertEquals("9007199254740991",event.singleId)
                assertTrue(history.recent(time).isEmpty())
                val posted=mapOf(event.topic to event.action)
                repeat(2) { assertTrue(history.record(one,posted,time) {}.isEmpty()) }
                assertEquals(listOf(DeliveredAlert(time,event.topic,mapOf(1 to 1))),history.recent(time))
                history.forget(setOf(AlertTopic.NEW_DEVICE))
                assertTrue(history.record(one,now=time) {}.isEmpty())
                assertEquals(1,history.recent(time+ALERT_RETENTION_MS-1).size)
                assertTrue(history.recent(time+ALERT_RETENTION_MS).isEmpty())
                var receipts=emptyMap<AlertTopic,String>()
                for(i in 0..ALERT_HISTORY_LIMIT+2) {
                    val sample=AlertSample(AlertTopic.NODES,nodeId,AlertMark(i%2))
                    val next=one.copy(samples=listOf(sample),devices=null)
                    receipts=history.record(next,receipts,time+i) {}.associate { it.topic to it.action }
                }
                val entries=history.recent(time+ALERT_HISTORY_LIMIT+2)
                assertEquals(ALERT_HISTORY_LIMIT,entries.size)
                assertTrue(entries.zipWithNext().all { it.first.at>it.second.at })
            }
            val stored=file.readBytes().decodeToString()
            for(value in listOf(secretDevice,"9007199254740991",nodeId,full.owners.keys.single()))
                assertFalse(stored.contains(value))
            NotificationHistory(file,"two",keys).use { history ->
                assertTrue(history.recent(time).isEmpty())
                assertTrue(history.record(one,now=time) {}.isEmpty())
            }
            assertTrue(SQLiteDatabase.deleteDatabase(file))
        }
    }

    @Test fun historyKeepsRecordsFromBeforeAClockRollback()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"rollback.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            val baseline=AlertPoll(listOf(AlertSample(AlertTopic.NODES,nodeId,AlertMark(0))),0,true,null)
            val event=AlertPoll(listOf(AlertSample(AlertTopic.NODES,nodeId,AlertMark(1))),0,true,null)
            val batch=NotificationHistory(file,"rollback",keys).use { history ->
                assertTrue(history.record(baseline,now=time) {}.isEmpty())
                history.record(event,now=time) {}.single()
            }
            assertTrue(NotificationHistory.acknowledge(file,"rollback",batch,keys,time))
            NotificationHistory(file,"rollback",keys).use { history ->
                val entry=listOf(DeliveredAlert(time,AlertTopic.NODES,mapOf(1 to 1)))
                assertEquals(entry,history.recent(time))
                assertEquals(entry,history.recent(time-60_000L))
                assertEquals(entry,history.recent(time))
            }
            assertTrue(SQLiteDatabase.deleteDatabase(file))
        }
    }

    @Test fun savedReceiptIsArchivedOnceBeforeForgetAndClearedHistoryStaysCleared()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"receipts.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            fun node(level:Int)=AlertPoll(listOf(AlertSample(AlertTopic.NODES,nodeId,AlertMark(level))),0,true,null)
            NotificationHistory(file,"receipts",keys).use { history ->
                history.record(node(0),now=time) {}
                val batch=history.record(node(1),now=time) {}.single()
                val posted=mapOf(AlertTopic.NODES to batch.action)
                // A failed SQL acknowledgement leaves pending; reset or a
                // partial 403 then forgets that state before record() runs.
                history.forget(setOf(AlertTopic.NODES),posted,time)
                history.forget(setOf(AlertTopic.NODES),posted,time)
                assertTrue(history.record(node(1),posted,time) {}.isEmpty())
                assertEquals(listOf(DeliveredAlert(time,AlertTopic.NODES,mapOf(1 to 1))),history.recent(time))
                // Undelivered pending is discarded, never archived.
                history.record(node(0),now=time) {}
                val unsent=history.record(node(1),now=time) {}.single()
                history.forget(setOf(AlertTopic.NODES),emptyMap(),time)
                assertTrue(history.record(node(1),mapOf(AlertTopic.NODES to unsent.action),time) {}.isEmpty())
                assertEquals(1,history.recent(time).size)
                // Explicitly cleared history is not restored by a stale receipt.
                val usage=AlertPoll(listOf(AlertSample(AlertTopic.TRAFFIC,"42",AlertMark(0))),0,false,null)
                val reached=AlertPoll(listOf(AlertSample(AlertTopic.TRAFFIC,"42",AlertMark(80))),0,false,null)
                history.record(usage,now=time) {}
                val traffic=history.record(reached,now=time) {}.single()
                val receipt=mapOf(AlertTopic.TRAFFIC to traffic.action)
                history.clearDelivered(receipt)
                history.forget(setOf(AlertTopic.TRAFFIC),receipt,time)
                assertTrue(history.record(reached,receipt,time) {}.isEmpty())
                assertTrue(history.recent(time).isEmpty())
            }
            assertTrue(SQLiteDatabase.deleteDatabase(file))
        }
    }

    @Test fun resetSettingsAfterFailedAcknowledgementArchivesDeliveredNotificationOnce()=exercise {
        online=false
        enable(setOf(AlertTopic.NODES,AlertTopic.EXPIRY))
        assertTrue(posted.isEmpty())
        online=true
        publish={false}
        tick()
        val batch=attempts.single()
        assertEquals(AlertTopic.NODES,batch.topic)
        assertEquals(mapOf(0 to 1),batch.counts)
        assertEquals(1,pending())
        // notify() succeeded and the receipt was saved, but SQL acknowledgement failed.
        publish={true}
        check(post(batch,options.days,false))
        check(preferences.edit().putString(batch.topic.channel,batch.action).commit())
        assertEquals(1,pending())
        posted.clear()
        restart()
        manager.attach(account)
        // A settings reset dismisses NODES before the next scan reconciles history.
        manager.configure(account,manager.settings.copy(topics=setOf(AlertTopic.EXPIRY)))
        assertFalse(AlertTopic.NODES in manager.settings.topics)
        assertEquals(batch.action,preferences.getString("dismissed."+AlertTopic.NODES.channel,null))
        tick()
        assertEquals(0,pending())
        val delivered=checkNotNull(manager.history(account))
        assertEquals(1,delivered.size)
        assertEquals(AlertTopic.NODES,delivered.single().topic)
        assertEquals(mapOf(0 to 1),delivered.single().counts)
        tick()
        assertEquals(0,pending())
        assertEquals(delivered,manager.history(account))
        // A later delivery uses a fresh receipt and does not replace this record.
        manager.configure(account,manager.settings.copy(topics=manager.settings.topics+AlertTopic.NODES))
        tick()
        online=false
        publish={true}
        tick()
        val fresh=posted.single()
        assertEquals(AlertTopic.NODES,fresh.first.topic)
        assertNotEquals(batch.action,fresh.second)
        assertEquals(2,checkNotNull(manager.history(account)).size)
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
            publish={false}
            online=!online
            tick()
            assertEquals(1,pending())
            publish={true}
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

    @Test fun interruptedStopCancelsJobAndAllTopicsBeforeAnyNewScan()=exercise {
        enable()
        online=false
        tick()
        assertNotNull(scheduled)
        assertTrue(posted.isNotEmpty())
        val owner=preferences.getString("owner",null)
        val stamp=preferences.getString("stamp",null)
        // Simulate process death at the boundary between the durable stop and OS cleanup.
        check(preferences.edit().clear().putString("owner",owner).putString("stamp",stamp)
            .putString("stopped",Fault.FORBIDDEN.name).commit())
        val before=calls.get()
        repeat(2) {
            dismissed.clear()
            restart()
            assertNull(scheduled)
            assertTrue(posted.isEmpty())
            assertEquals(AlertTopic.entries.toSet(),dismissed)
            erased()
            manager.attach(account)
            assertEquals(Fault.FORBIDDEN,manager.fault)
            assertFalse(manager.settings.enabled)
            assertEquals(before,calls.get())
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
        publish={false}
        online=false
        tick()
        assertEquals(1,pending())
        manager.configure(account,options.copy(topics=emptySet()))
        assertNull(scheduled)
        publish={true}
        tick()
        assertEquals(2,calls.get())
        restart()
        manager.attach(account)
        manager.configure(account,options)
        idle()
        assertEquals(0,pending())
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
        publish={false}
        online=false
        tick()
        assertEquals(1,pending())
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
        assertEquals(2,calls.get())
        assertEquals(Fault.STORAGE,manager.fault)
        assertFalse(manager.settings.enabled)
        assertNull(scheduled)
    }

    @Test fun cancellationAfterCommitReplaysTheAggregateOnceAfterRestart()=exercise {
        enable()
        assertEquals(0,pending())
        online=false
        time+=900_000
        val scan=checkNotNull(manager.check(scheduled=true))
        // The next channel check runs on Main after the SQL transaction commits.
        onAvailable={scan.cancel()}
        scan.join()
        onAvailable=null
        assertTrue(scan.isCancelled)
        assertTrue(attempts.isEmpty())
        assertEquals(1,pending())
        assertFalse(preferences.contains(AlertTopic.NODES.channel))
        restart()
        tick()
        val (message,action)=posted.single()
        assertTrue(message.retry)
        assertEquals(mapOf(1 to 1),message.counts)
        assertEquals(0,pending())
        manager.attach(account)
        assertEquals(AlertTarget(AlertTopic.NODES,null),manager.consume(account,action))
        restart()
        tick()
        assertEquals(1,attempts.size)
    }

    @Test fun skippedAndFailedPostsKeepTheSameReceiptUntilSuccessfulDelivery()=exercise {
        enable()
        online=false
        publish={false}
        tick()
        val first=attempts.single()
        assertFalse(first.retry)
        assertFalse(manager.hasTap(first.action))
        assertEquals(1,pending())
        publish={throw IllegalStateException("Fixture notification service unavailable")}
        tick()
        assertTrue(manager.settings.enabled)
        assertEquals(1,pending())
        assertTrue(posted.isEmpty())
        assertFalse(preferences.contains(AlertTopic.NODES.channel))
        restart()
        blocked=setOf(AlertTopic.NODES)
        tick()
        assertEquals(2,attempts.size)
        assertEquals(1,pending())
        blocked=emptySet()
        publish={true}
        failure=Fault.NETWORK
        tick()
        assertEquals(Fault.NETWORK,manager.fault)
        assertEquals(first.action,posted.single().second)
        assertTrue(attempts.all { it.action==first.action && it.counts==mapOf(1 to 1) })
        assertTrue(manager.hasTap(first.action))
        assertEquals(0,pending())
        failure=null
        restart()
        tick()
        assertEquals(3,attempts.size)
    }

    @Test fun oneFailedTopicDoesNotBlockOrReplayASuccessfulTopic()=exercise {
        enable(setOf(AlertTopic.NODES,AlertTopic.TRAFFIC))
        assertTrue(attempts.isEmpty())
        publish={it.topic!=AlertTopic.NODES}
        online=false
        tick()
        assertEquals(AlertTopic.TRAFFIC,posted.single().first.topic)
        assertEquals(1,pending())
        restart()
        publish={true}
        tick()
        assertEquals(listOf(AlertTopic.TRAFFIC,AlertTopic.NODES),posted.map { it.first.topic })
        assertEquals(0,pending())
        tick()
        assertEquals(3,attempts.size)
    }

    @Test fun failedReplacementLeavesThePreviousTapIntact()=exercise {
        enable()
        online=false
        tick()
        val first=posted.single().second
        publish={false}
        online=true
        tick()
        val replacement=attempts.last().action
        assertNotEquals(first,replacement)
        assertFalse(manager.hasTap(replacement))
        assertEquals(AlertTarget(AlertTopic.NODES,nodeId),manager.consume(account,first))
        publish={true}
        tick()
        assertEquals(replacement,posted.single().second)
        assertNull(manager.consume(account,first))
        assertEquals(AlertTarget(AlertTopic.NODES,null),manager.consume(account,replacement))
    }

    @Test fun consumingATapBeforeSqlRecoveryDoesNotRequeueTheDeliveredAlert()=exercise {
        enable()
        online=false
        publish={false}
        tick()
        val batch=attempts.single()
        // Recreate the state after notify() and the tap commit but before the SQL acknowledgement.
        publish={true}
        check(post(batch,options.days,false))
        check(preferences.edit().putString(batch.topic.channel,batch.action).commit())
        assertEquals(1,pending())
        restart()
        manager.attach(account)
        assertEquals(AlertTarget(batch.topic,null),manager.consume(account,batch.action))
        restart()
        assertFalse(manager.hasTap(batch.action))
        tick()
        assertEquals(0,pending())
        assertEquals(2,attempts.size)
        assertTrue(posted.isEmpty())
        assertTrue(preferences.all.values.none { it==batch.action })
    }

    @Test fun cancellationAfterFirstPostAcknowledgesOnlyTheSuccessfulTopic()=exercise {
        enable(setOf(AlertTopic.NODES,AlertTopic.TRAFFIC))
        online=false
        time+=900_000
        val scan=checkNotNull(manager.check(scheduled=true))
        publish={scan.cancel();true}
        scan.join()
        assertTrue(scan.isCancelled)
        assertEquals(AlertTopic.NODES,posted.single().first.topic)
        assertEquals(1,pending())
        restart()
        publish={true}
        tick()
        assertEquals(listOf(AlertTopic.NODES,AlertTopic.TRAFFIC),posted.map { it.first.topic })
        assertTrue(posted.last().first.retry)
        assertEquals(0,pending())
        tick()
        assertEquals(2,attempts.size)
    }

    @Test fun logoutDisableAndPanelChangesDiscardUndeliveredCounts()=exercise {
        repeat(3) { reason ->
            enable()
            publish={false}
            online=!online
            tick()
            assertEquals(1,pending())
            when(reason) {
                0 -> manager.detach(forget=true)
                1 -> manager.disable()
                else -> manager.select(accountFor("https://another.example/"))
            }
            erased()
            assertNull(scheduled)
            assertTrue(preferences.all.isEmpty())
            restart()
            publish={true}
            enable()
            tick()
            assertTrue(posted.isEmpty())
            assertEquals(0,pending())
        }
    }

    @Test fun partialScansKeepIndependentTopicsAndLateAcknowledgementsCannotEraseNewCounts()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"partial.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            val nodes=AlertTopic.NODES
            val traffic=AlertTopic.TRAFFIC
            fun node(level:Int)=AlertSample(nodes,nodeId,AlertMark(level))
            fun usage(level:Int)=AlertSample(traffic,"42",AlertMark(level))
            val partial=AlertPoll(listOf(node(1),usage(80)),100,false,Fault.SERVER)
            val baseline=partial.copy(samples=listOf(node(0),usage(0)),nextStart=0,fault=null)
            fun record(poll:AlertPoll,owner:String="first")=NotificationHistory(file,owner,keys).use { history ->
                history.record(poll) {}.associateBy { it.topic }
            }
            assertTrue(record(baseline).isEmpty())
            val first=record(partial)
            val outage=first.getValue(nodes)
            val threshold=first.getValue(traffic)
            assertEquals(nodeId,outage.singleId)
            assertEquals("42",threshold.singleId)
            assertTrue(NotificationHistory.acknowledge(file,"first",threshold,keys))
            assertFalse(NotificationHistory.acknowledge(file,"first",threshold,keys))
            val retry=record(partial.copy(samples=emptyList())).values.single()
            assertEquals(outage.action,retry.action)
            assertEquals(mapOf(1 to 1),retry.counts)
            assertNull(retry.singleId)
            val merged=record(partial.copy(samples=listOf(node(0)))).values.single()
            assertNotEquals(outage.action,merged.action)
            assertEquals(mapOf(1 to 1,0 to 1),merged.counts)
            assertNull(merged.singleId)
            assertFalse(NotificationHistory.acknowledge(file,"first",outage,keys))
            assertFalse(NotificationHistory.acknowledge(file,"other",merged,keys))
            assertEquals(merged.action,record(partial.copy(samples=emptyList())).values.single().action)
            assertTrue(record(baseline,"second").isEmpty())
            assertFalse(NotificationHistory.acknowledge(file,"first",merged,keys))
            assertEquals(2,record(partial,"second").size)
            assertTrue(SQLiteDatabase.deleteDatabase(file))
            assertFalse(NotificationHistory.acknowledge(file,"second",outage,keys))
            assertFalse(file.exists())
        }
    }

    @Test fun interruptedBatchRollsBackTheCursorMarksAndPendingCountsTogether()=exercise {
        withContext(Dispatchers.IO) {
            val file=File(context.noBackupFilesDir,"checkpoint.db")
            val keys=ByteArray(AlertSecrets.KEY_BYTES) { it.toByte() }
            fun batch(level:Int,offset:Int)=AlertPoll((1..800).map {
                AlertSample(AlertTopic.TRAFFIC,it.toString(),AlertMark(level))
            },offset,false,null)
            NotificationHistory(file,"first",keys).use { history ->
                var checkpoints=0
                assertTrue(history.record(batch(0,80)) { checkpoints++ }.isEmpty())
                var checks=0
                assertThrows(CancellationException::class.java) {
                    history.record(batch(80,160)) { if(++checks==checkpoints)throw CancellationException() }
                }
            }
            NotificationHistory(file,"first",keys).use { history ->
                assertEquals(80,history.offset())
                val message=history.record(batch(80,160)) {}.single()
                assertEquals(mapOf(80 to 800),message.counts)
                assertNull(message.singleId)
                // Simulate process death after the successful tap was saved but before SQL deletion.
                val receipt=mapOf(message.topic to message.action)
                assertTrue(history.record(batch(80,160),receipt) {}.isEmpty())
                assertTrue(history.record(batch(80,160)) {}.isEmpty())
            }
            NotificationHistory(file,"second",keys).use { history ->
                assertEquals(0,history.offset())
                assertTrue(history.record(batch(100,80)) {}.isEmpty())
            }
        }
    }
}
