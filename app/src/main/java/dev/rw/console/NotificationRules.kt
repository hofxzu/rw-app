package dev.rw.console

import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

internal enum class AlertTopic(val channel:String,val title:Label,val source:AlertSource?=null) {
    NODES("node_status",Label("Доступность нод","Node availability"),AlertSource.NODES),
    EXPIRY("subscription_expiry",Label("Срок подписки","Subscription expiry"),AlertSource.USERS),
    TRAFFIC("traffic_usage",Label("Расход трафика","Traffic usage"),AlertSource.USERS),
    PANEL("panel_status",Label("Доступность панели","Panel availability")),
    ACCESS("monitor_access",Label("Доступ фонового токена","Background token access")),
    NODE_TRAFFIC("node_traffic",Label("Лимит трафика нод","Node traffic limit"),AlertSource.NODES),
    LOAD("node_online_users",Label("Пользователи онлайн на ноде","Online users per node"),AlertSource.NODES),
    XRAY("xray_restart",Label("Перезапуск Xray","Xray restart"),AlertSource.NODES),
    BILLING("vps_billing",Label("Оплата VPS","VPS billing"),AlertSource.BILLING),
    FIRST_CONNECTION("first_connection",Label("Первое подключение","First connection"),AlertSource.USERS),
    NEW_DEVICE("new_device",Label("Новое устройство HWID","New HWID device"),AlertSource.DEVICES),
    DEVICE_LIMIT("device_limit",Label("Лимит устройств HWID","HWID device limit"),AlertSource.DEVICES)
}

internal val legacyTopics=setOf(AlertTopic.NODES,AlertTopic.EXPIRY,AlertTopic.TRAFFIC)
internal val AlertTopic.forNode get()=source==AlertSource.NODES || this==AlertTopic.BILLING
internal val AlertTopic.forUser get()=source==AlertSource.USERS || source==AlertSource.DEVICES
internal fun AlertTopic.missingSource(denied:Set<AlertSource>)=
    source!=null && source in denied || this==AlertTopic.DEVICE_LIMIT && AlertSource.USERS in denied

internal const val ALERT_SELECTION_LIMIT=100
internal fun validAlertUser(value:String)=value.toLongOrNull()?.let { it in 1..9007199254740991L && it.toString()==value }==true

internal data class AlertTargets(val nodes:Set<String> = emptySet(),val users:Set<String> = emptySet()) {
    init {
        require(nodes.size<=ALERT_SELECTION_LIMIT && nodes.all { uuidPattern.matches(it) && it==it.lowercase() })
        require(users.size<=ALERT_SELECTION_LIMIT && users.all(::validAlertUser))
    }
    fun node(uuid:String)=nodes.isEmpty() || uuid in nodes
    fun user(id:String)=users.isEmpty() || id in users
    override fun toString()="AlertTargets(redacted)"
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
        // There is only one panel. If a failed notification is still queued
        // when connectivity changes again, report the latest state.
        if(topic==AlertTopic.PANEL)counts.clear()
        singleId=if(counts.isEmpty() && (topic.source==AlertSource.NODES || topic.forUser))id else null
        val count=counts[level] ?: 0
        if(count<Int.MAX_VALUE)counts[level]=count+1
    }

    fun batch()=AlertBatch(topic,counts.toMap(),singleId)
}

