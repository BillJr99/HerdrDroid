package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.quota.parseQuotaReport
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (the user, 2026-12-19): a provider with several shared model groups is not full while one group has room. Every
 * window is still listed; a single figure is the fullest window of the group with the most room.
 */
class QuotaGroups2220Test {
    private val gemini = "gemini-shared"
    private val claudeGpt = "claude-gpt-shared"
    private fun item(label: String, used: Double, group: String?) = QuotaItem(label, used, null, group)
    private fun reading(vararg items: QuotaItem) = QuotaReading(0L, items.toList())
    private val now = ZonedDateTime.now()

    private val agy99and0 = reading(
        item("Gemini weekly", 99.0, gemini), item("Gemini 5-hour", 10.0, gemini),
        item("Claude and GPT weekly", 0.0, claudeGpt), item("Claude and GPT 5-hour", 0.0, claudeGpt),
    )

    @Test fun oneGroupFullAndOneEmptyIsNotFull() {
        assertEquals(0.0, agy99and0.plan!!.usedPercent, 0.0)
        assertEquals("Claude and GPT weekly", agy99and0.plan!!.label)
        assertNull(quotaHeldLabel(agy99and0, now))
        assertFalse(CrossServerNotice.quotaSkips(agy99and0, 95))
    }

    @Test fun everyLineIsKept() {
        assertEquals(4, agy99and0.items.size)
        assertEquals(mapOf(gemini to 99.0, claudeGpt to 0.0), agy99and0.groupPercents)
    }

    @Test fun bothGroupsFullIsFull() {
        val r = reading(item("Gemini weekly", 99.0, gemini), item("Claude and GPT weekly", 95.0, claudeGpt))
        assertEquals(95.0, r.plan!!.usedPercent, 0.0)
        assertNotNull(quotaHeldLabel(r, now))
        assertTrue(CrossServerNotice.quotaSkips(r, 95))
    }

    @Test fun theFullestWindowOfTheRoomiestGroupStands() {
        val r = reading(item("a", 10.0, gemini), item("b", 60.0, gemini), item("c", 70.0, claudeGpt), item("d", 5.0, claudeGpt))
        assertEquals("b", r.plan!!.label)
    }

    @Test fun aProviderWithOneGroupKeepsTheFullestWindow() {
        val r = reading(item("Week", 70.0, gemini), item("Hour", 99.0, gemini))
        assertEquals(99.0, r.plan!!.usedPercent, 0.0)
        assertTrue(r.groupPercents.isEmpty())
        val none = reading(item("Week", 70.0, null), item("Hour", 99.0, null))
        assertEquals(99.0, none.plan!!.usedPercent, 0.0)
        assertTrue(CrossServerNotice.quotaSkips(none, 95))
    }

    @Test fun anUnknownGroupNameIsAGroupToo() {
        val r = reading(item("x", 99.0, "other-shared"), item("y", 3.0, gemini))
        assertEquals(3.0, r.plan!!.usedPercent, 0.0)
        assertEquals("Other", quotaGroupName("other-shared"))
    }

    @Test fun aWindowWithNoGroupCountsInEveryGroup() {
        val r = reading(item("Account", 96.0, null), item("g", 0.0, gemini), item("c", 0.0, claudeGpt))
        assertEquals(96.0, r.plan!!.usedPercent, 0.0)
    }

    @Test fun theNoteNamesTheFullGroupAndTheOneWithRoom() {
        assertEquals("Gemini is full (99% used); Claude and GPT (0% used) has room.", quotaGroupNote(agy99and0))
        assertEquals("Gemini is full (99% used); Claude and GPT (0% used) has room.", quotaGroupNote(agy99and0, "Gemini 4 Neon"))
        assertNull(quotaGroupNote(agy99and0, "Claude Sonnet 5.5"))
        assertNull(quotaGroupNote(reading(item("a", 10.0, gemini), item("b", 20.0, claudeGpt))))
        assertNull(quotaGroupNote(reading(item("a", 99.0, gemini), item("b", 96.0, claudeGpt))))
        assertNull(quotaGroupNote(reading(item("a", 99.0, gemini))))
        assertNull(quotaGroupNote(null))
    }

