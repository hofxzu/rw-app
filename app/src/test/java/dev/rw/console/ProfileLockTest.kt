package dev.rw.console

import org.junit.Assert.*
import org.junit.Test

class ProfileLockTest {
    private fun unlocked()=ProfileLock().apply {
        assertTrue(mayPrompt)
        assertTrue(begin {})
        assertFalse(mayPrompt)
        approve()
        assertFalse(mayPrompt)
    }
    @Test fun elapsedThresholdIsStrict() {
        for(seconds in listOf(299L,300L,301L)) {
            val gate=unlocked()
            gate.background(157)
            assertEquals(seconds<300,gate.resume(157+1000*seconds,true))
            assertEquals(seconds>=300,gate.mayPrompt)
        }
    }
    @Test fun repeatedStopCannotExtendDeadline() {
        val gate=unlocked()
        gate.background(0)
        gate.background(299000)
        assertFalse(gate.expired(299999))
        assertTrue(gate.expired(300000))
        assertFalse(gate.resume(300000,true))
        assertTrue(gate.mayPrompt)
    }
    @Test fun onlyANewForegroundResetsGrace() {
        val gate=unlocked()
        gate.background(10)
        assertTrue(gate.resume(299010,true))
        gate.background(302000)
        assertTrue(gate.resume(601999,true))
        assertFalse(gate.away)
    }
    @Test fun notificationReadsRequireALiveGrantAndNeverExtendIt() {
        val gate=unlocked()
        assertFalse(gate.allowsBackgroundRead(100,true))
        gate.background(100)
        assertFalse(gate.allowsBackgroundRead(99,true))
        assertFalse(gate.allowsBackgroundRead(101,false))
        assertTrue(gate.allowsBackgroundRead(101,true))
        assertTrue(gate.allowsBackgroundRead(300_099,true))
        assertFalse(gate.allowsBackgroundRead(300_100,true))
        assertTrue(gate.away)
        gate.reset()
        assertFalse(gate.allowsBackgroundRead(102,true))
        assertFalse(ProfileLock().allowsBackgroundRead(102,true))
    }
    @Test fun cancelledPromptCannotReopenOrAuthorizeByItself() {
        var granted=0
        val gate=ProfileLock()
        assertTrue(gate.begin {granted++})
        assertFalse(gate.begin {granted++})
        gate.cancel()
        gate.approve()
        assertEquals(0,granted)
        assertFalse(gate.mayPrompt)
        assertTrue(gate.begin {granted++})
        gate.approve()
        gate.approve()
        assertEquals(1,granted)
    }
    @Test fun screenLockProfileChangeAndProcessDeathDiscardGrant() {
        val gate=unlocked()
        gate.background(100)
        gate.reset(true)
        assertTrue(gate.mayPrompt)
        assertFalse(gate.away)
        gate.begin {fail("late callback")}
        gate.reset()
        gate.approve()
        assertFalse(gate.mayPrompt)
        assertTrue(ProfileLock().mayPrompt)
    }
    @Test fun enrollmentChangeOrClockAnomalyForcesFreshAuthentication() {
        val gate=unlocked()
        gate.background(100)
        assertFalse(gate.resume(200,false))
        assertTrue(gate.mayPrompt)
        val other=unlocked()
        other.background(10)
        assertFalse(other.resume(9,true))
    }
}
