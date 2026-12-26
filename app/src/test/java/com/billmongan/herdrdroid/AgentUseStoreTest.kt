package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.AgentUse
import com.billmongan.herdrdroid.herdr.AgentUseRow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5: a first read that is still counting is asked again soon, not in five minutes. */
class AgentUseStoreTest {
    private val store = AgentUseStore()
    private val row = AgentUseRow("2026-12-25", "m", 1, 0, 0, 1, 0.0, 1)

    @Test fun a_counting_read_is_asked_again_soon() {
        val key = "claude|/a"
        val start = 1_000_000L
        assertTrue(store.due("s|$key", AGENT_USE_EVERY_MS, start))
        store.took("s", key, AgentUse("claude", listOf(row), complete = false))
        assertFalse(store.due("s|$key", AGENT_USE_EVERY_MS, start + 19_000))
        assertTrue(store.due("s|$key", AGENT_USE_EVERY_MS, start + 21_000))
        store.took("s", key, AgentUse("claude", listOf(row), complete = true))
        assertFalse(store.due("s|$key", AGENT_USE_EVERY_MS, start + 42_000))
    }

    @Test fun a_complete_read_waits_the_full_interval() {
        val key = "claude|/a"
        val start = 1_000_000L
        assertTrue(store.due("s|$key", AGENT_USE_EVERY_MS, start))
        store.took("s", key, AgentUse("claude", listOf(row), complete = true))
        assertFalse(store.due("s|$key", AGENT_USE_EVERY_MS, start + 60_000))
    }
}