    @Test fun theModelNamesFindTheirGroup() {
        assertEquals(gemini, quotaGroupOfModel("Gemini 4 Neon"))
        assertEquals(gemini, quotaGroupOfModel("Orchestrator"))
        assertEquals(claudeGpt, quotaGroupOfModel("Claude Sonnet 5.5"))
        assertEquals(claudeGpt, quotaGroupOfModel("GPT-6"))
        assertNull(quotaGroupOfModel("muse-wonder"))
        assertNull(quotaGroupOfModel(null))
    }

    @Test fun theSavedReportCarriesTheGroupsToTheFigureAndTheHold() {
        val at = System.currentTimeMillis() / 1000
        val json = """{"observed_at":$at,"providers":{"gemini":{"observed_at":$at,"windows":[
            {"duration_seconds":604800.0,"scope":"gemini-shared","used_percent":99.0},
            {"duration_seconds":18000.0,"scope":"gemini-shared","used_percent":4.0},
            {"duration_seconds":604800.0,"scope":"claude-gpt-shared","used_percent":0.0},
            {"duration_seconds":18000.0,"scope":"claude-gpt-shared","used_percent":0.0}]}}}"""
        val report = parseQuotaReport(json)
        val hold = report.holds.single()
        assertEquals(0.0, hold.usedPercent, 0.0)
        assertFalse(hold.held)
        assertEquals(4, report.readings.getValue("agy").items.size)
    }

    @Test fun aReportWithOneGroupHoldsOnItsFullestWindow() {
        val json = """{"providers":{"gemini":{"windows":[{"scope":"gemini-shared","used_percent":99.0},{"scope":"gemini-shared","used_percent":4.0}]}}}"""
        val hold = parseQuotaReport(json).holds.single()
        assertEquals(99.0, hold.usedPercent, 0.0)
        assertTrue(hold.held)
    }

    private val agyPane = Pane("p1", "t1", "w1", "agy", Status.IDLE, "", "")

    @Test fun theFigureIsThatOfTheModelInUseAndChangesWithIt() {
        assertEquals(99.0, shownPaneQuota(agy99and0, agyPane, "Gemini 4 Neon · high")!!.usedPercent, 0.0)
        assertEquals(0.0, shownPaneQuota(agy99and0, agyPane, "Claude Sonnet 5.5 · medium")!!.usedPercent, 0.0)
        assertEquals(0.0, shownPaneQuota(agy99and0, agyPane, "GPT-6 · high")!!.usedPercent, 0.0)
    }

    @Test fun anOrchestratorFooterUsesTheGroupOfTheModelItNames() {
        val footer = "esc to cancel   Orchestrator · Claude Sonnet 5.5 · high"
        assertEquals("Orchestrator · Claude Sonnet 5.5 · high", footerModel("agy", footer))
        assertEquals(claudeGpt, quotaGroupOfModel("Orchestrator · Claude Sonnet 5.5 · high"))
        assertEquals(claudeGpt, quotaGroupOfModel("Orchestrator · GPT-6 · medium"))
        assertEquals(gemini, quotaGroupOfModel("Orchestrator · Gemini 4 Neon · high"))
        assertEquals(gemini, quotaGroupOfModel("Orchestrator"))
        assertNull(quotaGroupOfModel("Orchestrator · Example · high"))
        assertEquals(0.0, shownPaneQuota(agy99and0, agyPane, footerModel("agy", footer))!!.usedPercent, 0.0)
    }

    @Test fun anUnreadableModelShowsNoFigureNotAnotherGroups() {
        assertNull(shownPaneQuota(agy99and0, agyPane, null))
        assertNull(shownPaneQuota(agy99and0, agyPane, "mystery-model"))
    }

    @Test fun aProviderWithOneGroupIgnoresTheModel() {
        val one = reading(item("Week", 70.0, gemini), item("Hour", 99.0, gemini))
        assertEquals(99.0, shownPaneQuota(one, agyPane, null)!!.usedPercent, 0.0)
        assertEquals(99.0, shownPaneQuota(one, agyPane, "Claude Sonnet 5.5")!!.usedPercent, 0.0)
    }

    @Test fun theUsageScreenListsEveryLine() {
        // Usage reads the reading's items, which keep all four windows with their percent and reset.
        assertEquals(listOf("Gemini weekly", "Gemini 5-hour", "Claude and GPT weekly", "Claude and GPT 5-hour"), agy99and0.items.map { it.label })
    }
}
