package dev.rw.console

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

fun formatLoad(value:String,locale:Locale):String {
    val number=value.toBigDecimalOrNull()?.takeIf{it.signum()>=0} ?: return "—"
    return NumberFormat.getNumberInstance(locale).apply {
        isGroupingUsed=false
        minimumFractionDigits=0
        maximumFractionDigits=3
        roundingMode=RoundingMode.HALF_UP
    }.format(number)
}

// System stats encodes lifetime bytes as an exact decimal string, unlike RAM and RSS.
internal fun dashboardLifetimeBytes(nodes:JsonObject):BigInteger? =
    (nodes["totalBytesLifetime"] as? JsonPrimitive)?.takeIf{it.isString}?.content
        ?.takeIf{it.length in 1..100 && it.all{c->c in '0'..'9'}}?.toBigIntegerOrNull()
internal fun dashboardMemoryTotal(memory:JsonObject):Long? = memory.trafficBytes("total")?.takeIf{it>0}
internal fun dashboardMetricTotal(parts:List<JsonObject>,key:String):BigInteger? {
    var total=BigInteger.ZERO
    for(part in parts) {
        val value=part.trafficBytes(key) ?: return null
        total=total.add(BigInteger.valueOf(value))
    }
    return total
}
internal fun dashboardStatusCounts(counts:JsonObject):List<Long>? {
    return statuses.map {counts.trafficBytes(it) ?: return null}
}
internal fun dashboardRuntimeMetrics(health:JsonObject?):List<JsonObject>? {
    val rows=health?.get("runtimeMetrics") as? JsonArray ?: return null
    return rows.filterIsInstance<JsonObject>().takeIf{it.size==rows.size}
}
private fun JsonObject.countText(key:String)=trafficBytes(key)?.toString() ?: "—"
private fun JsonObject.statText(key:String)=(get(key) as? JsonPrimitive)?.takeIf{it.isString}?.content?.takeIf{it.isNotBlank()}
private fun JsonObject.loadText(key:String)=(get(key) as? JsonPrimitive)?.takeUnless{it.isString}?.contentOrNull.orEmpty()

@Composable internal fun MetricValue(title:String,value:String,modifier:Modifier) {
    Column(modifier.semantics(mergeDescendants=true){},verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Text(title,color=glassInk,style=MaterialTheme.typography.bodySmall)
        Text(value,color=palette.onBackground,style=MaterialTheme.typography.titleLarge.copy(fontSize=21.sp,fontWeight=FontWeight.SemiBold,
            letterSpacing=(-.6).sp,fontFeatureSettings="tnum"))
    }
}

@Composable private fun LiveSummary(online:String,total:String,nodeTotal:String,today:String,
    counts:JsonObject,distribution:List<Long>?) {
    val summary:@Composable () -> Unit = {
        Column(Modifier.padding(horizontal=21.dp,vertical=18.dp)) {
            Column(Modifier.semantics(mergeDescendants=true) {}) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(if(online=="—")muted else green,CircleShape))
                    Text(tr("Сейчас онлайн","Online now"),color=glassInk,style=MaterialTheme.typography.titleSmall)
                }
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Text(online,Modifier.alignByBaseline().weight(1f,fill=false),color=palette.onBackground,style=MaterialTheme.typography.headlineMedium.copy(
                        fontWeight=FontWeight.SemiBold,fontSize=54.sp,lineHeight=62.sp,letterSpacing=(-2.7).sp))
                    Text(tr("из ","of ")+total,Modifier.alignByBaseline(),color=glassInk,style=MaterialTheme.typography.titleMedium.copy(fontSize=17.sp))
                }
            }
            Spacer(Modifier.height(13.dp))
            HorizontalDivider(color=palette.onSurface.copy(alpha=.17f),thickness=.6.dp)
            Spacer(Modifier.height(13.dp))
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                MetricValue(tr("На нодах","Online on nodes"),nodeTotal,Modifier.weight(1f))
                MetricValue(tr("Трафик сегодня","Traffic today"),today,Modifier.weight(1f))
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if(maxWidth>=690.dp && LocalDensity.current.fontScale<=1.16f) {
            Box(Modifier.fillMaxWidth().neutralGlass(30.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { summary() }
                    VerticalDivider(Modifier.height(126.dp),thickness=.6.dp,color=palette.onSurface.copy(.17f))
                    Box(Modifier.weight(1.1f).padding(horizontal=16.dp)) { UserDistribution(counts,total,distribution,true) }
                }
            }
        } else Column(verticalArrangement=Arrangement.spacedBy(gap)) {
            Box(Modifier.fillMaxWidth().neutralGlass(30.dp)) { summary() }
            UserDistribution(counts,total,distribution,false)
        }
    }
}

