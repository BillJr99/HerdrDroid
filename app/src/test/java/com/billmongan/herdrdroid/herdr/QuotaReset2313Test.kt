package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.paceStatus
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuotaReset2313Test {
    private val hour = 3_600_000L
    private val at = Instant.parse("2026-12-29T12:00:00Z").toEpochMilli()
    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()
    private val gemini = QuotaItem("Gemini 5-hour", 80.0, iso(at + 2 * hour), "gemini-shared", durationSeconds = 18000L)

    @Test fun earlyResetRestartsChartAndDrawerWithoutMovingOtherAllowances() {
        val week = gemini.copy(label = "Gemini weekly", durationSeconds = 604800L)
        val other = gemini.copy(group = "claude-gpt-shared")
        val before = QuotaReading(at - hour, listOf(gemini, week, other))
        val reset = QuotaReading(at, listOf(gemini.copy(usedPercent = 4.0), week, other)).afterResets(before)
        assertEquals(listOf(at, null, null), reset.items.map { it.observedReset })
        val later = QuotaReading(at + hour, listOf(gemini.copy(usedPercent = 15.0))).afterResets(reset)
        val start = usageWindowStart(later.items.single(), at + 2 * hour, ZoneOffset.UTC)
        assertEquals(at, start)
        assertEquals(at, chartAxis(at - hour, later.at, at + 2 * hour, start, ZoneOffset.UTC).from)
        assertEquals(50.0, paceStatus(later.items, later.at)!!.elapsedPercent, 0.001)
    }

    @Test fun actualDeadlineBeatsLatePollAndOldRefillsCannotExtendAWindow() {
        val old = QuotaReading(at - hour, listOf(gemini.copy(resets = iso(at))))
        val next = QuotaReading(at + hour, listOf(gemini.copy(usedPercent = 0.0))).afterResets(old)
        assertEquals(at, next.items.single().observedReset)
        assertEquals(at + hour, usageWindowStart(next.items.single(), at + 6 * hour, ZoneOffset.UTC))
    }

    @Test fun smallCorrectionsAndEstimatesDoNotRestartPace() {
        val before = QuotaReading(at - hour, listOf(gemini))
        val correction = QuotaReading(at, listOf(gemini.copy(usedPercent = 79.0)))
        assertNull(correction.afterResets(before).items.single().observedReset)
        val empty = QuotaReading(at, listOf(gemini.copy(usedPercent = 0.0)))
        assertNull(empty.afterResets(before.copy(estimated = true)).items.single().observedReset)
        assertNull(empty.afterResets(before.copy(at = at)).items.single().observedReset)
    }

    @Test fun refillToZeroWorksAcrossWindowLengthsEvenFromLowUsage() {
        for (label in listOf("Muse window", "Codex weekly", "Kiro monthly", "Daily", "3 days")) {
            val item = QuotaItem(label, 8.0, iso(at + hour))
            val before = QuotaReading(at - hour, listOf(item))
            val reset = QuotaReading(at, listOf(item.copy(usedPercent = 0.0))).afterResets(before)
            assertEquals(label, at, usageWindowStart(reset.items.single(), at + hour, ZoneOffset.UTC))
        }
    }
}
