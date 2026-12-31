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

internal data class AlertBatch(val topic:AlertTopic,val counts:Map<Int,Int>,val singleId:String?)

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
            val matches=db.rawQuery("SELECT owner FROM progress",null).use { it.moveToFirst() && it.getString(0)==scope }
            if(!matches) {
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
        topics.forEach { db.delete("marks","topic=?",arrayOf(it.channel)) }
    }

    private fun key(sample:AlertSample):String {
        hash.update(salt)
        val source="${sample.topic.channel}/${sample.id}"
        return Base64.getEncoder().encodeToString(hash.digest(source.encodeToByteArray()))
    }

    private fun seal(id:String,mark:AlertMark):ByteArray {
        cipher.init(Cipher.ENCRYPT_MODE,secret)
        cipher.updateAAD(id.encodeToByteArray())
        check(cipher.iv.size==12)
        val plain=ByteBuffer.allocate(12).putInt(mark.level).putLong(mark.period)
        return cipher.iv+cipher.doFinal(plain.array())
    }

    private fun unseal(id:String,blob:ByteArray):AlertMark {
        require(blob.size==40)
        cipher.init(Cipher.DECRYPT_MODE,secret,GCMParameterSpec(128,blob,0,12))
        cipher.updateAAD(id.encodeToByteArray())
        val plain=ByteBuffer.wrap(cipher.doFinal(blob,12,blob.size-12))
        return AlertMark(plain.int,plain.long)
    }

    // Bound SQLite parameters and cursor windows independently of panel size.
    private fun read(ids:Set<String>):Map<String,AlertMark> = buildMap {
        val parameters=ids.joinToString(",") { "?" }
        db.rawQuery("SELECT id,mark FROM marks WHERE id IN ($parameters)",ids.toTypedArray()).use {
            while(it.moveToNext()) {
                val id=it.getString(0)
                put(id,unseal(id,it.getBlob(1)))
            }
        }
    }

    fun record(poll:AlertPoll,checkActive:()->Unit):List<AlertBatch> {
        val changes=mutableMapOf<AlertTopic,MutableList<Pair<Int,String>>>()
        db.beginTransaction()
        try {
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
                    } else db.execSQL("INSERT OR REPLACE INTO marks VALUES(?,?,?,?)",
                        arrayOf<Any>(id,sample.topic.channel,seal(id,next),scan))
                    sample.crossing(previous)?.let { level ->
                        changes.getOrPut(sample.topic) { mutableListOf() }.add(level to sample.id)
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
            checkActive()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return changes.map { (topic,items) ->
            AlertBatch(topic,items.groupingBy { it.first }.eachCount(),items.singleOrNull()?.second)
        }
    }

    override fun close() {
        salt.fill(0)
        db.close()
    }
}
