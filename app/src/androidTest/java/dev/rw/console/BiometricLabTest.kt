package dev.rw.console

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith

/** Real system UI and Android Keystore, on a disposable test AVD overlay only. */
@RunWith(AndroidJUnit4::class)
class BiometricLabTest:PanelLab() {
    override val launchMain = true
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private lateinit var main:MainActivity
    override val signInActivity get()=main
    private fun until(step:String,condition:()->Boolean) {
        val until=SystemClock.elapsedRealtime()+20_000L
        while(SystemClock.elapsedRealtime()<until) {
            var ok=false
            inst.runOnMainSync { ok=condition() }
            if(ok)return
            SystemClock.sleep(120)
        }
        throw AssertionError("step-$step")
    }
    private fun scan() {
        until("prompt") { model.localLock.awaiting }
        val signal=File(inst.targetContext.cacheDir,"rw-lab-bio-request")
        check(signal.createNewFile())
        until("finger") { !signal.exists() }
        until("authenticated") { model.connected && !model.localLock.awaiting }
        waitFor("dashboard")
    }
    private fun switchAway(duration:Long) {
        inst.runOnMainSync { check(main.moveTaskToBack(true)) }
        until("background") { model.localLock.away && model.covered }
        SystemClock.sleep(duration)
        // A user returns from the launcher. A background Activity cannot reliably relaunch itself.
        val target=inst.targetContext.packageName+"/"+MainActivity::class.java.name
        val launch="am start -W --activity-single-top -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $target"
        android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(launch)).use {
            it.readBytes()
        }
        until("foreground") { main.hasWindowFocus() || model.localLock.awaiting }
    }
    @Test fun systemPrompt() {
        val host=ui.activity
        val app=host.application
        val vault=Vault(app)
        check(!vault.exists)
        // Only the test trust store and finite loopback timeout differ from a normal launch.
        val listener=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity,b:Bundle?) {
                if(a !is MainActivity)return
                main=a
                model=ViewModelProvider(a,object:ViewModelProvider.Factory {
                    override fun <T:ViewModel> create(modelClass:Class<T>):T =
                        modelClass.cast(PanelModel(app,transport))!!
                })[PanelModel::class.java]
            }
            override fun onActivityStarted(a:Activity) {}
            override fun onActivityResumed(a:Activity) {}
            override fun onActivityPaused(a:Activity) {}
            override fun onActivityStopped(a:Activity) {}
            override fun onActivitySaveInstanceState(a:Activity,b:Bundle) {}
            override fun onActivityDestroyed(a:Activity) {}
        }
        fun start()=inst.runOnMainSync { host.startActivity(Intent(host,MainActivity::class.java)) }
        app.registerActivityLifecycleCallbacks(listener)
        try {
            start()
            waitFor("address")
            fill("address",address)
            fill("credential",auth.required("limited"))
            click("save")
            click("connect")
            scan()
            check(vault.exists && model.stored && !model.demo)
            ui.runOnIdle { check(main.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE==0) }
            assertScreenVisible()
            // Stored profile removal is never implicit, even from the connected screen.
            waitFor("tab-MORE")
            tag("tab-MORE").performClick()
            waitFor("more")
            tag("more").performScrollToNode(androidx.compose.ui.test.hasTestTag("profile-logout"))
            tag("profile-logout").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitFor("forget-cancel")
            tag("forget-cancel").performClick()
            check(vault.exists && model.stored && model.connected)
            tag("tab-HOME").performClick()
            waitFor("dashboard")
            val first=main
            inst.runOnMainSync { first.finish() }
            until("destroyed") { first.isDestroyed }
            start()
            until("cold") { main!==first && model.localLock.awaiting }
            SystemClock.sleep(1300)
            inst.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").close()
            until("cancel") { !model.localLock.awaiting }
            SystemClock.sleep(1200)
            check(!model.connected && !model.localLock.mayPrompt && !model.localLock.awaiting)
            click("unlock")
            scan()
            val same=main
            switchAway(2100)
            check(main===same && model.connected && !model.localLock.awaiting && !model.covered)
            waitFor("dashboard")
            switchAway(ProfileLock.GRACE+1_000)
            scan()
            inst.uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
            until("device-locked") { !model.connected && !model.localLock.away }
        } finally {
            app.unregisterActivityLifecycleCallbacks(listener)
            if(::main.isInitialized)inst.runOnMainSync { main.finish() }
            if(vault.exists)vault.delete()
        }
    }
}
