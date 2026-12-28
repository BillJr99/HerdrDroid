package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 2.3.5: the agent token totals the card and Usage show, priced by the one order. */
class AgentUseSummaryTest {
    private val settings = UseSettings()
    private val today = LocalDate.now()

    private fun day(offset: Long) = today.minusDays(offset).toString()

    private fun row(day: String, model: String, input: Long, output: Long, cost: Double = 0.0) =
        AgentUseRow(day, model, input, 0, 0, output, cost, 1)

    @Test fun today_and_the_seven_days_are_summed() {
        val use = AgentUse("claude", listOf(
            row(day(0), "claude-sonnet-4-5", 100, 10),
            row(day(6), "claude-sonnet-4-5", 200, 20),
            row(day(7), "claude-sonnet-4-5", 400, 40),
        ), complete = true)
        val s = summarizeAgentUse("claude", use, settings)
        assertEquals(110L, s.today)
        assertEquals(330L, s.week)
        assertFalse(s.counting)
        assertTrue(s.read)
    }

    @Test fun a_free_route_is_zero_dollars() {
        val use = AgentUse("pi", listOf(row(day(0), "llmproxy/longcat", 1000, 100)), complete = true)
        val s = summarizeAgentUse("pi", use, settings)
        assertEquals(1100L, s.week)
        assertEquals(0.0, s.dollars!!.total, 0.0)
        assertTrue(s.dollars.known)
    }

    @Test fun a_known_model_is_priced_by_the_table() {
        val use = AgentUse("claude", listOf(row(day(0), "claude-sonnet-4-5", 1_000_000, 1_000_000)), complete = true)
        val s = summarizeAgentUse("claude", use, settings)
        // input $3 + output $15, marked estimated.
        assertEquals(18.0, s.dollars!!.total, 0.0001)
        assertTrue(s.dollars.estimated)
    }

    @Test fun an_unknown_model_says_so() {
        val use = AgentUse("claude", listOf(row(day(0), "a-model-not-in-the-table", 1000, 100)), complete = true)
        val s = summarizeAgentUse("claude", use, settings)
        assertFalse(s.dollars!!.known)
        assertTrue(s.dollars.missing)
    }

    @Test fun an_unread_agent_is_not_shown() {
        val s = summarizeAgentUse("claude", null, settings)
        assertFalse(s.read)
        assertFalse(s.counting)
    }

    @Test fun an_agent_the_reader_cannot_read_is_not_a_zero() {
        val use = AgentUse("grok", emptyList(), complete = true, why = "no session log in this folder")
        val s = summarizeAgentUse("grok", use, settings)
        assertFalse(s.read)
        assertFalse(s.counting)
    }

    @Test fun a_free_route_with_a_recorded_cost_shows_it() {
        val use = AgentUse("omp", listOf(
            row(day(6), "some/paid-model", 1000, 100, cost = 0.4),
            row(day(7), "some/paid-model", 1000, 100, cost = 0.8),
        ), complete = true)
        val s = summarizeAgentUse("omp", use, settings)
        assertEquals(0.4, s.dollars!!.total, 0.0001)
        assertFalse(s.dollars.estimated)
    }
}
