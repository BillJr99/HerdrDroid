package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.withNeedsYouCard
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.QuestionsAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** hd236-gone-elsewhere: a question answered somewhere else leaves Chat and Waiting on you at once. */
class GoneElsewhere236Test {
    private fun card(agent: String, status: Status, screen: String?) =
        withNeedsYouCard(status, null, false, agent.replaceFirstChar { it.uppercase() }, visibleScreen = screen, agentId = agent)

    private fun resource(path: String): String =
        checkNotNull(javaClass.getResource(path)).readText().replace("\r", "")

    /** Point 10: herdr goes on saying blocked, but a full settled screen holds no question. */
    @Test fun aSettledBlockedPaneWithAnEmptyComposerHasNoCard() {
        val claude = resource("/screens/claude/live-2026-11-30-empty/empty.ansi")
        assertNull("a settled screen with an empty composer waits for nothing: ${card("claude", Status.NEEDS_YOU, claude)?.question}",
            card("claude", Status.NEEDS_YOU, claude))
    }

    /** A busy screen that never reads the same twice must not hold a question on a pane that stopped blocking. */
    @Test fun aChangingScreenDoesNotHoldAQuestionOnAPaneThatIsDone() {
        var now = 1_000_000L
        val agg = QuestionsAggregator { now }
        val src = QuestionSource("open", "Open", true, Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "one", terminalId = "term"))
        agg.update(listOf(src))
        agg.applyRead(src, QuestionRead(Prompt("Run it?", listOf(Choice("Yes", "1", false))), Any()))
        assertEquals(EntryState.READY, agg.entry(src.key)?.state)
        now += 60_000
        val done = src.copy(pane = src.pane.copy(status = Status.DONE))
        agg.update(listOf(done))
        agg.applyRead(done, QuestionRead(null, null, timedOut = true))
        assertEquals(EntryState.ANSWERED, agg.entry(src.key)?.state)
    }

    /** The measured wait from a confirmed empty read to no Waiting row. */
    @Test fun answeredElsewhereLeavesWaitingWithinTwoSeconds() {
        var now = 1_000_000L
        val agg = QuestionsAggregator { now }
        val src = QuestionSource("open", "Open", true, Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "one", terminalId = "term"))
        agg.update(listOf(src))
        agg.applyRead(src, QuestionRead(Prompt("Run it?", listOf(Choice("Yes", "1", false))), Any()))
        now += 5_000
        agg.applyRead(src, QuestionRead(null, null))
        assertEquals(EntryState.ANSWERED, agg.entry(src.key)?.state)
        now += 2_000
        agg.update(emptyList())
        assertNull("gone within two seconds of the server showing no question", agg.entry(src.key))
    }
}
