package com.billmongan.herdrdroid.quota

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.quotaHeldLabel
import com.billmongan.herdrdroid.herdr.sameResetTime
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.0 fix findings: every window estimates, per-window flags, real-only holds, reset tolerance. */
class QuotaFix230Test {
    private val reset = "2027-01-01T00:00:00Z"
    private fun reading(at: Long, vararg items: QuotaItem) = QuotaReading(at, items.toList())

    @Test fun everyWindowIsEstimatedNotJustTheFullest() {
        val before = reading(0L, QuotaItem("Claude weekly", 6.0, reset), QuotaItem("Claude 5-hour", 4.0, reset))
        val last = reading(10 * 60_000L, QuotaItem("Claude weekly", 8.0, reset), QuotaItem("Claude 5-hour", 7.0, reset))
        val shown = estimateQuota(before, last, 20 * 60_000L) { 1.0 }!!
        val week = shown.items.first { it.label == "Claude weekly" }
        val five = shown.items.first { it.label == "Claude 5-hour" }
        assertTrue("the weekly window is estimated", week.estimated)
        assertTrue("the 5-hour window is estimated too", five.estimated)
        // Two points in ten minutes, and ten minutes later.
        assertEquals(10.0, week.usedPercent, 1e-6)
        assertEquals(10.0, five.usedPercent, 1e-6)
    }

    @Test fun aPassedResetDoesNotInventNewUsage() {
        val past = "2020-01-01T00:00:00Z"
        val now = java.time.Instant.parse("2021-01-01T00:00:00Z").toEpochMilli()
        val last = reading(0L, QuotaItem("Claude weekly", 80.0, past), QuotaItem("Claude 5-hour", 20.0, reset))
        val shown = estimateQuota(null, last, now)!!
        val week = shown.items.first { it.label == "Claude weekly" }
        val five = shown.items.first { it.label == "Claude 5-hour" }
        assertFalse(week.estimated)
        assertEquals(80.0, week.usedPercent, 1e-6)
        assertNull(week.realPercent)
        assertFalse(five.estimated)
    }

    @Test fun aTwoMinuteBaseGivesTooNoisyARateToEstimate() {
        val before = reading(0L, QuotaItem("Claude weekly", 20.0, reset))
        val last = reading(2 * 60_000L, QuotaItem("Claude weekly", 21.0, reset))
        val shown = estimateQuota(before, last, 3 * 60_000L) { 0.5 }!!
        assertFalse(shown.items.single().estimated)
        assertEquals(21.0, shown.items.single().usedPercent, 1e-6)
    }

    @Test fun anEstimateNeverHoldsAPane() {
        val now = ZonedDateTime.now()
        val reset = now.plusDays(2).toInstant().toString()
        val before = reading(0L, QuotaItem("Claude weekly", 90.0, reset))
        val last = reading(10 * 60_000L, QuotaItem("Claude weekly", 94.0, reset))
        val estimated = estimateQuota(before, last, 20 * 60_000L) { 1.0 }!!
        assertTrue(estimated.items.single().estimated)
        assertEquals(98.0, estimated.items.single().usedPercent, 1e-6)
        assertNull(quotaHeldLabel(estimated, now))
        assertFalse(com.billmongan.herdrdroid.herdr.CrossServerNotice.quotaSkips(estimated, 95))
    }

    @Test fun sameResetTimesWithinTenMinutesAreOneWindow() {
        assertTrue(sameResetTime("2027-01-01T00:00:00Z", 0L, "2027-01-01T00:05:00Z", 0L))
        assertFalse(sameResetTime("2027-01-01T00:00:00Z", 0L, "2027-01-01T00:20:00Z", 0L))
        assertTrue(sameResetTime(null, 0L, null, 0L))
    }
}
