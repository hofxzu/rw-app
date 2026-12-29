package dev.rw.console

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.getOrNull
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConsoleTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private fun tag(name:String)=ui.onNodeWithTag(name)
    private fun moreItem(name:String) {
        tag("more").performScrollToNode(hasTestTag(name))
        // Compose 1.8 performClick() is a real touch at the node centre; the bottom edge of More
        // is covered by the dock, so list rows are activated through the OnClick semantics action.
        tag(name).performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    }
    private fun waitFor(name:String) {
        ui.waitUntil(12000) { ui.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun demo() {
        tag("demo").performScrollTo().performClick()
        waitFor("dashboard")
    }
    private fun enterCredential(value:String) {
        tag("credential").performScrollTo()
        ui.runOnIdle { ui.activity.typeSecret(value) }
    }

    private fun assertSinglePasswordField(fixture:String):android.view.accessibility.AccessibilityNodeInfo {
        var field:android.view.accessibility.AccessibilityNodeInfo?=null
        val automation=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        fun count(node:android.view.accessibility.AccessibilityNodeInfo):Int {
            check(node.text?.contains(fixture)!=true && node.contentDescription?.contains(fixture)!=true)
            var fields=0
            if(node.isEditable && node.isPassword) { field=node;fields++ }
            for(i in 0 until node.childCount)node.getChild(i)?.let { fields+=count(it) }
            return fields
        }
        ui.waitUntil(5000) { automation.rootInActiveWindow?.let(::count)==1 }
        return checkNotNull(field)
    }

    @Test fun proxyUsesOneMaskedNativeEditor() {
        demo()
        tag("tab-NODES").performClick()
        waitFor("node-1")
        tag("node-1").performClick()
        waitFor("detail")
        tag("edit-node").performClick()
        waitFor("field-proxyUrl")
        tag("field-proxyUrl").performScrollTo()
        val fixture="socks5://192.0.2.99:1080"
        val input=assertSinglePasswordField(fixture)
        val args=android.os.Bundle().apply {
            putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,fixture)
        }
        check(input.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT,args))
        ui.waitForIdle()
        check(assertSinglePasswordField(fixture).text?.length==fixture.length)
    }

    @Test fun explicitPasteUsesOneMaskedNativeEditor() {
        org.junit.Assume.assumeTrue(android.os.Build.HARDWARE in setOf("ranchu","goldfish") && android.os.Build.VERSION.SDK_INT>=28)
        val clipboard=checkNotNull(ui.activity.getSystemService(android.content.ClipboardManager::class.java))
        val fixture="paste-demo-value"
        enterCredential("manual-entry")
        ui.runOnIdle {
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("fixture",fixture))
            check(ui.activity.secretEditor().text.toString()=="manual-entry")
        }
        try {
            ui.onNode(hasText("Вставить") or hasText("Paste")).performScrollTo().performClick()
            ui.runOnIdle {
                val field=ui.activity.secretEditor()
                check(field.text.toString()==fixture)
                field.selectAll()
                check(!field.onTextContextMenuItem(android.R.id.copy))
                check(!field.onTextContextMenuItem(android.R.id.cut))
                check(field.text.toString()==fixture)
            }
            assertSinglePasswordField(fixture)
        } finally {
            ui.runOnIdle { clipboard.clearPrimaryClip() }
        }
    }

    @Test fun nativeCredentialEditorDoesNotSaveOrClassifySecret() {
        tag("credential").assertExists()
        ui.runOnIdle {
            val field=ui.activity.secretEditor()
            check(!field.isSaveEnabled && !field.isSaveFromParentEnabled)
            check(field.textClassifier===android.view.textclassifier.TextClassifier.NO_OP)
            check(field.transformationMethod is android.text.method.PasswordTransformationMethod)
            check(!field.isLongClickable)
            check(field.importantForAutofill==android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS)
            check(!field.onTextContextMenuItem(android.R.id.copy))
            check(!field.onTextContextMenuItem(android.R.id.cut))
        }
    }

    @Test fun loginIsProtectedAndDashboardCanBeCaptured() {
        fun secure() = ui.runOnIdle {
            ui.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
        }
        tag("credential").assertExists()
        check(secure())
        demo()
        check(!secure())
        assertScreenVisible()
        tag("tab-MORE").performClick()
        moreItem("en")
        tag("more").performScrollToNode(hasText("Leave demo"))
        ui.onNodeWithText("Leave demo").performScrollTo().performClick()
        waitFor("credential")
        check(secure())
    }
    @Test fun compactListControlsKeepCreateAndStatusFilters() {
        demo()
        ui.onNodeWithContentDescription("Open users").assertDoesNotExist()
        ui.onNodeWithContentDescription("К пользователям").assertDoesNotExist()
        tag("tab-NODES").performClick()
        waitFor("node-1")
        fun compactSearchBounds(searchTag:String) {
            val density=ui.activity.resources.displayMetrics.density
            val search=tag(searchTag).fetchSemanticsNode().boundsInRoot
            val controls=tag("list-controls").fetchSemanticsNode().boundsInRoot
            check(search.height/density<=52f)
            check((controls.top-search.bottom)/density>=7f)
        }
        compactSearchBounds("nodeSearch")
        tag("status-picker").performClick()
        tag("status-OFFLINE").performClick()
        tag("node-1").assertDoesNotExist()
        tag("status-picker").performClick()
        tag("status-").performClick()
        waitFor("node-1")
        tag("new-node").assertIsDisplayed().performClick()
        waitFor("form")
        tag("form-back").performClick()
        tag("tab-USERS").performClick()
        waitFor("user-1032")
        compactSearchBounds("search")
        tag("new-user").assertIsDisplayed().performClick()
        waitFor("form")
        tag("form-back").performClick()
        tag("status-picker").assertIsDisplayed()
    }
    @Test fun hostTagsFilterAndSortLikePanel() {
        demo()
        tag("tab-MORE").performClick();moreItem("area-HOST");waitFor("record-0")
        tag("host-tag-MOBILE").performScrollTo().performClick()
        ui.onNodeWithText("Stockholm · EDGE").assertExists()
        ui.onNodeWithText("Helsinki · EDGE").assertDoesNotExist()
        tag("host-tag-untagged").performScrollTo().performClick()
        ui.onNodeWithText("Oslo · TEST").assertExists()
        ui.onNodeWithText("Stockholm · EDGE").assertDoesNotExist()
        tag("host-tag-all").performScrollTo().performClick()
        tag("record-menu").performClick();tag("sort-3").performClick()
        tag("record-0").assertTextContains("Oslo · TEST")
        tag("record-menu").performClick();tag("sort-4").performClick()
        tag("record-0").assertTextContains("Stockholm · EDGE")
        tag("host-tag-EDGE").performScrollTo().performClick()
        tag("host-filter").performClick();tag("host-filter-1").performClick()
        tag("record-0").assertTextContains("Helsinki · EDGE")
        ui.onNodeWithText("Stockholm · EDGE").assertDoesNotExist()
    }
    @Test fun inspectorsAreReachableInMoreAndUseDemoOnly() {
        demo()
        tag("tab-MORE").performClick()
        fun openTool(name:String) {
            tag("more").performScrollToNode(hasTestTag(name))
            tag(name).performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        openTool("tool-hwid")
        waitFor("hwid-inspector")
        tag("hwid-devices").performClick()
        tag("hwid-inspector").performScrollToNode(hasTestTag("hwid-device-row"))
        tag("back").performClick()
        openTool("tool-srh")
        try {waitFor("srh-inspector")} catch(e:AssertionError) {
            throw AssertionError(ui.onRoot().printToString(maxDepth=6),e)
        }
        tag("srh-inspector").performScrollToNode(hasTestTag("srh-row-12"))
        tag("back").performClick()
        openTool("tool-sessions")
        waitFor("sessions-explorer")
        ui.waitUntil(12000){ui.onAllNodes(hasTestTag("sessions-start") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        tag("sessions-start").performClick()
        waitFor("sessions-search")
        tag("sessions-explorer").performScrollToNode(hasTestTag("sessions-user"))
        tag("sessions-drop-node").assertDoesNotExist()
        tag("back").performClick()
        waitFor("more")
    }
    @Test fun brandOnAllTabsAndGlobalSettingsDemo() {
        demo()
        tag("header-brand").assertIsDisplayed()
        for((tab,content) in listOf("USERS" to "user-1032","NODES" to "node-1","MORE" to "more")) {
            tag("tab-$tab").performClick();waitFor(content)
            tag("header-brand").assertIsDisplayed()
        }
        tag("more").performScrollToNode(hasTestTag("theme-OLED"))
        tag("theme-OLED").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.runOnIdle {
            check(ui.activity.getSharedPreferences("appearance",0).getString("theme","")=="OLED")
        }
        tag("more").performScrollToNode(hasTestTag("theme-DARK"))
        tag("theme-DARK").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.runOnIdle {
            check(ui.activity.getSharedPreferences("appearance",0).getString("theme","")=="DARK")
        }
        tag("more").performScrollToNode(hasTestTag("tool-subscription-settings"))
        tag("tool-subscription-settings").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("global-subscription");tag("header-brand").assertIsDisplayed()
        tag("global-options").performClick();waitFor("form")
        tag("field-randomizeHosts").performClick()
        ui.onNodeWithTag("review").performClick()
        waitFor("confirm");tag("confirm").performClick()
        ui.waitUntil(12000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        tag("global-subscription").performScrollToNode(hasTestTag("global-rule-add"))
        tag("global-rule-add").assertIsDisplayed()
        tag("back").performClick();waitFor("more")
    }
    @Test fun usageHistoryDemoNavigationAndRange() {
        demo()
        tag("tab-USERS").performClick();waitFor("user-1032")
        tag("user-1032").performClick();waitFor("detail")
        tag("detail").performScrollToNode(hasTestTag("usage-history"))
        tag("usage-history").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("usage-page")
        tag("usage-page").performScrollToNode(hasTestTag("usage-day"))
        tag("usage-page").performScrollToNode(hasTestTag("usage-preset-30"))
        tag("usage-preset-30").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("usage-page")
        tag("usage-page").performScrollToNode(hasTestTag("usage-day"))
        tag("back").performClick();waitFor("detail")
        tag("tab-NODES").performClick();waitFor("node-1")
        tag("node-1").performClick();waitFor("detail")
        tag("detail").performScrollToNode(hasTestTag("usage-history"))
        tag("usage-history").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("usage-page")
        tag("usage-page").performScrollToNode(hasTestTag("usage-rank"))
        tag("back").performClick();waitFor("detail")
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-usage"))
        tag("tool-usage").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("usage-page")
        tag("usage-page").performScrollToNode(hasTestTag("usage-rank"))
    }
    @Test fun groupUsageDemoRead() {
        demo()
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-group-usage"))
        tag("tool-group-usage").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("group-usage-page")
        for(id in listOf("00000000-0000-4000-8000-000000000001","00000000-0000-4000-8000-000000000002")) {
            tag("group-usage-page").performScrollToNode(hasTestTag("group-select-"+id))
            tag("group-select-"+id).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        tag("group-usage-page").performScrollToNode(hasTestTag("group-load"))
        tag("group-load").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("group-usage-page").performScrollToNode(hasTestTag("group-summary"))
        tag("group-usage-page").performScrollToNode(hasTestTag("group-detail-tab"))
        tag("group-detail-tab").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("group-usage-page").performScrollToNode(hasTestTag("group-detail-row"))
        tag("back").performClick();waitFor("more")
    }
    @Test fun finalDiagnosticsDemo() {
        demo();tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-subscription-settings"))
        tag("tool-subscription-settings").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("global-subscription")
        tag("global-subscription").performScrollToNode(hasTestTag("srr-test"))
        tag("srr-test").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("diagnostic-result");tag("diagnostic-json").assertTextContains("matched",substring=true)
        tag("diagnostic-json").assertTextContains("false",substring=true);tag("diagnostic-close").performClick()
        tag("tab-NODES").performClick();waitFor("node-1");tag("node-1").performClick();waitFor("detail")
        tag("detail").performScrollToNode(hasTestTag("geocheck-open"));tag("geocheck-open").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("geo-page");tag("diagnostic-result").assertDoesNotExist()
        tag("geo-start").performClick();waitFor("diagnostic-result");tag("diagnostic-json").assertTextContains("fixture",substring=true)
        tag("diagnostic-close").performClick();tag("diagnostic-result").assertDoesNotExist()
    }
    @Test fun keyToolsDemoExplicitAndClear() {
        demo();tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-keygen"))
        tag("tool-keygen").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("key-tools");tag("key-result").assertDoesNotExist()
        tag("key-tool-NODE").performClick();tag("key-result").assertDoesNotExist()
        tag("key-confirm").performClick();waitFor("key-result")
        tag("key-json").assertTextContains("DEMO-NOT-A-REAL-NODE-KEY",substring=true)
        tag("key-close").performClick();tag("key-result").assertDoesNotExist()
        tag("refresh").performClick();ui.waitForIdle();tag("key-result").assertDoesNotExist()
        tag("key-tool-X25519").performClick();tag("key-confirm").performClick();waitFor("key-result")
        tag("key-json").assertTextContains("publicKey",substring=true)
        tag("key-close").performClick();tag("back").performClick();waitFor("more")
    }
    @Test fun computedProfileAndSystemConfigDemoRead() {
        demo();tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("area-PROFILE"))
        tag("area-PROFILE").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("catalog")
        tag("catalog").performScrollToNode(hasTestTag("host-tag-CORE"))
        tag("host-tag-CORE").performClick()
        tag("record-0").assertTextContains("Standard",substring=true)
        tag("record-0").performClick();waitFor("record")
        tag("record").performScrollToNode(hasTestTag("profile-computed"))
        tag("profile-computed").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("metadata-show");tag("metadata-show").performClick();waitFor("metadata-json")
        tag("metadata-close").performClick();tag("tab-MORE").performClick()
        waitFor("more");tag("more").performScrollToNode(hasTestTag("tool-system-config"))
        tag("tool-system-config").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("metadata-show");tag("metadata-show").performClick();waitFor("metadata-json")
        tag("metadata-json").assertTextContains("demo.invalid",substring=true)
    }
    @Test fun torrentReportsDemoRead() {
        demo();tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-torrent"))
        tag("tool-torrent").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("torrent-reports")
        tag("torrent-reports").performScrollToNode(hasTestTag("torrent-row-1"))
        tag("torrent-reports").performScrollToNode(hasTestTag("torrent-details-1"))
        tag("torrent-details-1").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("torrent-details-json")
        tag("torrent-details-json").assertTextContains("192.0.2.5",substring=true)
    }
    @Test fun metadataDemoRead() {
        demo()
        tag("tab-USERS").performClick();waitFor("user-1032")
        tag("user-1032").performClick();waitFor("detail")
        tag("detail").performScrollToNode(hasTestTag("metadata-open"))
        tag("metadata-open").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("metadata-page")
        tag("metadata-show").assertDoesNotExist()
        tag("back").performClick();waitFor("detail")
        tag("tab-NODES").performClick();waitFor("node-1")
        tag("node-1").performClick();waitFor("detail")
        tag("detail").performScrollToNode(hasTestTag("metadata-open"))
        tag("metadata-open").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("metadata-show")
        tag("metadata-show").performClick();waitFor("metadata-json")
        tag("metadata-close").performClick()
        tag("back").performClick();waitFor("detail")
    }
    @Test fun squadNodesDemoRead() {
        demo()
        tag("tab-MORE").performClick()
        moreItem("area-INTERNAL")
        waitFor("record-0")
        tag("record-0").performClick()
        waitFor("record")
        tag("record").performScrollToNode(hasTestTag("squad-nodes"))
        tag("squad-nodes").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("squad-nodes-page")
        tag("squad-nodes-page").performScrollToNode(hasTestTag("squad-accessible-node"))
        tag("back").performClick();waitFor("record")
    }
    @Test fun squadUsageDemoReadAndRange() {
        demo()
        tag("tab-MORE").performClick()
        moreItem("area-INTERNAL")
        waitFor("record-0")
        tag("record-0").performClick()
        waitFor("record")
        tag("record").performScrollToNode(hasTestTag("squad-usage"))
        tag("squad-usage").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("squad-usage-page")
        tag("squad-usage-page").performScrollToNode(hasTestTag("squad-days-30"))
        tag("squad-days-30").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("squad-usage-page")
        tag("squad-usage-page").performScrollToNode(hasTestTag("squad-user-1002"))
        tag("squad-user-1002").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("squad-day")
        tag("squad-usage-page").performScrollToNode(hasTestTag("squad-users-back"))
        tag("squad-users-back").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("squad-usage-page").performScrollToNode(hasTestTag("squad-user-1002"))
        tag("back").performClick();waitFor("record")
    }
    @Test fun recapDemoReadAndRange() {
        demo()
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-recap"))
        tag("tool-recap").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("recap-page")
        tag("recap-page").performScrollToNode(hasTestTag("recap-total"))
        tag("recap-page").performScrollToNode(hasTestTag("recap-preset-30"))
        tag("recap-preset-30").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("recap-page")
        tag("recap-page").performScrollToNode(hasTestTag("recap-digest"))
        tag("recap-digest").assertExists()
        tag("back").performClick();waitFor("more")
    }
    @Test fun systemStatisticsDemo() {
        demo()
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-statistics"))
        tag("tool-statistics").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("statistics")
        tag("statistics").performScrollToNode(hasTestTag("statistics-day"))
        tag("statistics").performScrollToNode(hasTestTag("statistics-tab-METRICS"))
        tag("statistics-tab-METRICS").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("statistics").performScrollToNode(hasTestTag("statistics-node"))
        tag("statistics").performScrollToNode(hasTestTag("statistics-tab-HTTP"))
        tag("statistics-tab-HTTP").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("statistics").performScrollToNode(hasTestTag("statistics-route"))
        tag("back").performClick();waitFor("more")
    }
    @Test fun infrastructureBillingDemoReadAndPage() {
        demo()
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-infra-billing"))
        tag("tool-infra-billing").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("infra-billing")
        tag("infra-billing").performScrollToNode(hasTestTag("billing-node"))
        ui.onAllNodesWithTag("billing-node").onFirst().assertExists()
        tag("infra-billing").performScrollToNode(hasTestTag("billing-tab-PROVIDERS"))
        tag("billing-tab-PROVIDERS").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("infra-billing").performScrollToNode(hasTestTag("billing-provider"))
        tag("billing-provider").assertExists()
        tag("infra-billing").performScrollToNode(hasTestTag("billing-tab-HISTORY"))
        tag("billing-tab-HISTORY").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("infra-billing").performScrollToNode(hasTestTag("billing-next"))
        tag("billing-next").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        ui.waitUntil(15000){ui.onAllNodes(hasText("26–31 / 31")).fetchSemanticsNodes().isNotEmpty()}
        tag("back").performClick()
        waitFor("more")
    }
    @Test fun billingProviderDemoCreateEditDelete() {
        demo()
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-infra-billing"))
        tag("tool-infra-billing").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("infra-billing")
        tag("infra-billing").performScrollToNode(hasTestTag("billing-tab-PROVIDERS"))
        tag("billing-tab-PROVIDERS").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("infra-billing").performScrollToNode(hasTestTag("billing-provider-create"))
        tag("billing-provider-create").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("form")
        tag("field-name").performTextReplacement("Demo fixture provider")
        tag("review").performClick()
        waitFor("confirm");tag("confirm").performClick()
        ui.waitUntil(15000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        tag("infra-billing").performScrollToNode(hasText("Demo fixture provider"))
        ui.onNodeWithText("Demo fixture provider").assertExists()
        val card=ui.onNode(hasTestTag("billing-provider") and hasAnyDescendant(hasText("Demo fixture provider")))
        val menu=ui.onNode(SemanticsMatcher("provider menu"){node->node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("billing-provider-menu-")==true} and hasAnyAncestor(hasTestTag("billing-provider") and hasAnyDescendant(hasText("Demo fixture provider"))))
        card.assertExists()
        menu.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("billing-provider-edit").performClick()
        waitFor("form");tag("field-name").performTextReplacement("Demo renamed provider")
        tag("review").performClick();waitFor("confirm");tag("confirm").performClick()
        ui.waitUntil(15000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        tag("infra-billing").performScrollToNode(hasText("Demo renamed provider"))
        ui.onNode(SemanticsMatcher("provider menu"){node->node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("billing-provider-menu-")==true} and hasAnyAncestor(hasTestTag("billing-provider") and hasAnyDescendant(hasText("Demo renamed provider"))))
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("billing-provider-delete").performClick()
        waitFor("confirm");tag("confirm").performClick()
        ui.waitUntil(15000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        ui.onNodeWithText("Demo renamed provider").assertDoesNotExist()
        tag("infra-billing").performScrollToNode(hasText("Demo Cloud"))
        ui.onNodeWithText("Demo Cloud").assertExists()
    }
    @Test fun billingNodesAndHistoryDemoWrites() {
        demo()
        tag("tab-MORE").performClick()
        tag("more").performScrollToNode(hasTestTag("tool-infra-billing"))
        tag("tool-infra-billing").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("infra-billing")
        fun scrollClick(name:String) {
            tag("infra-billing").performScrollToNode(hasTestTag(name))
            tag(name).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        }
        fun reviewConfirm() {
            tag("review").performClick();waitFor("confirm");tag("confirm").performClick()
            ui.waitUntil(15000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        }
        scrollClick("billing-node-create")
        waitFor("form")
        tag("field-providerUuid").performClick()
        tag("option-providerUuid-0").performClick()
        tag("field-mode").performClick()
        tag("option-mode-1").performClick()
        tag("field-name").performTextReplacement("Demo billing fixture")
        tag("field-nextBillingAt").performTextReplacement("2027-03-01")
        reviewConfirm()
        tag("infra-billing").performScrollToNode(hasText("Demo billing fixture"))
        ui.onNodeWithText("Demo billing fixture").assertExists()
        val card=hasTestTag("billing-node") and hasAnyDescendant(hasText("Demo billing fixture"))
        ui.onNode(SemanticsMatcher("billing node menu"){node->node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("billing-node-menu-")==true} and hasAnyAncestor(card))
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("billing-node-date").performClick();waitFor("form")
        tag("field-nextBillingAt").performTextReplacement("2027-03-02")
        reviewConfirm()
        tag("infra-billing").performScrollToNode(hasText("Demo billing fixture"))
        ui.onNode(card).assertExists()
        ui.onNode(SemanticsMatcher("billing node menu"){node->node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("billing-node-menu-")==true} and hasAnyAncestor(card))
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("billing-node-remove").performClick();waitFor("confirm");tag("confirm").performClick()
        ui.waitUntil(15000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        ui.onNodeWithText("Demo billing fixture").assertDoesNotExist()
        scrollClick("billing-tab-HISTORY")
        scrollClick("billing-history-create")
        waitFor("form");tag("field-providerUuid").performClick();tag("option-providerUuid-0").performClick()
        tag("field-amount").performTextReplacement("19.75")
        tag("field-billedAt").performTextReplacement("2027-01-01")
        reviewConfirm()
        tag("infra-billing").performScrollToNode(hasText("$19.75",substring=true))
        ui.onNodeWithText("$19.75",substring=true).assertExists()
        val record=hasTestTag("billing-record") and hasAnyDescendant(hasText("$19.75",substring=true))
        ui.onNode(SemanticsMatcher("billing history menu"){node->node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.startsWith("billing-history-menu-")==true} and hasAnyAncestor(record))
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("billing-history-remove").performClick();waitFor("confirm");tag("confirm").performClick()
        ui.waitUntil(15000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        ui.onNodeWithText("$19.75",substring=true).assertDoesNotExist()
    }
    @Test fun demoNavigationAndFilters() {
        demo()
        tag("tab-USERS").performClick()
        waitFor("user-1032")
        tag("search").performTextInput("aurora")
        tag("search").performImeAction()
        waitFor("user-1001")
        tag("user-1001").performClick()
        waitFor("detail")
        ui.onNodeWithText("aurora").assertIsDisplayed()
        tag("back").performClick()
        tag("tab-NODES").performClick()
        waitFor("node-1")
        tag("node-1").performClick()
        waitFor("detail")
        ui.onNodeWithText("Helsinki 01").assertIsDisplayed()
        tag("back").performClick()
        tag("tab-MORE").performClick()
        moreItem("ru")
        ui.onNodeWithText("Оформление").assertIsDisplayed()
        moreItem("en")
        ui.onNodeWithText("Appearance").assertIsDisplayed()
        tag("more").performScrollToNode(hasText("Leave demo"))
        ui.onNodeWithText("Leave demo").performScrollTo().performClick()
        tag("demo").assertExists()
        ui.runOnIdle { check(ui.activity.secretEditor().text.isEmpty()) }
    }
    @Test fun floatingDockDragCommitsOneDestination() {
        demo()
        tag("glass-dock").assertExists()
        tag("glass-dock").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width*.15f,height*.5f))
            moveTo(androidx.compose.ui.geometry.Offset(width*.85f,height*.5f),120)
        }
        tag("tab-HOME").assertIsSelected()
        // The entire screenshot is synthetic demo data, captured while the lens is held.
        val frame=checkNotNull(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(ui.activity.cacheDir,"demo-dock-lift.png").outputStream().use {
                check(frame.compress(Bitmap.CompressFormat.PNG,100,it))
            }
        } finally { frame.recycle() }
        tag("glass-dock").performTouchInput { cancel() }
        tag("tab-HOME").assertIsSelected()
        tag("glass-dock").performTouchInput {
            swipe(start=androidx.compose.ui.geometry.Offset(width*.15f,height*.5f),
                end=androidx.compose.ui.geometry.Offset(width*.9f,height*.5f),durationMillis=450)
        }
        waitFor("more")
        tag("tab-MORE").assertIsSelected()
        tag("glass-dock").performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.125f,height*.5f))}
        waitFor("dashboard")
        tag("tab-HOME").assertIsSelected()
        tag("glass-dock").performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.375f,height*.5f))}
        waitFor("users")
        tag("tab-USERS").assertIsSelected()
        waitFor("user-1032")
        tag("user-1032").performClick()
        waitFor("detail")
        tag("glass-dock").performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.375f,height*.5f))}
        waitFor("users")
        tag("tab-USERS").assertIsSelected()
    }
    @Test fun dockLensBeginsOnDownBeforeNavigationCommits() {
        demo()
        fun center()=ui.onNodeWithTag("dock-lens",useUnmergedTree=true).getUnclippedBoundsInRoot().let {(it.left.value+it.right.value)/2f}
        // Layout size stays constant. The press animation scales a graphics layer.
        fun barWidth()=tag("glass-dock").fetchSemanticsNode().boundsInRoot.width/ui.density.density
        val initial=center()
        val restingWidth=barWidth()
        ui.mainClock.autoAdvance=false
        tag("glass-dock").performTouchInput {down(androidx.compose.ui.geometry.Offset(width*.375f,height*.5f))}
        ui.mainClock.advanceTimeBy(64)
        check(center()>initial+3f) {"Lens must move visibly while the tap is held: initial=$initial current=${center()}"}
        check(barWidth()>restingWidth+.2f) {"Dock must swell on press"}
        ui.mainClock.advanceTimeBy(180)
        check(barWidth()>restingWidth+.2f) {"Dock must remain swollen while held"}
        tag("tab-HOME").assertIsSelected()
        tag("glass-dock").performTouchInput {up()}
        ui.mainClock.advanceTimeBy(1500)
        check(kotlin.math.abs(barWidth()-restingWidth)<.2f) {"Dock must settle after release"}
        ui.mainClock.autoAdvance=true
        waitFor("users");tag("tab-USERS").assertIsSelected()
    }
    @Test fun shortTapBeginsLensAndCommitsPage() {
        demo()
        fun center()=ui.onNodeWithTag("dock-lens",useUnmergedTree=true).getUnclippedBoundsInRoot().let {(it.left.value+it.right.value)/2f}
        val start=center()
        ui.mainClock.autoAdvance=false
        tag("glass-dock").performTouchInput {down(androidx.compose.ui.geometry.Offset(width*.375f,height*.5f));advanceEventTime(5);up()}
        ui.mainClock.advanceTimeBy(64)
        check(center()>start) {"Even a 5 ms tap must start the lens"}
        ui.mainClock.autoAdvance=true
        waitFor("users");tag("tab-USERS").assertIsSelected()
    }
    private fun chooseStandardDock() {
        tag("more").performScrollToNode(hasTestTag("dock-mode-standard"))
        tag("dock-mode-standard").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("dock-mode-standard").assertIsSelected()
    }
    @Test fun optInTimingCopiesOnlyFrameStatistics() {
        demo();tag("tab-MORE").performClick();waitFor("more")
        chooseStandardDock()
        tag("more").performScrollToNode(hasTestTag("dock-perf"));tag("dock-perf").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("glass-dock").performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.125f,height*.5f))}
        waitFor("dashboard")
        tag("glass-dock").performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.875f,height*.5f))}
        waitFor("more");android.os.SystemClock.sleep(1200)
        tag("more").performScrollToNode(hasTestTag("dock-perf"));tag("dock-perf").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("more");tag("more").performScrollToNode(hasTestTag("dock-perf-report"))
        val report=tag("dock-perf-report").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("\n") {it.text}
        check(report.contains("taps=2 ") && report.contains("p95_total_ms=") && report.contains("render_mode=standard")) {"Unexpected local timing report: $report"}
        check(!report.contains("https://") && !report.contains("token"))
        check(Regex("frames=([1-9][0-9]*)").containsMatchIn(report)) {"No frame samples: $report"}
    }
    @Test fun glassOffMeasuresSameNavigationAndLabelsMode() {
        demo();tag("tab-MORE").performClick();waitFor("more")
        chooseStandardDock()
        tag("more").performScrollToNode(hasTestTag("dock-mode-off"))
        tag("dock-mode-off").performScrollTo().assertIsNotSelected().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("more");tag("more").performScrollToNode(hasTestTag("dock-mode-off"))
        tag("dock-mode-off").assertIsSelected()
        tag("more").performScrollToNode(hasTestTag("dock-perf"))
        tag("dock-perf").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("more");tag("more").performScrollToNode(hasTestTag("dock-mode-off"))
        tag("dock-mode-off").assertIsNotEnabled()
        tag("glass-dock").performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.125f,height*.5f))}
        waitFor("dashboard");tag("tab-HOME").assertIsSelected()
        tag("glass-dock").performTouchInput {click(androidx.compose.ui.geometry.Offset(width*.875f,height*.5f))}
        waitFor("more");android.os.SystemClock.sleep(1200)
        tag("more").performScrollToNode(hasTestTag("dock-perf"));tag("dock-perf").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("more");tag("more").performScrollToNode(hasTestTag("dock-perf-report"))
        val report=tag("dock-perf-report").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("\n") {it.text}
        check(report.contains("render_mode=off") && report.contains("taps=2 ") && report.contains("all_frames="))
        tag("more").performScrollToNode(hasTestTag("dock-mode-standard"))
        tag("dock-mode-standard").performScrollTo().assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("more");tag("more").performScrollToNode(hasTestTag("dock-mode-standard"))
        tag("dock-mode-standard").assertIsSelected()
        tag("dock-mode-maximum").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("dock-mode-maximum").assertIsSelected()
        check(ui.activity.getSharedPreferences("appearance",0).getString("dockQuality",null)=="maximum")
        tag("dock-mode-standard").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        tag("dock-mode-standard").assertIsSelected()
        check(ui.activity.getSharedPreferences("appearance",0).getString("dockQuality",null)=="standard")
    }
    @Test fun listPositionSurvivesDetailAndFiltersRemainAccessible() {
        demo()
        tag("tab-MORE").performClick()
        moreItem("en")
        tag("tab-USERS").performClick()
        waitFor("user-1032")
        tag("filters").performClick()
        ui.onNodeWithText("Search by").assertExists()
        tag("filters").performClick()
        ui.onNodeWithText("Search by").assertDoesNotExist()
        tag("users").performScrollToNode(hasTestTag("user-1024"))
        tag("user-1024").performClick()
        waitFor("detail")
        tag("back").performClick()
        waitFor("users")
        tag("user-1024").assertIsDisplayed()
    }
    @Test fun pageJsonImportIsNativeAndExplicit() {
        demo()
        tag("tab-MORE").performClick()
        moreItem("en")
        moreItem("area-PAGE")
        waitFor("record-0")
        tag("record-0").performClick()
        waitFor("record")
        val data=ui.activity.assets.open("demo.json").bufferedReader().use {it.readText()}
        val config=kotlinx.serialization.json.Json.parseToJsonElement(data).obj().items("configs").first().child("config")
        val revised=config.withFields("brandingSettings" to config.child("brandingSettings").withFields("title" to kotlinx.serialization.json.JsonPrimitive("North Native Import")))
        tag("record").performScrollToNode(hasTestTag("page-import-text"))
        tag("page-import-text").performScrollTo().performClick()
        waitFor("field-mode")
        tag("field-mode").performClick()
        tag("option-mode-0").performScrollTo().performClick()
        tag("field-document").performScrollTo().performTextReplacement(revised.toString())
        tag("review").performClick()
        waitFor("confirm")
        tag("confirm").performClick()
        ui.waitUntil(12000) {ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        tag("record").performScrollToNode(hasText("North Native Import"))
        ui.onNodeWithText("North Native Import").assertExists()
    }
    @Test fun connectionScreensAndPresenceAreIndependentOfSubscription() {
        demo()
        tag("tab-MORE").performClick()
        moreItem("en")
        tag("tab-USERS").performClick()
        waitFor("user-1032")
        tag("user-1032").assertTextContains("Active")
        tag("presence-1032").assertTextContains("Online")
        tag("user-1032").performClick()
        waitFor("presence-1032")
        tag("presence-1032").assertTextContains("Online")
        tag("presence-1032").assertTextContains("Last seen",substring=true)
        tag("connections").performScrollTo().performClick()
        waitFor("connection-list")
        ui.onNodeWithText("192.0.2.68").assertExists()
        tag("back").performClick()
        waitFor("detail")
        ui.onNodeWithText("192.0.2.68").assertDoesNotExist()
        tag("tab-NODES").performClick()
        waitFor("node-1")
        tag("node-1").performClick()
        waitFor("connections")
        tag("connections").performScrollTo().performClick()
        waitFor("connection-list")
        ui.waitUntil(12000) {ui.onAllNodesWithText("aurora").fetchSemanticsNodes().isNotEmpty()}
        ui.onAllNodesWithText("aurora").onFirst().assertExists()
        ui.onNodeWithText("2001:db8::8").assertExists()
        tag("tab-HOME").performClick()
        waitFor("dashboard")
        ui.onNodeWithText("2001:db8::8").assertDoesNotExist()
        tag("dashboard").performScrollToNode(hasText("11.873 ms"))
        ui.onNodeWithText("11.873 ms").assertIsDisplayed()
        tag("tab-MORE").performClick()
        moreItem("ru")
    }
    @Test fun rejectsHttpBeforeNetwork() {
        tag("address").performTextInput("http://example.invalid")
        tag("connect").performScrollTo().performClick()
        waitFor("error-ADDRESS")
        tag("error-ADDRESS").assertExists()
    }
    @Test fun tokenOnlySignInAcceptsBareDomainAndRejectsInvalidTokenLocally() {
        tag("mode-admin").assertDoesNotExist()
        tag("mode-api").assertDoesNotExist()
        tag("username").assertDoesNotExist()
        tag("address").performTextInput("example.invalid")
        enterCredential("fixture-only-password")
        tag("connect").performScrollTo().performClick()
        waitFor("error-LOGIN_INPUT")
        val root=ui.activity.window.decorView
        ui.waitUntil(5000) {
            ui.runOnUiThread {
                androidx.core.view.ViewCompat.getRootWindowInsets(root)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==false
            }
        }
        ui.runOnIdle { check(ui.activity.secretEditor().text.isEmpty()) }
        tag("save").assertIsEnabled()
    }

    @Test fun loginDraftSurvivesActivityRecreationInMemory() {
        tag("address").performTextReplacement("example.invalid")
        enterCredential("fixture-only-input")
        tag("save").performScrollTo().performClick()
        val model=ui.runOnIdle { androidx.lifecycle.ViewModelProvider(ui.activity)[PanelModel::class.java] }
        ui.activityRule.scenario.recreate()
        waitFor("credential")
        tag("address").assertTextContains("example.invalid")
        tag("save").assertIsOn()
        ui.runOnIdle {
            check(androidx.lifecycle.ViewModelProvider(ui.activity)[PanelModel::class.java]===model)
            check(model.loginDraft.secret=="fixture-only-input")
            check(ui.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE!=0)
            model.loginDraft.clear()
        }
        tag("address").assertTextContains("")
        tag("save").assertIsOff()
    }

    @Test fun addressErrorRetainsInputUntilBackgroundAndReportsDiscard() {
        tag("address").performTextReplacement("http://example.invalid")
        enterCredential("fixture-only-input")
        tag("connect").performScrollTo().performClick()
        waitFor("error-ADDRESS")
        val model=ui.runOnIdle { androidx.lifecycle.ViewModelProvider(ui.activity)[PanelModel::class.java] }
        ui.runOnIdle { check(model.loginDraft.secret=="fixture-only-input") }
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor("draft-discarded")
        ui.runOnIdle {
            check(model.loginDraft.secret.isEmpty() && model.loginDraft.address.isEmpty())
        }
        tag("draft-discarded-dismiss").performScrollTo().performClick()
        tag("draft-discarded").assertDoesNotExist()
    }

    @Test fun openingDemoClearsDiscardNoticeAndDoesNotClaimConnectedPanel() {
        tag("address").performTextReplacement("example.invalid")
        enterCredential("fixture-only-input")
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor("draft-discarded")
        // A failed local sign-in is not a successful retry and must not hide the warning.
        tag("address").performTextReplacement("http://example.invalid")
        tag("connect").performScrollTo().performClick()
        waitFor("error-ADDRESS")
        tag("draft-discarded").assertExists()
        demo()
        tag("draft-discarded").assertDoesNotExist()
        ui.onNodeWithText("dev · $PANEL_VERSION").assertDoesNotExist()
    }

    @Test fun backgroundDiscardOfOfflineFormIsReportedInEditor() {
        demo()
        tag("tab-NODES").performClick();waitFor("node-1")
        tag("node-1").performClick();waitFor("edit-node")
        tag("edit-node").performClick();waitFor("field-note")
        tag("field-note").performScrollTo().performTextReplacement("discarded fixture input")
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor("draft-discarded")
        tag("field-note").performScrollTo().assert(hasText(""))
        tag("draft-discarded-dismiss").performClick()
        tag("draft-discarded").assertDoesNotExist()
        // Repeat the loss, then recover by entering a new value and successfully submitting.
        tag("field-note").performScrollTo().performTextReplacement("discarded second fixture")
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitFor("draft-discarded")
        tag("field-note").performScrollTo().performTextReplacement("recovered fixture")
        tag("review").performClick();waitFor("confirm")
        tag("draft-discarded").assertExists()
        tag("confirm").performClick()
        ui.waitUntil(12000){ui.onAllNodesWithTag("form").fetchSemanticsNodes().isEmpty()}
        waitFor("edit-node")
        tag("draft-discarded").assertDoesNotExist()
        tag("edit-node").performClick();waitFor("field-note")
        tag("field-note").assertTextContains("recovered fixture")
        tag("draft-discarded").assertDoesNotExist()
        tag("cancel").performClick()
        waitFor("edit-node")
    }

    @Test fun offlineEditorReviewAndDiscard() {
        demo()
        tag("tab-NODES").performClick()
        waitFor("node-1")
        tag("node-1").performClick()
        waitFor("edit-node")
        tag("edit-node").performClick()
        waitFor("field-note")
        tag("field-note").performScrollTo().performTextReplacement("offline note")
        ui.activityRule.scenario.recreate()
        waitFor("field-note")
        tag("field-note").assertTextContains("offline note")
        tag("review").performClick()
        waitFor("confirm")
        ui.activityRule.scenario.recreate()
        waitFor("confirm")
        tag("form-back").performClick()
        tag("field-note").assertTextContains("offline note")
        tag("form-back").performClick()
        waitFor("discard-confirm")
        tag("discard-keep").performClick()
        tag("field-note").assertTextContains("offline note")
        tag("cancel").performClick()
        waitFor("discard-confirm")
        tag("discard-confirm").performClick()
        waitFor("edit-node")
        tag("edit-node").performClick()
        waitFor("field-note")
        tag("field-note").assert(hasText(""))
        tag("field-note").performScrollTo().performTextReplacement("saved offline")
        tag("review").performClick()
        tag("confirm").performClick()
        waitFor("edit-node")
        tag("edit-node").performClick()
        waitFor("field-note")
        tag("field-note").assertTextContains("saved offline")
        tag("cancel").performClick()
    }
}
