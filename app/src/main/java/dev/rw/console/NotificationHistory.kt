package dev.rw.console

import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal const val ALERT_HISTORY_LIMIT=100
internal const val ALERT_RETENTION_MS=30L*24*60*60*1000
private const val MARK_LIMIT=50_000
internal data class DeliveredAlert(val at:Long,val topic:AlertTopic,val counts:Map<Int,Int>)

// Accessed only on the serial disk dispatcher. Public progress consists of a
// random generation, offset and scan counters. No raw entity IDs or dates.
internal class NotificationHistory private constructor(private val db:SQLiteDatabase,keys:ByteArray):Closeable {
    private val hash=MessageDigest.getInstance("SHA-256")
    private val salt=keys.copyOfRange(0,32)
    private val secret=SecretKeySpec(keys,32,32,"AES")
    private val cipher=Cipher.getInstance("AES/GCM/NoPadding")

    constructor(file:File,scope:String,keys:ByteArray):this(SQLiteDatabase.openOrCreateDatabase(file,null),keys) {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS progress(owner TEXT, start INTEGER, users INTEGER, nodes INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS marks(id TEXT PRIMARY KEY, topic TEXT, mark BLOB, scan INTEGER)")
            db.execSQL("CREATE INDEX IF NOT EXISTS marks_by_scan ON marks(topic,scan)")
            db.execSQL("CREATE TABLE IF NOT EXISTS pending(topic TEXT PRIMARY KEY, action TEXT NOT NULL, counts BLOB NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS delivered(action TEXT PRIMARY KEY, detail BLOB NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS devices(id INTEGER PRIMARY KEY, snapshot BLOB NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS billing(scan INTEGER NOT NULL)")
            val matches=db.rawQuery("SELECT owner FROM progress",null).use { it.moveToFirst() && it.getString(0)==scope }
            if(!matches) {
                db.execSQL("DELETE FROM delivered")
                db.execSQL("DELETE FROM devices")
                db.execSQL("DELETE FROM billing")
                db.execSQL("DELETE FROM pending")
                db.execSQL("DELETE FROM marks")
                db.execSQL("DELETE FROM progress")
                db.execSQL("INSERT INTO progress VALUES(?,0,1,1)",arrayOf(scope))
            }
            db.execSQL("INSERT INTO billing SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM billing)")
        } catch(e:Exception) {
            db.close()
            throw e
        }
    }

