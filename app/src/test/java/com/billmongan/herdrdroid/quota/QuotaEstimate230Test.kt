package com.billmongan.herdrdroid.quota

import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.0: an estimate between two real readings of one window; the smallest rule, with the clock passed in. */
class QuotaEstimate230Test {
    private val reset = "2027-01-01T00:00:00Z"
    private fun reading(at: Long, percent: Double) = QuotaReading(
        at, listOf(QuotaItem("Week", percent, reset)),
    )

    @Test fun oneReadingIsNotEnough() {
        assertFalse(estimateQuota(null, reading(1_000L, 40.0), 61_000L)!!.estimated)
    }

    @Test fun risingHistoryIsExtrapolatedAndMarkedEstimated() {
        val shown = estimateQuota(reading(0L, 20.0), reading(10 * 60_000L, 30.0), 15 * 60_000L) { 0.5 }
        assertNotNull(shown)
        assertTrue(shown!!.estimated)
        assertEquals(35.0, shown.tightest!!.usedPercent, 1e-6)
        // The last real reading still dates the figure.
        assertEquals(10 * 60_000L, shown.at)
    }

    @Test fun estimateNeverFallsBelowTheLastRealReadingOrAbove99() {
        val falling = estimateQuota(reading(0L, 40.0), reading(10 * 60_000L, 30.0), 20 * 60_000L) { 1.0 }
        assertFalse(falling!!.estimated)
        assertEquals(30.0, falling.tightest!!.usedPercent, 1e-6)

        val ceiling = estimateQuota(reading(0L, 95.0), reading(10 * 60_000L, 98.0), 20 * 60_000L) { 1.0 }
        assertTrue(ceiling!!.estimated)
        assertEquals(99.0, ceiling.tightest!!.usedPercent, 1e-6)
    }

    /** 2.3.3: a plan read above 99% crashed the drawer, because the estimate's range ran from 100 down to 99. */
    @Test fun aPlanAtOrAbove99StaysTheRealReading() {
        for (real in listOf(99.0, 99.5, 100.0, 104.0)) for (before in listOf(20.0, 98.0, real)) {
            val shown = estimateQuota(reading(0L, before), reading(10 * 60_000L, real), 20 * 60_000L) { 1.0 }!!
            assertFalse("$before to $real", shown.estimated)
            assertEquals(real, shown.tightest!!.usedPercent, 1e-6)
        }
    }

    @Test fun flatHistoryStaysAPlainReading() {
        val shown = estimateQuota(reading(0L, 40.0), reading(10 * 60_000L, 40.0), 20 * 60_000L) { 1.0 }
        assertFalse(shown!!.estimated)
    }

    @Test fun aReadingOverTwoHoursOldIsNeverEstimated() {
        val shown = estimateQuota(reading(0L, 20.0), reading(10 * 60_000L, 30.0), 10 * 60_000L + 2 * 3_600_000L + 1L) { 1.0 }
        assertFalse(shown!!.estimated)
    }

    @Test fun aPassedResetKeepsOnlyTheLastRealReading() {
        val past = "2020-01-01T00:00:00Z"
        val reading = QuotaReading(0L, listOf(QuotaItem("Week", 80.0, past)))
        val shown = estimateQuota(null, reading, 2_000_000_000_000L)
        assertFalse(shown!!.estimated)
        assertEquals(80.0, shown.tightest!!.usedPercent, 1e-6)
    }

    @Test fun aResetBetweenReadingsIsNotExtrapolated() {
        val old = QuotaReading(0L, listOf(QuotaItem("Week", 20.0, "2020-01-01T00:00:00Z")))
        val next = QuotaReading(10 * 60_000L, listOf(QuotaItem("Week", 30.0, reset)))
        val shown = estimateQuota(old, next, 15 * 60_000L) { 0.5 }
        assertFalse(shown!!.estimated)
        assertEquals(30.0, shown.tightest!!.usedPercent, 1e-6)
    }
}
