package dev.rw.console

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.UserManager
import kotlinx.coroutines.Job
import java.util.concurrent.TimeUnit

internal const val NOTIFICATION_JOB=701
// JobScheduler clamps flex to at least five minutes and 5% of the period.
internal fun alertFlexMinutes(minutes:Int)=maxOf(5,minutes/20)
private const val ALERT_ACTION="dev.rw.console.NOTIFICATION."
private const val ALERT_ID=0

// A restored batch may never have reached notify(). Only the same tap in
// the same notification slot proves that this update is already visible.
internal fun <T:Any> AlertBatch.isVisibleRetry(tap:T,activeTap:(String,Int)->T?)=
    retry && activeTap(topic.channel,ALERT_ID)==tap

// Only local labels and aggregate counts, shared with the encrypted log.
internal fun AlertTopic.event(level:Int,days:Int?=null):Label=when(this) {
    AlertTopic.NODES -> if(level==1)Label("Недоступны","Offline") else Label("Снова в сети","Back online")
    AlertTopic.EXPIRY -> when {
        level==2 -> Label("Истекли","Expired")
        days!=null -> Label("Истекают в течение $days дн.","Expiring within $days d")
        else -> Label("Скоро истекают","Expiring soon")
    }
    AlertTopic.TRAFFIC,AlertTopic.NODE_TRAFFIC -> if(level==100)Label("Лимит исчерпан","Limit reached")
        else Label("Достигли $level%","Reached $level%")
    AlertTopic.PANEL -> if(level==1)Label("Не удалось связаться с панелью дважды подряд","Could not reach the panel twice in a row")
        else Label("Связь с панелью восстановлена","Panel connection restored")
    AlertTopic.ACCESS -> when(level) {
        401 -> Label("401 · Фоновый токен отклонён","401 · Background token rejected")
        403 -> Label("403 · Доступ запрещён. Проверьте токен и права","403 · Access denied. Check the token and permissions")
        2 -> Label("Срок действия фонового токена истёк","Background token expired")
        else -> Label("Часть проверок недоступна. Проверьте права","Some checks are unavailable. Review permissions")
    }
    AlertTopic.LOAD -> if(level==1)Label("Достигнут порог онлайна","Online user threshold reached")
        else Label("Число пользователей онлайн снизилось","Online user count back down")
    AlertTopic.XRAY -> Label("Время работы Xray уменьшилось","Xray uptime decreased")
    AlertTopic.BILLING -> when {
        level==2 -> Label("Оплата просрочена","Payment overdue")
        days!=null -> Label("К оплате в течение $days дн. (UTC)","Due within $days d (UTC)")
        else -> Label("Скоро оплачивать","Due soon")
    }
    AlertTopic.FIRST_CONNECTION -> Label("Подключились впервые","Connected for the first time")
    AlertTopic.NEW_DEVICE -> Label("Добавлено устройств","Devices added")
    AlertTopic.DEVICE_LIMIT -> Label("Достигнут личный лимит устройств","Individual device limit reached")
}

internal fun Intent.notificationAction():String? =
    action?.takeIf { it.startsWith(ALERT_ACTION) }?.removePrefix(ALERT_ACTION)?.takeIf(uuidPattern::matches)

internal fun Context.notificationIntent(action:String)=Intent(this,MainActivity::class.java)
    .setAction(ALERT_ACTION+action)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

