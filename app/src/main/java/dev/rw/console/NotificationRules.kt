package dev.rw.console

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

internal enum class AlertTopic(val channel:String,val title:Label) {
    NODES("node_status",Label("Доступность нод","Node availability")),
    EXPIRY("subscription_expiry",Label("Срок подписки","Subscription expiry")),
    TRAFFIC("traffic_usage",Label("Расход трафика","Traffic usage"))
}

internal data class AlertBatch(
    val topic:AlertTopic,val counts:Map<Int,Int>,val singleId:String?,
    val action:String=UUID.randomUUID().toString(),val retry:Boolean=false
)

// Keep a direct destination only for a single fresh transition. Any merge
// creates a new receipt so a late acknowledgement cannot remove new events.
internal class AlertChanges(private val topic:AlertTopic,pending:AlertBatch?=null) {
    init { require(pending==null || pending.topic==topic) }
    private val counts=pending?.counts.orEmpty().toMutableMap()
    private var singleId:String?=null

    fun add(level:Int,id:String) {
        singleId=if(counts.isEmpty())id else null
        val count=counts[level] ?: 0
        if(count<Int.MAX_VALUE)counts[level]=count+1
    }

    fun batch()=AlertBatch(topic,counts.toMap(),singleId)
}

internal data class AlertSettings(
    val enabled:Boolean=false,
    val topics:Set<AlertTopic> = AlertTopic.entries.toSet(),
    val minutes:Int=30,
    val days:Int=3,
    val percentages:Set<Int> = setOf(80,100)
) {
    init {
        require(minutes in intervals && days in warnings)
        require(percentages.isNotEmpty() && thresholds.containsAll(percentages))
    }
    companion object {
        val intervals=listOf(15,30,60,120)
        val warnings=listOf(1,3,7,14)
        val thresholds=listOf(50,75,80,90,95,100)
    }
}

// One observation per entity and category. Unknown data produces no observation.
// Disabled entities and unlimited plans explicitly end the previous baseline.
internal data class AlertMark(val level:Int,val period:Long=0)
internal data class AlertSample(val topic:AlertTopic,val id:String,val mark:AlertMark?,val connecting:Boolean=false) {
    fun updated(previous:AlertMark?):AlertMark? {
        if(connecting)return previous
        val next=mark ?: return null
        if(previous==null)return next
        return when(topic) {
            AlertTopic.NODES -> next
            // Temporary clock/status regressions must not re-arm the same term.
            AlertTopic.EXPIRY -> if(previous.period==next.period && previous.level>next.level)previous else next
            AlertTopic.TRAFFIC -> when {
                next.period==0L -> next.copy(period=previous.period)
                next.period<previous.period -> previous // Stale data from before a confirmed reset.
                else -> next
            }
        }
    }

    fun crossing(previous:AlertMark?):Int? {
        val next=updated(previous) ?: return null
        if(previous==null)return null
        return when(topic) {
            AlertTopic.NODES -> next.level.takeIf { it!=previous.level }
            AlertTopic.EXPIRY -> {
                val renewed=previous.level==2 && next.period>previous.period
                next.level.takeIf { it>0 && (it>previous.level || renewed) }
            }
            AlertTopic.TRAFFIC -> {
                val reset=next.period>previous.period
                next.level.takeIf { it>0 && (it>previous.level || reset) }
            }
        }
    }
}

private fun String.instantOrNull()=runCatching { Instant.parse(this).toEpochMilli() }.getOrNull()

// Compare integers at the exact boundary, including limits near Long.MAX_VALUE.
internal fun trafficLevel(used:Long,limit:Long,thresholds:Set<Int>):Int {
    require(limit>0 && used>=0)
    return thresholds.maxOf { p ->
        val boundary=limit/100*p + (limit%100*p+99)/100
        if(used>=boundary)p else 0
    }
}