@Composable private fun UserDistribution(counts:JsonObject,total:String,values:List<Long>?,onGlass:Boolean) {
    val caption=if(onGlass)glassInk else muted
    Column(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=10.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            SectionTitle(tr("Пользователи","Users"),Modifier.weight(1f))
            Text(tr("Всего ","Total ")+total,style=MaterialTheme.typography.labelMedium,color=caption)
        }
        Spacer(Modifier.height(16.dp))
        if(values!=null)Row(Modifier.fillMaxWidth().height(8.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
            values.forEachIndexed { i,n ->
                if(n>0)Spacer(Modifier.weight(n.toFloat()).fillMaxHeight().background(statusColor(statuses[i]),CircleShape))
            }
        }
        Spacer(Modifier.height(4.dp))
        statuses.chunked(2).forEach { pair ->
            Row(horizontalArrangement=Arrangement.spacedBy(32.dp),modifier=Modifier.padding(top=12.dp)) {
                pair.forEach { key ->
                    Row(Modifier.weight(1f).semantics(mergeDescendants=true) {},verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(statusColor(key),CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Text(statusText(key),Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium.copy(fontSize=13.sp),color=caption)
                        Text(counts.trafficBytes(key)?.toString()?:"—",style=MaterialTheme.typography.titleMedium,color=palette.onBackground)
                    }
                }
            }
        }
    }
}

@Composable private fun TrafficPeriod(label:String,current:String,change:String) {
    val large=LocalDensity.current.fontScale>1.16f
    val negative=change.startsWith('-')
    val delta=if(change.isBlank()) "" else (if(negative)"↘ " else "↗ ")+change
    val tint=if(negative)palette.error else green
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants=true){}.heightIn(min=48.dp).padding(vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium.copy(fontSize=13.sp),color=muted)
        Column(Modifier.weight(if(large)1.22f else 1.15f),horizontalAlignment=Alignment.End) {
            Text(current,style=MaterialTheme.typography.titleSmall.copy(fontFeatureSettings="tnum",letterSpacing=(-.2).sp),color=palette.onBackground)
            if(large)Small(delta,color=tint)
        }
        if(!large)Text(delta,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,color=tint,textAlign=TextAlign.End)
    }
}

@Composable fun Dashboard(m: PanelModel,s: Summary) {
    val locale=if(m.russian) Locale.forLanguageTag("ru-RU") else Locale.ENGLISH
    val unit=tr(" мс"," ms")
    fun millis(raw:String)=formatLoad(raw,locale).let { if(it=="—")it else it+unit }
    val stats=s.stats
    val users=stats.child("users")
    val counts=users.child("statusCounts")
    val online=stats.child("onlineStats")
    val bw=s.traffic
    val memory=stats.child("memory")
    val runtimeMetrics=dashboardRuntimeMetrics(s.health)
    val parts=runtimeMetrics.orEmpty()
    val distribution=dashboardStatusCounts(counts)
    LazyColumn(Modifier.fillMaxSize().testTag("dashboard"),contentPadding=screenPadding(6.dp),
        verticalArrangement=Arrangement.spacedBy(gap)) {
        item {
            LiveSummary(online.countText("onlineNow"),users.countText("totalUsers"),
                stats.child("nodes").countText("totalOnline"),bw?.child("bandwidthLastTwoDays")?.statText("current")?:"—",
                counts,distribution)
        }
        if(s.partial.isNotEmpty())item {
            Small(tr("Часть показателей недоступна. ","Some metrics are unavailable. ")+describe(s.partial.first()),color=amber)
        }
        if(bw!=null)item {
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                SectionTitle(tr("Трафик","Traffic"),Modifier.padding(horizontal=5.dp))
                Group {
                    listOf(
                        "bandwidthLastSevenDays" to tr("7 дней","7 days"),
                        "bandwidthLast30Days" to tr("30 дней","30 days"),
                        "bandwidthCalendarMonth" to tr("Этот месяц","This month"),
                        "bandwidthCurrentYear" to tr("Этот год","This year")
                    ).forEachIndexed { i,(key,title) ->
                        if(i>0)HorizontalDivider(color=quietLine,thickness=.65.dp)
                        val data=bw.child(key)
                        TrafficPeriod(title,data.statText("current") ?: "—",data.statText("difference").orEmpty())
                    }
                }
            }
        }
        item {
            LowerSection {
                if(!m.demo)Small(m.panelVersionLabel)
                SectionTitle(tr("Статистика онлайна","Online statistics"))
                Value(tr("Сегодня","Today"),online.countText("lastDay"))
                Value(tr("За неделю","Last week"),online.countText("lastWeek"))
                Value(tr("Ни разу","Never online"),online.countText("neverOnline"))
            }
        }
        item {
            LowerSection {
                SectionTitle(tr("Система","System"))
                Value(tr("Всего трафика","Total traffic"),dashboardLifetimeBytes(stats.child("nodes"))?.let(::statsBytes) ?: "—")
                Value(tr("Ядра CPU","CPU cores"),stats.child("cpu").countText("cores"))
                Traffic(memory.trafficBytes("used"),dashboardMemoryTotal(memory),"RAM")
                Value(tr("Время работы","Uptime"),duration(uptimeSeconds(stats["uptime"])))
            }
        }
        if(s.health!=null && runtimeMetrics==null) item {
            Small(tr("Показатели процессов недоступны.","Process metrics unavailable."),color=amber)
        }
        if(parts.isNotEmpty()) item {
            LowerSection {
                SectionTitle(tr("Нагрузка Remnawave","Remnawave usage"))
                Value(tr("Всего процессов","Processes"),parts.size.toString())
                Value(tr("Всего памяти","Memory"),dashboardMetricTotal(parts,"rss")?.let(::statsBytes) ?: "—")
                Value(tr("Память кучи","Heap used"),dashboardMetricTotal(parts,"heapUsed")?.let(::statsBytes) ?: "—")
                parts.forEach { process ->
                    SectionRule()
                    Value(process.text("instanceType").uppercase()+" · "+process.text("instanceId"),process.trafficBytes("rss")?.let(::bytes) ?: "—")
                    Value(tr("Цикл событий","Event loop"),millis(process.loadText("eventLoopDelayMs")))
                    Value(tr("99-й процентиль","P99"),millis(process.loadText("eventLoopP99Ms")))
                }
            }
        }
    }
}