// No job extras, Activity or UI session. Android only starts this service in
// credential-encrypted mode. Check again before opening any app-private state.
class NotificationJobService:JobService() {
    private var running:Job?=null
    override fun onStartJob(params:JobParameters):Boolean {
        if(!getSystemService(UserManager::class.java).isUserUnlocked)return false
        val job=PanelNotifications.get(this).check(scheduled=true) ?: return false
        running=job
        job.invokeOnCompletion {
            Handler(Looper.getMainLooper()).post {
                if(running===job) {
                    running=null
                    jobFinished(params,false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params:JobParameters):Boolean {
        val job=running
        running=null
        job?.cancel()
        return false
    }

    override fun onDestroy() {
        val job=running
        running=null
        job?.cancel()
        super.onDestroy()
    }
}

internal data class AlertNetwork(val handle:Long,val validated:Boolean)

internal interface NotificationSystem {
    fun now():Long=System.currentTimeMillis()
    fun network():AlertNetwork?=AlertNetwork(0,false)
    fun allowed():Boolean
    fun ready():Boolean
    fun unlocked():Boolean
    fun channels(russian:Boolean)
    fun available(topics:Set<AlertTopic>):Set<AlertTopic>
    fun schedule(minutes:Int):Boolean
    fun stop()
    fun dismiss(topic:AlertTopic)
    fun post(batch:AlertBatch,days:Int,russian:Boolean):Boolean
}

internal class AndroidNotifications(private val context:Context):NotificationSystem {
    private val manager=context.getSystemService(NotificationManager::class.java)
    private val scheduler=context.getSystemService(JobScheduler::class.java)

    override fun allowed()=runCatching {
        (Build.VERSION.SDK_INT<33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled()
    }.getOrDefault(false)

    override fun ready()=context.getSystemService(UserManager::class.java).isUserUnlocked
    override fun network():AlertNetwork?=runCatching {
        val service=context.getSystemService(ConnectivityManager::class.java)
        val network=service.activeNetwork ?: return@runCatching null
        val capabilities=service.getNetworkCapabilities(network)
        AlertNetwork(network.networkHandle,
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)==true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }.getOrNull()
    override fun unlocked()=!context.getSystemService(KeyguardManager::class.java).isDeviceLocked &&
        context.getSystemService(PowerManager::class.java).isInteractive

    override fun channels(russian:Boolean) {
        manager.createNotificationChannels(AlertTopic.entries.map { topic ->
            NotificationChannel(topic.channel,topic.title.value(russian),NotificationManager.IMPORTANCE_DEFAULT).apply {
                lockscreenVisibility=Notification.VISIBILITY_PRIVATE
            }
        })
    }

    override fun available(topics:Set<AlertTopic>)=topics.filterTo(mutableSetOf()) { topic ->
        manager.getNotificationChannel(topic.channel)?.let { it.importance!=NotificationManager.IMPORTANCE_NONE }==true
    }

    override fun schedule(minutes:Int):Boolean {
        val interval=TimeUnit.MINUTES.toMillis(minutes.toLong())
        val flex=TimeUnit.MINUTES.toMillis(alertFlexMinutes(minutes).toLong())
        val current=scheduler.getPendingJob(NOTIFICATION_JOB)
        if(current?.intervalMillis==interval && current.isPersisted && current.flexMillis==flex)return true
        val job=JobInfo.Builder(NOTIFICATION_JOB,ComponentName(context,NotificationJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .setPeriodic(interval,flex)
            .build()
        return scheduler.schedule(job)==JobScheduler.RESULT_SUCCESS
    }

    override fun stop()=scheduler.cancel(NOTIFICATION_JOB)
    override fun dismiss(topic:AlertTopic)=manager.cancel(topic.channel,ALERT_ID)

    override fun post(batch:AlertBatch,days:Int,russian:Boolean):Boolean {
        if(Build.VERSION.SDK_INT>=33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return false
        if(!manager.areNotificationsEnabled() || batch.topic !in available(setOf(batch.topic)))return false
        val topic=batch.topic
        // Explicit immutable intent with an opaque one-time action. No panel or
        // entity identifiers, URLs or content from the server reach System UI.
        val open=context.notificationIntent(batch.action)
        val tap=PendingIntent.getActivity(context,0,open,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            ?: return false
        // PendingIntent equality includes our opaque Intent action across process restarts.
        val onlyAlertOnce=batch.isVisibleRetry(tap) { tag,id ->
            manager.activeNotifications.firstOrNull {
                it.packageName==context.packageName && it.tag==tag && it.id==id
            }?.notification?.contentIntent
        }
        val text=batch.counts.toSortedMap().entries.joinToString("  •  ") { (level,count) ->
            val label=topic.event(level,days).value(russian)
            if(topic==AlertTopic.PANEL || topic==AlertTopic.ACCESS)label else "$label · $count"
        }
        val safe=Notification.Builder(context,topic.channel)
            .setSmallIcon(R.drawable.ic_brand).setContentTitle(context.getString(R.string.app_name))
            .setContentText(Label("Откройте приложение для просмотра","Open the app to view").value(russian))
            .build()
        val message=Notification.Builder(context,topic.channel)
            .setSmallIcon(R.drawable.ic_brand)
            .setContentTitle(topic.title.value(russian)).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(onlyAlertOnce)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(safe).build()
        manager.notify(topic.channel,ALERT_ID,message)
        return true
    }
}
