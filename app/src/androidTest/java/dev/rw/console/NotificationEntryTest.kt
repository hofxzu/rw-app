package dev.rw.console

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.*
import android.app.job.JobScheduler
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

// Dedicated fresh debug emulator only. Exercise the launcher activity, native
// credential field, Android permission dialog, channels, job and PendingIntents.
// Only the clock and the HTTP responses are fixtures. No request can proceed.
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
        val platform=object:NotificationSystem by AndroidNotifications(app) {
            var clock=now-300_000
            override fun now()=clock
        }
        val calls=AtomicInteger()
        val changes=AtomicInteger()
        val http={
            defaultHttp().addInterceptor { chain ->
                val request=chain.request()
                check(request.method=="GET" && request.url.host=="panel.example")
                calls.incrementAndGet()
                val changed=changes.get()>0
                val latestNode=node.withFields("isConnected" to JsonPrimitive(!changed))
                val latestUser=user.withFields(
                    "trafficLimitBytes" to JsonPrimitive(100),
                    "userTraffic" to user.child("userTraffic").withFields("usedTrafficBytes" to JsonPrimitive(if(changed)90 else 0)),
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
                    "/api/nodes/"+node.required("uuid") -> latestNode
                    "/api/users/"+user.required("id") -> latestUser
                    else -> error("Unexpected request")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(buildJsonObject { put("response",payload) }.toString().toResponseBody()).build()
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
                        modelClass.cast(PanelModel(app,http,platform))!!
                })[PanelModel::class.java]
            }
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) {}
            override fun onActivityPaused(a:Activity) {}
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) {}
        }
        app.registerActivityLifecycleCallbacks(listener)
        try {
            ui.runOnUiThread { host.startActivity(Intent(host,MainActivity::class.java)) }
            waitFor("address")
            tag("address").performTextReplacement("panel.example")
            tag("credential").performScrollTo()
            val role=Base64.getUrlEncoder().withoutPadding().encodeToString("""{"role":"API"}""".encodeToByteArray())
            ui.runOnIdle { checkNotNull(activity).typeSecret("fixture.$role.synthetic") }
            tag("connect").performScrollTo().performClick()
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
            ui.waitUntil(15_000) { model.notifications.settings.enabled && !model.notifications.checking }
            check(model.notifications.fault==null)
            check(jobs.getPendingJob(NOTIFICATION_JOB)?.intervalMillis==900_000L)
            check(AlertTopic.entries.all { system.getNotificationChannel(it.channel)!=null })
            check(system.activeNotifications.isEmpty())
            changes.incrementAndGet()
            ui.runOnIdle { platform.clock+=120_000L }
            select(list,"notify-check")
            ui.waitUntil(15_000) { system.activeNotifications.size==3 }
            val notifications=system.activeNotifications.associate { it.tag to it.notification }
            for(message in notifications.values) {
                check(message.visibility==Notification.VISIBILITY_PRIVATE)
                if(Build.VERSION.SDK_INT>=31)check(message.contentIntent.isImmutable)
                for(version in listOf(message,checkNotNull(message.publicVersion))) {
                    val text=listOf(Notification.EXTRA_TITLE,Notification.EXTRA_TEXT,Notification.EXTRA_BIG_TEXT)
                        .joinToString { version.extras.getCharSequence(it).toString() }
                    check(listOf("panel.example","synthetic",user.required("username"),node.required("name"),
                        node.required("uuid"),user.required("id")).none { it in text })
                }
            }
            notifications.getValue(AlertTopic.NODES.channel).contentIntent.send()
            waitFor("detail")
            ui.runOnIdle { check(model.screen==Screen.NODE && model.detail?.text("uuid")==node.text("uuid")) }
            notifications.getValue(AlertTopic.EXPIRY.channel).contentIntent.send()
            ui.waitUntil(15_000) { model.screen==Screen.USER && model.detail?.text("id")==user.text("id") }
            tag("tab-MORE").performClick()
            select("more","profile-logout")
            waitFor("address")
            ui.waitUntil(5_000) { system.activeNotifications.isEmpty() }
            check(jobs.getPendingJob(NOTIFICATION_JOB)==null)
            val previous=calls.get()
            try { notifications.getValue(AlertTopic.TRAFFIC.channel).contentIntent.send() }
            catch(_:PendingIntent.CanceledException) {}
            waitFor("address")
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
        }
    }
}