@Composable internal fun LowerSection(content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal=5.dp,vertical=10.dp),
        verticalArrangement=Arrangement.spacedBy(13.dp),content=content)
}

@Composable fun Value(label:String,value:String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants=true){},horizontalArrangement=Arrangement.spacedBy(16.dp),
        verticalAlignment=Alignment.Top) {
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium.copy(fontSize=13.sp,lineHeight=18.sp),color=muted)
        Text(value.ifBlank { "—" },Modifier.weight(1.35f),
            style=MaterialTheme.typography.titleSmall,textAlign=TextAlign.End)
    }
}
internal fun uptimeSeconds(value:JsonElement?):Long? {
    val number=(value as? JsonPrimitive)?.takeUnless{it.isString}?.contentOrNull?.toBigDecimalOrNull() ?: return null
    if(number.signum()<0)return null
    return runCatching {number.setScale(0,RoundingMode.FLOOR).longValueExact()}.getOrNull()
}
@Composable fun duration(seconds:Long?):String {
    if(seconds==null)return "—"
    if(seconds<60)return "$seconds"+tr(" сек."," s")
    val days=seconds/86400
    val hours=seconds%86400/3600
    return if(days>0) "$days"+tr(" д. "," d ")+"$hours"+tr(" ч."," h") else
        "$hours"+tr(" ч. "," h ")+(seconds%3600/60)+tr(" мин."," min")
}
@Composable fun Traffic(used:Long?,limit:Long?,label:String="") {
    val ratio=if(used!=null && limit!=null && limit>0) (used.toDouble()/limit).coerceIn(0.0,1.0).toFloat() else 0f
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants=true){},verticalArrangement=Arrangement.spacedBy(6.dp)) {
        if(label.isNotBlank()) Small(label)
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(used?.let(::bytes) ?: "—",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
            Small(when {limit==null -> tr("Нет данных","No data");limit>0 -> bytes(limit);else -> tr("Без лимита","Unlimited")})
        }
        if(used!=null && limit!=null && limit>0) {
            TrafficTrack(ratio,5.dp)
        }
    }
}

@Composable internal fun TrafficTrack(ratio:Float,height:androidx.compose.ui.unit.Dp,normal:Color=green) {
    val tint=when {ratio>=1 -> palette.error; ratio>=.85f -> amber; else -> normal}
    val progress by animateFloatAsState(ratio,tween(320,easing=softMotion),label="traffic progress")
    val track=quietLine
    Spacer(Modifier.fillMaxWidth().height(height).progressSemantics(ratio).drawBehind {
        val corners=CornerRadius(size.height/2f)
        drawRoundRect(track,cornerRadius=corners)
        val w=size.width*progress
        if(w>0f)drawRoundRect(tint,size=Size(w,size.height),cornerRadius=CornerRadius(minOf(w,size.height)/2f))
    })
}
