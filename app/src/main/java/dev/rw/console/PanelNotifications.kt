package dev.rw.console

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.UUID

// Close/delete and a subsequent opt-in must be ordered even across UI lifetimes.
private val alertDisk=Dispatchers.IO.limitedParallelism(1)
private val cleanup=CoroutineScope(SupervisorJob()+alertDisk)
private val AlertTopic.dismissedReceipt get()="dismissed.$channel"

internal data class AlertTarget(val topic:AlertTopic,val id:String?)

// Main-thread owner shared by the foreground UI and JobService. The job can be
// the first component in a new process. It never authenticates the UI.
internal class PanelNotifications(
    context:Context,private val system:NotificationSystem,
    private val vault:NotificationVault=NotificationVault(context),
    private val scope:CoroutineScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate),
    private val reader:(AlertCredential)->Gateway={ NotificationGateway(it) }
) {
    companion object {
        private var instance:PanelNotifications?=null
        fun get(context:Context):PanelNotifications {
            val app=context.applicationContext
            return instance ?: PanelNotifications(app,AndroidNotifications(app)).also { instance=it }
        }
    }

    private val prefs=context.getSharedPreferences("notifications",Context.MODE_PRIVATE)
    private val appearance=context.getSharedPreferences("appearance",Context.MODE_PRIVATE)
    private val russian get()=appearance.getBoolean("ru",Locale.getDefault().language=="ru")
    private val file=File(context.noBackupFilesDir,"notifications.db")
    // Identity by reference additionally distinguishes two UI sessions for
    // the same panel. A stale Activity must not detach or navigate a new one.
    private var uiSession by mutableStateOf<Any?>(null)
    fun owns(account:AlertAccount?)=account!=null && account.session===uiSession
    private var binding:AlertBinding?=null
    private val taps=mutableMapOf<AlertTopic,Pair<String,String?>>()
    private var running:Job?=null
    private var resetTopics=emptySet<AlertTopic>()

    var settings by mutableStateOf(AlertSettings())
        private set
    var granted by mutableStateOf(false)
        private set
    var blocked by mutableStateOf(emptySet<AlertTopic>())
        private set
    var checking by mutableStateOf(false)
        private set
    var provisioning by mutableStateOf(false)
        private set
    var lastAttempt by mutableLongStateOf(0L)
        private set
    var more by mutableStateOf(false)
        private set
    var fault by mutableStateOf<Fault?>(null)
        private set
    var scheduleFailed by mutableStateOf(false)
        private set

    init {
        granted=system.allowed()
        if(prefs.contains("owner")) {
            try {
                binding=AlertBinding(prefs.getString("owner",null)!!,prefs.getString("stamp",null)!!)
                if(prefs.contains("stopped")) {
                    fault=Fault.valueOf(prefs.getString("stopped",null)!!)
                    cancelSystem()
                    erase()
                } else if(!granted || !prefs.getBoolean("readOnly",false)) {
                    stop()
                } else {
                    settings=AlertSettings(true,
                        prefs.getStringSet("topics",null)!!.mapTo(mutableSetOf(),AlertTopic::valueOf),
                        prefs.getInt("minutes",0),prefs.getInt("days",0),
                        prefs.getStringSet("percentages",null)!!.mapTo(mutableSetOf()) { it.toInt() })
                    lastAttempt=prefs.getLong("attempt",0)
                    fault=prefs.getString("fault",null)?.let(Fault::valueOf)
                    more=prefs.getBoolean("more",false)
                    resetTopics=prefs.getStringSet("reset",emptySet())!!.mapTo(mutableSetOf(),AlertTopic::valueOf)
                    for(topic in settings.topics) {
                        prefs.getString(topic.channel,null)?.let { taps[topic]=it to null }
                    }
                }
            } catch(_:RuntimeException) {
                stop(Fault.STORAGE)
            }
        } else if(vault.exists || file.exists() || prefs.contains("cleanup")) {
            // Interrupted provisioning or removal never grants permission to run.
            stop()
        }
    }

    private fun save(afterScan:Boolean=false):Boolean {
        val id=binding ?: return false
        val edit=prefs.edit()
        for(topic in AlertTopic.entries)if(afterScan || topic in resetTopics)edit.remove(topic.dismissedReceipt)
        return edit.remove("stopped").remove("cleanup").putBoolean("readOnly",true)
            .putString("owner",id.owner).putString("stamp",id.stamp)
            .putStringSet("topics",settings.topics.mapTo(mutableSetOf()) { it.name })
            .putInt("minutes",settings.minutes).putInt("days",settings.days)
            .putStringSet("percentages",settings.percentages.mapTo(mutableSetOf()) { it.toString() })
            .putStringSet("reset",resetTopics.mapTo(mutableSetOf()) { it.name })
            .putLong("attempt",lastAttempt).putBoolean("more",more).putString("fault",fault?.name)
            .commit()
    }

    private fun erase() {
        val id=binding
        cleanup.launch {
            val removed=runCatching { vault.delete() }.isSuccess
            val cleared=runCatching { !file.exists() || SQLiteDatabase.deleteDatabase(file) }.getOrDefault(false)
            if(!removed || !cleared)withContext(Dispatchers.Main.immediate) {
                if(binding===id && !settings.enabled && !provisioning) {
                    prefs.edit().putBoolean("cleanup",true).apply()
                    if(fault==null)fault=Fault.STORAGE
                }
            }
        }
    }

    private fun cancelCheck() {
        running?.cancel()
        running=null
        checking=false
    }

    private fun dismiss(topic:AlertTopic) {
        // A tap is one-shot. Keep proof of a successful post until the next
        // history transaction, even if the user opens it before SQL cleanup.
        taps.remove(topic)?.let { (action,_) ->
            prefs.edit().remove(topic.channel).putString(topic.dismissedReceipt,action).commit()
        }
        runCatching { system.dismiss(topic) }
    }

    // The process may die right after the stop marker was committed.
    private fun cancelSystem() {
        runCatching { system.stop() }
        AlertTopic.entries.forEach { runCatching { system.dismiss(it) } }
    }

    // Revoke the generation before another request, disk write or post can run.
    // Keep only an account-bound error for a rejected key, never its credentials.
    private fun stop(reason:Fault?=null,keepChoices:Boolean=false) {
        cancelCheck()
        val previous=binding
        binding=previous?.takeIf { reason!=null }
        val edit=prefs.edit().clear()
        binding?.let { edit.putString("owner",it.owner).putString("stamp",it.stamp).putString("stopped",reason?.name) }
        val forgotten=edit.commit()
        cancelSystem()
        taps.clear()
        provisioning=false
        lastAttempt=0
        fault=if(forgotten)reason else Fault.STORAGE
        scheduleFailed=false
        blocked=emptySet()
        more=false
        resetTopics=emptySet()
        settings=if(keepChoices)settings.copy(enabled=false) else AlertSettings()
        erase()
    }

    fun disable()=stop(keepChoices=true)

    // Compare the destination before a fresh login makes any requests. The
    // account is attached only after the main login and version check succeed.
    fun select(next:AlertAccount?):Boolean {
        val match=binding?.matches(next)==true
        if(!match && binding!=null) {
            uiSession=null
            stop()
        }
        return match
    }

    fun attach(verified:AlertAccount?) {
        if(provisioning && !owns(verified))disable()
        select(verified)
        if(!owns(verified))taps.replaceAll { _,tap -> tap.first to null }
        uiSession=verified?.session
        refresh()
    }

    fun detach(forget:Boolean=false) {
        uiSession=null
        if(forget || provisioning)stop()
        else {
            taps.replaceAll { _,tap -> tap.first to null }
            if(binding==null) {
                settings=AlertSettings()
                fault=null
            }
        }
    }

    private fun permission():Boolean {
        granted=system.allowed()
        if(!granted && (settings.enabled || provisioning))disable()
        return granted
    }

    fun enable(signedIn:AlertAccount,raw:String,confirmed:Boolean) {
        if(!owns(signedIn) || settings.enabled || provisioning || !permission() || !system.ready() || !system.unlocked())return
        val credential=try { AlertCredential.prepare(signedIn,raw,confirmed) }
        catch(e:Problem) { fault=e.fault;return }
        val topics=try {
            system.channels(russian)
            system.available(settings.topics)
        } catch(_:RuntimeException) {
            scheduleFailed=true
            return
        }
        blocked=settings.topics-topics
        if(topics.isEmpty())return
        val owner=UUID.randomUUID().toString()
        val id=AlertBinding(owner,signedIn.stamp(owner))
        binding=id
        provisioning=true
        fault=null
        // Verify the exact selected GETs and use the replies as the silent baseline.
        scan(id,settings.copy(enabled=true,topics=topics),credential)
    }

    fun configure(signedIn:AlertAccount,next:AlertSettings) {
        if(!owns(signedIn) || provisioning || !system.unlocked())return
        if(!next.enabled || !permission()) {
            if(settings.enabled)disable()
            settings=next.copy(enabled=false)
            return
        }
        // Only enable() can establish a new generation.
        if(!settings.enabled || next==settings)return
        val old=settings
        settings=next
        val reset=buildSet {
            addAll(old.topics-next.topics)
            if(next.days!=old.days)add(AlertTopic.EXPIRY)
            if(next.percentages!=old.percentages)add(AlertTopic.TRAFFIC)
        }
        if(reset.isNotEmpty()) {
            cancelCheck()
            reset.forEach(::dismiss)
            resetTopics=resetTopics+reset
        }
        if(!save())stop(Fault.STORAGE) else refresh()
    }

    fun refresh() {
        if(!system.ready() || !permission() || !settings.enabled)return
        if(!vault.exists) {
            stop(Fault.STORAGE)
            return
        }
        try {
            system.channels(russian)
            val previous=blocked
            blocked=settings.topics-system.available(settings.topics)
            if((blocked-previous).isNotEmpty())cancelCheck()
            blocked.forEach(::dismiss)
            if(blocked.size==settings.topics.size) {
                cancelCheck()
                system.stop()
                return
            }
            scheduleFailed=!system.schedule(settings.minutes)
        } catch(_:RuntimeException) {
            scheduleFailed=true
            return
        }
        if(uiSession!=null)check()
    }

    fun check(scheduled:Boolean=false,manual:Boolean=false):Job? {
        if(!system.ready() || running!=null)return null
        if(!settings.enabled || !permission()) {
            if(scheduled)runCatching { system.stop() }
            return null
        }
        val id=binding ?: return null
        val wait=when {
            manual && fault!=Fault.RATE_LIMIT -> 60_000L
            scheduled && fault!=Fault.RATE_LIMIT -> (settings.minutes-alertFlexMinutes(settings.minutes))*60_000L
            else -> settings.minutes*60_000L
        }
        if(system.now()-lastAttempt in 0L until wait)return null
        val options=try { settings.copy(topics=system.available(settings.topics)) }
        catch(_:RuntimeException) {
            scheduleFailed=true
            return null
        }
        if(options.topics.isEmpty()) {
            if(scheduled)runCatching { system.stop() }
            return null
        }
        return scan(id,options)
    }

    private fun verify(id:AlertBinding) {
        if(id!==binding || !system.ready() || !permission())throw CancellationException()
        if(provisioning && (uiSession==null || !system.unlocked())) {
            disable()
            throw CancellationException()
        }
    }

    private fun failed(problem:Fault) {
        when {
            problem.stopsMonitoring || problem==Fault.STORAGE -> stop(problem,keepChoices=true)
            provisioning -> {
                disable()
                fault=problem
            }
            else -> {
                fault=problem
                prefs.edit().putString("fault",problem.name).apply()
            }
        }
    }

    private suspend fun deliver(id:AlertBinding,options:AlertSettings,messages:List<AlertBatch>) {
        for(batch in messages) {
            currentCoroutineContext().ensureActive()
            verify(id)
            val topic=batch.topic
            if(topic !in options.topics || topic !in settings.topics)continue
            val message=batch.copy(singleId=null)
            val sent=try {
                if(topic !in system.available(settings.topics))continue
                currentCoroutineContext().ensureActive()
                system.post(message,options.days,russian)
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { false }
            if(!sent) {
                // A failed post keeps its aggregate. Revoked permission stops the monitor.
                if(!permission())return
                continue
            }
            if(binding!==id || !settings.enabled || topic !in settings.topics || topic in resetTopics)return
            val target=batch.singleId?.takeIf { uiSession!=null && runCatching { system.unlocked() }.getOrDefault(false) }
            taps[topic]=batch.action to target
            if(!prefs.edit().putString(topic.channel,batch.action).commit())continue
            // Only finish the receipt after a successful notify(). Cancellation
            // still prevents any subsequent posts, reads or changes of owner.
            withContext(NonCancellable+alertDisk) {
                try { NotificationHistory.acknowledge(file,id.owner,message) }
                catch(_:android.database.SQLException) {
                    // The next transaction also recognizes the saved receipt.
                }
            }
        }
    }

    private fun scan(id:AlertBinding,options:AlertSettings,proposed:AlertCredential?=null):Job {
        val now=system.now()
        lastAttempt=now
        if(proposed==null)prefs.edit().putLong("attempt",now).apply()
        checking=true
        val job=scope.launch(start=CoroutineStart.LAZY) {
            try {
                val secrets=withContext(alertDisk) {
                    if(proposed!=null)AlertSecrets(proposed) else vault.load(id)
                }
                secrets.use {
                    val reset=resetTopics
                    val start=if(proposed!=null)0 else withContext(alertDisk) {
                        NotificationHistory(file,id.owner,secrets.historyKeys).use { history ->
                            history.forget(reset)
                            history.offset()
                        }
                    }
                    val until=SystemClock.elapsedRealtime()+60_000L
                    val result=try {
                        withTimeout(90_000L) {
                            withContext(Dispatchers.IO) {
                                reader(secrets.credential).pollAlerts(options,start,Instant.ofEpochMilli(now)) {
                                    if(SystemClock.elapsedRealtime()>=until)throw Problem(Fault.TIMEOUT)
                                    withContext(Dispatchers.Main.immediate) { verify(id) }
                                }
                            }
                        }
                    } catch(_:TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        AlertPoll(emptyList(),start,false,Fault.TIMEOUT)
                    } catch(e:Problem) {
                        // A transient failure leaves marks and cursor intact.
                        // An authenticated earlier scan may still have pending alerts.
                        if(e.fault.stopsMonitoring || e.fault==Fault.STORAGE)throw e
                        AlertPoll(emptyList(),start,false,e.fault)
                    }
                    verify(id)
                    if(proposed!=null && result.fault!=null)throw Problem(result.fault)
                    val posted=AlertTopic.entries.associateWith { topic ->
                        taps[topic]?.first ?: prefs.getString(topic.dismissedReceipt,null)
                    }
                    val messages=withContext(alertDisk) {
                        val context=currentCoroutineContext()
                        if(proposed!=null)vault.save(id,secrets)
                        NotificationHistory(file,id.owner,secrets.historyKeys).use { history ->
                            history.record(result,posted) { context.ensureActive() }
                        }
                    }
                    verify(id)
                    resetTopics=resetTopics-reset
                    more=result.nextStart>0
                    fault=result.fault
                    settings=settings.copy(enabled=true)
                    provisioning=false
                    if(!save(afterScan=true))throw Problem(Fault.STORAGE)
                    if(proposed!=null)refresh() else deliver(id,options,messages)
                }
            } catch(_:TimeoutCancellationException) {
                if(isActive)failed(Fault.TIMEOUT)
            } catch(e:CancellationException) { throw e }
            catch(e:Problem) {
                if(isActive)failed(e.fault)
            } catch(_:Exception) {
                if(isActive)failed(Fault.STORAGE)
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

    fun hasTap(action:String)=settings.enabled && taps.values.any { it.first==action }

    fun consume(signedIn:AlertAccount?,action:String):AlertTarget? {
        if(!owns(signedIn) || binding?.matches(signedIn)!=true || !settings.enabled || !permission() || !system.unlocked())return null
        val (topic,tap)=taps.entries.firstOrNull { it.value.first==action } ?: return null
        dismiss(topic)
        return AlertTarget(topic,tap.second)
    }
}
