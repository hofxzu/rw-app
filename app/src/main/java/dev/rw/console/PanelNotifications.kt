package dev.rw.console

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.lang.ref.WeakReference
import java.time.Instant
import java.util.UUID

// The same dispatcher orders an old session's close/delete before the next open.
// Closing a database must also work after the ViewModel's scope is cancelled.
private val alertDisk=Dispatchers.IO.limitedParallelism(1)
private val cleanup=CoroutineScope(SupervisorJob()+alertDisk)

internal data class AlertTarget(val topic:AlertTopic,val id:String?)

// Main-thread session owner. The supplied gateway is the one already authorized
// by PanelModel. No worker opens Vault or keeps a second copy of a profile.
internal class PanelNotifications(
    context:Context,private val scope:CoroutineScope,
    private val api:()->Gateway?,private val russian:()->Boolean,
    private val system:NotificationSystem,
    private val unauthorized:(Fault)->Unit
) {
    private val prefs=context.getSharedPreferences("notifications",Context.MODE_PRIVATE)
    private val file=File(context.noBackupFilesDir,"notifications.db")
    private var history:NotificationHistory?=null // alertDisk only
    private var attached=false
    private var stamp:String?=null
    private val saved get()=stamp!=null
    private var owner=""
    private val taps=mutableMapOf<AlertTopic,Pair<String,String?>>()
    private var running:Job?=null

    var settings by mutableStateOf(AlertSettings())
        private set
    var granted by mutableStateOf(false)
        private set
    var blocked by mutableStateOf(emptySet<AlertTopic>())
        private set
    var checking by mutableStateOf(false)
        private set
    var lastAttempt by mutableLongStateOf(0L)
        private set
    var more by mutableStateOf(false)
        private set
    var fault by mutableStateOf<Fault?>(null)
        private set
    var scheduleFailed by mutableStateOf(false)
        private set

    // The OS may have killed a transient session or revoked permission while
    // no Activity or JobService was alive. Never revive work from preferences.
    fun signedOut(stored:Boolean) {
        if(attached || NotificationJobService.current.get()!=null)return
        if(!stored || !system.allowed() || !prefs.contains("owner"))stop(clear=true)
        else runCatching { system.stop() }
    }

    fun attach(connectionStamp:String?) {
        NotificationJobService.current.get()?.takeUnless { it===this }?.detach()
        if(attached)detach()
        attached=true
        stamp=connectionStamp
        if(prefs.contains("owner")) {
            try {
                if(!saved || prefs.getString("stamp",null)!=stamp) {
                    stop(clear=true)
                    refresh()
                    return
                }
                owner=prefs.getString("owner",null)!!.also { require(uuidPattern.matches(it)) }
                settings=AlertSettings(true,
                    prefs.getStringSet("topics",null)!!.mapTo(mutableSetOf(),AlertTopic::valueOf),
                    prefs.getInt("minutes",0),prefs.getInt("days",0),
                    prefs.getStringSet("percentages",null)!!.mapTo(mutableSetOf()) { it.toInt() })
                lastAttempt=prefs.getLong("attempt",0)
                for(topic in settings.topics) {
                    prefs.getString(topic.channel,null)?.let { taps[topic]=it to null }
                }
            } catch(_:RuntimeException) {
                disable()
                fault=Fault.STORAGE
            }
        }
        refresh()
    }

    private fun save():Boolean {
        if(!saved)return true
        return prefs.edit().putString("owner",owner).putString("stamp",stamp)
            .putStringSet("topics",settings.topics.mapTo(mutableSetOf()) { it.name })
            .putInt("minutes",settings.minutes).putInt("days",settings.days)
            .putStringSet("percentages",settings.percentages.mapTo(mutableSetOf()) { it.toString() })
            .commit()
    }

    private fun cancelCheck() {
        running?.cancel()
        running=null
        checking=false
    }

    private fun dismiss(topic:AlertTopic) {
        taps.remove(topic)
        if(saved)prefs.edit().remove(topic.channel).apply()
        runCatching { system.dismiss(topic) }
    }

    private fun stop(clear:Boolean) {
        cancelCheck()
        if(NotificationJobService.current.get()===this)NotificationJobService.current.clear()
        runCatching { system.stop() }
        if(clear) {
            prefs.edit().clear().commit()
            AlertTopic.entries.forEach { runCatching { system.dismiss(it) } }
        }
        taps.clear()
        owner=""
        lastAttempt=0
        fault=null
        scheduleFailed=false
        blocked=emptySet()
        more=false
        settings=AlertSettings()
        cleanup.launch {
            runCatching { history?.close() }
            history=null
            if(clear && file.exists())runCatching { SQLiteDatabase.deleteDatabase(file) }
        }
    }

    private fun disable() {
        val off=settings.copy(enabled=false)
        stop(clear=true)
        settings=off
    }

    // Only locking a saved profile preserves opt-in and its baseline. Explicit
    // logout, demo, a fresh login and authorization failures all forget them.
    fun detach(forget:Boolean=false) {
        if(forget)NotificationJobService.current.get()?.takeUnless { it===this }?.detach()
        if(attached || forget)stop(clear=forget || !saved)
        stamp=null
        attached=false
    }

    fun configure(next:AlertSettings) {
        if(!attached || api()==null)return
        granted=system.allowed()
        if(!next.enabled || !granted) {
            if(settings.enabled)disable()
            settings=next.copy(enabled=false)
            return
        }
        if(next==settings)return
        val old=settings
        if(!old.enabled)owner=UUID.randomUUID().toString()
        settings=next
        val reset=buildSet {
            addAll(old.topics-next.topics)
            if(next.days!=old.days)add(AlertTopic.EXPIRY)
            if(next.percentages!=old.percentages)add(AlertTopic.TRAFFIC)
        }
        if(reset.isNotEmpty()) {
            cancelCheck()
            reset.forEach(::dismiss)
        }
        if(!save()) {
            disable()
            fault=Fault.STORAGE
            return
        }
        if(reset.isNotEmpty()) {
            val id=owner
            val path=file.takeIf { saved }
            scope.launch {
                try { withContext(alertDisk) { database(path,id).forget(reset) } }
                catch(e:CancellationException) { throw e }
                catch(_:Exception) {
                    if(owner==id) {
                        disable()
                        fault=Fault.STORAGE
                    }
                }
            }
        }
        refresh()
    }

    fun refresh() {
        if(!attached)return
        granted=system.allowed()
        if(!settings.enabled)return
        if(!granted) {
            disable()
            return
        }
        try {
            system.channels(russian())
            val previous=blocked
            blocked=settings.topics-system.available(settings.topics)
            if((blocked-previous).isNotEmpty())cancelCheck()
            blocked.forEach(::dismiss)
            if(blocked.size==settings.topics.size) {
                cancelCheck()
                system.stop()
                return
            }
            NotificationJobService.current=WeakReference(this)
            scheduleFailed=!system.schedule(settings.minutes)
        } catch(_:RuntimeException) {
            scheduleFailed=true
            return
        }
        check()
    }

    private fun database(path:File?,id:String)=history ?: NotificationHistory(path,id).also { history=it }

    private fun verify(gateway:Gateway) {
        if(!attached || !settings.enabled || !system.unlocked() || api()!==gateway)throw CancellationException()
        if(!system.allowed()) {
            granted=false
            disable()
            throw CancellationException()
        }
    }

    fun check(scheduled:Boolean=false,manual:Boolean=false):Job? {
        if(!attached || !settings.enabled || running!=null)return null
        if(!system.allowed()) {
            granted=false
            disable()
            return null
        }
        val now=system.now()
        val wait=when {
            manual && fault!=Fault.RATE_LIMIT -> 60_000L
            scheduled -> (settings.minutes-5)*60_000L
            else -> settings.minutes*60_000L
        }
        if(now-lastAttempt in 0L until wait || !system.unlocked())return null
        val gateway=api() ?: return null
        val options=settings.copy(topics=system.available(settings.topics))
        if(options.topics.isEmpty())return null
        val id=owner
        val path=file.takeIf { saved }
        lastAttempt=now
        if(saved)prefs.edit().putLong("attempt",now).apply()
        checking=true
        val job=scope.launch(start=CoroutineStart.LAZY) {
            try {
                val start=withContext(alertDisk) { database(path,id).offset() }
                // Leave room for one final bounded HTTP call. Slow pages should
                // advance the cursor too, without keeping the job alive indefinitely.
                val until=SystemClock.elapsedRealtime()+60_000L
                val result=withTimeout(90_000L) {
                    withContext(Dispatchers.IO) {
                        gateway.pollAlerts(options,start,Instant.ofEpochMilli(now)) {
                            if(SystemClock.elapsedRealtime()>=until)throw Problem(Fault.TIMEOUT)
                            withContext(Dispatchers.Main.immediate) { verify(gateway) }
                        }
                    }
                }
                verify(gateway)
                val messages=withContext(alertDisk) {
                    val context=currentCoroutineContext()
                    database(path,id).record(result) { context.ensureActive() }
                }
                verify(gateway)
                more=result.nextStart>0
                fault=result.fault
                for(batch in messages) {
                    if(batch.topic !in system.available(settings.topics))continue
                    val action=UUID.randomUUID().toString()
                    taps[batch.topic]=action to batch.singleId
                    if(saved)prefs.edit().putString(batch.topic.channel,action).apply()
                    system.post(batch,action,options.days,russian())
                }
            } catch(_:TimeoutCancellationException) {
                if(isActive)fault=Fault.TIMEOUT
            } catch(e:CancellationException) { throw e }
            catch(e:Problem) {
                if(isActive && e.fault in setOf(Fault.UNAUTHORIZED,Fault.SESSION_EXPIRED,Fault.ADMIN_RESTRICTED))
                    unauthorized(e.fault)
                else if(isActive)fault=e.fault
            } catch(_:Exception) {
                if(isActive)fault=Fault.STORAGE
            } finally {
                if(running===currentCoroutineContext().job) {
                    running=null
                    checking=false
                }
            }
        }
        running=job
        job.start()
        return job
    }

    fun consume(action:String):AlertTarget? {
        if(!attached || !settings.enabled || !system.allowed() || !system.unlocked() || api()==null)return null
        val (topic,tap)=taps.entries.firstOrNull { it.value.first==action } ?: return null
        dismiss(topic)
        // After reauthentication only the destination list is retained.
        return AlertTarget(topic,tap.second)
    }
}
