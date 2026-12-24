package com.billmongan.herdrdroid.herdr

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.1: the time axis of the usage charts: where it starts and ends, its guide lines and their labels. */
class ChartAxisTest {
    private val zone = ZoneId.of("America/New_York")
    private val hour = 3_600_000L
    private val day = 24 * hour

    private fun at(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0) = LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()
    private fun local(t: Long) = java.time.Instant.ofEpochMilli(t).atZone(zone).toLocalDateTime()

    @Test fun aWeekRunsFromItsStartToTheResetWithMidnights() {
        val reset = at(2026, 6, 11, 3)
        val now = at(2026, 6, 8, 12)
        val axis = chartAxis(first = now - day, now = now, reset = reset, start = windowStart("Codex weekly", reset, zone), zone = zone)
        assertEquals(reset - 7 * day, axis.from)
        assertEquals(reset, axis.end)
        assertEquals(reset, axis.reset)
        assertEquals(now, axis.now)
        assertEquals((5..11).map { LocalDateTime.of(2026, 6, it, 0, 0) }, axis.guides.map(::local))
        assertEquals("Fri", guideLabel(axis.guides.first(), axis, zone, false))
    }

    @Test fun fiveHoursHaveWholeHours() {
        val reset = at(2026, 6, 8, 15, 30)
        val now = at(2026, 6, 8, 12, 10)
        val axis = chartAxis(now - hour, now, reset, windowStart("5h", reset, zone), zone)
        assertEquals(reset - 5 * hour, axis.from)
        assertEquals(listOf(11, 12, 13, 14, 15), axis.guides.map { local(it).hour })
        assertEquals("11 AM", guideLabel(axis.guides.first(), axis, zone, false))
        assertEquals("11:00", guideLabel(axis.guides.first(), axis, zone, true))
    }

    @Test fun windowsBetweenHaveAFewLines() {
        for (hours in listOf(12, 24, 36, 48)) {
            val now = at(2026, 6, 8, 12, 10)
            val axis = chartAxis(now - hours * hour, now, null, null, zone)
            assertTrue("$hours h: ${axis.guides.size}", axis.guides.size in 3..8)
        }
    }

    @Test fun aMonthIsACalendarMonthWithDates() {
        val reset = at(2026, 3, 1)
        val axis = chartAxis(reset - 2 * day, reset - day, reset, windowStart("Kiro monthly", reset, zone), zone)
        assertEquals(at(2026, 2, 1), axis.from)
        assertEquals(27, axis.guides.size)
        assertEquals("2/2", guideLabel(axis.guides.first(), axis, zone, false))
    }

    @Test fun midnightsFollowTheCalendarAcrossDaylightSaving() {
        // 2026-03-08 has 23 hours and 2026-11-01 has 25.
        for ((month, first) in listOf(3 to 6, 10 to 30)) {
            val from = at(2026, month, first, 12)
            val axis = chartAxis(from, from + 4 * day, null, null, zone)
            assertEquals(4, axis.guides.size)
            assertTrue(axis.guides.all { local(it).hour == 0 && local(it).minute == 0 })
        }
    }

    @Test fun hoursSkipTheMissingOneAndShowTheRepeatedOneTwice() {
        fun hours(month: Int, d: Int): List<Int> {
            val from = at(2026, month, d, 0, 30)
            return chartAxis(from, from + 4 * hour, null, null, zone).guides.map { local(it).hour }
        }
        assertEquals(listOf(1, 3, 4, 5), hours(3, 8))
        assertEquals(listOf(1, 1, 2, 3), hours(11, 1))
    }

    @Test fun anUnknownResetEndsTheAxisAtNow() {
        val now = at(2026, 6, 8, 12)
        val axis = chartAxis(now - 30 * day, now, null, null, zone)
        assertEquals(now - PLOT_MS, axis.from)
        assertEquals(now, axis.end)
        assertNull(axis.reset)
    }

    @Test fun aPastResetIsNotShown() {
        val now = at(2026, 6, 8, 12)
        val axis = chartAxis(now - day, now, now - hour, now - 6 * hour, zone)
        assertEquals(now - day, axis.from)
        assertEquals(now, axis.end)
        assertNull(axis.reset)
    }

    @Test fun aResetFarAwayKeepsTheLinesFew() {
        val now = at(2026, 6, 8, 12)
        val axis = chartAxis(now - day, now, now + 200 * day, null, zone)
        assertEquals(now - day, axis.from)
        assertEquals(now + 200 * day, axis.end)
        assertTrue(axis.guides.size in 3..31)
    }

    @Test fun aWindowOfUnknownLengthHasNoStart() {
        assertNull(windowStart("Vibe usage", at(2026, 6, 8), zone))
        assertEquals(at(2026, 6, 8) - 3 * day, windowStart("3 day limit", at(2026, 6, 8), zone))
    }

    @Test fun theResetIsNamedByDayAndTime() {
        val now = at(2026, 6, 8, 12)
        assertEquals("Resets Thu 3 AM", resetLabel(at(2026, 6, 11, 3), now, zone, false))
        assertEquals("Resets Thu 15:30", resetLabel(at(2026, 6, 11, 15, 30), now, zone, true))
        assertEquals("Resets Wed 7/1 3:30 PM", resetLabel(at(2026, 7, 1, 15, 30), now, zone, false))
    }

    @Test fun labelsNeverOverlapOnANarrowScreen() {
        // Seven days on 300 pixels, each label 70 wide as at twice the font size; "now" (the last) wins.
        val centers = listOf(20f, 60f, 100f, 140f, 180f, 220f, 260f, 150f)
        val widths = List(7) { 70 } + 60
        val left = placeLabels(centers, widths, total = 300, gap = 8, firstChoice = 7)
        val shown = left.indices.mapNotNull { i -> left[i]?.let { it to it + widths[i] } }.sortedBy { it.first }
        assertTrue(left[7] != null)
        assertTrue(shown.size >= 2)
        assertTrue(shown.zipWithNext().all { (a, b) -> a.second + 8 <= b.first })
        assertTrue(shown.all { it.first >= 0 && it.second <= 300 })
    }

    @Test fun aLabelWiderThanTheChartIsLeftOut() {
        assertEquals(listOf(null), placeLabels(listOf(10f), listOf(50), total = 40, gap = 4, firstChoice = 0))
    }
}
