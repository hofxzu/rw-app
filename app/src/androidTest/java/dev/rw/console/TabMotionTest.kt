package dev.rw.console

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.animation.core.updateTransition
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TabMotionTest {
    @get:Rule val ui=createComposeRule()
    @Test fun twoPagesMoveTogetherAndSkipIntermediateTabs() {
        val tab=mutableIntStateOf(0)
        ui.setContent { PanelTheme(Appearance.DARK,false) {
            SlidingTabs(tab.intValue,{it},true,Modifier.fillMaxSize()) { _,_->Box(Modifier.fillMaxSize()) }
        } }
        fun bounds(index:Int)=ui.onNodeWithTag("tab-page-$index",useUnmergedTree=true).getUnclippedBoundsInRoot()
        ui.waitForIdle()
        val resting=bounds(0).left.value
        val width=bounds(0).right.value-bounds(0).left.value
        ui.mainClock.autoAdvance=false
        ui.runOnIdle {tab.intValue=3}
        ui.mainClock.advanceTimeBy(64)
        val outgoing=bounds(0).left.value
        val incoming=bounds(3).left.value
        assertTrue("outgoing=$outgoing incoming=$incoming",outgoing<resting && incoming>resting)
        assertEquals(width,incoming-outgoing,3f)
        ui.onNodeWithTag("tab-page-1").assertDoesNotExist()
        ui.onNodeWithTag("tab-page-2").assertDoesNotExist()
        ui.mainClock.advanceTimeBy(96)
        assertTrue(bounds(0).left.value<outgoing && bounds(3).left.value<incoming)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithTag("tab-page-0").assertDoesNotExist()
        assertEquals(resting,bounds(3).left.value,1f)
        ui.runOnIdle {tab.intValue=0}
        ui.mainClock.advanceTimeBy(64)
        val oldRight=bounds(3).left.value
        val newLeft=bounds(0).left.value
        assertTrue("outgoing=$oldRight incoming=$newLeft",newLeft<resting && oldRight>resting)
        assertEquals(width,oldRight-newLeft,3f)
        ui.mainClock.advanceTimeBy(400)
        assertEquals(resting,bounds(0).left.value,1f)
    }
    @Test fun lensTracksLatestIntentWhileRapidPagesCoalesceWithoutGap() {
        val tab=mutableIntStateOf(0)
        lateinit var request:(Int)->Unit
        var intended=0
        ui.setContent { PanelTheme(Appearance.DARK,false) {
            val transition=updateTransition(tab.intValue,label="shared")
            val nav=rememberTabRequest(transition,{tab.intValue},true,true,{tab.intValue=it})
            intended=nav.intended
            request=nav.select
            SharedSlidingTabs(transition,{it},true,Modifier.fillMaxSize()) { _,_->Box(Modifier.fillMaxSize()) }
        } }
        fun bounds(index:Int)=ui.onNodeWithTag("tab-page-$index",useUnmergedTree=true).getUnclippedBoundsInRoot()
        ui.waitForIdle()
        val width=bounds(0).right.value-bounds(0).left.value
        assertEquals(0,intended)
        ui.mainClock.autoAdvance=false
        ui.runOnIdle {request(3)}
        ui.mainClock.advanceTimeBy(64)
        assertEquals(3,intended)
        assertEquals(width,bounds(3).left.value-bounds(0).left.value,3f)
        ui.runOnIdle {request(1);request(2)}
        ui.mainClock.advanceTimeBy(64)
        assertEquals(3,tab.intValue)
        assertEquals(2,intended)
        ui.onNodeWithTag("tab-page-1").assertDoesNotExist()
        ui.onNodeWithTag("tab-page-2").assertDoesNotExist()
        ui.mainClock.advanceTimeUntil(2000){tab.intValue==2}
        ui.mainClock.advanceTimeBy(64)
        ui.onNodeWithTag("tab-page-0").assertDoesNotExist()
        ui.onNodeWithTag("tab-page-1").assertDoesNotExist()
        assertEquals(width,bounds(3).left.value-bounds(2).left.value,3f)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithTag("tab-page-3").assertDoesNotExist()
        assertEquals(2,intended)
    }

}
