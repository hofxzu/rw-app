package dev.rw.console

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual system DocumentsUI, only against the synthetic offline demo. */
@RunWith(AndroidJUnit4::class)
class PageFileUiTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val system get()=InstrumentationRegistry.getInstrumentation().uiAutomation
    private fun tag(name:String)=ui.onNodeWithTag(name)
    private fun waitFor(name:String) {
        ui.waitUntil(15000){runCatching {ui.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty()}.getOrDefault(false)}
    }
    private fun pickerRoot():AccessibilityNodeInfo?=system.rootInActiveWindow?.takeIf {
        it.packageName?.toString()?.contains("documentsui",ignoreCase=true)==true
    }
    private fun nodes(root:AccessibilityNodeInfo):Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for(i in 0 until root.childCount)root.getChild(i)?.let {yieldAll(nodes(it))}
    }
    private fun waitPicker():AccessibilityNodeInfo {
        val until=SystemClock.elapsedRealtime()+15000
        do {pickerRoot()?.let{return it};SystemClock.sleep(150)}while(SystemClock.elapsedRealtime()<until)
        error("System DocumentsUI did not appear; active package=${system.rootInActiveWindow?.packageName}")
    }
    private fun clickPicker(value:String,timeout:Long=8000):Boolean {
        val until=SystemClock.elapsedRealtime()+timeout
        do {
            val item=pickerRoot()?.let {nodes(it).firstOrNull {n->
                n.text?.toString()?.equals(value,ignoreCase=true)==true || n.contentDescription?.toString()?.equals(value,ignoreCase=true)==true
            }}
            var target=item
            while(target!=null) {
                if(target.isClickable && target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true
                target=target.parent
            }
            SystemClock.sleep(150)
        }while(SystemClock.elapsedRealtime()<until)
        return false
    }
    private fun select(value:String) {
        check(clickPicker(value)) {"DocumentsUI control '$value' not found: ${pickerRoot()?.let {nodes(it).mapNotNull{n->n.text?.toString()?:n.contentDescription?.toString()}.take(35).toList()}}"}
    }
    private fun page() {
        tag("demo").performScrollTo().performClick();waitFor("dashboard")
        tag("tab-MORE").performClick();waitFor("more")
        tag("more").performScrollToNode(hasTestTag("en"));tag("en").performScrollTo().performClick()
        tag("more").performScrollToNode(hasTestTag("area-PAGE"));tag("area-PAGE").performScrollTo().performClick()
        waitFor("record-0");tag("record-0").performClick();waitFor("record")
    }
    private fun transfer(name:String) {
        tag("record").performScrollToNode(hasTestTag(name));tag(name).performScrollTo().performClick();waitPicker()
    }
    @Test fun cancelExportAndImportThroughRealDocumentsUi() {
        page()
        transfer("page-import-file")
        check(system.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        waitFor("record");tag("form").assertDoesNotExist()
        transfer("page-export-file")
        select("Save")
        waitFor("record")
        ui.waitUntil(15000){ui.onAllNodesWithText("JSON file saved").fetchSemanticsNodes().isNotEmpty()}
        transfer("page-import-file")
        if(!clickPicker("rw-saf-fixture.json",2000)) {
            if(!clickPicker("Downloads",1000)) {
                check(clickPicker("Show roots",1500) || clickPicker("Open navigation drawer",1500)) {"No DocumentsUI roots control"}
                select("Downloads")
            }
            select("rw-saf-fixture.json")
        }
        waitFor("form");waitFor("field-mode")
        tag("field-mode").performClick();tag("option-mode-0").performScrollTo().performClick()
        tag("review").performClick();waitFor("confirm")
        tag("confirm").performClick();ui.waitUntil(15000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        tag("record").performScrollToNode(hasText("SAF Fixture North"))
        ui.onNodeWithText("SAF Fixture North").assertExists()
    }
}