internal data class AlertSettings(
    val enabled:Boolean=false,
    val topics:Set<AlertTopic> = legacyTopics,
    val minutes:Int=30,
    val days:Int=3,
    val percentages:Set<Int> = setOf(80,100),
    val nodePercentages:Set<Int> = setOf(80),
    val onlineLimit:Int=100,
    val billingDays:Int=3,
    val targets:AlertTargets=AlertTargets()
) {
    init {
        require(minutes in intervals && days in warnings && billingDays in warnings)
        require(percentages.isNotEmpty() && thresholds.containsAll(percentages))
        require(nodeThresholds.containsAll(nodePercentages) && onlineLimit in 1..1_000_000)
    }
    private fun explicitSources(selected:Set<AlertTopic>):Set<AlertSource> = buildSet {
        selected.mapNotNullTo(this) { it.source }
        if(AlertTopic.DEVICE_LIMIT in selected) {
            add(AlertSource.USERS)
            add(AlertSource.HWID_SETTINGS)
            add(AlertSource.SQUADS)
        }
    }
    // Panel/access checks share existing requests. Only a standalone monitor
    // needs metadata. Squad overrides are fetched only for relevant users.
    val sources:Set<AlertSource> get()=buildSet {
        addAll(explicitSources(topics))
        if(isEmpty() && topics.isNotEmpty())add(AlertSource.METADATA)
    }
    fun availableSources(paused:Set<AlertSource>):Set<AlertSource> {
        if(paused.isEmpty())return sources
        val active=topics.filterNot { it.missingSource(paused) }.toSet()
        return copy(topics=active).sources.intersect(sources)-paused
    }
    // Deliverable topics only decide what can be shown. Approved reads are
    // separate. Panel/access may reuse an approved diagnostic read without
    // silently adding metadata or another scope.
    fun scanSources(
        deliverable:Set<AlertTopic>, approved:Set<AlertSource>, paused:Set<AlertSource>
    ):Set<AlertSource> {
        val active=deliverable.filterNot { it.missingSource(paused) }.toSet()
        if(active.isEmpty())return emptySet()
        val needed=explicitSources(active).intersect(sources)-paused
        val allowed=needed.intersect(approved)
        if(allowed.isNotEmpty()||active.none { it==AlertTopic.PANEL || it==AlertTopic.ACCESS })return allowed
        val diagnostic=availableSources(paused).intersect(approved)
        val pick=AlertSource.entries.firstOrNull {
            it in diagnostic && it!=AlertSource.HWID_SETTINGS && it!=AlertSource.SQUADS
        } ?: return emptySet()
        return setOf(pick)
    }
    fun resetSince(old:AlertSettings):Set<AlertTopic> = buildSet {
        addAll(old.topics-topics)
        addAll(topics-old.topics)
        if(days!=old.days)add(AlertTopic.EXPIRY)
        if(percentages!=old.percentages)add(AlertTopic.TRAFFIC)
        if(nodePercentages!=old.nodePercentages)add(AlertTopic.NODE_TRAFFIC)
        if(onlineLimit!=old.onlineLimit)add(AlertTopic.LOAD)
        if(billingDays!=old.billingDays)add(AlertTopic.BILLING)
        if(targets.nodes!=old.targets.nodes)addAll(AlertTopic.entries.filter { it.forNode })
        if(targets.users!=old.targets.users)addAll(AlertTopic.entries.filter { it.forUser })
    }
    companion object {
        val intervals=listOf(15,30,60,120)
        val warnings=listOf(1,3,7,14)
        val nodeThresholds=listOf(50,75,80,90,95)
        val thresholds=nodeThresholds+100
    }
}

// One observation per entity and category. Unknown is distinct from a
// measured zero. The optional trailing value and configured reset day extend
// the 1.2.0 encrypted mark; old marks without resetDay keep zero.
internal data class AlertMark(val level:Int,val period:Long=0,val value:Long=0,val resetDay:Int=0)
internal const val UNKNOWN_LEVEL=-1
private const val LOAD_BAND=-2

// One valid response is enough to confirm the panel is reachable. Both
// directions of the load alarm need two samples outside the dead band.
private fun AlertMark.confirm(previous:AlertMark?,panel:Boolean):AlertMark? {
    if(level==LOAD_BAND)return previous?.copy(value=0) ?: AlertMark(0)
    if(previous==null)return takeUnless { level==UNKNOWN_LEVEL || panel && level!=0 }
    if(level==UNKNOWN_LEVEL || level==previous.level)return previous.copy(value=0)
    if(panel && level==0 || previous.value!=0L)return this
    return previous.copy(value=1)
}

