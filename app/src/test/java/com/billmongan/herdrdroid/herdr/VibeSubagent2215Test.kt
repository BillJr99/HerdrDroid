package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-05: "Vibe thinks there is a question but I don't see one in chat view or terminal view please
 * approve if there is one and fix 2.2.15 either way"). Live: herdr reported the Vibe pane waiting while its main view
 * showed only "◷ Waiting for 1 subagent…"; the subagent's transcript held an "⏷ Asked ... How should I proceed?" that
 * Vibe had refused ("└ Error: Only the main agent can ask the user a question"), and the subagent went on.
 */
class VibeSubagent2215Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private val mainWait get() = res("/screens/vibe/live-2026-12-05-subagent/main-wait.ansi")
    private val refused get() = res("/screens/vibe/derived-2026-12-05-subagent/asked-refused.txt")
    private val refusedLast get() = res("/screens/vibe/derived-2026-12-05-subagent/asked-refused-last.txt")

    /** (1) An "Asked" block Vibe refused, with the subagent going on after it, is history: no question card. */
    @Test fun aRefusedAskFollowedByWorkIsNoQuestion() {
        for (blocked in listOf(true, false)) {
            val p = detectPrompt(refused, blocked, "vibe")
            assertTrue("blocked=$blocked: ${p?.question} ${p?.choices}", p == null || p.choices.isEmpty())
            assertFalse(p?.question.orEmpty(), p?.question.orEmpty().contains("How should I proceed"))
        }
    }

    /** (1) The refusal ends the ask even when nothing but Vibe's input box follows it. */
    @Test fun aRefusedAskAtTheBottomIsNoQuestion() {
        val p = detectPrompt(refusedLast, true, "vibe")
        assertTrue("${p?.question} ${p?.choices}", p == null || p.choices.isEmpty())
        assertFalse(p?.question.orEmpty(), p?.question.orEmpty().contains("How should I proceed"))
        assertFalse(vibeAnsweredAsks(refusedLast).contains("Asked"))
    }

    /** An "Asked" block with nothing after it but the input box, and no refusal, is left for the parsers. */
    @Test fun aLiveAskIsNotBlanked() {
        val live = refusedLast.replace("  └ Error: Only the main agent can ask the user a question\n", "")
        assertEquals(live, vibeAnsweredAsks(live))
    }

    /**
     * (2, 3) herdr's wait on the live main view (only the subagent wait under the conversation): a card that says
     * there is no question on the main view and exactly where a subagent's question would be, never a status alone.
     */
    @Test fun aWaitWithOnlyASubagentRunningShowsWhereToLook() {
        val p = checkNotNull(detectPrompt(mainWait, true, "vibe")) { "no card while herdr says Vibe waits" }
        assertTrue(p.terminalReview)
        assertTrue(p.choices.isEmpty())
        assertEquals(VIBE_SUBAGENT_WAIT_NOTE, p.question)
        assertTrue(p.question, "Ctrl+X" in p.question && "subagent" in p.question)
        assertTrue(p.region.orEmpty().single().contains("Waiting for 1 subagent"))
        assertNotNull(p.forCard())
    }

    /** Not waiting (herdr says working): the subagent wait is ordinary work, no card. */
    @Test fun aWorkingSubagentWaitIsNoCard() {
        assertNull(vibeSubagentWait(stripAnsi(mainWait), blocked = false))
        val p = detectPrompt(mainWait, false, "vibe")
        assertTrue("${p?.question}", p == null || p.choices.isEmpty() && p.question != VIBE_SUBAGENT_WAIT_NOTE)
    }

    /** The wait line must be Vibe's newest row: text written after it (the agent went on) is no subagent wait. */
    @Test fun anOldWaitLineAboveNewWorkIsNotTheWait() {
        val later = stripAnsi(mainWait) +
            "\n  The subagent finished; writing the review now.\n"
        assertNull(vibeSubagentWait(later, blocked = true))
    }
}
