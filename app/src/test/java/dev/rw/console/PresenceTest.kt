package dev.rw.console

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.Locale

class PresenceTest {
    private val seen=Instant.parse("2026-01-02T03:04:05Z")
    private val snapshot=UserSnapshot(seen,500L)
    @Test fun freshObservationsUseWholeSecondsLikeWebUi() {
        assertEquals(Presence.ONLINE,snapshot.status(seen.minusMillis(60_999),500))
        assertEquals(Presence.OFFLINE,snapshot.status(seen.minusSeconds(61),500))
        assertEquals(Presence.OFFLINE,snapshot.status(seen.minusSeconds(3600),500))
    }
    @Test fun onlyNewObservationCanTurnOnlineIntoOffline() {
        assertEquals(Presence.STALE,snapshot.status(seen.minusSeconds(60),1_500))
        assertEquals(Presence.STALE,snapshot.status(seen,60_500))
        assertEquals(Presence.STALE,snapshot.status(seen.minusSeconds(180),60_500))
        assertEquals(Presence.OFFLINE,UserSnapshot(seen.plusSeconds(62),62_500).status(seen,62_500))
    }
    @Test fun nullMalformedAndFutureDoNotMeanOffline() {
        for(raw in listOf("null","false","123","\"invalid\"","\"2026-01-03T00:00:00Z\"")) {
            val user=Json.parseToJsonElement("""{"status":"ACTIVE","userTraffic":{"onlineAt":$raw}}""").obj()
            assertEquals(Presence.UNKNOWN,snapshot.status(user.lastSeen(),500))
        }
        assertEquals(Presence.UNKNOWN,snapshot.status(JsonObject(emptyMap()).lastSeen(),500))
    }
    @Test fun subscriptionDoesNotDefinePresence() {
        for(status in statuses) {
            val user=Json.parseToJsonElement("""{"status":"$status","userTraffic":{"onlineAt":"$seen"}}""").obj()
            assertEquals(Presence.ONLINE,snapshot.status(user.lastSeen(),500))
        }
    }
    @Test fun localizedLoadHasAtMostThreeDigitsAndNoTrailingZeros() {
        val ru=Locale.forLanguageTag("ru-RU")
        assertEquals("11,873",formatLoad("11.872651234",ru))
        assertEquals("11.873",formatLoad("11.872651234",Locale.ENGLISH))
        assertEquals("14,2",formatLoad("14.2000",ru))
        assertEquals("0",formatLoad("1E-5",ru))
        assertEquals("12345",formatLoad("12345.000",ru))
        assertEquals("0.001",formatLoad("5e-4",Locale.US))
        assertEquals("—",formatLoad("",ru))
    }
}
