package dev.rw.console

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompactToolbarTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    @Test fun listSelectionAndGlobalActionsFitNarrowRow() {
        val model=PanelModel(ui.activity.application)
        val rows=listOf(buildJsonObject { put("id",1) },buildJsonObject { put("id",2) })
        ui.setContent {
            PanelTheme(Appearance.OLED,true) {
                Box(Modifier.width(288.dp).padding(top=16.dp)) {
                    Row(Modifier.fillMaxWidth().testTag("fixture-row"),horizontalArrangement=Arrangement.spacedBy(4.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Spacer(Modifier.width(116.dp))
                        Small("Найдено · 16",Modifier.weight(1f))
                        UserToolbar(model,rows)
                    }
                }
            }
        }
        fun tag(s:String)=ui.onNodeWithTag(s)
        val row=tag("fixture-row").fetchSemanticsNode().boundsInRoot
        for(name in listOf("selection","all-users")) {
            tag(name).assertIsDisplayed()
            val bounds=tag(name).fetchSemanticsNode().boundsInRoot
            check(bounds.left>=row.left && bounds.right<=row.right)
            check(bounds.height<=row.height)
        }
        tag("all-users").performClick()
        tag("all-UPDATE").assertIsDisplayed()
        ui.onNodeWithText("Вся база").assertExists()
        ui.runOnIdle { check(model.selected.isEmpty()) }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        tag("selection").performClick()
        tag("select-page").performClick()
        ui.runOnIdle { check(model.selected==setOf("1","2")) }
        tag("all-users").assertDoesNotExist()
        tag("selection").performClick()
        tag("select-none").performClick()
        ui.runOnIdle { check(model.selected.isEmpty()) }
        tag("all-users").assertIsDisplayed()
    }
}
