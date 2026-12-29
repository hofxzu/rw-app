package dev.rw.console

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import java.time.Duration
import java.time.Instant

enum class Presence { ONLINE, OFFLINE, UNKNOWN, STALE }

// A previous positive observation expiring locally is not evidence of a disconnection.
data class UserSnapshot(val at:Instant,val elapsed:Long) {
    fun status(seen:Instant?,now:Long):Presence {
        if(seen==null || seen>at)return Presence.UNKNOWN
        val age=now-elapsed
        if(age !in 0L until 60_000L)return Presence.STALE
        val gap=Duration.between(seen,at)
        return when {
            gap.seconds>60 -> Presence.OFFLINE
            gap.plusMillis(age).seconds<=60 -> Presence.ONLINE
            else -> Presence.STALE
        }
    }
    companion object {
        fun current()=UserSnapshot(Instant.now(),SystemClock.elapsedRealtime())
    }
}

fun JsonObject.lastSeen():Instant? = runCatching { Instant.parse(child("userTraffic").text("onlineAt")) }.getOrNull()

@Composable fun PresenceLine(user:JsonObject,snapshot:UserSnapshot?,onGlass:Boolean=false) {
    val seen=remember(user) {user.lastSeen()}
    val status by produceState(Presence.UNKNOWN,snapshot,seen) {
        do {
            value=snapshot?.status(seen,SystemClock.elapsedRealtime()) ?: Presence.UNKNOWN
            if(value==Presence.STALE || value==Presence.UNKNOWN)break
            delay(1_000)
        } while(true)
    }
    val (title,color)=when(status) {
        Presence.ONLINE -> tr("Онлайн","Online") to green
        Presence.OFFLINE -> tr("Офлайн","Offline") to palette.error
        Presence.UNKNOWN -> tr("Нет данных об онлайне","Online status unknown") to amber
        Presence.STALE -> tr("Обновите данные","Refresh status") to amber
    }
    val stamp=if(seen!=null && snapshot!=null && seen<=snapshot.at)date(seen.toString(),true)else null
    val ink=if(onGlass)glassInk else muted
    val active=if(onGlass && status==Presence.ONLINE) {
        if(Dark.current)androidx.compose.ui.graphics.Color(0xFF77F4C7) else androidx.compose.ui.graphics.Color(0xFF005D44)
    } else color
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("presence-"+user.text("id")).semantics(mergeDescendants=true){}) {
        val last=tr("Последний онлайн","Last seen")
        val compact=maxWidth/LocalDensity.current.fontScale<280.dp || status==Presence.STALE
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).background(active,CircleShape))
                Small(title,Modifier.weight(1f),color=active)
                if(!compact && stamp!=null) {
                    androidx.compose.material3.Icon(Marks.Clock,last,Modifier.size(14.dp),tint=ink)
                    Small(stamp,color=ink)
                }
            }
            if(compact && stamp!=null)Small("$last · $stamp",color=ink)
        }
    }
}