private fun JsonObject.userSamples(settings:AlertSettings,now:Instant):List<AlertSample> = buildList {
    val id=required("id")
    val disabled=text("status")=="DISABLED"
    if(AlertTopic.EXPIRY in settings.topics) {
        val end=text("expireAt").instantOrNull()
        if(disabled)add(AlertSample(AlertTopic.EXPIRY,id,null))
        else if(end!=null) {
            val level=when {
                text("status")=="EXPIRED" || end<=now.toEpochMilli() -> 2
                end<=now.plus(settings.days.toLong(),ChronoUnit.DAYS).toEpochMilli() -> 1
                else -> 0
            }
            add(AlertSample(AlertTopic.EXPIRY,id,AlertMark(level,end)))
        }
    }
    if(AlertTopic.TRAFFIC in settings.topics) {
        val limit=trafficBytes("trafficLimitBytes")
        val used=child("userTraffic").trafficBytes("usedTrafficBytes")
        val reset=when(this@userSamples["lastTrafficResetAt"]) {
            null,JsonNull -> 0L
            else -> text("lastTrafficResetAt").instantOrNull()
        }
        if(disabled || limit==0L)add(AlertSample(AlertTopic.TRAFFIC,id,null))
        else if(limit!=null && used!=null && reset!=null) {
            val level=trafficLevel(used,limit,settings.percentages)
            add(AlertSample(AlertTopic.TRAFFIC,id,AlertMark(level,reset)))
        }
    }
}

private suspend fun Gateway.nodeSamples():List<AlertSample> {
    val ids=hashSetOf<String>()
    return get("nodes").arr().map { item ->
        val node=item.obj().checkedNode()
        val uuid=node.required("uuid").lowercase()
        if(!ids.add(uuid) || listOf("isConnected","isDisabled","isConnecting").any {
                (node[it] as? JsonPrimitive)?.isString!=false
            })throw Problem(Fault.FORMAT)
        val mark=when(node.nodeState) {
            "ONLINE" -> AlertMark(0)
            "OFFLINE" -> AlertMark(1)
            "DISABLED" -> null
            else -> return@map AlertSample(AlertTopic.NODES,uuid,null,connecting=true)
        }
        AlertSample(AlertTopic.NODES,uuid,mark)
    }
}

internal const val ALERT_PAGE_SIZE=100
internal const val ALERT_PAGES=8

internal val Fault.stopsMonitoring get()=this==Fault.UNAUTHORIZED || this==Fault.FORBIDDEN ||
    this==Fault.SESSION_EXPIRED || this==Fault.ADMIN_RESTRICTED || this==Fault.TOKEN

internal data class AlertPoll(
    val samples:List<AlertSample>,
    val nextStart:Int,
    val usersComplete:Boolean,
    val fault:Fault?
)

// No detail fan-out. Ascending ID keeps appends at the end. Only fully validated
// pages advance the saved offset, even when a later page fails.
internal suspend fun Gateway.pollAlerts(
    settings:AlertSettings,start:Int,now:Instant,checkAccess:suspend ()->Unit={}
):AlertPoll {
    val samples=mutableListOf<AlertSample>()
    var offset=start
    var fault:Fault?=null
    if(!settings.enabled)return AlertPoll(samples,start,false,null)
    if(AlertTopic.NODES in settings.topics) {
        checkAccess()
        try {
            samples+=nodeSamples()
        } catch(e:Problem) {
            if(e.fault !in setOf(Fault.FORMAT,Fault.MISSING))throw e
            fault=e.fault
        }
    }
    if(settings.topics.any { it!=AlertTopic.NODES }) {
        var lastId=0L
        try {
            repeat(ALERT_PAGES) {
                currentCoroutineContext().ensureActive()
                checkAccess()
                val page=users(UserFilter(desc=false,start=offset),ALERT_PAGE_SIZE)
                val size=page.rows.size
                if(size==0 && offset>0 && offset>=page.total) {
                    // The list shrank since the last run. Restart without pruning.
                    return AlertPoll(samples,0,false,fault)
                }
                if(size>ALERT_PAGE_SIZE || size>page.total-offset || size==0 && offset<page.total)
                    throw Problem(Fault.FORMAT)
                val batch=page.rows.flatMap { row ->
                    val id=row.number("id")
                    if(id<=lastId)throw Problem(Fault.FORMAT)
                    lastId=id
                    row.userSamples(settings,now)
                }
                samples+=batch
                if(!page.hasNext)return AlertPoll(samples,0,true,fault)
                offset=page.nextOffset()
            }
        } catch(e:Problem) {
            if(e.fault.stopsMonitoring)throw e
            fault=e.fault
        }
    }
    return AlertPoll(samples,offset,false,fault)
}
