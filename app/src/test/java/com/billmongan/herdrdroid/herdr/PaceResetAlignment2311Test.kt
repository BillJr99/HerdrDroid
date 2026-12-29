package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.paceStatus
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class PaceResetAlignment2311Test {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-29T12:00:00Z")
    private val nowMs = now.toEpochMilli()

    private fun window(label: String, used: Double, durationSeconds: Long?, reset: Instant) =
        QuotaItem(label, used, reset.toString(), durationSeconds = durationSeconds)

    private fun fiveHour(used: Double, reset: Instant, durationSeconds: Long? = 18_000L) =
        window("Gemini 5-hour", used, durationSeconds, reset)

    private fun weekly(used: Double, reset: Instant, durationSeconds: Long? = 604_800L) =
        window("Gemini weekly", used, durationSeconds, reset)

    private fun elapsed(reset: Instant, lengthMs: Long) =
        100.0 * (1.0 - (reset.toEpochMilli() - nowMs).toDouble() / lengthMs)

    @Test fun fiveHourWindowStartsFiveHoursBeforeReset() {
        val reset = now.plusSeconds(3600)
        assertEquals(
            reset.toEpochMilli() - 5 * 3_600_000L,
            usageWindowStart(fiveHour(70.0, reset), reset.toEpochMilli(), zone),
        )
    }

    @Test fun weekWindowStartsSevenDaysBeforeReset() {
        val reset = now.plusSeconds(423_360)
        assertEquals(
            reset.toEpochMilli() - 7 * 24 * 3_600_000L,
            usageWindowStart(weekly(10.0, reset), reset.toEpochMilli(), zone),
        )
    }

    @Test fun restoredReadingWithoutDurationFallsBackToLabel() {
        val resetFive = now.plusSeconds(3600)
        val resetWeek = now.plusSeconds(423_360)
        assertEquals(
            resetFive.toEpochMilli() - 5 * 3_600_000L,
            usageWindowStart(fiveHour(70.0, resetFive, durationSeconds = null), resetFive.toEpochMilli(), zone),
        )
        assertEquals(
            resetWeek.toEpochMilli() - 7 * 24 * 3_600_000L,
            usageWindowStart(weekly(10.0, resetWeek, durationSeconds = null), resetWeek.toEpochMilli(), zone),
        )
    }

    @Test fun changedResetMovesChartStart() {
        val before = now.plusSeconds(3600)
        val after = now.plusSeconds(7200)
        assertEquals(
            before.toEpochMilli() - 5 * 3_600_000L,
            usageWindowStart(fiveHour(70.0, before), before.toEpochMilli(), zone),
        )
        assertEquals(
            after.toEpochMilli() - 5 * 3_600_000L,
            usageWindowStart(fiveHour(70.0, after), after.toEpochMilli(), zone),
        )
        val weekBefore = now.plusSeconds(423_360)
        val weekAfter = now.plusSeconds(509_760)
        assertEquals(
            weekBefore.toEpochMilli() - 7 * 24 * 3_600_000L,
            usageWindowStart(weekly(10.0, weekBefore), weekBefore.toEpochMilli(), zone),
        )
        assertEquals(
            weekAfter.toEpochMilli() - 7 * 24 * 3_600_000L,
            usageWindowStart(weekly(10.0, weekAfter), weekAfter.toEpochMilli(), zone),
        )
    }

    @Test fun drawerElapsedFollowsTheSameResetChange() {
        val before = now.plusSeconds(3600)
        val after = now.plusSeconds(7200)
        val was = paceStatus(listOf(fiveHour(70.0, before)), nowMs, zone = zone)!!
        val isNow = paceStatus(listOf(fiveHour(70.0, after)), nowMs, zone = zone)!!
        assertEquals("Gemini 5-hour", was.window)
        assertEquals("Behind pace", was.word)
        assertEquals(80.0, was.elapsedPercent, 1e-9)
        assertEquals("Gemini 5-hour", isNow.window)
        assertEquals("Above pace", isNow.word)
        assertEquals(60.0, isNow.elapsedPercent, 1e-9)
        val weekBefore = now.plusSeconds(423_360)
        val weekAfter = now.plusSeconds(509_760)
        val weekWas = paceStatus(listOf(weekly(10.0, weekBefore)), nowMs, zone = zone)!!
        val weekIs = paceStatus(listOf(weekly(10.0, weekAfter)), nowMs, zone = zone)!!
        assertEquals("Gemini weekly", weekWas.window)
        assertEquals("Behind pace", weekWas.word)
        assertEquals(30.0, weekWas.elapsedPercent, 1e-9)
        assertEquals("Gemini weekly", weekIs.window)
        assertEquals("Behind pace", weekIs.word)
        assertEquals(elapsed(weekAfter, 604_800_000L), weekIs.elapsedPercent, 1e-9)
    }

    @Test fun chartStartAndDrawerElapsedShareOneWindowLength() {
        val reset = now.plusSeconds(7200)
        val item = fiveHour(70.0, reset)
        val start = usageWindowStart(item, reset.toEpochMilli(), zone)!!
        val pace = paceStatus(listOf(item), nowMs, zone = zone)!!
        assertEquals(18_000_000L, reset.toEpochMilli() - start)
        assertEquals(elapsed(reset, reset.toEpochMilli() - start), pace.elapsedPercent, 1e-9)
        val weekReset = now.plusSeconds(509_760)
        val weekItem = weekly(10.0, weekReset)
        val weekStart = usageWindowStart(weekItem, weekReset.toEpochMilli(), zone)!!
        val weekPace = paceStatus(listOf(weekItem), nowMs, zone = zone)!!
        assertEquals(604_800_000L, weekReset.toEpochMilli() - weekStart)
        assertEquals(elapsed(weekReset, weekReset.toEpochMilli() - weekStart), weekPace.elapsedPercent, 1e-9)
    }
}
