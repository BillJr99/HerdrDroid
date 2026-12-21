package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.quota.savedReportReading
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.19 (the user, 2026-12-17: "the agents list still shows context for quota I believe because each Claude
 * shows a different quota"). Panes of one agent on one server share one account, so the agents list,
 * the drawer and the chat header must show the same usage figure on every one of them, even when the
 * pane quota command reports a different, per-pane number (such as each session's context use) for each.
 */
class AgentsQuota2219Test {
    private val now = Instant.parse("2026-12-17T08:00:00Z")
    private val claude1 = Pane("p1", "t1", "w1", "claude", Status.IDLE, "", "", terminalId = "term1")
    private val claude2 = Pane("p2", "t2", "w1", "claude", Status.IDLE, "", "", terminalId = "term2")
    private val codex = Pane("p3", "t3", "w1", "codex", Status.IDLE, "", "", terminalId = "term3")
    private val shellA = Pane("p4", "t4", "w1", "demo", Status.IDLE, "", "", terminalId = "term4")
    private val shellB = Pane("p5", "t5", "w1", "demo", Status.IDLE, "", "", terminalId = "term5")

    private fun shown(json: String, panes: List<Pane>): Map<String, Double?> = runBlocking {
        val connection = Any()
        val source = PaneQuotaSource({ connection }, { _, _ -> 0 to json.toByteArray() }, wallTime = { now })
        source.decorate(panes, "quota-source", connection) { panes }.associate { it.id to it.quotaReading?.usedPercent }
    }

    @Test fun twoClaudePanesWithDifferentPerPaneFiguresShowOneAccountFigure() {
        // Two Claude panes, each with its own context-like figure: 92% in one, 3% in the other.
        val json = """{"p1":{"used_percent":92,"observed_at":"2026-12-17T07:50:00Z"},""" +
            """"p2":{"used_percent":3,"observed_at":"2026-12-17T07:55:00Z"}}"""
        val r = shown(json, listOf(claude1, claude2))
        assertEquals("every Claude pane shows the same account figure", r["p1"], r["p2"])
        // The newest observation stands for the account.
        assertEquals(3.0, r["p1"]!!, 0.0)
    }

    @Test fun anotherAgentKeepsItsOwnFigure() {
        val json = """{"p1":{"used_percent":40,"observed_at":"2026-12-17T07:50:00Z"},""" +
            """"p2":{"used_percent":41,"observed_at":"2026-12-17T07:51:00Z"},""" +
            """"p3":{"used_percent":70,"observed_at":"2026-12-17T07:59:00Z"}}"""
        val r = shown(json, listOf(claude1, claude2, codex))
        assertEquals(41.0, r["p1"]!!, 0.0)
        assertEquals(41.0, r["p2"]!!, 0.0)
        assertEquals(70.0, r["p3"]!!, 0.0)
    }

    @Test fun agentsWithNoKnownAccountStayPerPane() {
        val json = """{"p4":{"used_percent":10,"observed_at":"2026-12-17T07:50:00Z"},""" +
            """"p5":{"used_percent":20,"observed_at":"2026-12-17T07:55:00Z"}}"""
        val r = shown(json, listOf(shellA, shellB))
        assertEquals(10.0, r["p4"]!!, 0.0)
        assertEquals(20.0, r["p5"]!!, 0.0)
    }

    @Test fun aPaneTheCommandDidNotNameStillShowsNothing() {
        val json = """{"p1":{"used_percent":40,"observed_at":"2026-12-17T07:50:00Z"}}"""
        val r = shown(json, listOf(claude1, claude2))
        assertEquals(40.0, r["p1"]!!, 0.0)
        assertNull(r["p2"])
    }

    // The confirmed path: the app had no usage source for Claude at all (no CLI report, no footer gauge), so a
    // Claude row showed whatever reading each server had saved long ago, and two servers' Claude rows disagreed.
    // Claude now reads its account usage from the server's saved quota report, one figure for the account.
    private val report = """{"observed_at": 1797500000, "providers": {
        "claude": {"coverage": [], "windows": [{"duration_seconds": 604800.0, "reset_at": 1798099200.0, "scope": "all", "used_percent": 2.0}]},
        "codex": {"coverage": [], "windows": [{"duration_seconds": 604800.0, "reset_at": 1797893855.0, "used_percent": 71.0}]}}}"""

    @Test fun claudeHasAnAccountUsageSourceThatTypesNothing() {
        val p = QuotaProfiles.forAgent("claude")!!
        assertEquals(true, p.hasPassiveSource)
    }

    @Test fun claudeReadsTheAccountFigureFromTheReportAndNothingElse() {
        val r = savedReportReading(report, QuotaProfiles.forAgent("claude")!!.reportProvider!!)!!
        assertEquals(1, r.items.size)
        assertEquals(2.0, r.plan!!.usedPercent, 0.0)
        assertNull(savedReportReading("""{"providers": {}}""", "claude"))
        assertNull(savedReportReading("not json", "claude"))
    }

    // The user, 2026-12-17: "Remember you have usage info already via the usage window, you can refer to that for the
    // quick quota view in the agents left menu". The drawer's figure is the usage window's account figure for
    // the agent; a pane's own figure (here, each session's context use) is only for agents with no usage data.
    @Test fun twoClaudePanesWithDifferentContextShowTheUsageWindowFigureOnBothRows() {
        val usage = QuotaReading(1_000L, listOf(QuotaItem("Claude weekly", 2.0, null)))
        val a = claude1.copy(quotaReading = PaneQuotaReading(92.0, now))
        val b = claude2.copy(quotaReading = PaneQuotaReading(3.0, now))
        assertEquals(2.0, shownPaneQuota(usage, a)!!.usedPercent, 0.0)
        assertEquals(2.0, shownPaneQuota(usage, b)!!.usedPercent, 0.0)
    }

    @Test fun usageDataWithNoPlanWindowNeverFallsBackToThePanesOwnFigure() {
        // Only a session row and a context gauge: the usage window has data for Claude but no plan figure.
        val usage = QuotaReading(1_000L, listOf(QuotaItem("Current session", 40.0, null), QuotaItem("Context window", 88.0, null)))
        assertNull(shownPaneQuota(usage, claude1.copy(quotaReading = PaneQuotaReading(88.0, now))))
    }

    @Test fun aMissingAccountReportNeverShowsPaneContextAsPlanUsage() {
        val pane = codex.copy(quotaReading = PaneQuotaReading(88.0, now))
        assertNull(shownPaneQuota(null, pane))
        assertNull(shownPaneQuota(null, pane.copy(agent = "agy"), "Gemini"))
        assertNull(shownPaneQuota(null, pane.copy(agent = "pi")))
    }

    @Test fun anAgentWithNoUsageDataKeepsItsOwnFigure() {
        assertEquals(10.0, shownPaneQuota(null, shellA.copy(quotaReading = PaneQuotaReading(10.0, now)))!!.usedPercent, 0.0)
    }
}
