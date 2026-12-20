package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.readingQuestionCard
import com.billmongan.herdrdroid.herdr.unreadQuestionCard
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.15 (the user, 2026-12-04: "No need to prompt me to see the entire question or to refresh a question just do it"):
 * the Chat card's automatic reads ([rememberQuestionAutoReads], as AgentScreen wires it to [PromptCard]). The
 * couldn't-read and "Reading it..." cards read the pane again by themselves, and when a later read gets the question
 * the card becomes the verified, answerable card: Refresh question is never the state shown. A pane that never reads
 * ends in a clear final state with Refresh question as the fallback.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w392dp-h760dp")
class QuestionAutoReadUi2215Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val verified: Prompt = checkNotNull(detectPrompt(
        checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd(), true, "claude")).forCard()

    /** The card as AgentScreen draws it, with [onRead] standing in for the live read (it may change the card). */
    private fun show(start: Prompt, onRead: (Int) -> Prompt?): Counter {
        val counter = Counter()
        rule.setContent {
            var p by androidx.compose.runtime.remember { mutableStateOf(start) }
            val reads = rememberQuestionAutoReads(p, "p1", enabled = true) {
                counter.reads++
                onRead(counter.reads)?.let { p = it }
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptCard(p, agent = "Claude", onChoice = {}, onKey = { counter.keys++ }, onTypeAnswer = {},
                    autoReads = if (QuestionAutoRead.wanted(p)) reads else null,
                    onRefreshQuestion = if (QuestionAutoRead.refreshOffered(reads)) ({ counter.refreshes++ }) else null,
                    onShowTerminal = {})
            }
        }
        return counter
    }

    private class Counter { var reads = 0; var keys = 0; var refreshes = 0 }

    private fun refreshShown() = rule.onAllNodesWithTag("card-refresh-question").fetchSemanticsNodes().isNotEmpty()
    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tree() = rule.onRoot(useUnmergedTree = true).printToString().take(3000)

    private fun stepUntil(limitMs: Long, done: () -> Boolean, each: () -> Unit = {}) {
        var t = 0L
        while (t < limitMs && !done()) { rule.mainClock.advanceTimeBy(250); t += 250; rule.waitForIdle(); each() }
    }

    @Test fun theCouldntReadCardBecomesTheVerifiedQuestionWithoutRefresh() {
        assertTrue(verified.choices.any { it.label == "Green" })
        var refreshSeen = false
        // The first read still fails; the second gets the question.
        val c = show(unreadQuestionCard("Claude")) { n -> if (n >= 2) verified else null }
        refreshSeen = refreshShown()
        stepUntil(20_000, { shown("Green") }) { refreshSeen = refreshSeen || refreshShown() }
        assertTrue("the verified card shows: ${tree()}", shown("Green"))
        assertEquals("read twice by itself", 2, c.reads)
        assertFalse("Refresh question was never shown", refreshSeen || refreshShown())
        assertTrue("no review note", rule.onAllNodesWithTag("card-review-note").fetchSemanticsNodes().isEmpty())
        // The verified card is not read again.
        rule.mainClock.advanceTimeBy(QuestionAutoRead.PAUSES_MS.sum()); rule.waitForIdle()
        assertEquals(2, c.reads)
        assertEquals("no keys", 0, c.keys)
    }

    @Test fun theReadingCardBecomesTheVerifiedQuestionWithoutRefresh() {
        var refreshSeen = false
        val c = show(readingQuestionCard("Claude")) { n -> if (n >= 3) verified else null }
        stepUntil(20_000, { shown("Green") }) { refreshSeen = refreshSeen || refreshShown() }
        assertTrue("the verified card shows: ${tree()}", shown("Green"))
        assertEquals(3, c.reads)
        assertFalse("Refresh question was never shown", refreshSeen || refreshShown())
    }

    @Test fun aPaneThatNeverReadsEndsInAClearFinalStateWithRefreshAsTheFallback() {
        val c = show(unreadQuestionCard("Claude")) { null }
        rule.mainClock.advanceTimeBy(500); rule.waitForIdle()
        assertFalse("no Refresh before the automatic reads", refreshShown())
        assertTrue("says it keeps reading", shown("keeps reading it by itself"))
        stepUntil(QuestionAutoRead.PAUSES_MS.sum() + 5_000, { shown("stopped reading by itself") })
        assertEquals(QuestionAutoRead.PAUSES_MS.size, c.reads)
        assertTrue("the final state: ${tree()}", shown("stopped reading by itself"))
        assertTrue("Refresh question is the fallback", refreshShown())
        rule.mainClock.advanceTimeBy(120_000); rule.waitForIdle()
        assertEquals("bounded: no more reads after the last", QuestionAutoRead.PAUSES_MS.size, c.reads)
        assertEquals("no keys", 0, c.keys)
    }
}