internal data class AlertSample(
    val topic:AlertTopic,val id:String,val mark:AlertMark?,val connecting:Boolean=false,val onResetDay:Boolean=false
) {
    private fun AlertMark.counterReset(previous:AlertMark)=
        previous.period!=0L && period>previous.period && value<previous.value

    // A manual reset inside the same period may leave a nonzero counter.
    // Less than half of the last observed value is a new baseline; smaller
    // fluctuations keep the previous level and cannot re-arm it.
    private fun AlertMark.significantDrop(previous:AlertMark)=
        previous.value>0L && value<=(previous.value-1)/2

    // Changing trafficResetDay recalculates the period month without any
    // counter reset. It can move the anchor at most one month back while the
    // calendar itself moves forward; anything further is a clock rollback.
    private fun AlertMark.resetDayChanged(previous:AlertMark)=
        resetDay!=0 && previous.resetDay!=0 && resetDay!=previous.resetDay

    private fun AlertMark.oneMonthBack(previous:AlertMark):Boolean {
        if(period<=0L || previous.period<=0L)return false
        val moved=YearMonth.from(LocalDate.ofEpochDay(period))
        return moved.plusMonths(1)==YearMonth.from(LocalDate.ofEpochDay(previous.period))
    }

    fun updated(previous:AlertMark?):AlertMark? {
        if(connecting)return previous
        val next=mark ?: return null
        if(topic==AlertTopic.PANEL || topic==AlertTopic.LOAD)return next.confirm(previous,topic==AlertTopic.PANEL)
        if(previous==null)return next
        return when(topic) {
            // Temporary clock/status regressions must not re-arm the same term.
            AlertTopic.EXPIRY -> if(previous.period==next.period && previous.level>next.level)previous else next
            AlertTopic.BILLING -> when {
                next.value<previous.value -> previous
                previous.period==next.period -> next.copy(level=maxOf(previous.level,next.level))
                else -> next
            }
            AlertTopic.TRAFFIC -> when {
                next.period==0L -> next.copy(period=previous.period)
                next.period<previous.period -> previous
                else -> next
            }
            AlertTopic.NODE_TRAFFIC -> when {
                next.period==0L -> if(previous.period==0L)next else previous
                previous.period==0L -> next
                next.period<previous.period -> when {
                    // A reset-day change recalculated the anchor; a legacy
                    // mark without the day is migrated by the same bound.
                    next.resetDayChanged(previous) && next.oneMonthBack(previous) -> next
                    previous.resetDay==0 && next.resetDay!=0 && next.oneMonthBack(previous) -> next
                    // A smaller period with the same schedule is a clock rollback.
                    else -> previous
                }
                // A reset-day change that moves the anchor forward is not a
                // scheduled counter reset either. Keep the reached level.
                next.resetDayChanged(previous) && next.period>previous.period -> when {
                    next.value==0L || next.significantDrop(previous) -> next
                    else -> next.copy(level=maxOf(previous.level,next.level),value=maxOf(previous.value,next.value))
                }
                // Nodes lack a last-reset timestamp. Require actual zero or a
                // drop across the scheduled boundary or below half of the
                // previous actual value, never just a new date or small noise.
                next.value==0L || next.counterReset(previous) || next.significantDrop(previous) -> next
                // The reset task runs during the day. Do not keep waiting
                // for a drop weeks after the boundary has passed.
                else -> next.copy(level=maxOf(previous.level,next.level),
                    period=if(onResetDay && previous.period!=0L)previous.period else next.period,
                    value=maxOf(previous.value,next.value))
            }
            AlertTopic.FIRST_CONNECTION -> if(previous.level==1 || next.level==0)previous else next
            else -> next
        }
    }

    fun crossing(previous:AlertMark?):Int? {
        val next=updated(previous) ?: return null
        if(previous==null)return null
        return when(topic) {
            AlertTopic.NODES,AlertTopic.PANEL,AlertTopic.LOAD -> next.level.takeIf { it!=previous.level }
            AlertTopic.EXPIRY -> {
                val renewed=previous.level==2 && next.period>previous.period
                next.level.takeIf { it>0 && (it>previous.level || renewed) }
            }
            AlertTopic.TRAFFIC, AlertTopic.NODE_TRAFFIC -> {
                val reset=if(topic==AlertTopic.NODE_TRAFFIC)
                    next.counterReset(previous) && !next.resetDayChanged(previous)
                else next.period>previous.period
                next.level.takeIf { it>0 && (it>previous.level || reset) }
            }
            AlertTopic.BILLING -> next.level.takeIf { it>0 && (it>previous.level || next.period!=previous.period) }
            AlertTopic.XRAY -> 1.takeIf { next.period==previous.period && next.value in 1L until previous.value }
            AlertTopic.FIRST_CONNECTION -> 1.takeIf { previous.level==0 && next.level==1 && next.period>=previous.period }
            AlertTopic.DEVICE_LIMIT,AlertTopic.ACCESS -> 1.takeIf { previous.level==0 && next.level==1 }
            AlertTopic.NEW_DEVICE -> null // Compared as a complete set in the history transaction.
        }
    }
}

internal fun String.instantOrNull()=runCatching { Instant.parse(this).toEpochMilli() }.getOrNull()

// Compare integers at the exact boundary, including limits near Long.MAX_VALUE.
internal fun trafficLevel(used:Long,limit:Long,thresholds:Set<Int>):Int {
    require(limit>0 && used>=0)
    return thresholds.maxOf { p ->
        val boundary=limit/100*p + (limit%100*p+99)/100
        if(used>=boundary)p else 0
    }
}

