package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.18 connection health banner: ordinary reconnects stay quiet; a failed try shows its error
 * and the queued-send count. The banner clears on recovery, and the waits between reconnect tries
 * follow the exact backoff the reconnect loop has always used (1 s, doubling to 8 s).
 */
class ConnHealth2217Test {

    @Test fun reconnectingWithoutFailureHasNoBanner() {
        assertNull(connHealth(Link.RECONNECTING, 3).text)
        assertNull(connHealth(Link.RECONNECTING, 3, reconnectError = null).text)
    }

    @Test fun failedReconnectShowsErrorAndQueuedCount() {
        assertEquals(
            "Reconnect failed: Connection refused · 3 sends queued",
            connHealth(Link.RECONNECTING, 3, reconnectError = "Connection refused").text,
        )
        assertEquals(
            "Reconnect failed: Connection refused",
            connHealth(Link.RECONNECTING, 0, reconnectError = "Connection refused").text,
        )
    }

    @Test fun recoveryClearsTheBanner() {
        assertNull(connHealth(Link.CONNECTED, 0).text)
        assertNull(connHealth(Link.CONNECTED, 3).text)
        assertNull(connHealth(Link.CONNECTED, 3, reconnectError = "Connection refused").text)
    }

    @Test fun offlineKeepsTheExistingOfflineBanner() {
        // ServerBanners owns the offline case (with its Retry and Disconnect actions); the
        // reconnecting banner must not stack a second message on top of it.
        assertNull(connHealth(Link.OFFLINE, 2).text)
    }

    @Test fun aNegativeCountWithoutFailureHasNoBanner() {
        assertNull(connHealth(Link.RECONNECTING, -1).text)
    }

    @Test fun backoffScheduleIsExact() {
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L, 8_000L),
            (1..6).map { ReconnectBackoff.delayAfterAttempt(it) },
        )
        // Stepping the same rule the reconnect loop steps gives the same waits.
        var wait = ReconnectBackoff.FIRST_MS
        val stepped = mutableListOf(wait)
        repeat(5) {
            wait = ReconnectBackoff.nextWaitMs(wait, cutShort = false)
            stepped += wait
        }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L, 8_000L), stepped)
        // Coming to the front cuts a long wait short back to the first value.
        assertEquals(1_000L, ReconnectBackoff.nextWaitMs(8_000L, cutShort = true))
        assertEquals(1_000L, ReconnectBackoff.delayAfterAttempt(0))
    }
}
