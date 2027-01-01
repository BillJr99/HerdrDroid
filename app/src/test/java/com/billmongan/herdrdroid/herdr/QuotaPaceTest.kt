package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.drawerPace
import com.billmongan.herdrdroid.ui.paceStatus
import com.billmongan.herdrdroid.ui.quotaStatus
import com.billmongan.herdrdroid.ui.quotaStatusDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** 2.3.5 (hd235-usage): the status is the worst window's pace against the part of it that has passed. */
class QuotaPaceTest {
    private val now = Instant.parse("2026-12-25T12:00:00Z")

    /** A window of [durationSec] seconds whose reset leaves [elapsedFraction] of it still to come. */
    private fun item(label: String, used: Double, durationSec: Long, elapsedFraction: Double): QuotaItem {
        val reset = now.plusSeconds((durationSec.toDouble() * (1.0 - elapsedFraction)).toLong())
        return QuotaItem(label, used, reset.toString(), durationSeconds = durationSec)
    }

    private fun status(items: List<QuotaItem>, used: Double = items.maxOf { it.usedPercent }): String {
        val figure = PaneQuotaReading(used, now)
        return quotaStatus(figure, QuotaReading(now.toEpochMilli(), items), held = null, now = now)
    }

    @Test fun claudeCaseIsAbovePaceForTheWeek() {
        // 35% of the week with 17% gone, and 23% of 5 hours with 77% gone: the week is the worse window.
        val week = item("Claude weekly", 35.0, 604_800L, 0.17)
        val five = item("Claude 5-hour", 23.0, 18_000L, 0.77)
        val pace = paceStatus(listOf(week, five), now.toEpochMilli())!!
        assertEquals("Above pace", pace.word)
        assertEquals("Claude weekly", pace.window)
        assertEquals("Above pace (week)", status(listOf(week, five)))
    }

    @Test fun onPaceAndAtLimit() {
        assertEquals("Behind pace", paceStatus(listOf(item("Claude weekly", 20.0, 604_800L, 0.5)), now.toEpochMilli())!!.word)
        assertEquals("At limit", paceStatus(listOf(item("Claude weekly", 95.0, 604_800L, 0.5)), now.toEpochMilli())!!.word)
        assertEquals("At limit", paceStatus(listOf(item("Claude 5-hour", 100.0, 18_000L, 0.1)), now.toEpochMilli())!!.word)
    }

    @Test fun noResetOrNoDurationSaysNoPace() {
        assertNull(paceStatus(listOf(QuotaItem("Claude weekly", 35.0, null, durationSeconds = 604_800L)), now.toEpochMilli()))
        assertNull(paceStatus(listOf(QuotaItem("Unknown", 35.0, now.plusSeconds(100).toString())), now.toEpochMilli()))
        // Only the figure, no pace word.
        assertEquals("35% used · no reset known", status(listOf(QuotaItem("Claude weekly", 35.0, null, durationSeconds = 604_800L))))
    }

    @Test fun earlyWindowHasPaceButPassedResetIsLeftOut() {
        assertEquals("Above pace (week)", status(listOf(item("Claude weekly", 90.0, 604_800L, 0.01))))
        assertEquals("Behind pace (week)", status(listOf(item("Claude weekly", 14.0, 604_800L, 0.5))))
        assertEquals("On pace (week)", status(listOf(item("Claude weekly", 50.0, 604_800L, 0.5))))
        val passed = QuotaItem("Claude weekly", 90.0, now.minusSeconds(100).toString(), durationSeconds = 604_800L)
        assertNull(paceStatus(listOf(passed), now.toEpochMilli()))
    }

    @Test fun aRestoredMultiDayReadingKeepsItsLength() {
        // A restored reading has no durationSeconds; the label still says three days (2.3.10 hd2310-usage-line).
        val item = QuotaItem("3 day limit", 30.0, now.plusSeconds(2 * 86_400).toString())
        val pace = paceStatus(listOf(item), now.toEpochMilli(), zone = ZoneId.of("America/New_York"))!!
        assertEquals("Behind pace", pace.word)
    }

    @Test fun aRestoredCalendarMonthReadingKeepsItsLength() {
        val item = QuotaItem("Kiro monthly", 40.0, now.plusSeconds(15 * 86_400).toString())
        val pace = paceStatus(listOf(item), now.toEpochMilli(), zone = ZoneId.of("America/New_York"))!!
        assertEquals("Behind pace", pace.word)
    }

    @Test fun drawerShowsBothDirectionsAndKeepsStaleAndUnknownDistinct() {
        fun label(used: Double, stale: Boolean = false): String {
            val week = item("Claude weekly", used, 604_800L, 0.5).copy(durationSeconds = null)
            return drawerPace(paceStatus(listOf(week), now.toEpochMilli()), stale)
        }
        assertEquals("Ahead of pace (week)", label(80.0))
        assertEquals("Ahead of pace (week)", label(96.0))
        assertEquals("Behind pace (week)", label(25.0))
        assertEquals("On pace (week)", label(51.0))
        assertEquals("Pace unavailable", label(25.0, true))
        assertEquals("Pace unavailable", drawerPace(null, false))
    }

