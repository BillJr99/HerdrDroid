package com.billmongan.herdrdroid.herdr

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 2.3.10 (hd2310-usage-line): one window-length rule, right for a count of days and a calendar month. */
class UsageWindowDuration2310Test {
    private val zone = ZoneId.of("America/New_York")
    private val day = 86_400_000L
    private fun at(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0) =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()

    @Test fun durationOfReadsTheDayCount() {
        assertEquals(259_200L, durationOf("3 day limit"))
        assertEquals(86_400L, durationOf("daily"))
        assertEquals(86_400L, durationOf("24 hour limit"))
        assertEquals(3_600L, durationOf("hourly limit"))
        assertEquals(604_800L, durationOf("Claude weekly"))
        assertEquals(18_000L, durationOf("Claude 5-hour"))
        assertEquals(2_592_000L, durationOf("Kiro monthly"))
        assertNull(durationOf("Vibe usage"))
    }

    @Test fun theParserKeepsTheDayCountAndLeavesTheCalendarMonthToTheReset() {
        val items = parseQuota("3 day limit\n████ 40% used\nResets Jul 1, 2:59am (America/New_York)")
        assertEquals(listOf("3 day limit"), items.map { it.label })
        assertEquals(259_200L, items.single().durationSeconds)
        val month = parseQuota("Kiro monthly\n████ 40% used\nResets Jul 1, 2:59am (America/New_York)")
        assertNull(month.single().durationSeconds)
    }

    @Test fun aCalendarMonthIsMeasuredFromTheResetNotAsThirtyDays() {
        val july = at(2026, 7, 1, 3)
        assertEquals(at(2026, 6, 1, 3), windowStart("Kiro monthly", july, zone))
        assertEquals(30 * day, windowLengthMs("Kiro monthly", july, zone))
        assertEquals(28 * day, windowLengthMs("Kiro monthly", at(2026, 3, 1, 3), zone))
    }

    @Test fun anExplicitDurationWinsAndARestoredReadingFallsBackToTheLabel() {
        val reset = at(2026, 7, 1, 3)
        assertEquals(reset - 10 * day,
            usageWindowStart(QuotaItem("Custom", 1.0, null, durationSeconds = 10 * 86_400L), reset, zone))
        assertEquals(reset - 3 * day, usageWindowStart(QuotaItem("3 day limit", 1.0, null), reset, zone))
        assertEquals(at(2026, 6, 1, 3), usageWindowStart(QuotaItem("Kiro monthly", 1.0, null), reset, zone))
        // A provider's explicit duration wins over the calendar month.
        assertEquals(reset - 10 * day,
            usageWindowStart(QuotaItem("Kiro monthly", 1.0, null, durationSeconds = 10 * 86_400L), reset, zone))
        assertNull(usageWindowStart(QuotaItem("Vibe usage", 1.0, null), reset, zone))
    }
}
