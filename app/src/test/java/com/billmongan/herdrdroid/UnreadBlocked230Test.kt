package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.GROK_ELSEWHERE
import com.billmongan.herdrdroid.herdr.QuestionReads
import com.billmongan.herdrdroid.herdr.QuestionState
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UNREAD_AFTER_MS
import com.billmongan.herdrdroid.herdr.withNeedsYouCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.0: a pane herdr calls blocked is never silent. */
class UnreadBlocked230Test {
    private val agents = listOf("claude", "codex", "agy", "grok", "hermes", "copilot", "junie", "opencode",
        "pi", "omp", "kiro", "vibe", "muse", "freehand", "someagent")
    private val screen = "  Some output.\n  Something the app does not know.\n"
    private fun card(agent: String, status: Status, visible: String?) =
        withNeedsYouCard(status, null, false, agent.replaceFirstChar { it.uppercase() }, visibleScreen = visible, agentId = agent)

    @Test fun everyBlockedAgentGetsOneCard() {
        for (agent in agents) {
            val p = checkNotNull(card(agent, Status.NEEDS_YOU, screen)) { agent }
            val name = agent.replaceFirstChar { it.uppercase() }
            val said = if (agent == "grok") GROK_ELSEWHERE else "$name waits for you, but the app can't read the question"
            assertEquals(said, p.question)
            assertTrue(agent, p.terminalReview && p.unreadQuestion && p.choices.isEmpty())
            assertEquals(agent, agent == "grok", p.grokElsewhere)
            assertNull(agent, card(agent, Status.IDLE, screen))
            assertNull(agent, card(agent, Status.WORKING, screen))
        }
    }

    @Test fun anUnreadScreenStillGetsTheCard() {
        for (agent in agents) assertTrue(agent, card(agent, Status.NEEDS_YOU, null) != null)
    }

    @Test fun aWorkingAgentGetsNoneExceptGrok() {
        val working = "  Some output.\n\n✻ Cogitating… (12s · esc to interrupt)\n"
        assertNull(card("claude", Status.NEEDS_YOU, working))
        val grok = checkNotNull(javaClass.getResource("/captures/hd230-grok/working.ansi")).readText()
        assertEquals(GROK_ELSEWHERE, card("grok", Status.NEEDS_YOU, grok)?.question)
    }

    /** Rows that change on every read fail after five seconds, not after forty-eight reads. */
    @Test fun aChangingScreenFailsAfterFiveSeconds() {
        var now = 0L
        val reads = QuestionReads { now }
        fun read(waits: Boolean = true) = reads.onRead("p", "output ${"x".repeat((now / 1000).toInt() + 1)}\n", "grok",
            null, false, waits)
        while (now < UNREAD_AFTER_MS) {
            assertEquals(QuestionState.READING, read())
            now += 1000
        }
        assertEquals(QuestionState.FAILED, read())
        assertEquals(QuestionState.NONE, read(waits = false))
        now += 1000
        assertEquals(QuestionState.READING, read())
    }
}
