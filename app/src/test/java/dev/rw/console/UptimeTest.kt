package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class UptimeTest {
    @Test fun fractionalSecondsFromOsUptimeAreFlooredNotDiscarded() {
        assertEquals(1234567L,uptimeSeconds(JsonPrimitive(1234567.89)))
        assertEquals(7L,uptimeSeconds(JsonPrimitive(7)))
        assertEquals(0L,uptimeSeconds(JsonPrimitive(.99)))
        assertNull(uptimeSeconds(JsonNull));assertNull(uptimeSeconds(JsonPrimitive(-1.0)))
        assertNull(uptimeSeconds(JsonPrimitive("invalid")))
        assertNull(uptimeSeconds(JsonPrimitive("0")))
        assertNull(uptimeSeconds(JsonPrimitive("1e50")))
    }
}
