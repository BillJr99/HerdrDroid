package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.18 (Bill, 2026-12-15): the server list shows the agent's highest *real* usage window, never a
 * session or context figure. Quota is per account; a per-pane context gauge or "Current session"
 * would make two panes of the same account disagree.
 *
 * The labels below are the real ones each agent draws (from [QuotaTest], [NewAgentsTest] and
 * [MuseQuotaTest]), so a parser that yields a session or context row for one of them is caught.
 */
class QuotaPercent2218Test {
    private fun reading(vararg items: Pair<String, Double>) =
        QuotaReading(at = 0L, items = items.map { QuotaItem(it.first, it.second, null) })

    @Test fun claudeShowsTheHighestRealWindowNotTheSession() {
        // Bill's case: a session at 92% and a weekly all-models at 70% showed 92 on one pane.
        val r = reading(
            "Current session" to 92.0,
            "Current week (all models)" to 70.0,
            "Current week (Sonnet only)" to 40.0,
        )
        assertEquals(70, planPercent(r))
        // Two panes on one account read the same account quota: the same reading gives the same number.
        assertEquals(planPercent(r), planPercent(reading("Current week (all models)" to 70.0)))
    }

    @Test fun codexShowsTheWeeklyLimitNotTheContextWindow() {
        // Codex's /status rows, with its context gauge, which is not a limit.
        val r = reading("Weekly limit" to 31.0, "Context window" to 95.0)
        assertEquals(31, planPercent(r))
        assertEquals(31, planPercent(reading("Weekly limit" to 31.0)))
    }

    @Test fun antigravityShowsTheHighestGroupWindow() {
        val r = reading(
            "Claude and GPT Models · Weekly Limit Remaining" to 20.0,
            "Claude and GPT Models · Five Hour Limit Remaining" to 8.03,
            "Gemini 4 Neon · Weekly Limit Remaining" to 31.21,
            "Gemini 4 Argon Weekly Limit" to 100.0,
        )
        assertEquals(100, planPercent(r))
    }

    @Test fun museShowsTheHighestOfWindowAndWeekly() {
        val r = reading("Muse window" to 1.0, "Muse weekly" to 31.0)
        assertEquals(31, planPercent(r))
    }

    @Test fun grokShowsItsWeeklyLimit() {
        // Grok's /usage dialog holds one window, the weekly limit; the credits balance it prints
        // beside it is a dollar figure with no percent, so it never becomes a quota item.
        assertEquals(44, planPercent(reading("Weekly limit (SuperGrok)" to 44.0)))
    }

    @Test fun kiroShowsItsCreditsAndNeverTheSessionSpend() {
        // Kiro's panel: "This session" is the spend so far, "Credits" is the plan.
        val r = reading("This session" to 90.0, "Credits (0.06 of 50 covered in plan)" to 0.1)
        assertEquals(0, planPercent(r))
        assertEquals(0, planPercent(reading("Credits (0.06 of 50 covered in plan)" to 0.1)))
    }

    @Test fun vibeShowsItsFooterUsageAndNeverTheContextGauge() {
        // Vibe's footer holds two gauges: the plan's usage, then the pane's context, whose label is
        // a token gauge ("9.26k/202k"), never a percent. Only the usage row is quota.
        val r = reading("Vibe usage" to 7.0, "ctx 9.26k/202k" to 9.26)
        assertEquals(7, planPercent(r))
        assertEquals(7, planPercent(reading("Vibe usage" to 7.0)))
    }

    @Test fun copilotShowsItsPlanRow() {
        assertEquals(0, planPercent(reading("Plan" to 0.0)))
    }

    @Test fun aContextOnlyReadingShowsNothingRatherThanTheContextPercent() {
        // No real window at all: the reading is not shown rather than inventing a percent.
        assertNull(planPercent(reading("Context window" to 92.0)))
        assertNull(planPercent(reading("Current context" to 25.0)))
        assertNull(planPercent(null))
        assertNull(planPercent(QuotaReading(at = 0L, items = emptyList())))
    }

    @Test fun theHoldBadgeStillUsesTheTightestWindow() {
        // The 95% hold reacts to any window, including a session, while the list shows the plan.
        val r = reading("Current session" to 96.0, "Current week (all models)" to 70.0)
        assertEquals(96.0, r.tightest!!.usedPercent, 0.01)
        assertEquals(70, planPercent(r))
    }
}
