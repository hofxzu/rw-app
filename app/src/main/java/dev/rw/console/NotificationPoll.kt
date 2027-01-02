package dev.rw.console

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import java.time.Instant

internal const val ALERT_PAGE_SIZE=100
internal const val ALERT_PAGES=8

internal val Fault.stopsMonitoring get()=this==Fault.UNAUTHORIZED || this==Fault.FORBIDDEN ||
    this==Fault.SESSION_EXPIRED || this==Fault.ADMIN_RESTRICTED || this==Fault.TOKEN
internal val Fault.contactFailure get()=this==Fault.NETWORK || this==Fault.TIMEOUT || this==Fault.SERVER

internal data class AlertPoll(
    val samples:List<AlertSample>,
    val nextStart:Int,
    val usersComplete:Boolean,
    val fault:Fault?,
    val succeeded:Set<AlertSource> = emptySet(),
    val denied:Set<AlertSource> = emptySet(),
    val devices:AlertDevices?=null,
    val oversized:Boolean=false,
    val contactFailed:Boolean=false,
    val incomplete:Set<AlertSource> = emptySet()
) {
    // At most one observation per job, independent of the number of GETs.
    // Unknown breaks a streak without clearing a confirmed outage.
    fun withPanel(validated:Boolean):AlertPoll {
        val observation=when {
            succeeded.isNotEmpty() -> 0
            validated && contactFailed -> 1
            else -> UNKNOWN_LEVEL
        }
        return copy(samples=samples+AlertSample(AlertTopic.PANEL,"panel",AlertMark(observation)))
    }
}