    @Test fun oldFigureOrOldProviderCannotSupplyCurrentPace() {
        val old = PaneQuotaReading(35.0, now.minusSeconds(3 * 3_600))
        val reading = QuotaReading(now.toEpochMilli(), listOf(item("Claude weekly", 35.0, 604_800L, 0.17)))
        val status = quotaStatus(old, reading, held = null, now = now)
        assertEquals("Pace unavailable", status)
        val fresh = old.copy(observedAt = now)
        val yesterday = reading.copy(at = now.minusSeconds(20 * 3600).toEpochMilli())
        assertEquals("Pace unavailable", quotaStatus(fresh, yesterday, null, now))
        assertEquals("Above pace (week)", quotaStatus(fresh, reading, null, now))
    }

    @Test fun estimatedSaysSo() {
        val figure = PaneQuotaReading(35.0, now, estimated = true, realPercent = 20.0)
        val reading = QuotaReading(now.toEpochMilli(), listOf(item("Claude weekly", 35.0, 604_800L, 0.17)), estimated = true)
        assertEquals("Above pace (week) (estimated)", quotaStatus(figure, reading, held = null, now = now))
    }

    @Test fun savedMuseWindowPaceAndUsageFollowTheNextReset() {
        val reset = now.plusSeconds(7200)
        val saved = QuotaItem("Muse window", 80.0, reset.toString())
        val start = usageWindowStart(saved, reset.toEpochMilli(), java.time.ZoneOffset.UTC)
        assertEquals(now.minusSeconds(10800).toEpochMilli(), start)
        val pace = paceStatus(listOf(saved), now.toEpochMilli())!!
        assertEquals(60.0, pace.elapsedPercent, 0.001)
        assertEquals("Above pace", pace.word)
        assertEquals("5h", quotaWindowName(saved.label))
        val moved = saved.copy(resets = now.plusSeconds(3600).toString())
        assertEquals(80.0, paceStatus(listOf(moved), now.toEpochMilli())!!.elapsedPercent, 0.001)
        assertNull(paceStatus(listOf(saved.copy(resets = null)), now.toEpochMilli()))
    }

    @Test fun museWeeklyAndTheUsersOwnLimitCarryTheirLength() {
        val json = """{"allowance":{"window":{"resetsAtMs":1735000000,"usedPercent":5},"weekly":{"resetsAtMs":1735000000,"usedPercent":9}}}"""
        val items = museUsage(json)
        assertEquals(604_800L, items.first { it.label == "Muse weekly" }.durationSeconds)
        assertEquals(18_000L, items.first { it.label == "Muse window" }.durationSeconds)
        assertNull(parsedDurationSeconds("Other window"))
        val limit = ManualLimit("id", LimitTarget(), 100.0, LimitUnit.REQUESTS, every = 2, period = LimitPeriod.WEEKS)
        assertEquals(1_209_600L, limit.durationSeconds())
    }

    @Test fun theDetailLineIsOrangeForAbovePaceAndAtLimitWhenFresh() {
        val fresh = QuotaReading(now.toEpochMilli(), listOf(item("Claude weekly", 35.0, 604_800L, 0.17)))
        val atLimit = QuotaReading(now.toEpochMilli(), listOf(item("Claude weekly", 96.0, 604_800L, 0.5)))
        val onPace = QuotaReading(now.toEpochMilli(), listOf(item("Claude weekly", 20.0, 604_800L, 0.5)))
        val stale = QuotaReading(now.toEpochMilli() - 3 * 3_600_000L, listOf(item("Claude weekly", 35.0, 604_800L, 0.17)))
        val a = checkNotNull(quotaStatusDetail(fresh, now))
        assertEquals("Above pace this week, 35% used, 17% of the time gone", a.text)
        assertTrue(a.highlight)
        val l = checkNotNull(quotaStatusDetail(atLimit, now))
        assertEquals("At limit this week, 96% used, 50% of the time gone", l.text)
        assertTrue(l.highlight)
        val b = checkNotNull(quotaStatusDetail(onPace, now))
        assertEquals("Behind pace this week, 20% used, 50% of the time gone", b.text)
        assertFalse(b.highlight)
        val c = checkNotNull(quotaStatusDetail(stale, now))
        assertEquals("Pace unavailable", c.text)
        assertFalse(c.highlight)
    }

    @Test fun relativeResetsStayAnchoredToTheReadingAcrossAgents() {
        val at = now.minusSeconds(86400).toEpochMilli()
        for (agent in listOf("Claude", "Codex", "Gemini", "Muse", "Copilot")) {
            val item = QuotaItem("$agent weekly", 50.0, "in 4 days")
            val reading = QuotaReading(at, listOf(item))
            // The relative reset still falls three days from now, but yesterday's use cannot show current pace.
            val pace = checkNotNull(paceStatus(reading.items, now.toEpochMilli(), observedAt = at))
            assertEquals("Behind pace", pace.word)
            assertEquals(400.0 / 7, pace.elapsedPercent, 0.01)
            assertEquals("Pace unavailable", quotaStatus(PaneQuotaReading(50.0, now), reading, null, now))
            val expired = reading.copy(at = now.minusSeconds(5 * 86400L).toEpochMilli())
            assertEquals(null, paceStatus(expired.items, now.toEpochMilli(), observedAt = expired.at))
            assertEquals("Was 50% used", quotaStatus(PaneQuotaReading(50.0, now), expired, null, now))
        }
    }
}