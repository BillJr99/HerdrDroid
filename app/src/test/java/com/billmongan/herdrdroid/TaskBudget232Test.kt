package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.BudgetReading
import com.billmongan.herdrdroid.herdr.BudgetState
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TaskBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.2 (the user: "A limit per task: stop and ask after this much quota"): the rules, without a screen or a server. */
class TaskBudget232Test {
    private val claude = Pane("p1", "t", "w1", "claude", Status.WORKING, "", "/fixture", terminalId = "t1", sessionId = "s1")
    private fun reading(percent: Double, at: Long = 1_000, resets: String? = "2030-01-01T00:00:00Z", estimated: Boolean = false,
        old: String? = null, window: String = "week") = BudgetReading(window, percent, at, resets, estimated, old)
    private val budget by lazy { checkNotNull(TaskBudget.set(claude, reading(31.0), 10)) }

    @Test fun theLimitCountsFromTheReadingAtTheTimeItWasSet() {
        assertEquals(41.0, budget.stopsAt, 0.001)
        assertFalse(budget.due(reading(40.9, 2_000)))
        assertTrue(budget.due(reading(41.0, 2_000)))
    }

    @Test fun nothingIsSetWithoutAUsableReading() {
        assertNull(TaskBudget.set(claude, null, 10))
        assertNull(TaskBudget.set(claude, reading(31.0, old = "the last reading is old"), 10))
        assertNull("the window would run out first", TaskBudget.set(claude, reading(95.0), 10))
        assertNull(TaskBudget.set(claude, reading(31.0), 0))
        assertNull("an agent that can't be told apart from the next one",
            TaskBudget.set(claude.copy(terminalId = null, sessionId = null), reading(31.0), 10))
    }

    @Test fun anOldMissingEarlierOrOtherWindowReadingNeverStops() {
        assertFalse(budget.due(null))
        assertFalse(budget.due(reading(90.0, 2_000, old = "the last reading is old")))
        assertFalse("read before the newest one that counted", budget.due(reading(90.0, 999)))
        assertFalse(budget.due(reading(90.0, 2_000, window = "5h")))
    }

    @Test fun anEstimateStopsAndIsKeptAsAnEstimate() {
        val r = reading(45.0, 2_000, estimated = true)
        assertTrue(budget.due(r))
        assertTrue(budget.read(r).estimated)
    }

    @Test fun aResetStartsTheCountAgain() {
        val later = reading(3.0, 2_000, resets = "2030-01-08T00:00:00Z")
        val next = budget.read(later)
        assertEquals(13.0, next.stopsAt, 0.001)
        // The same, when the window names no reset: the figure fell.
        val plain = checkNotNull(TaskBudget.set(claude, reading(31.0, resets = null), 10))
        assertEquals(13.0, plain.read(reading(3.0, 2_000, resets = null)).stopsAt, 0.001)
        // A new window that already reads high does not stop on the old count.
        assertFalse(budget.due(reading(60.0, 2_000, resets = "2030-01-08T00:00:00Z")))
    }

    @Test fun onlyAnArmedLimitStops() {
        assertFalse(budget.copy(state = BudgetState.STOPPED).due(reading(90.0, 2_000)))
        assertFalse(budget.copy(state = BudgetState.UNSURE).due(reading(90.0, 2_000)))
    }

    @Test fun anotherAgentInThePaneIsNotHeld() {
        assertTrue(budget.holds(claude))
        assertTrue("the session id moves on /clear", budget.holds(claude.copy(sessionId = "s2")))
        assertFalse(budget.holds(claude.copy(agent = "codex")))
        assertFalse(budget.holds(claude.copy(terminalId = "t9")))
        assertFalse(budget.holds(claude.copy(agent = null)))
        assertNotNull(TaskBudget.set(claude.copy(terminalId = null), reading(31.0), 10))
        assertFalse("no terminal id: the session is all that tells them apart",
            checkNotNull(TaskBudget.set(claude.copy(terminalId = null), reading(31.0), 10)).holds(claude.copy(terminalId = null, sessionId = "s2")))
    }
}
