package dev.rw.console

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real preferences and a new retained model; does not contact a panel or access Vault contents. */
@RunWith(AndroidJUnit4::class)
class WriteOutcomePersistenceTest {
    @Test fun restoredModelRequiresExplicitAcknowledgementOfPendingFlag() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val app=instrumentation.targetContext.applicationContext as Application
        val preferences=app.getSharedPreferences("write_outcome",0)
        // Do not change any extant marker; this test is for a disposable installation.
        check(!preferences.getBoolean("pending",false))
        check(preferences.edit().putBoolean("pending",true).commit())
        try {
            instrumentation.runOnMainSync {
                val restored=PanelModel(app)
                assertTrue(restored.previousOperationUnknown)
                restored.lock()
                assertTrue(restored.previousOperationUnknown)
                assertTrue(preferences.getBoolean("pending",false))
                restored.acknowledgeUnknownWrite()
                assertFalse(restored.previousOperationUnknown)
                assertFalse(PanelModel(app).previousOperationUnknown)
            }
        } finally {
            check(preferences.edit().remove("pending").commit())
        }
    }
}
