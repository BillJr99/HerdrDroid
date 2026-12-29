package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** dispatch-recovery-1229: unknown shared groups and fallback holds, no screen or server. */
internal class QuotaGroups1229Test {
    private val gemini = "gemini-shared"
    private val claudeGpt = "claude-gpt-shared"
    private fun item(label: String, used: Double, group: String?) = QuotaItem(label, used, null, group)
    private fun reading(vararg items: QuotaItem) = QuotaReading(0L, items.toList())
    private val grouped = reading(
        item("Gemini weekly", 99.0, gemini), item("Gemini 5-hour", 10.0, gemini),
        item("Claude and GPT weekly", 0.0, claudeGpt), item("Claude and GPT 5-hour", 0.0, claudeGpt),
    )
    private val now = 1_900_000_000_000L
    private val agyPane = Pane("p1", "t1", "w1", "agy", Status.IDLE, "", "")
    private val claudePane = Pane("p1", "t1", "w1", "claude", Status.IDLE, "", "")

    @Test fun unknownModelOnAGroupedProviderYieldsNoBudgetWindows() {
        assertTrue(budgetReadings(grouped, null, "mystery-model", now).isEmpty())
        assertTrue(budgetReadings(grouped, null, null, now).isEmpty())
        val known = budgetReadings(grouped, null, "Gemini 4 Neon", now)
        assertTrue(known.isNotEmpty())
        assertEquals(listOf("Gemini week" to 99.0, "Gemini 5h" to 10.0), known.map { it.window to it.percent })
    }

    @Test fun unknownGroupHoldsNothing() {
        assertNull(quotaGroupOfModel("mystery-model"))
        assertNull(quotaGroupOfModel("4o-mini"))
        assertNull(quotaGroupOfModel("  "))
        assertEquals(claudeGpt, quotaGroupOfModel("  GPT-6 "))
    }

    @Test fun tmpSuffixedAgentSharesItsBaseQuotaGroup() {
        val tmpPane = agyPane.copy(agent = "claude-tmp2")
        val model = "Claude Sonnet 5.5"
        assertEquals(
            shownPaneQuota(grouped, claudePane, model)!!.usedPercent,
            shownPaneQuota(grouped, tmpPane, model)!!.usedPercent, 0.0)
    }

    @Test fun agentWithoutAProfileUsesKnownGroupOrFallsBackToPlan() {
        val shellPane = agyPane.copy(agent = "shell")
        assertEquals(99.0, shownPaneQuota(grouped, shellPane, "Gemini 4 Neon")!!.usedPercent, 0.0)
        assertEquals(0.0, shownPaneQuota(grouped, shellPane, "Claude Sonnet 5.5")!!.usedPercent, 0.0)
        assertEquals(99.0, shownPaneQuota(grouped, shellPane, null)!!.usedPercent, 0.0)
        assertNull(shownPaneQuota(grouped, agyPane, null))
    }
}