    fun offset():Int = db.rawQuery("SELECT start FROM progress",null).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    fun forget(
        topics:Set<AlertTopic>, posted:Map<AlertTopic,String?> = emptyMap(),
        receiptAt:Long = System.currentTimeMillis()
    ) {
        if(topics.isEmpty())return
        db.beginTransaction()
        try {
            reconcile(topics,posted,receiptAt)
            if(topics.containsAll(AlertTopic.entries.filter { it.forUser }))db.execSQL("UPDATE progress SET start=0")
            if(AlertTopic.NEW_DEVICE in topics)db.execSQL("DELETE FROM devices")
            topics.forEach {
                db.delete("pending","topic=?",arrayOf(it.channel))
                db.delete("marks","topic=?",arrayOf(it.channel))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // A saved delivery receipt must reach the history before reset or denial
    // forgets its pending row. Repeated reconciliation archives the action once.
    private fun reconcile(topics:Set<AlertTopic>, posted:Map<AlertTopic,String?>, receiptAt:Long) {
        if(posted.isEmpty())return
        val matches=mutableListOf<AlertBatch>()
        db.rawQuery("SELECT topic,action,counts FROM pending",null).use { rows ->
            while(rows.moveToNext()) {
                val topic=AlertTopic.entries.first { it.channel==rows.getString(0) }
                if(topic !in topics)continue
                val action=rows.getString(1)
                if(posted[topic]!=action)continue
                val data=unseal("pending/${topic.channel}/$action",rows.getBlob(2))
                matches+=AlertBatch(topic,counts(data),null,action,retry=true)
            }
        }
        matches.forEach { batch ->
            archive(batch,receiptAt)
            db.delete("pending","topic=? AND action=?",arrayOf(batch.topic.channel,batch.action))
        }
    }

    private fun key(sample:AlertSample):String {
        hash.update(salt)
        val source="${sample.topic.channel}/${sample.id}"
        return Base64.getEncoder().encodeToString(hash.digest(source.encodeToByteArray()))
    }

    private fun seal(id:String,plain:ByteBuffer):ByteArray {
        cipher.init(Cipher.ENCRYPT_MODE,secret)
        cipher.updateAAD(id.encodeToByteArray())
        check(cipher.iv.size==12)
        return cipher.iv+cipher.doFinal(plain.array())
    }

    private fun unseal(id:String,blob:ByteArray):ByteBuffer {
        cipher.init(Cipher.DECRYPT_MODE,secret,GCMParameterSpec(128,blob,0,12))
        cipher.updateAAD(id.encodeToByteArray())
        return ByteBuffer.wrap(cipher.doFinal(blob,12,blob.size-12))
    }

    // Bound SQLite parameters and cursor windows independently of panel size.
    private fun read(ids:Set<String>):Map<String,AlertMark> = buildMap {
        val parameters=ids.joinToString(",") { "?" }
        db.rawQuery("SELECT id,mark FROM marks WHERE id IN ($parameters)",ids.toTypedArray()).use {
            while(it.moveToNext()) {
                val id=it.getString(0)
                val mark=unseal(id,it.getBlob(1))
                require(mark.remaining()==12 || mark.remaining()==20 || mark.remaining()==24)
                val level=mark.int
                val period=mark.long
                val value=if(mark.hasRemaining())mark.long else 0
                val resetDay=if(mark.hasRemaining())mark.int else 0
                require(resetDay in 0..31)
                put(id,AlertMark(level,period,value,resetDay))
            }
        }
    }

    private fun counts(data:ByteBuffer):Map<Int,Int> = buildMap {
        require(data.remaining() in 8..128 && data.remaining()%8==0)
        while(data.hasRemaining()) {
            val level=data.int
            val count=data.int
            require(count>0 && put(level,count)==null)
        }
    }

    private fun archive(batch:AlertBatch,at:Long) {
        val name=batch.topic.channel.encodeToByteArray()
        val data=ByteBuffer.allocate(12+name.size+batch.counts.size*8).putLong(at).putInt(name.size).put(name)
        batch.counts.forEach { (level,count) -> data.putInt(level).putInt(count) }
        db.execSQL("INSERT OR IGNORE INTO delivered VALUES(?,?)",
            arrayOf<Any>(batch.action,seal("delivered/"+batch.action,data)))
        db.execSQL("DELETE FROM delivered WHERE rowid IN (SELECT rowid FROM delivered ORDER BY rowid DESC LIMIT -1 OFFSET $ALERT_HISTORY_LIMIT)")
    }

    fun recent(now:Long):List<DeliveredAlert> = buildList {
        val expired=mutableListOf<String>()
        db.rawQuery("SELECT action,detail FROM delivered ORDER BY rowid DESC",null).use { rows ->
            while(rows.moveToNext()) {
                val action=rows.getString(0)
                val data=unseal("delivered/$action",rows.getBlob(1))
                val at=data.long
                if(at<=now-ALERT_RETENTION_MS) {
                    expired+=action
                    continue
                }
                val length=data.int
                require(length in 1..64)
                val name=ByteArray(length).also { data.get(it) }.decodeToString()
                val topic=AlertTopic.entries.single { it.channel==name }
                add(DeliveredAlert(at,topic,counts(data)))
            }
        }
        expired.forEach { db.delete("delivered","action=?",arrayOf(it)) }
    }

    // Clearing the log must not re-arm any rule or lose an unsent batch.
    fun clearDelivered(posted:Map<AlertTopic,String?>) {
        db.beginTransaction()
        try {
            posted.forEach { (topic,action) ->
                if(action!=null)db.delete("pending","topic=? AND action=?",arrayOf(topic.channel,action))
            }
            db.execSQL("DELETE FROM delivered")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // At most one aggregate per topic. Retried notifications open a list:
    // singleId is only ever held in memory during the original scan.
    private fun pending(posted:Map<AlertTopic,String?>,receiptAt:Long):MutableMap<AlertTopic,AlertBatch> {
        val batches=mutableMapOf<AlertTopic,AlertBatch>()
        db.rawQuery("SELECT topic,action,counts FROM pending",null).use { rows ->
            while(rows.moveToNext()) {
                val topic=AlertTopic.entries.first { it.channel==rows.getString(0) }
                val action=rows.getString(1)
                require(uuidPattern.matches(action))
                val data=unseal("pending/${topic.channel}/$action",rows.getBlob(2))
                batches[topic]=AlertBatch(topic,counts(data),null,action,retry=true)
            }
        }
        // A successful post can survive process death just before its SQL acknowledgement.
        for(batch in batches.values.toList())if(posted[batch.topic]==batch.action) {
            archive(batch,receiptAt)
            db.delete("pending","topic=? AND action=?",arrayOf(batch.topic.channel,batch.action))
            batches.remove(batch.topic)
        }
        return batches
    }

    private fun enqueue(batch:AlertBatch) {
        val counts=ByteBuffer.allocate(batch.counts.size*8)
        batch.counts.forEach { (level,count) -> counts.putInt(level).putInt(count) }
        val sealed=seal("pending/${batch.topic.channel}/${batch.action}",counts)
        db.execSQL("INSERT OR REPLACE INTO pending VALUES(?,?,?)",
            arrayOf<Any>(batch.topic.channel,batch.action,sealed))
    }

    private fun compareDevices(snapshot:AlertDevices,onAdded:(String)->Unit) {
        val previous=db.rawQuery("SELECT snapshot FROM devices WHERE id=1",null).use { rows ->
            if(!rows.moveToFirst())null else {
                val data=unseal("devices",rows.getBlob(0))
                require(data.remaining()%32==0 && data.remaining()<=ALERT_DEVICE_LIMIT*32)
                buildSet<String> {
                    val bytes=ByteArray(32)
                    while(data.hasRemaining()) {
                        data.get(bytes)
                        add(Base64.getEncoder().encodeToString(bytes))
                    }
                }
            }
        }
        snapshot.additions(previous).forEach(onAdded)
        if(previous==snapshot.owners.keys)return
        val next=ByteBuffer.allocate(snapshot.owners.size*32)
        for(key in snapshot.owners.keys)next.put(Base64.getDecoder().decode(key))
        db.execSQL("INSERT OR REPLACE INTO devices VALUES(1,?)",arrayOf<Any>(seal("devices",next)))
    }

    fun record(
        poll:AlertPoll,posted:Map<AlertTopic,String?> = emptyMap(),now:Long=System.currentTimeMillis(),
        receiptAt:Long=now,accessDenied:Boolean=poll.denied.isNotEmpty(),checkActive:()->Unit
    ):List<AlertBatch> {
        db.beginTransaction()
        try {
            val batches=pending(posted,receiptAt)
            // A failed access warning is obsolete once the last denied
            // route is restored. Reconcile successful receipts first.
            if(!accessDenied && batches.remove(AlertTopic.ACCESS)!=null)
                db.delete("pending","topic=?",arrayOf(AlertTopic.ACCESS.channel))
            recent(now)
            val changes=mutableMapOf<AlertTopic,AlertChanges>()
            fun add(topic:AlertTopic,level:Int,id:String) {
                changes.getOrPut(topic) { AlertChanges(topic,batches[topic]) }.add(level,id)
            }
            val (users,nodes)=db.rawQuery("SELECT users,nodes FROM progress",null).use {
                check(it.moveToFirst())
                it.getLong(0) to it.getLong(1)
            }
            val billing=db.rawQuery("SELECT scan FROM billing",null).use {
                check(it.moveToFirst())
                it.getLong(0)
            }
            // After diagnostics have their own baseline, the first denial
            // on a newly selected endpoint should be reported once too.
            val accessReady=poll.denied.isNotEmpty() && db.rawQuery(
                "SELECT 1 FROM marks WHERE topic=? LIMIT 1",arrayOf(AlertTopic.ACCESS.channel)
            ).use { it.moveToFirst() }
            val nodeSnapshot=AlertSource.NODES in poll.succeeded || poll.samples.any { it.topic.source==AlertSource.NODES }
            val billingSnapshot=AlertSource.BILLING in poll.succeeded
            for(chunk in poll.samples.asSequence().chunked(400)) {
                checkActive()
                val batch=chunk.associateBy(::key)
                val marks=read(batch.keys)
                for((id,sample) in batch) {
                    checkActive()
                    val previous=marks[id] ?: if(accessReady && sample.topic==AlertTopic.ACCESS && sample.mark?.level==1)
                        AlertMark(0) else null
                    val next=sample.updated(previous)
                    val scan=when(sample.topic.source) {
                        AlertSource.NODES -> nodes
                        AlertSource.BILLING -> billing
                        else -> users
                    }
                    if(next==null) {
                        if(previous!=null)db.delete("marks","id=?",arrayOf(id))
                    } else if(previous==next) {
                        db.execSQL("UPDATE marks SET scan=? WHERE id=?",arrayOf<Any>(scan,id))
                    } else {
                        val mark=if(next.resetDay==0)
                            ByteBuffer.allocate(20).putInt(next.level).putLong(next.period).putLong(next.value)
                        else ByteBuffer.allocate(24).putInt(next.level).putLong(next.period)
                            .putLong(next.value).putInt(next.resetDay)
                        db.execSQL("INSERT OR REPLACE INTO marks VALUES(?,?,?,?)",
                            arrayOf<Any>(id,sample.topic.channel,seal(id,mark),scan))
                    }
                    sample.crossing(previous)?.let { level -> add(sample.topic,level,sample.id) }
                }
            }
            poll.devices?.let { snapshot ->
                compareDevices(snapshot) { id -> add(AlertTopic.NEW_DEVICE,1,id) }
            }
            // Keep a full extra scan for records missed during concurrent list edits.
            // A successful user page says nothing about HWID, billing or nodes.
            val touched=poll.samples.mapTo(mutableSetOf()) { it.topic }
            for(topic in AlertTopic.entries) {
                val complete=when(topic.source) {
                    AlertSource.NODES -> nodes.takeIf { nodeSnapshot }
                    AlertSource.BILLING -> billing.takeIf { billingSnapshot }
                    AlertSource.USERS -> users.takeIf { poll.usersComplete }
                    else -> null
                }
                if(complete!=null)db.delete("marks","topic=? AND scan<?",
                    arrayOf(topic.channel,(complete-1).toString()))
                if(topic in touched)db.execSQL("DELETE FROM marks WHERE rowid IN "+
                    "(SELECT rowid FROM marks WHERE topic=? ORDER BY scan DESC,rowid DESC LIMIT -1 OFFSET $MARK_LIMIT)",
                    arrayOf(topic.channel))
            }
            if(billingSnapshot)db.execSQL("UPDATE billing SET scan=scan+1")
            db.execSQL("UPDATE progress SET start=?, users=?, nodes=?",
                arrayOf(poll.nextStart.toLong(),if(poll.usersComplete)users+1 else users,if(nodeSnapshot)nodes+1 else nodes))
            for((topic,events) in changes) {
                val batch=events.batch()
                enqueue(batch)
                batches[topic]=batch
            }
            checkActive()
            db.setTransactionSuccessful()
            return batches.values.toList()
        } finally { db.endTransaction() }
    }

    companion object {
        // A late acknowledgement must never recreate a deleted DB, initialize
        // an old generation over a new one, or delete a newer aggregate.
        fun acknowledge(file:File,owner:String,batch:AlertBatch,keys:ByteArray,at:Long=System.currentTimeMillis()):Boolean {
            if(!file.exists())return false
            val db=SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE)
            return NotificationHistory(db,keys).use { history ->
                db.beginTransaction()
                try {
                    val removed=db.delete("pending","topic=? AND action=? AND EXISTS (SELECT 1 FROM progress WHERE owner=?)",
                        arrayOf(batch.topic.channel,batch.action,owner))==1
                    if(removed)history.archive(batch,at)
                    db.setTransactionSuccessful()
                    removed
                } finally { db.endTransaction() }
            }
        }
    }

    override fun close() {
        salt.fill(0)
        db.close()
    }
}
