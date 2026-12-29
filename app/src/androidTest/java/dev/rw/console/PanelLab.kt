package dev.rw.console

import android.system.Os
import android.system.OsConstants
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import org.junit.*
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Only tools/lab/android.py supplies this test's one-use FIFO and the loopback certificate. */
abstract class PanelLab {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    protected lateinit var auth: JsonObject
    protected lateinit var address: String
    protected lateinit var model: PanelModel
    protected lateinit var transport: () -> OkHttpClient.Builder

    protected open val launchMain=false
    protected open val signInActivity:android.app.Activity get()=ui.activity
    @Before fun prepare() {
        val pipe=InstrumentationRegistry.getArguments().getString("labPipe").orEmpty()
        Assume.assumeTrue(pipe.matches(Regex("rw-lab-[a-f0-9]{20}")))
        val activity=ui.activity
        val file=File(activity.cacheDir,pipe)
        check(OsConstants.S_ISFIFO(Os.lstat(file.path).st_mode))
        auth=Json.parseToJsonElement(file.readText()).obj()
        address="https://127.0.0.1:"+auth.required("port").toInt()
        val cert=CertificateFactory.getInstance("X.509").generateCertificate(auth.required("cert").byteInputStream())
        val keys=KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("ephemeral",cert)
        }
        val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
        val manager=trust.trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls=SSLContext.getInstance("TLS").apply { init(null,arrayOf(manager),null) }
        transport={ defaultHttp().sslSocketFactory(tls.socketFactory,manager).callTimeout(30,TimeUnit.SECONDS) }
        if(launchMain)return
        model=PanelModel(activity.application) { transport() }
        ui.runOnUiThread {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            model.language(true)
        }
        ui.setContent { PanelTheme(model.appearance,model.russian) { Console(model,{ error("No vault") }) } }
    }
    @After fun close() { if(::model.isInitialized) ui.runOnUiThread { model.lock() } }
    protected fun tag(name:String)=ui.onNodeWithTag(name)
    protected fun waitFor(name:String) {
        try {
            ui.waitUntil(38000) { ui.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty() }
        } catch(e:ComposeTimeoutException) {
            throw AssertionError("step-"+name+"-"+model.error)
        }
    }
    protected fun click(name:String) { tag(name).performScrollTo().performClick() }
    protected fun fill(name:String,text:String) {
        val field=tag(name).performScrollTo()
        if(name=="credential")ui.runOnIdle { signInActivity.typeSecret(text) }
        else field.performTextReplacement(text)
    }
    protected fun signIn(key:String="token") {
        fill("address",address.removePrefix("https://"))
        fill("credential",auth.required(key))
        click("connect")
        waitFor("dashboard")
        // Navigation is hidden while the system keyboard animates out. It must return without a Back press.
        waitFor("tab-USERS")
    }

    protected fun ready() {
        ui.waitUntil(50000) { !model.busy && !model.writing }
        check(model.error==null) { "load "+model.error }
        check(model.formError==null) { "form "+model.formError }
    }
    protected fun users() {
        tag("tab-USERS").performClick()
        waitFor("new-user")
        ready()
    }
    protected fun discardEditedForm() {
        tag("cancel").performClick()
        waitFor("discard-confirm")
        tag("discard-confirm").performClick()
    }
    protected fun reviewForm() {
        // The IME can still move the footer after text input. Invoke the visible button once.
        tag("review").assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("confirm")
    }
    protected fun confirmForm() {
        tag("confirm").performClick()
        ready()
        check(model.form==null)
    }
    protected fun chosenUser(name:String):JsonObject {
        val user=model.page!!.rows.single { it.text("username")==name }
        val row="user-"+user.required("id")
        waitFor(row)
        tag(row).performClick()
        waitFor("detail")
        ready()
        return model.detail!!
    }

    protected fun submit() { reviewForm();confirmForm() }
    protected fun openArea(area:Area) {
        tag("tab-MORE").performClick()
        val name="area-$area"
        tag("more").performScrollToNode(hasTestTag(name))
        tag(name).performClick()
        waitFor("catalog")
        ready()
    }
    protected fun openRecord(name:String) {
        check(model.records!!.count { model.area.caption(it)==name }==1)
        fill("record-search",name)
        waitFor("record-0")
        tag("record-0").performClick()
        waitFor("record")
        ready()
        check(model.area.caption(model.detail!!)==name)
    }
    protected fun createItem(area:Area,name:String) {
        openArea(area)
        check(model.records!!.none { area.caption(it)==name })
        tag("record-create").performClick()
        waitFor("field-name")
        fill("field-name",name)
    }
    protected fun action(menu:String,choice:String) {
        tag(menu).performClick()
        waitFor(choice)
        tag(choice).performClick()
    }
    protected fun recordAction(choice:String)=action("record-actions",choice)
    protected fun confirmAction() { waitFor("confirm");confirmForm() }
    protected fun tagItem(name:String="ANDROID") {
        val before=model.detail!!
        recordAction("tags")
        waitFor("field-tags")
        fill("field-tags",name)
        submit()
        check(model.detail!!.strings("tags")==listOf(name))
        check(before["uuid"]==model.detail!!["uuid"] && before["name"]==model.detail!!["name"])
    }
    protected fun clickRecordItem(name:String) {
        val list=tag("record").performScrollToNode(hasTestTag(name))
        val row=tag(name).performScrollTo()
        // The floating dock overlays the bottom of the list, including partially visible rows.
        val bottom=list.fetchSemanticsNode().boundsInRoot.bottom-with(ui.density) { (DockHeight+DockGap+DockGap).toPx() }
        val scroll=row.fetchSemanticsNode().boundsInRoot.bottom-bottom
        if(scroll>0f)list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f,scroll) }
        check(row.fetchSemanticsNode().boundsInRoot.center.y<bottom)
        row.assertIsDisplayed().assertIsEnabled().performClick()
    }
    protected fun openSubform(name:String) {
        clickRecordItem(name)
        waitFor("form")
    }
    protected fun reloadUntil(accept:()->Boolean) {
        for(i in 0..10) {
            ready()
            if(accept())return
            if(i==10)break
            android.os.SystemClock.sleep(400)
            tag("refresh").performClick()
        }
        error("Expected refresh did not arrive")
    }
    protected fun pick(field:String,index:Int=0) {
        click("field-$field")
        waitFor("option-$field-$index")
        tag("option-$field-$index").performScrollTo().assertIsDisplayed().performClick()
    }
    protected fun backTo(name:String) {
        tag("back").performClick()
        waitFor(name)
        ready()
    }
}
