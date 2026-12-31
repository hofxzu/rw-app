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

// Accessed only on the serial disk dispatcher. Public progress consists of a
// random generation, offset and scan counters. No raw entity IDs or dates.
internal class NotificationHistory(file:File,scope:String,keys:ByteArray):Closeable {
    private val hash=MessageDigest.getInstance("SHA-256")
    private val salt=keys.copyOfRange(0,32)
    private val secret=SecretKeySpec(keys,32,32,"AES")
    private val cipher=Cipher.getInstance("AES/GCM/NoPadding")
    private val db=SQLiteDatabase.openOrCreateDatabase(file,null)

    init {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS progress(owner TEXT, start INTEGER, users INTEGER, nodes INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS marks(id TEXT PRIMARY KEY, topic TEXT, mark BLOB, scan INTEGER)")
            db.execSQL("CREATE INDEX IF NOT EXISTS marks_by_scan ON marks(topic,scan)")
            db.execSQL("CREATE TABLE IF NOT EXISTS pending(topic TEXT PRIMARY KEY, action TEXT NOT NULL, counts BLOB NOT NULL)")
            val matches=db.rawQuery("SELECT owner FROM progress",null).use { it.moveToFirst() && it.getString(0)==scope }
            if(!matches) {
                db.execSQL("DELETE FROM pending")
                db.execSQL("DELETE FROM marks")
                db.execSQL("DELETE FROM progress")
                db.execSQL("INSERT INTO progress VALUES(?,0,1,1)",arrayOf(scope))
            }
        } catch(e:Exception) {
            db.close()
            throw e
        }
    }

    fun offset():Int = db.rawQuery("SELECT start FROM progress",null).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    fun forget(topics:Set<AlertTopic>) {
        topics.forEach {
            db.delete("pending","topic=?",arrayOf(it.channel))
            db.delete("marks","topic=?",arrayOf(it.channel))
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
                require(mark.remaining()==12)
                put(id,AlertMark(mark.int,mark.long))
            }
        }
    }

    // At most one aggregate per topic. Retried notifications open a list:
    // singleId is only ever held in memory during the original scan.
    private fun pending(posted:Map<AlertTopic,String?>):MutableMap<AlertTopic,AlertBatch> {
        val batches=mutableMapOf<AlertTopic,AlertBatch>()
        db.rawQuery("SELECT topic,action,counts FROM pending",null).use { rows ->
            while(rows.moveToNext()) {
                val topic=AlertTopic.entries.first { it.channel==rows.getString(0) }
                val action=rows.getString(1)
                require(uuidPattern.matches(action))
                val data=unseal("pending/${topic.channel}/$action",rows.getBlob(2))
                val counts=mutableMapOf<Int,Int>()
                while(data.hasRemaining()) {
                    val level=data.int
                    counts[level]=data.int
                }
                batches[topic]=AlertBatch(topic,counts,null,action,retry=true)
            }
        }
        // A successful post can survive process death just before its SQL acknowledgement.
        for(batch in batches.values.toList())if(posted[batch.topic]==batch.action) {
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

    fun record(poll:AlertPoll,posted:Map<AlertTopic,String?> = emptyMap(),checkActive:()->Unit):List<AlertBatch> {
        db.beginTransaction()
        try {
            val batches=pending(posted)
            val changes=mutableMapOf<AlertTopic,AlertChanges>()
            val (users,nodes)=db.rawQuery("SELECT users,nodes FROM progress",null).use {
                check(it.moveToFirst())
                it.getLong(0) to it.getLong(1)
            }
            val nodeSnapshot=poll.samples.any { it.topic==AlertTopic.NODES }
            for(chunk in poll.samples.asSequence().chunked(400)) {
                checkActive()
                val batch=chunk.associateBy(::key)
                val marks=read(batch.keys)
                for((id,sample) in batch) {
                    checkActive()
                    val previous=marks[id]
                    val next=sample.updated(previous)
                    val scan=if(sample.topic==AlertTopic.NODES)nodes else users
                    if(next==null) {
                        if(previous!=null)db.delete("marks","id=?",arrayOf(id))
                    } else if(previous==next) {
                        db.execSQL("UPDATE marks SET scan=? WHERE id=?",arrayOf<Any>(scan,id))
                    } else {
                        val mark=ByteBuffer.allocate(12).putInt(next.level).putLong(next.period)
                        db.execSQL("INSERT OR REPLACE INTO marks VALUES(?,?,?,?)",
                            arrayOf<Any>(id,sample.topic.channel,seal(id,mark),scan))
                    }
                    sample.crossing(previous)?.let { level ->
                        changes.getOrPut(sample.topic) {
                            AlertChanges(sample.topic,batches[sample.topic])
                        }.add(level,sample.id)
                    }
                }
            }
            // Keep a full extra scan for records missed during concurrent list edits.
            if(poll.usersComplete)db.delete("marks","topic!=? AND scan<?",
                arrayOf(AlertTopic.NODES.channel,(users-1).toString()))
            if(nodeSnapshot)db.delete("marks","topic=? AND scan<?",
                arrayOf(AlertTopic.NODES.channel,(nodes-1).toString()))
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
        fun acknowledge(file:File,owner:String,batch:AlertBatch):Boolean {
            if(!file.exists())return false
            return SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.delete("pending","topic=? AND action=? AND EXISTS (SELECT 1 FROM progress WHERE owner=?)",
                    arrayOf(batch.topic.channel,batch.action,owner))==1
            }
        }
    }

    override fun close() {
        salt.fill(0)
        db.close()
    }
}
