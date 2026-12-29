package dev.rw.console

import org.junit.Assert.*
import org.junit.Test

class WriteOutcomeTest {
    @Test fun markBeforeDispatchSurvivesProcessDeathAndBlocksNewWrite() {
        var flag=false
        val before=WriteOutcome(flag){flag=it;true}
        before.begin()
        assertTrue(flag)
        val after=WriteOutcome(flag){flag=it;true}
        assertTrue(after.unknown)
        assertEquals(Fault.UNKNOWN_WRITE,(runCatching{after.begin()}.exceptionOrNull() as Problem).fault)
        assertTrue(after.acknowledge())
        assertFalse(flag)
        assertFalse(after.unknown)
    }

    @Test fun acceptedOrExplicitRefusalClearsFlagButAmbiguousOutcomeDoesNot() {
        var flag=false
        val outcome=WriteOutcome(flag){flag=it;true}
        outcome.finish(outcome.begin(),true)
        assertFalse(flag)
        assertFalse(outcome.unknown)
        assertTrue(knownWriteFailure(Fault.FORBIDDEN))
        assertTrue(knownWriteFailure(Fault.SESSION_EXPIRED))
        assertFalse(knownWriteFailure(Fault.UNKNOWN_WRITE))
        assertFalse(knownWriteFailure(Fault.FORMAT))
        outcome.finish(outcome.begin(),false)
        assertTrue(flag)
        assertTrue(outcome.unknown)
    }

    @Test fun cancellationAndLateCompletionCannotClearAnotherTicket() {
        var flag=false
        val outcome=WriteOutcome(flag){flag=it;true}
        val old=outcome.begin()
        assertFalse(outcome.acknowledge())
        outcome.interrupt()
        assertTrue(flag);assertTrue(outcome.unknown)
        assertTrue(outcome.acknowledge())
        val next=outcome.begin()
        outcome.finish(old,true)
        assertTrue(flag)
        outcome.finish(next,true)
        assertFalse(flag)
    }

    @Test fun persistenceFailureRefusesDispatchAndFailedClearStaysUnknown() {
        val noStore=WriteOutcome(false){false}
        assertEquals(Fault.STORAGE,(runCatching{noStore.begin()}.exceptionOrNull() as Problem).fault)
        var allowClear=false
        var flag=false
        val outcome=WriteOutcome(flag){value->
            if(value || allowClear){flag=value;true}else false
        }
        outcome.finish(outcome.begin(),true)
        assertTrue(flag);assertTrue(outcome.unknown)
        assertFalse(outcome.acknowledge())
        allowClear=true
        assertTrue(outcome.acknowledge())
        assertFalse(flag);assertFalse(outcome.unknown)
    }
}
