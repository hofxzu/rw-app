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
    private var targetLoad:Job?=null
    private var encryptedTargets:String?=null
    private var targetsPending=false
    private var approved=emptySet<AlertSource>()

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
    var loadingTargets by mutableStateOf(false)
        private set
    var denied by mutableStateOf(emptySet<AlertSource>())
        private set
    var incomplete by mutableStateOf(emptySet<AlertSource>())
        private set
    var oversized by mutableStateOf(false)
        private set
    var unverifiedNetwork by mutableStateOf(false)
        private set
    private var failures by mutableIntStateOf(0)
    var historyVersion by mutableIntStateOf(0)
        private set

    init {
        granted=system.allowed()
        if(prefs.contains("owner")) {
            try {
                val id=AlertBinding(prefs.getString("owner",null)!!,prefs.getString("stamp",null)!!)
                binding=id
                if(prefs.contains("stopped")) {
                    fault=Fault.valueOf(prefs.getString("stopped",null)!!)
                    if(granted)prefs.getString(AlertTopic.ACCESS.channel,null)?.takeIf(uuidPattern::matches)?.let {
                        taps[AlertTopic.ACCESS]=it to null
                    }
                    cancelSystem(keepNotice=taps.isNotEmpty())
                    erase()
                } else if(!granted || !prefs.getBoolean("readOnly",false)) {
                    stop()
                } else {
                    // Version 1.2.0 stored only the three original topic names.
                    val consent=prefs.getStringSet("consent",null)
                    val chosen=prefs.getStringSet("topics",null)!!.mapTo(mutableSetOf(),AlertTopic::valueOf)
                    settings=AlertSettings(
                        enabled=true,
                        topics=if(consent==null)chosen.intersect(legacyTopics) else chosen,
                        minutes=prefs.getInt("minutes",0),days=prefs.getInt("days",0),
                        percentages=prefs.getStringSet("percentages",null)!!.mapTo(mutableSetOf()) { it.toInt() },
                        nodePercentages=prefs.getStringSet("nodePercentages",setOf("80"))!!.mapTo(mutableSetOf()) { it.toInt() },
                        onlineLimit=prefs.getInt("onlineLimit",100),billingDays=prefs.getInt("billingDays",3))
                    approved=consent?.mapTo(mutableSetOf(),AlertSource::valueOf) ?: settings.sources
                    require(approved.containsAll(settings.sources))
                    denied=prefs.getStringSet("denied",emptySet())!!.mapTo(mutableSetOf(),AlertSource::valueOf)
                    incomplete=prefs.getStringSet("incomplete",emptySet())!!.mapTo(mutableSetOf(),AlertSource::valueOf)
                    oversized=prefs.getBoolean("oversized",false)
                    unverifiedNetwork=prefs.getBoolean("unverified",false)
                    failures=prefs.getInt("failures",0).coerceIn(0,3)
                    lastAttempt=prefs.getLong("attempt",0)
                    fault=prefs.getString("fault",null)?.let(Fault::valueOf)
                    more=prefs.getBoolean("more",false)
                    resetTopics=prefs.getStringSet("reset",emptySet())!!.mapTo(mutableSetOf(),AlertTopic::valueOf)
                    for(topic in settings.topics) {
                        prefs.getString(topic.channel,null)?.let { taps[topic]=it to null }
                    }
                    encryptedTargets=prefs.getString("targets",null)
                    encryptedTargets?.let { encoded ->
                        loadingTargets=true
                        targetsPending=true
                        targetLoad=scope.launch {
                            try {
                                val targets=withContext(alertDisk) { vault.openTargets(id,encoded) }
                                if(binding===id)settings=settings.copy(targets=targets)
                            } catch(e:CancellationException) { throw e }
                            catch(_:Exception) { if(binding===id)stop(Fault.STORAGE) }
                            finally {
                                if(binding===id) {
                                    loadingTargets=false
                                    targetsPending=false
                                }
                            }
                        }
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
        // A dismissed receipt is proof of a notification that may not yet be
        // archived in SQL. Clear it only after a scan reconciles the history.
        for(topic in AlertTopic.entries)if(afterScan)edit.remove(topic.dismissedReceipt)
        return edit.remove("stopped").remove("cleanup").putBoolean("readOnly",true)
            .putString("owner",id.owner).putString("stamp",id.stamp)
            .putStringSet("topics",settings.topics.mapTo(mutableSetOf()) { it.name })
            .putStringSet("consent",approved.mapTo(mutableSetOf()) { it.name })
            .putInt("minutes",settings.minutes).putInt("days",settings.days)
            .putStringSet("percentages",settings.percentages.mapTo(mutableSetOf()) { it.toString() })
            .putStringSet("nodePercentages",settings.nodePercentages.mapTo(mutableSetOf()) { it.toString() })
            .putInt("onlineLimit",settings.onlineLimit).putInt("billingDays",settings.billingDays)
            .putString("targets",encryptedTargets)
            .putStringSet("denied",denied.mapTo(mutableSetOf()) { it.name })
            .putStringSet("incomplete",incomplete.mapTo(mutableSetOf()) { it.name })
            .putBoolean("oversized",oversized).putBoolean("unverified",unverifiedNetwork)
            .putInt("failures",failures)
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
    private fun cancelSystem(keepNotice:Boolean=false) {
        runCatching { system.stop() }
        for(topic in AlertTopic.entries)if(!keepNotice || topic!=AlertTopic.ACCESS)runCatching { system.dismiss(topic) }
    }

    // Revoke the generation before another request, disk write or post can run.
    // Keep only an account-bound error for a rejected key, never its credentials.
    private fun stop(reason:Fault?=null,keepChoices:Boolean=false,keepDraft:Boolean=false) {
        cancelCheck()
        val pendingTargets=targetsPending
        targetLoad?.cancel()
        targetLoad=null
        loadingTargets=false
        targetsPending=false
        encryptedTargets=null
        approved=emptySet()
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
        denied=emptySet()
        incomplete=emptySet()
        oversized=false
        unverifiedNetwork=false
        failures=0
        historyVersion++
        resetTopics=emptySet()
        settings=when {
            !keepChoices -> AlertSettings()
            keepDraft && uiSession!=null -> settings.copy(enabled=false)
            // Erasing a filter must never silently turn a targeted opt-in
            // into a subscription to events for the entire panel. If the
            // stored filters were not restored yet, drop both groups.
            else -> settings.copy(enabled=false,targets=AlertTargets(),topics=settings.topics.filterNot {
                if(pendingTargets) it.forNode || it.forUser
                else it.forNode && settings.targets.nodes.isNotEmpty() ||
                    it.forUser && settings.targets.users.isNotEmpty()
            }.toSet())
        }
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
            if(!settings.enabled) {
                settings=AlertSettings()
                if(binding==null)fault=null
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
        if(topics.isEmpty() || settings.scanSources(topics,settings.sources,emptySet()).isEmpty())return
        if(taps.containsKey(AlertTopic.ACCESS))dismiss(AlertTopic.ACCESS)
        val owner=UUID.randomUUID().toString()
        val id=AlertBinding(owner,signedIn.stamp(owner))
        binding=id
        approved=settings.sources
        provisioning=true
        fault=null
        // Verify the exact selected GETs and use the replies as the silent baseline.
        scan(id,settings.copy(enabled=true,topics=topics),credential)
    }

    fun additionalReads(next:AlertSettings)=if(settings.enabled)next.sources-approved else emptySet()

    fun configure(signedIn:AlertAccount,next:AlertSettings,confirmReads:Boolean=false) {
        if(!owns(signedIn) || provisioning || loadingTargets || !system.unlocked())return
        if(!next.enabled || !permission()) {
            if(settings.enabled)disable()
            settings=next.copy(enabled=false)
            return
        }
        // Only enable() can establish a new generation.
        if(!settings.enabled || next==settings)return
        val extra=additionalReads(next)
        if(extra.isNotEmpty() && !confirmReads)return
        approved=approved+extra
        if(next.targets!=settings.targets && next.targets!=AlertTargets()) {
            val id=binding ?: return
            cancelCheck()
            loadingTargets=true
            targetLoad=scope.launch {
                try {
                    val encoded=withContext(alertDisk) { vault.sealTargets(id,next.targets) }
                    if(binding===id && owns(signedIn) && system.unlocked()) {
                        encryptedTargets=encoded
                        applySettings(next)
                    }
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) { if(binding===id)stop(Fault.STORAGE) }
                finally { if(binding===id)loadingTargets=false }
            }
            return
        }
        if(next.targets==AlertTargets())encryptedTargets=null
        applySettings(next)
    }

    private fun applySettings(next:AlertSettings) {
        val reset=next.resetSince(settings)
        settings=next
        updateDenied(denied.intersect(next.sources))
        incomplete=incomplete.intersect(next.sources)
        if(AlertSource.DEVICES !in next.sources)oversized=false
        if(AlertSource.USERS !in next.sources)more=false
        if(reset.isNotEmpty()) {
            cancelCheck()
            reset.forEach(::dismiss)
            resetTopics=resetTopics+reset
        }
        if(!save())stop(Fault.STORAGE) else refresh()
    }

    private fun updateDenied(next:Set<AlertSource>) {
        if(denied.isNotEmpty() && next.isEmpty())dismiss(AlertTopic.ACCESS)
        denied=next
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
            if((blocked-previous).isNotEmpty()) {
                cancelCheck()
                resetTopics=resetTopics+blocked
                if(!save())return stop(Fault.STORAGE)
            }
            blocked.forEach(::dismiss)
            val active=settings.scanSources(settings.topics-blocked,approved,denied)
            if(active.isEmpty()) {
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

    fun waitMillis(scheduled:Boolean=false,manual:Boolean=false):Long {
        if(failures>=2)return settings.minutes*60_000L*(1L shl (failures-1))
        return when {
            manual && fault!=Fault.RATE_LIMIT -> 60_000L
            scheduled && fault!=Fault.RATE_LIMIT -> (settings.minutes-alertFlexMinutes(settings.minutes))*60_000L
            else -> settings.minutes*60_000L
        }
    }

    fun check(scheduled:Boolean=false,manual:Boolean=false):Job? {
        if(!system.ready() || running!=null)return null
        if(!settings.enabled || !permission()) {
            if(scheduled)runCatching { system.stop() }
            return null
        }
        val id=binding ?: return null
        val wait=waitMillis(scheduled,manual)
        if(system.now()-lastAttempt in 0L until wait)return null
        val options=try { settings.copy(topics=system.available(settings.topics)) }
        catch(_:RuntimeException) {
            scheduleFailed=true
            return null
        }
        val paused=if(manual)emptySet() else denied
        if(settings.scanSources(options.topics,approved,paused).isEmpty()) {
            if(scheduled)runCatching { system.stop() }
            return null
        }
        return scan(id,options,paused=paused)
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
            problem.stopsMonitoring -> {
                val notify=settings.enabled && AlertTopic.ACCESS in settings.topics && !provisioning
                // Persist revocation before posting. No retries with a rejected
                // key, even if the process dies between these operations.
                stop(problem,keepChoices=true,keepDraft=provisioning)
                if(notify && fault==problem && system.allowed())postAccessFailure(problem)
            }
            problem==Fault.STORAGE -> stop(problem,keepChoices=true)
            provisioning -> {
                val local=unverifiedNetwork
                stop(keepChoices=true,keepDraft=true)
                unverifiedNetwork=local
                fault=problem
            }
            else -> {
                fault=problem
                prefs.edit().putString("fault",problem.name).apply()
            }
        }
    }

    private fun postAccessFailure(problem:Fault) {
        val id=binding ?: return
        val topic=AlertTopic.ACCESS
        val level=when(problem) {
            Fault.UNAUTHORIZED -> 401
            Fault.SESSION_EXPIRED -> 2
            else -> 403
        }
        val batch=AlertBatch(topic,mapOf(level to 1),null)
        val sent=runCatching {
            topic in system.available(setOf(topic)) && system.post(batch,settings.days,russian)
        }.getOrDefault(false)
        if(sent && binding===id && !settings.enabled && prefs.edit().putString(topic.channel,batch.action).commit())
            taps[topic]=batch.action to null
    }

    private fun postedActions()=AlertTopic.entries.associateWith { topic ->
        taps[topic]?.first ?: prefs.getString(topic.dismissedReceipt,null)
    }

    // Called only by the authenticated settings screen, never via a tap
    // before unlock. Discard a result if its UI session has changed.
    suspend fun history(signedIn:AlertAccount,clear:Boolean=false):List<DeliveredAlert>? {
        val id=binding ?: return null
        fun active()=owns(signedIn) && binding===id && settings.enabled && system.unlocked()
        if(!active() || !permission())return null
        val posted=postedActions()
        val now=system.now()
        return try {
            val entries=withContext(alertDisk) {
                vault.load(id).use { secrets ->
                    NotificationHistory(file,id.owner,secrets.historyKeys).use { history ->
                        if(clear)history.clearDelivered(posted)
                        history.recent(now)
                    }
                }
            }
            if(active())entries else null
        } catch(e:CancellationException) { throw e }
        catch(_:Exception) { null }
    }

    private suspend fun deliver(id:AlertBinding,options:AlertSettings,messages:List<AlertBatch>,keys:ByteArray) {
        for(batch in messages) {
            currentCoroutineContext().ensureActive()
            verify(id)
            val topic=batch.topic
            if(topic !in options.topics || topic !in settings.topics || topic.missingSource(denied))continue
            val message=batch.copy(singleId=null)
            val sent=try {
                if(topic !in system.available(settings.topics))continue
                currentCoroutineContext().ensureActive()
                system.post(message,if(topic==AlertTopic.BILLING)options.billingDays else options.days,russian)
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
            val at=system.now()
            withContext(NonCancellable+alertDisk) {
                try { NotificationHistory.acknowledge(file,id.owner,message,keys,at) }
                catch(_:android.database.SQLException) {
                    // The next transaction also recognizes the saved receipt.
                }
            }
        }
    }

    private fun scan(
        id:AlertBinding,requested:AlertSettings,proposed:AlertCredential?=null,paused:Set<AlertSource> = emptySet()
    ):Job {
        val now=system.now()
        val receiptAt=lastAttempt.takeIf { it in 1..now } ?: now
        lastAttempt=now
        if(proposed==null)prefs.edit().putLong("attempt",now).apply()
        checking=true
        val job=scope.launch(start=CoroutineStart.LAZY) {
            try {
                targetLoad?.join()
                verify(id)
                val options=requested.copy(targets=settings.targets)
                val allowed=settings.scanSources(options.topics,approved,paused)
                val secrets=withContext(alertDisk) {
                    if(proposed!=null)AlertSecrets(proposed) else vault.load(id)
                }
                secrets.use {
                    if(checkNotNull(secrets.credential.profile.expiresAt)<=now)throw Problem(Fault.SESSION_EXPIRED)
                    val reset=resetTopics
                    val receipts=postedActions()
                    val start=if(proposed!=null)0 else withContext(alertDisk) {
                        NotificationHistory(file,id.owner,secrets.historyKeys).use { history ->
                            history.forget(reset,receipts,receiptAt)
                            history.offset()
                        }
                    }
                    val until=SystemClock.elapsedRealtime()+60_000L
                    val network=system.network()
                    val response=if(network==null)AlertPoll(emptyList(),start,false,Fault.NETWORK) else try {
                        withTimeout(90_000L) {
                            withContext(Dispatchers.IO) {
                                reader(secrets.credential.forScan(allowed)).pollAlerts(
                                    options,start,Instant.ofEpochMilli(now),allowed,paused
                                ) {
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
                    val validated=network?.validated==true && system.network()==network
                    unverifiedNetwork=!validated && response.fault?.contactFailure==true
                    val result=if(AlertTopic.PANEL in options.topics)response.withPanel(validated) else response
                    if(proposed!=null && result.succeeded.isEmpty())throw Problem(result.fault ?: Fault.FORBIDDEN)
                    val posted=postedActions()
                    val nextDenied=(denied-result.succeeded)+result.denied
                    val (messages,selection)=withContext(alertDisk) {
                        val context=currentCoroutineContext()
                        if(proposed!=null)vault.save(id,secrets)
                        val selection=if(proposed!=null && options.targets!=AlertTargets())
                            vault.sealTargets(id,options.targets) else encryptedTargets
                        NotificationHistory(file,id.owner,secrets.historyKeys).use { history ->
                            history.forget(options.topics.filterTo(mutableSetOf()) { it.missingSource(result.denied) },
                                posted,receiptAt)
                            history.record(result,posted,now,receiptAt,accessDenied=nextDenied.isNotEmpty()) {
                                context.ensureActive()
                            } to selection
                        }
                    }
                    verify(id)
                    encryptedTargets=selection
                    val permissionsChanged=nextDenied!=denied
                    updateDenied(nextDenied)
                    incomplete=result.incomplete
                    if(result.oversized || AlertSource.DEVICES in result.succeeded)oversized=result.oversized
                    failures=if(result.fault==Fault.RATE_LIMIT || validated && result.contactFailed)
                        (failures+1).coerceAtMost(3) else 0
                    resetTopics=resetTopics-reset
                    more=result.nextStart>0 && AlertSource.USERS in options.sources
                    fault=result.fault
                    settings=settings.copy(enabled=true)
                    provisioning=false
                    if(!save(afterScan=true))throw Problem(Fault.STORAGE)
                    if(proposed!=null || permissionsChanged)refresh()
                    if(proposed==null)deliver(id,options,messages,secrets.historyKeys)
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
                    historyVersion++
                }
            }
        }
        running=job
        job.start()
        return job
    }

    fun hasTap(action:String)=taps.any { (topic,tap) ->
        tap.first==action && (settings.enabled || topic==AlertTopic.ACCESS && fault?.stopsMonitoring==true)
    }

    fun consume(signedIn:AlertAccount?,action:String):AlertTarget? {
        if(!owns(signedIn) || binding?.matches(signedIn)!=true || !hasTap(action) || !permission() || !system.unlocked())return null
        val (topic,tap)=taps.entries.firstOrNull { it.value.first==action } ?: return null
        dismiss(topic)
        return AlertTarget(topic,tap.second)
    }
}
