package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.18 (Bill, 2026-12-15): the server list shows the agent's highest *real* usage window, never a
 * session or context figure. Quota is per account; a per-pane context gauge or "Current session"
 * would make two panes of the same account disagree.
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

    @Test fun codexPrefersTheHighestOfItsWindowsAndSkipsTheContextRow() {
        val r = reading(
            "Weekly limit" to 31.0,
            "5-hour limit" to 95.0,
            "Context window" to 92.0,
        )
        assertEquals(95, planPercent(r))
        assertEquals(95, planPercent(reading("5-hour limit" to 95.0)))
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

    @Test fun singleWindowAgentsAreUnchanged() {
        for ((label, percent) in listOf("Plan" to 12.0, "Weekly limit" to 44.0, "Credits" to 7.0)) {
            assertEquals(percent.toInt(), planPercent(reading(label to percent)))
        }
    }

    @Test fun aContextOnlyReadingShowsNothingRatherThanTheContextPercent() {
        // No real window at all: the reading is not shown rather than inventing a percent.
        assertNull(planPercent(reading("Context window" to 92.0)))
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