internal fun JsonObject.userSamples(settings:AlertSettings,now:Instant):List<AlertSample> = buildList {
    val id=required("id")
    if(!settings.targets.user(id))return@buildList
    val disabled=text("status")=="DISABLED"
    if(AlertTopic.FIRST_CONNECTION in settings.topics) {
        // Only an explicit null establishes "never connected". A missing
        // field, onlineAt or a last node is not evidence of a first login.
        val first=child("userTraffic")["firstConnectedAt"]
        val at=(first as? JsonPrimitive)?.takeIf { it.isString }?.content?.instantOrNull()
        val observed=now.toEpochMilli()
        if(first==JsonNull)add(AlertSample(AlertTopic.FIRST_CONNECTION,id,AlertMark(0,observed)))
        else if(at!=null && at in 1..observed)add(AlertSample(AlertTopic.FIRST_CONNECTION,id,AlertMark(1,at)))
    }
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

private fun JsonObject.nodeTraffic(id:String,settings:AlertSettings,now:Instant):AlertSample {
    val tracking=(get("isTrafficTrackingActive") as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
    val limit=trafficBytes("trafficLimitBytes")
    val used=trafficBytes("trafficUsedBytes")
    val empty=AlertSample(AlertTopic.NODE_TRAFFIC,id,null)
    if(nodeState=="DISABLED" || tracking==false || limit==0L || get("trafficLimitBytes")==JsonNull)return empty
    if(tracking==null || limit==null || used==null)return empty.copy(connecting=true)
    val day=when(get("trafficResetDay")) {
        JsonNull -> 1
        else -> (get("trafficResetDay") as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    }
    val today=now.atOffset(ZoneOffset.UTC).toLocalDate()
    val configured=day?.takeIf { it in 1..31 }
    val resetDay=configured?.coerceAtMost(today.lengthOfMonth())
    val period=if(resetDay!=null) {
        val month=if(today.dayOfMonth>=resetDay)today else today.minusMonths(1)
        month.withDayOfMonth(1).toEpochDay()
    } else 0L
    return empty.copy(mark=AlertMark(trafficLevel(used,limit,settings.nodePercentages+100),
        period,used,configured ?: 0),onResetDay=resetDay==today.dayOfMonth)
}

internal fun JsonObject.nodeSamples(settings:AlertSettings,now:Instant):List<AlertSample> = buildList {
    val id=required("uuid").lowercase()
    if(!settings.targets.node(id))return@buildList
    val state=nodeState
    if(AlertTopic.NODES in settings.topics) {
        val mark=when(state) {
            "ONLINE" -> AlertMark(0)
            "OFFLINE" -> AlertMark(1)
            else -> null
        }
        add(AlertSample(AlertTopic.NODES,id,mark,connecting=state=="CONNECTING"))
    }
    if(AlertTopic.NODE_TRAFFIC in settings.topics)add(nodeTraffic(id,settings,now))
    val uptime=trafficBytes("xrayUptime")?.takeIf { it>0 }
    if(AlertTopic.LOAD in settings.topics) {
        val online=trafficBytes("usersOnline")
        val level=when {
            // The panel returns zeros for both values when its hot cache is empty.
            online==null || online==0L && uptime==null -> UNKNOWN_LEVEL
            online>=settings.onlineLimit -> 1
            online<=settings.onlineLimit*9L/10 -> 0
            else -> LOAD_BAND
        }
        add(AlertSample(AlertTopic.LOAD,id,if(state=="ONLINE")AlertMark(level) else null))
    }
    if(AlertTopic.XRAY in settings.topics) {
        val epoch=when(this@nodeSamples["lastStatusChange"]) {
            null,JsonNull -> 0L
            else -> text("lastStatusChange").instantOrNull()
        }
        val mark=if(state=="ONLINE" && uptime!=null && epoch!=null)AlertMark(1,epoch,uptime) else null
        add(AlertSample(AlertTopic.XRAY,id,mark))
    }
}

internal fun JsonObject.billingSample(settings:AlertSettings,now:Instant):AlertSample? {
    if(AlertTopic.BILLING !in settings.topics)return null
    if(!settings.targets.node(text("nodeUuid").lowercase()))return null
    val dueAt=text("nextBillingAt").instantOrNull() ?: return null
    val due=Instant.ofEpochMilli(dueAt).atOffset(ZoneOffset.UTC).toLocalDate()
    val today=now.atOffset(ZoneOffset.UTC).toLocalDate()
    val level=when {
        due<today -> 2
        due<=today.plusDays(settings.billingDays.toLong()) -> 1
        else -> 0
    }
    val updated=text("updatedAt").instantOrNull() ?: return null
    return AlertSample(AlertTopic.BILLING,required("uuid").lowercase(),AlertMark(level,due.toEpochDay(),updated))
}
