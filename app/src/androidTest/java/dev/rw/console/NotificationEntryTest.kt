package dev.rw.console

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.*
import android.app.job.JobScheduler
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

// Dedicated fresh debug emulator only. Exercise the launcher activity, native
// credential field, Android permission dialog, channels, job and PendingIntents.
// Both clients terminate in separate mock interceptors. The native job has
// no access to the fixture's private settings or Keystore namespace.
@RunWith(AndroidJUnit4::class)
class NotificationEntryTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private fun tag(name:String)=ui.onNodeWithTag(name)
    private fun waitFor(name:String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun select(list:String,name:String) {
        waitFor(list)
        tag(list).performScrollToNode(hasTestTag(name))
        tag(name).performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    }
    private fun permissionButton(name:String) {
        val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.serviceInfo=automation.serviceInfo.apply {
            flags=flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        ui.waitUntil(10_000) {
            val root=automation.rootInActiveWindow ?: return@waitUntil false
            val pkg=root.packageName?.toString() ?: return@waitUntil false
            pkg.endsWith(".permissioncontroller") && root.findAccessibilityNodeInfosByViewId("$pkg:id/$name")
                .any { it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        }
        ui.waitForIdle()
    }

    private fun chooseNewEvents(user:String,node:String) {
        val list="notification-settings"
        fun choose(kind:String,value:String) {
            select(list,"notify-select-$kind")
            waitFor("notify-picker-input")
            tag("notify-picker-input").performTextReplacement(value)
            select("notify-picker","notify-picker-add")
            select("notify-picker","notify-picker-save")
            waitFor(list)
        }
        choose("nodes",node)
        choose("users",user)
        for(channel in listOf("panel_status","monitor_access","node_traffic","node_online_users",
            "xray_restart","first_connection"))select(list,"notify-$channel")
        select(list,"notify-node-percent-90")
        tag(list).performScrollToNode(hasTestTag("notify-load-limit"))
        tag("notify-load-limit").performTextReplacement("20")
        select(list,"notify-load-apply")
        select(list,"notify-vps_billing")
        waitFor("notify-consent-cancel")
        tag("notify-consent-cancel").performClick()
        tag("notify-vps_billing").assertIsOff()
        for(channel in listOf("vps_billing","new_device","device_limit")) {
            select(list,"notify-$channel")
            waitFor("notify-consent")
            tag("notify-consent").performClick()
        }
        select(list,"notify-billing-days-7")
    }

    private fun clearLog() {
        select("notification-settings","notify-history")
        waitFor("notify-log-node_traffic")
        select("notify-log","notify-log-node_traffic")
        tag("notify-log").performScrollToNode(hasTestTag("notify-log-entry"))
        select("notify-log","notify-log-clear")
        waitFor("notify-log-confirm")
        tag("notify-log-confirm").performClick()
        waitFor("notify-log-empty")
        select("notify-log","notify-log-back")
        waitFor("notification-settings")
    }

    @Test fun signInEnableOpenEachDestinationThenLogoutAndEnterDemo() {
        val host=ui.activity
        val app=host.application
        val jobs=app.getSystemService(JobScheduler::class.java)
        val system=app.getSystemService(NotificationManager::class.java)
        assumeTrue(Build.HARDWARE in setOf("ranchu","goldfish") && app.packageName.endsWith(".debug"))
        assumeTrue(!Vault(app).exists && app.getSharedPreferences("notifications",0).all.isEmpty())
        assumeTrue(jobs.getPendingJob(NOTIFICATION_JOB)==null && system.activeNotifications.isEmpty())
        val fixture=app.assets.open("demo.json").bufferedReader().use { Json.parseToJsonElement(it.readText()).obj() }
        val node=fixture.items("nodes").first()
        val user=fixture.items("users").first()
        val now=System.currentTimeMillis()
        val notificationsApi=AndroidNotifications(app)
        val platform=object:NotificationSystem by notificationsApi {
            var clock=now-3_600_000
            override fun now()=clock
            override fun network()=AlertNetwork(10,true)
            val trafficPosts=mutableListOf<AlertBatch>()
            val expanded=mutableListOf<AlertBatch>()
            override fun post(batch:AlertBatch,days:Int,russian:Boolean):Boolean {
                if(batch.topic !in legacyTopics)expanded+=batch
                if(batch.topic!=AlertTopic.TRAFFIC)return notificationsApi.post(batch,days,russian)
                trafficPosts+=batch
                // A succeeds. B fails before notify(), then is interrupted just after notify().
                if(trafficPosts.size==2)return false
                val sent=notificationsApi.post(batch,days,russian)
                if(sent && trafficPosts.size==3)throw CancellationException()
                return sent
            }
        }
        val calls=AtomicInteger()
        val changes=AtomicInteger()
        val stage=AtomicInteger()
        val usage=AtomicInteger(90)
        val mainToken=notificationToken(1)
        val backgroundToken=notificationToken(2)
        val reads=AtomicInteger()
        fun http(monitor:Boolean)=
            defaultHttp().addInterceptor { chain ->
                val request=chain.request()
                check(request.method=="GET" && request.url.host=="panel.example")
                val token=if(monitor)backgroundToken else mainToken
                check(request.header("Authorization")=="Bearer $token")
                val step=stage.get()
                if(monitor) {
                    val routes=setOf("/api/nodes","/api/users")
                    check(request.url.encodedPath in routes || step>0 && request.url.encodedPath in
                        setOf("/api/infra-billing/nodes","/api/subscription-settings","/api/hwid/devices"))
                    reads.incrementAndGet()
                    if(changes.get()==2 || step==1 && request.url.encodedPath=="/api/infra-billing/nodes")
                        return@addInterceptor Response.Builder().request(request)
                        .protocol(Protocol.HTTP_1_1).code(403).message("Forbidden").body("".toResponseBody()).build()
                }
                calls.incrementAndGet()
                val changed=changes.get()>0
                val latestNode=if(step==0)node.withFields("isConnected" to JsonPrimitive(!changed)) else node.withFields(
                    "trafficUsedBytes" to JsonPrimitive(if(step==1)10 else 93),"trafficLimitBytes" to JsonPrimitive(100),
                    "usersOnline" to JsonPrimitive(if(step==1)1 else 30),"xrayUptime" to JsonPrimitive(if(step>=3)30 else 1000))
                val first=if(step>=2)JsonPrimitive(Instant.ofEpochMilli(platform.clock).toString()) else JsonNull
                val latestUser=user.withFields(
                    "trafficLimitBytes" to JsonPrimitive(100),
                    "hwidDeviceLimit" to JsonPrimitive(1),"externalSquadUuid" to JsonNull,
                    "userTraffic" to user.child("userTraffic").withFields("firstConnectedAt" to first,
                        "usedTrafficBytes" to JsonPrimitive(if(changed)usage.get() else 0)),
                    "expireAt" to JsonPrimitive(Instant.ofEpochMilli(now).plusSeconds(if(changed)3600L else 864000L).toString()))
                val payload=when(request.url.encodedPath) {
                    "/api/system/metadata" -> buildJsonObject {
                        put("version",PANEL_VERSION)
                        put("git",buildJsonObject { put("backend",buildJsonObject { put("commitSha",BACKEND_SHA) }) })
                    }
                    "/api/system/stats" -> fixture.child("stats")
                    "/api/system/stats/bandwidth" -> fixture.child("bandwidth")
                    "/api/system/health" -> fixture.child("health")
                    "/api/nodes" -> JsonArray(listOf(latestNode))
                    "/api/users" -> buildJsonObject { put("total",1);put("users",JsonArray(listOf(latestUser))) }
                    "/api/subscription-settings" -> buildJsonObject {
                        put("hwidSettings",buildJsonObject { put("enabled",true) })
                    }
                    "/api/hwid/devices" -> buildJsonObject {
                        put("total",if(step==1)0 else 1)
                        put("devices",buildJsonArray {
                            if(step>1)add(buildJsonObject {
                                put("hwid","synthetic-device");put("userId",user.number("id"))
                                put("createdAt","2026-01-01T10:00:00Z");put("updatedAt","2026-01-01T10:00:00Z")
                            })
                        })
                    }
                    "/api/infra-billing/nodes" -> {
                        val data=demoBilling("infra-billing/nodes",emptyMap(),listOf(node))
                        val due=Instant.ofEpochMilli(platform.clock).plusSeconds(if(step==2)864000L else 86400L)
                        data.withFields("billingNodes" to JsonArray(data.items("billingNodes").map {
                            it.withFields("nextBillingAt" to JsonPrimitive(due.toString()))
                        }))
                    }
                    "/api/nodes/"+node.required("uuid") -> latestNode
                    "/api/users/"+user.required("id") -> latestUser
                    else -> error("Unexpected request")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(buildJsonObject { put("response",payload) }.toString().toResponseBody()).build()
            }
        val id="entry-"+UUID.randomUUID()
        val dir=File(app.cacheDir,id).apply { check(mkdir()) }
        val context=object:ContextWrapper(app) {
            override fun getNoBackupFilesDir()=dir
            override fun getSharedPreferences(name:String,mode:Int)=
                app.getSharedPreferences(if(name=="notifications")id else name,mode)
        }
        val monitor=ui.runOnIdle {
            PanelNotifications(context,platform,NotificationVault(context,id)) { key ->
                NotificationGateway(key,http(true))
            }
        }
        var activity:MainActivity?=null
        lateinit var model:PanelModel
        val listener=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {
                if(a !is MainActivity)return
                activity=a
                model=ViewModelProvider(a,object:ViewModelProvider.Factory {
                    override fun <T:ViewModel> create(modelClass:Class<T>):T =
                        modelClass.cast(PanelModel(app,{http(false)},monitor))!!
                })[PanelModel::class.java]
            }
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) {}
            override fun onActivityPaused(a:Activity) {}
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) {}
        }
        fun signIn() {
            waitFor("address")
            tag("address").performTextReplacement("panel.example")
            tag("credential").performScrollTo()
            ui.runOnIdle { checkNotNull(activity).typeSecret(mainToken) }
            tag("connect").performScrollTo().performClick()
        }
        fun awaitNewMain(previous:MainActivity) {
            ui.waitUntil(15_000) {
                ui.runOnUiThread {
                    activity!==previous && activity?.lifecycle?.currentState==Lifecycle.State.RESUMED
                }
            }
            ui.waitForIdle()
        }
        fun recreateMain() {
            val previous=ui.runOnIdle { checkNotNull(activity).also { it.recreate() } }
            awaitNewMain(previous)
        }
        app.registerActivityLifecycleCallbacks(listener)
        try {
            ui.runOnUiThread { host.startActivity(Intent(host,MainActivity::class.java)) }
            signIn()
            waitFor("dashboard")
            waitFor("tab-MORE")
            tag("tab-MORE").performClick()
            select("more","notifications")
            waitFor("notify-enabled")
            tag("notify-enabled").assertIsOff()
            check(jobs.getPendingJob(NOTIFICATION_JOB)==null)
            val list="notification-settings"
            select(list,"notify-minutes-15")
            select(list,"notify-days-7")
            select(list,"notify-percent-90")
            ui.runOnIdle {
                check(model.notifications.settings==AlertSettings(minutes=15,days=7,percentages=setOf(80,90,100)))
            }
            if(Build.VERSION.SDK_INT>=33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                !=PackageManager.PERMISSION_GRANTED) {
                select(list,"notify-enabled")
                permissionButton("permission_deny_button")
                waitFor("notify-permission")
                tag("notify-enabled").assertIsOff()
                check(jobs.getPendingJob(NOTIFICATION_JOB)==null)
                select(list,"notify-enabled")
                permissionButton("permission_allow_button")
            } else select(list,"notify-enabled")
            waitFor("notify-token")
            fun submit(token:String) {
                tag("notify-token").performScrollTo()
                ui.runOnIdle {
                    val screen=checkNotNull(activity)
                    check(screen.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE!=0)
                    screen.typeSecret(token)
                }
                tag("notify-save").assertIsNotEnabled()
                select(list,"notify-confirm")
                select(list,"notify-save")
            }
            submit(mainToken)
            waitFor("notify-error")
            check(reads.get()==0 && jobs.getPendingJob(NOTIFICATION_JOB)==null)
            submit(backgroundToken)
            ui.waitUntil(15_000) { model.notifications.settings.enabled && !model.notifications.checking }
            check(model.notifications.fault==null && reads.get()==2)
            val job=checkNotNull(jobs.getPendingJob(NOTIFICATION_JOB))
            check(job.isPersisted && job.intervalMillis==900_000L && job.extras.isEmpty)
            check(AlertTopic.entries.all { system.getNotificationChannel(it.channel)!=null })
            check(system.activeNotifications.isEmpty())
            fun checkNow(count:Int=2) {
                val expected=reads.get()+count
                ui.runOnIdle { platform.clock+=120_000L }
                select(list,"notify-check")
                ui.waitUntil(15_000) { reads.get()==expected && !monitor.checking }
            }
            fun traffic()=system.activeNotifications.singleOrNull {
                it.tag==AlertTopic.TRAFFIC.channel && it.id==0
            }?.notification
            changes.incrementAndGet()
            checkNow()
            ui.waitUntil(15_000) { system.activeNotifications.size==3 }
            val a=checkNotNull(traffic())
            val firstAction=ui.runOnIdle { platform.trafficPosts.single().action }
            check(a.flags and Notification.FLAG_ONLY_ALERT_ONCE==0)
            usage.set(100)
            checkNow()
            val b=ui.runOnIdle { platform.trafficPosts.last() }
            check(!b.retry && b.action!=firstAction && b.counts==mapOf(100 to 1))
            check(traffic()?.contentIntent==a.contentIntent)
            checkNow()
            ui.waitUntil(15_000) { traffic()?.let { it.contentIntent!=a.contentIntent }==true }
            val replacement=checkNotNull(traffic())
            check(replacement.flags and Notification.FLAG_ONLY_ALERT_ONCE==0)
            ui.runOnIdle {
                check(platform.trafficPosts.last()==b.copy(retry=true))
                check(monitor.hasTap(firstAction) && !monitor.hasTap(b.action))
            }
            checkNow()
            ui.waitUntil(15_000) { (traffic()?.flags ?: 0) and Notification.FLAG_ONLY_ALERT_ONCE!=0 }
            check(traffic()?.contentIntent==replacement.contentIntent)
            ui.runOnIdle {
                check(monitor.hasTap(b.action) && !monitor.hasTap(firstAction))
                check(platform.trafficPosts.size==4 && platform.trafficPosts.last()==b.copy(retry=true))
            }
            val afterRetries=reads.get()
            val notifications=system.activeNotifications.associate { it.tag to it.notification }
            for(message in notifications.values) {
                check(message.visibility==Notification.VISIBILITY_PRIVATE)
                if(Build.VERSION.SDK_INT>=31)check(message.contentIntent.isImmutable)
                for(version in listOf(message,checkNotNull(message.publicVersion))) {
                    val text=listOf(Notification.EXTRA_TITLE,Notification.EXTRA_TEXT,Notification.EXTRA_BIG_TEXT)
                        .joinToString { version.extras.getCharSequence(it).toString() }
                    check(listOf("panel.example","synthetic",b.action,user.required("username"),node.required("name"),
                        node.required("uuid"),user.required("id")).none { it in text })
                }
            }
            notifications.getValue(AlertTopic.NODES.channel).contentIntent.send()
            waitFor("detail")
            ui.runOnIdle { check(model.screen==Screen.NODE && model.detail?.text("uuid")==node.text("uuid")) }
            ui.runOnIdle { model.deviceLocked() }
            waitFor("address")
            waitFor("notify-remove-signed-out")
            val before=calls.get()
            val prefs=context.getSharedPreferences("notifications",0)
            val first=checkNotNull(prefs.getString(AlertTopic.EXPIRY.channel,null))
            val second=checkNotNull(prefs.getString(AlertTopic.TRAFFIC.channel,null))
            // Make the first tap the Activity's original launch intent. The
            // second tap must supersede it even when the first is still valid.
            val closed=ui.runOnIdle { checkNotNull(activity).also { it.finish() } }
            ui.waitUntil(15_000) { ui.runOnUiThread { closed.isDestroyed } }
            notifications.getValue(AlertTopic.EXPIRY.channel).contentIntent.send()
            awaitNewMain(closed)
            waitFor("address")
            val launched=ui.runOnIdle { checkNotNull(activity) }
            val earlier=ui.runOnIdle {
                val intent=launched.intent
                check(model.notificationTap==first && intent.notificationAction()==first)
                Intent(intent)
            }
            notifications.getValue(AlertTopic.TRAFFIC.channel).contentIntent.send()
            ui.waitUntil(5_000) { model.notificationTap==second }
            ui.runOnIdle { check(activity===launched && launched.intent.notificationAction()==second) }
            recreateMain()
            waitFor("address")
            ui.runOnIdle {
                check(model.notificationTap==second && checkNotNull(activity).intent.notificationAction()==second)
                check(!model.connected && model.detail==null && calls.get()==before)
            }
            signIn()
            ui.waitUntil(15_000) { model.screen==Screen.USERS && !model.busy }
            ui.runOnIdle { check(monitor.hasTap(first) && !monitor.hasTap(second)) }
            recreateMain()
            ui.runOnIdle {
                check(model.notificationTap==null && checkNotNull(activity).intent.notificationAction()==null)
                check(model.screen==Screen.USERS && monitor.hasTap(first) && reads.get()==afterRetries)
            }
            tag("tab-MORE").performClick()
            select("more","notifications")
            changes.set(2)
            ui.runOnIdle { platform.clock+=120_000L }
            select(list,"notify-check")
            ui.waitUntil(15_000) { !model.notifications.settings.enabled && !model.notifications.checking }
            tag(list).performScrollToNode(hasTestTag("notify-error"))
            ui.runOnIdle {
                check(model.connected && model.error==null && model.notifications.fault==Fault.FORBIDDEN)
                // A 403 on one route is ambiguous until the other selected read is checked.
                check(reads.get()==afterRetries+2 && jobs.getPendingJob(NOTIFICATION_JOB)==null)
            }
            changes.set(1)
            select(list,"notify-enabled")
            waitFor("notify-token")
            submit(backgroundToken)
            ui.waitUntil(15_000) { model.notifications.settings.enabled && !model.notifications.checking }
            check(jobs.getPendingJob(NOTIFICATION_JOB)!=null && system.activeNotifications.isEmpty())
            val beforeSelection=reads.get()
            chooseNewEvents(user.required("id"),node.required("uuid"))
            ui.runOnIdle {
                val selected=monitor.settings
                check(selected.topics==AlertTopic.entries.toSet())
                check(selected.onlineLimit==20 && selected.billingDays==7 && selected.nodePercentages==setOf(80,90))
                check(selected.targets.users==setOf(user.required("id")))
                check(selected.targets.nodes==setOf(node.required("uuid")))
                check(beforeSelection==reads.get())
            }
            stage.set(1)
            checkNow(5)
            tag(list).performScrollToNode(hasTestTag("notify-denied"))
            ui.runOnIdle {
                check(monitor.denied==setOf(AlertSource.BILLING))
                check(platform.expanded.isEmpty() && system.activeNotifications.isEmpty())
            }
            stage.set(2)
            checkNow(5)
            ui.runOnIdle {
                check(monitor.denied.isEmpty())
                check(platform.expanded.map { it.topic }.toSet()==setOf(AlertTopic.NODE_TRAFFIC,
                    AlertTopic.FIRST_CONNECTION,AlertTopic.NEW_DEVICE,AlertTopic.DEVICE_LIMIT))
                check(platform.expanded.single { it.topic==AlertTopic.NODE_TRAFFIC }.counts==mapOf(90 to 1))
            }
            stage.set(3)
            checkNow(5)
            ui.runOnIdle {
                check(platform.expanded.size==7)
                check(platform.expanded.takeLast(3).map { it.topic }.toSet()==
                    setOf(AlertTopic.LOAD,AlertTopic.XRAY,AlertTopic.BILLING))
                check(platform.expanded.all { it.singleId==null })
            }
            clearLog()
            tag("tab-MORE").performClick()
            select("more","profile-logout")
            waitFor("address")
            ui.waitUntil(5_000) { system.activeNotifications.isEmpty() }
            check(jobs.getPendingJob(NOTIFICATION_JOB)==null)
            val previous=calls.get()
            ui.runOnUiThread { host.startActivity(earlier) }
            waitFor("address")
            ui.runOnIdle { check(model.notificationTap==null) }
            tag("demo").performScrollTo().performClick()
            waitFor("dashboard")
            tag("tab-MORE").performClick()
            waitFor("more")
            tag("more").performScrollToNode(hasTestTag("notifications"))
            tag("notifications").assertIsNotEnabled()
            check(calls.get()==previous && jobs.getPendingJob(NOTIFICATION_JOB)==null)
        } finally {
            app.unregisterActivityLifecycleCallbacks(listener)
            ui.runOnUiThread {
                activity?.let { model.logout();it.finish() }
            }
            ui.waitUntil(5_000) { !File(dir,"notifications.v1").exists() && !File(dir,"notifications.db").exists() }
            app.deleteSharedPreferences(id)
            dir.deleteRecursively()
        }
    }
}
