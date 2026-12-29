package dev.rw.console

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Captures the isolated demo only. Run on a dedicated Android virtual device. */
@RunWith(AndroidJUnit4::class)
class DemoScreensTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private fun tag(value:String) = ui.onNodeWithTag(value)
    // Compose 1.8 performClick() sends a real touch at the node centre; items scrolled to the
    // bottom edge of a LazyColumn sit under the floating dock and the touch hits a dock tab.
    // List rows and menu items are therefore activated through their OnClick semantics action.
    private fun tap(name:String) {
        tag(name).performScrollTo()
        tag(name).performSemanticsAction(SemanticsActions.OnClick)
    }
    private fun moreItem(name:String) {
        tag("more").performScrollToNode(hasTestTag(name))
        tap(name)
    }
    private fun waitFor(name:String) {
        ui.waitUntil(20000) { ui.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun capture(name:String,dialog:Boolean=false) {
        ui.waitForIdle()
        check(ui.onAllNodes(hasText("ДЕМО") or hasText("DEMO"),useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty())
        val inst=InstrumentationRegistry.getInstrumentation()
        val bitmap=(if(dialog)tag("form")else ui.onRoot()).captureToImage().asAndroidBitmap()
        File(inst.targetContext.cacheDir,"demo-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))
        }
    }
    private fun sessions(name:String) {
        tap("connections")
        waitFor("connection-list")
        ui.onNodeWithText("192.0.2.68").assertExists()
        capture(name)
        tag("back").performClick()
        waitFor("detail")
    }
    // The offline demo answers the official subscription reads with invented values only.
    private fun copySubscription() {
        tap("copy-subscription")
        ui.waitUntil(20000) { ui.onAllNodes(hasText("Скопировано в буфер")).fetchSemanticsNodes().isNotEmpty() }
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val clipboard=context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip=clipboard.primaryClip ?: error("clipboard entry missing")
        val key=if(Build.VERSION.SDK_INT>=33)ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE"
        check(clip.description.extras?.getBoolean(key)==true) { "clipboard entry is not marked sensitive" }
        check(clip.getItemAt(0).text.toString()=="rw-demo-subscription-1001.invalid")
    }
    private fun userParts() {
        tap("part-SUBSCRIPTION")
        waitFor("user-data")
        ui.onNodeWithText("rw-demo-subscription-1001.invalid").assertDoesNotExist()
        capture("subscription")
        tag("back").performClick()
        waitFor("detail")
        tap("part-KEYS")
        waitFor("user-data")
        capture("keys")
        tag("back").performClick()
        waitFor("detail")
    }
    @Test fun demoOnly() {
        tap("demo")
        waitFor("dashboard")
        tag("tab-MORE").performClick()
        moreItem("ru")
        moreItem("theme-DARK")
        tag("tab-HOME").performClick()
        waitFor("dashboard")
        capture("home")
        tag("tab-USERS").performClick()
        waitFor("user-1032")
        capture("users")
        tag("search").performTextInput("aurora")
        tag("search").performImeAction()
        waitFor("user-1001")
        tap("user-1001")
        waitFor("detail")
        capture("user")
        sessions("user-connections")
        copySubscription()
        capture("user-copy")
        userParts()
        tap("edit-user")
        waitFor("form")
        capture("user-edit",true)
        tag("cancel").performClick()
        waitFor("detail")
        tag("back").performClick()
        tag("tab-NODES").performClick()
        waitFor("node-1")
        capture("nodes")
        tap("node-1")
        waitFor("detail")
        capture("node")
        sessions("node-connections")
        tap("edit-node")
        waitFor("form")
        capture("node-edit",true)
        tag("cancel").performClick()
        waitFor("detail")
        tag("back").performClick()
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("dock-mode-standard"))
        capture("more")
        moreItem("area-INTERNAL")
        waitFor("record-0")
        capture("squads")
        tap("record-0")
        waitFor("record")
        capture("squad")
        tag("tab-MORE").performClick()
        moreItem("area-EXTERNAL")
        waitFor("record-0")
        tap("record-0")
        waitFor("record")
        capture("external")
        tag("tab-MORE").performClick()
        moreItem("area-PROFILE")
        waitFor("record-0")
        tap("record-0")
        waitFor("record-edit")
        tap("record-edit")
        waitFor("field-config")
        capture("config",true)
        tag("cancel").performClick()
        tag("tab-MORE").performClick()
        moreItem("area-HOST")
        waitFor("record-0")
        capture("hosts")
        tap("record-0")
        waitFor("record-edit")
        tap("record-edit")
        waitFor("field-address")
        capture("host-edit",true)
        tag("cancel").performClick()
        tag("tab-MORE").performClick()
        moreItem("area-TEMPLATE")
        waitFor("record-0")
        tap("record-0")
        waitFor("record-edit")
        tap("record-edit")
        waitFor("field-templateJson")
        capture("template-json",true)
        tag("cancel").performClick()
        tag("back").performClick()
        waitFor("template-type")
        tap("template-type")
        waitFor("choose-MIHOMO")
        tap("choose-MIHOMO")
        waitFor("record-0")
        tap("record-0")
        waitFor("record-edit")
        tap("record-edit")
        waitFor("field-yaml")
        capture("template-yaml",true)
        tag("cancel").performClick()
        tag("tab-MORE").performClick()
        moreItem("area-PAGE")
        waitFor("record-0")
        tap("record-0")
        waitFor("record-edit")
        capture("page")
        tag("record").performScrollToNode(hasTestTag("page-BRAND"))
        tap("page-BRAND")
        waitFor("field-title")
        capture("page-brand",true)
        tag("cancel").performClick()
        tag("tab-HOME").performClick()
        waitFor("dashboard")
        tag("dashboard").performScrollToNode(hasText("14,2 мс"))
        capture("usage")
        tag("tab-MORE").performClick()
        moreItem("en")
        moreItem("theme-LIGHT")
        tag("tab-HOME").performClick()
        waitFor("dashboard")
        capture("home-en-light")
        tag("tab-MORE").performClick()
        moreItem("ru")
        moreItem("theme-DARK")
    }
}
