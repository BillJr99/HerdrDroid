package com.billmongan.herdrdroid.herdr

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.17 (Bill, 2026-12-10): a pane at or over its quota hold shows a "Held until <reset>" badge in
 * the session drawer and the server list. The hold is the same rule the coordinator marks "(held)"
 * with in `bill-pane-send --list`: used percent at or above CrossServerNotice.DEFAULT_QUOTA_THRESHOLD
 * (per-pane overrides live server-side, so the app uses the default it already parses).
 */
class QuotaHeld2217Test {
    private val ny = java.time.ZoneId.of("America/New_York")
    private val now = ZonedDateTime.of(2026, 11, 13, 9, 0, 0, 0, ny) // a Friday

    private fun reading(percent: Double, reset: String?) =
        QuotaReading(at = 0L, items = listOf(QuotaItem("Current week", percent, reset)))

    @Test fun heldWithAResetSaysWhenItLifts() {
        assertEquals("Held until Thu 11/19", quotaHeldLabel(reading(97.3, "Nov 19, 7:59am (UTC)"), now))
    }

    @Test fun heldWithNoUsableResetSaysOnlyHeld() {
        assertEquals("Held", quotaHeldLabel(reading(98.0, null), now))
        assertEquals("Held", quotaHeldLabel(reading(98.0, "   "), now))
    }

    @Test fun exactlyAtTheHoldIsHeld() {
        assertEquals("Held", quotaHeldLabel(reading(95.0, null), now))
    }

    @Test fun belowTheHoldShowsNothing() {
        assertNull(quotaHeldLabel(reading(94.9, "Nov 19, 7:59am (UTC)"), now))
        assertNull(quotaHeldLabel(reading(50.0, null), now))
    }

    @Test fun noReadingOrNoLimitsShowsNothing() {
        assertNull(quotaHeldLabel(null, now))
        assertNull(quotaHeldLabel(QuotaReading(at = 0L, items = emptyList()), now))
    }

    @Test fun theResetIsRenderedInTheDevicesOwnZone() {
        // "3:00am" in New York is 7:00am UTC; the phone set to UTC shows the converted time.
        val utc = ZonedDateTime.of(2026, 11, 18, 23, 30, 0, 0, java.time.ZoneId.of("UTC"))
        assertEquals("Held until 7:00a", quotaHeldLabel(reading(96.0, "Nov 19, 3:00am (America/New_York)"), utc))
    }

    @Test fun theMarkerMatchesTheCoordinatorsHeldSuffix() {
        // A scrubbed `bill-pane-send --list` row: the percent comes from Hermes, "(held)" from
        // block_percent(agent). The badge derives the same decision from the reading it parses.
        listOf(
            "copilot        copilot    idle     quota=97.3%@27m26s(held)   id=w2:tF0",
            "vibe           vibe       idle     quota=98%@9h27m(held)      id=w2:tF1",
            "pi             pi         idle     quota=12%@3m                id=w2:tF2",
        ).forEach { row ->
            val percent = Regex("""quota=([\d.]+)%""").find(row)!!.groupValues[1].toDouble()
            val heldByList = row.substringAfter("quota=").substringBefore("id=").contains("(held)")
            val r = reading(percent, null)
            assertEquals(row, CrossServerNotice.quotaSkips(r, CrossServerNotice.DEFAULT_QUOTA_THRESHOLD), heldByList)
            assertEquals(row, heldByList, quotaHeldLabel(r, now) != null)
        }
    }
}
