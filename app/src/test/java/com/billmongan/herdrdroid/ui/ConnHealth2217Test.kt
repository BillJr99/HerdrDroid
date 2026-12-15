package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.17 connection health banner (Bill, 2026-12-10): when the link drops, the screen says
 * "Reconnecting... N sends queued" with the count of sends the app already holds, the banner
 * clears on recovery, and the waits between reconnect tries follow the exact backoff the
 * reconnect loop has always used (1 s, doubling to 8 s). The link values here are the fake
 * link states fed to the pure state function; the VM's queued count is only read, never changed.
 */
class ConnHealth2217Test {

    @Test fun dropShowsReconnectingWithTheQueuedCount() {
        assertEquals("Reconnecting... 3 sends queued", connHealth(Link.RECONNECTING, 3).text)
        assertEquals("Reconnecting... 1 send queued", connHealth(Link.RECONNECTING, 1).text)
        assertEquals("Reconnecting...", connHealth(Link.RECONNECTING, 0).text)
    }

    @Test fun recoveryClearsTheBanner() {
        assertNull(connHealth(Link.CONNECTED, 0).text)
        assertNull(connHealth(Link.CONNECTED, 3).text)
    }

    @Test fun offlineKeepsTheExistingOfflineBanner() {
        // ServerBanners owns the offline case (with its Retry and Disconnect actions); the
        // reconnecting banner must not stack a second message on top of it.
        assertNull(connHealth(Link.OFFLINE, 2).text)
    }

    @Test fun aNegativeCountReadsAsZero() {
        assertEquals("Reconnecting...", connHealth(Link.RECONNECTING, -1).text)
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