// One shared read per source (or bounded page). A rejected route must not
// erase unrelated observations. A 401 or a refusal mid-stream invalidates
// the whole scan, including any successful earlier pages.
private class AlertScan(
    val api:Gateway,val settings:AlertSettings,start:Int,val now:Instant,
    val allowed:Set<AlertSource>,val paused:Set<AlertSource>,val checkAccess:suspend ()->Unit
) {
    private val samples=mutableListOf<AlertSample>()
    private val succeeded=mutableSetOf<AlertSource>()
    private val denied=mutableSetOf<AlertSource>()
    private val incomplete=mutableSetOf<AlertSource>()
    private val limits=mutableListOf<DeviceLimit>()
    private var offset=start
    private var usersComplete=false
    private var devices:AlertDevices?=null
    private var oversized=false
    private var fault:Fault?=null
    private var halted=false
    private var onlyContactErrors=true

    private fun selected(source:AlertSource)=source in allowed && source !in paused && !halted

    private suspend fun <T:Any> read(source:AlertSource,block:suspend ()->T):T? {
        if(!selected(source))return null
        currentCoroutineContext().ensureActive()
        try {
            checkAccess()
        } catch(e:Problem) {
            if(e.fault!=Fault.TIMEOUT)throw e
            // The local scan budget is not a transport timeout.
            halted=true
            incomplete+=source
            if(fault==null) {
                onlyContactErrors=false
                fault=e.fault
            }
            return null
        }
        return try {
            block().also { succeeded+=source }
        } catch(e:Problem) {
            val problem=e.fault
            if(problem!=Fault.FORBIDDEN)incomplete+=source
            if(!problem.contactFailure)onlyContactErrors=false
            when {
                problem==Fault.FORBIDDEN && source !in succeeded -> denied+=source
                problem.stopsMonitoring || problem==Fault.STORAGE || problem==Fault.CERTIFICATE && succeeded.isEmpty() -> throw e
                problem==Fault.RATE_LIMIT || problem==Fault.CERTIFICATE -> {
                    halted=true
                    fault=problem
                }
                fault==null -> fault=problem
            }
            null
        }
    }

    private suspend fun nodes() {
        val rows=read(AlertSource.NODES) {
            val ids=hashSetOf<String>()
            api.get("nodes").arr().flatMap { item ->
                val node=item.obj().checkedNode()
                val uuid=node.required("uuid").lowercase()
                if(!ids.add(uuid) || listOf("isConnected","isDisabled","isConnecting").any {
                        (node[it] as? JsonPrimitive)?.isString!=false
                    })throw Problem(Fault.FORMAT)
                node.nodeSamples(settings,now)
            }
        }
        if(rows!=null)samples+=rows
    }

    // Ascending IDs keep appends at the end. Only a fully validated page
    // advances the cursor, even when a later page fails.
    private suspend fun users() {
        var lastId=0L
        val lastSelected=settings.targets.users.maxOfOrNull { it.toLong() }
        repeat(ALERT_PAGES) {
            val page=read(AlertSource.USERS) {
                val data=api.users(UserFilter(desc=false,start=offset),ALERT_PAGE_SIZE)
                val size=data.rows.size
                if(size>ALERT_PAGE_SIZE || size>0 && size>data.total-offset || size==0 && offset<data.total)
                    throw Problem(Fault.FORMAT)
                for(row in data.rows) {
                    val id=row.number("id")
                    if(id<=lastId)throw Problem(Fault.FORMAT)
                    lastId=id
                }
                data
            } ?: return
            if(page.rows.isEmpty() && offset>0) {
                offset=0 // The list shrank. Restart without pruning.
                return
            }
            for(row in page.rows) {
                samples+=row.userSamples(settings,now)
                if(AlertTopic.DEVICE_LIMIT in settings.topics && settings.targets.user(row.required("id")))
                    row.individualLimit()?.let { limits+=it }
            }
            if(!page.hasNext || lastSelected!=null && lastId>=lastSelected) {
                offset=0
                usersComplete=true
                return
            }
            offset=page.nextOffset()
        }
    }

    private suspend fun activeLimits():List<DeviceLimit> {
        val overrides=if(limits.any { it.squad!=null })read(AlertSource.SQUADS) {
            api.get("external-squads").obj().hwidOverrides()
        }.orEmpty() else emptyMap()
        val known=limits.filter { it.squad==null || it.squad in overrides }
        val global=if(known.any { it.limit>0 && (it.squad==null || overrides[it.squad]==null) })read(AlertSource.HWID_SETTINGS) {
            api.get("subscription-settings").obj().hwidEnabled() ?: false
        } else null
        return known.filter { limit ->
            val enabled=if(limit.limit==0)false else limit.squad?.let { overrides[it] } ?: global
            if(enabled==false)samples+=limit.sample(null)
            enabled==true
        }
    }

    private suspend fun deviceSamples() {
        if(!selected(AlertSource.DEVICES))return
        val active=activeLimits()
        val trackNew=AlertTopic.NEW_DEVICE in settings.topics
        if(!trackNew && active.isEmpty()) {
            if(settings.topics.none { it.source==AlertSource.DEVICES })
                read(AlertSource.DEVICES) { api.get("hwid/devices",alertDeviceQuery(0)).obj() }
            return
        }
        var first:DevicePages?=null
        for(pass in 0 until ALERT_DEVICE_PASSES) {
            val pages=DevicePages(settings.targets)
            var complete=false
            for(index in 0 until ALERT_DEVICE_PAGES) {
                read(AlertSource.DEVICES) {
                    val query=alertDeviceQuery(index*ALERT_DEVICE_PAGE_SIZE)
                    pages.append(api.get("hwid/devices",query).obj())
                } ?: return
                if(pages.oversized) {
                    oversized=true
                    return
                }
                if(pages.complete) {
                    api.devicePassComplete()
                    complete=true
                    break
                }
            }
            if(!complete)return
            val previous=first
            if(previous==null) {
                first=pages
            } else {
                // Equal total does not freeze offset pages. Publish only two
                // complete passes with an identical normalized membership;
                // this rejects a mix of two states without a server snapshot.
                if(previous.membership()!=pages.membership()) {
                    incomplete+=AlertSource.DEVICES
                    return
                }
                val snapshot=pages.snapshot()
                if(trackNew)devices=snapshot
                val counts=snapshot.owners.values.groupingBy { it }.eachCount()
                for(limit in active)samples+=limit.sample(counts[limit.user] ?: 0)
                return
            }
        }
    }

    suspend fun run():AlertPoll {
        read(AlertSource.METADATA) { api.checkVersion() }
        nodes()
        read(AlertSource.BILLING) {
            api.billingNodes().rows.mapNotNull { it.billingSample(settings,now) }
        }?.let { samples+=it }
        if(selected(AlertSource.USERS)) {
            if(settings.topics.any { it.source==AlertSource.USERS || it==AlertTopic.DEVICE_LIMIT })users()
            else read(AlertSource.USERS) { api.users(UserFilter(desc=false),ALERT_PAGE_SIZE) }
        }
        deviceSamples()
        if(succeeded.isEmpty() && denied.isNotEmpty() && fault==null)throw Problem(Fault.FORBIDDEN)
        if(AlertTopic.ACCESS in settings.topics) {
            for(source in succeeded+denied)samples+=AlertSample(AlertTopic.ACCESS,source.path,
                AlertMark(if(source in denied)1 else 0))
        }
        val unreachable=succeeded.isEmpty() && denied.isEmpty() && onlyContactErrors && fault?.contactFailure==true
        return AlertPoll(samples,offset,usersComplete,fault,succeeded,denied,devices,oversized,
            contactFailed=unreachable,incomplete=if(succeeded.isEmpty())emptySet() else incomplete)
    }
}

internal suspend fun Gateway.pollAlerts(
    settings:AlertSettings,start:Int,now:Instant,allowed:Set<AlertSource> = settings.sources,
    paused:Set<AlertSource> = emptySet(),checkAccess:suspend ()->Unit={}
):AlertPoll {
    if(!settings.enabled || settings.topics.isEmpty())return AlertPoll(emptyList(),start,false,null)
    // The caller has already separated approved GET sources from deliverable
    // topics. settings.topics only controls which samples may be produced.
    return AlertScan(this,settings,start,now,allowed,paused,checkAccess).run()
}
