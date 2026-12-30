package dev.rw.console

import android.database.sqlite.SQLiteDatabase
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.Base64

internal data class AlertBatch(val topic:AlertTopic,val counts:Map<Int,Int>,val singleId:String?)

// Only accessed on the serial disk dispatcher. A transient login uses an in-memory
// database. A saved login keeps opaque keys, threshold marks and the next offset
// in noBackupFilesDir. Never persist rows from the panel, names or credentials.
internal class NotificationHistory(file:File?,private val scope:String):Closeable {
    private val hash=MessageDigest.getInstance("SHA-256")
    private val db=if(file==null)SQLiteDatabase.create(null)
        else SQLiteDatabase.openOrCreateDatabase(file,null)

    init {
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS progress(owner TEXT, start INTEGER, users INTEGER, nodes INTEGER)")
            db.execSQL("CREATE TABLE IF NOT EXISTS marks(id TEXT PRIMARY KEY, topic TEXT, level INTEGER, period INTEGER, scan INTEGER)")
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
        val source="$scope/${sample.topic.channel}/${sample.id}"
        return Base64.getEncoder().encodeToString(hash.digest(source.encodeToByteArray()))
    }

    // Bound SQLite parameters and cursor windows independently of panel size.
    private fun read(ids:Set<String>):Map<String,AlertMark> = buildMap {
        val parameters=ids.joinToString(",") { "?" }
        db.rawQuery("SELECT id,level,period FROM marks WHERE id IN ($parameters)",ids.toTypedArray()).use {
            while(it.moveToNext())put(it.getString(0),AlertMark(it.getInt(1),it.getLong(2)))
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
                    } else db.execSQL("INSERT OR REPLACE INTO marks VALUES(?,?,?,?,?)",
                        arrayOf<Any>(id,sample.topic.channel,next.level,next.period,scan))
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

    override fun close()=db.close()
}
