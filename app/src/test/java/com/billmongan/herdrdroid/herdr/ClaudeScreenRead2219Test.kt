package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user, 2026-12-17): "ClAude says it can't read the pane screen and isn't rendering the question please fix
 * in 2.2.19", and "Claude submit question on multi question doesn't render". Card hd2219-claude-screen-read.
 *
 * Every screen here was captured from Claude Code 2.1.352 in a real pane (herdr 0.9.5, `--source visible --format
 * ansi`, CR LF rows as herdr sends them). Panes on the computer are 28 rows tall, so a question with a long text and
 * long option descriptions is taller than the pane: Claude scrolls the dialog's top rule off and draws "↑ 1 more
 * line" over its footer. In a shorter pane it switches to a compact view whose indicator reads "↑ N more lines · +M
 * more options". With text in the input box, 2.1.352 draws the question with no highlight over the draft and the
 * footer "Send or clear your message to answer · ctrl+s to stash" (the 2.1.329 one-line cue is gone).
 */
class ClaudeScreenRead2219Test {
    private fun raw(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2219/claude-screen-read/$name.visible.ansi")?.readText()) { name }

    /** The card the app reads from a live styled screen, as the chat and the Questions view parse it. */
    private fun card(name: String): Prompt? = detectPrompt(sanitizeStyledLivePaneText(raw(name)), true, "claude", null)

    /** Verdicts of nine reads of the same screen, as the confirm gate gives them. */
    private fun verdicts(name: String, p: Prompt): List<CardShows> {
        val text = sanitizeStyledLivePaneText(raw(name))
        val gate = QuestionConfirm()
        return (1..9).map { gate.decide("k", questionRead(text, p.forCard(), "claude", null, true)).shows }
    }

    /** A question taller than the 28-row pane: its top rule scrolled off, "↑ 1 more line" over the footer. */
    @Test fun tallQuestionInA28RowPaneIsAnAnswerableCard() {
        for ((name, focus) in listOf("qtall-t1-94x28" to "1", "qtall-t1-down3-94x28" to "4", "qtall-t1-down4-94x28" to "5")) {
            val p = checkNotNull(card(name)) { name }
            assertTrue("$name is Claude's Ask", p.claudeAsk)
            assertFalse("$name answers in Chat, not only in the terminal", p.terminalReview)
            assertEquals("$name options", listOf("1", "2", "3", "4", "5"), p.choices.map { it.keys })
            assertEquals("$name labels", (1..4).map { "Choice 1.$it: a fairly long option label for lane 1" },
                p.choices.take(4).map { it.label })
            assertTrue("$name write-in row", isClaudeTypeSomethingLabel(p.choices[4].label))
            assertEquals("$name focus", focus, p.selected)
            assertEquals("$name tabs", listOf("Lane 1", "Lane 2", "Submit"), p.shownParts().tabs.map { it.title })
            assertTrue("$name question text", p.question.startsWith("Lane 1: before the batch runs tonight"))
            assertTrue("$name confirms as a card", verdicts(name, p).last() == CardShows.CARD)
        }
    }

    /** The compact view of a short pane is never misread as a numbered list, and never ends as "couldn't read". */
    @Test fun compactViewIsNotMisreadOrUnread() {
        for (name in listOf("q4long-t1-narrow-short", "q4long-t1-wide-short")) {
            val p = card(name) ?: continue
            assertTrue("$name is Claude's Ask, not a generic list: ${p.choices.map { it.label }}", p.claudeAsk)
            assertTrue("$name shows only real options: ${p.choices.map { it.label }}",
                p.choices.all { it.label.startsWith("Option 1.") || isClaudeTypeSomethingLabel(it.label) })
            assertFalse("$name never says the app couldn't read it", CardShows.UNREAD in verdicts(name, p))
        }
    }

    /** 2.1.352 draws a held question over the draft with its own footer: the draft card says a question waits. */
    @Test fun questionHeldBehindDraftIsSeen() {
        assertTrue(claudeQuestionBehindDraft(raw("qtall-draft-94x28")))
        assertTrue(claudeQuestionBehindDraft(raw("q4long-draft-typed-94x28")))
        assertFalse("after Esc the question is gone", claudeQuestionBehindDraft(raw("qtall-draft-after-esc")))
        assertFalse("an open question with no draft", claudeQuestionBehindDraft(raw("qtall-t1-94x28")))
    }

    /** The 4-question Submit tab, every question answered: a card with the answers and Submit answers / Cancel. */
    @Test fun multiQuestionSubmitTabRenders() {
        val p = checkNotNull(card("q4long-submit-94x28"))
        assertTrue(p.claudeAsk)
        assertFalse(p.terminalReview)
        assertEquals(listOf("Submit answers", "Cancel"), p.choices.map { it.label })
        assertEquals("1", p.selected)
        assertEquals(listOf("Q1", "Q2", "Q3", "Q4", "Submit"), p.shownParts().tabs.map { it.title })
        assertTrue(p.shownParts().tabs.last().current)
        assertEquals((1..4).map { "Q$it: Option $it.1 with a fairly long label to wrap" },
            p.shownParts().details.map { it.replace(Regex("""\s+"""), " ").trim() })
        assertEquals(CardShows.CARD, verdicts("q4long-submit-94x28", p).last())
    }

    /** A 4-question Ask with long options that fits the 28-row pane stays a whole card (regression guard). */
    @Test fun longFourQuestionAskFitsAndRenders() {
        val p = checkNotNull(card("q4long-t1-94x28"))
        assertFalse(p.terminalReview)
        assertEquals(5, p.choices.size)
        assertEquals(CardShows.CARD, verdicts("q4long-t1-94x28", p).last())
    }

    /** With Claude's session log, the compact view shows the whole question and every option, to answer. */
    @Test fun compactViewShowsTheWholeLoggedQuestion() = runBlocking {
        fun text(i: Int) = "Question $i: which of these long options should the release lane take next, given everything " +
            "we know about the batch, the gate queue and the review backlog right now?"
        val ask = LoggedAsk((1..4).map { i ->
            LoggedQuestion("Q$i", text(i), multi = i == 4, labels = (1..4).map { "Option $i.$it with a fairly long label to wrap" })
        })
        for (name in listOf("q4long-t1-narrow-short", "q4long-t1-wide-short")) {
            val p = checkNotNull(QuestionCaptures.pipelineCard(raw(name), "claude", true, null, ask) { null }) { name }
            assertEquals(name, text(1), p.question)
            val shown = QuestionCaptures.cardText(p)
            for (j in 1..4) assertTrue("$name shows option $j", "Option 1.$j with a fairly long label to wrap" in shown)
            assertFalse("$name can be answered", p.terminalReview)
            assertEquals("$name offers every option, never only those on screen",
                ask.questions[0].labels + "Type something else", p.choices.map { it.label })
        }
    }
}
