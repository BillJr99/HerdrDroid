package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.CardFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ClaudeRecoveredAsk2212Test {
    private fun frame(tab: String): String = buildList {
        add(tab)
        add("│ Which method should the sample use?")
        add("│ Compare the expected results before making a choice.")
        add("  1. Check the sample")
        repeat(6) { add("     Compare the sample output with the expected result for condition ${it + 1}.") }
        add("❯ 2. Keep the sample")
        add("     Keep the current result while collecting feedback.")
        add("     Review the feedback before making another change.")
        add("  3. Type something.")
        add("────────────────────────────────")
        add("  4. Chat about this")
        add(" ↑ 8 more lines")
        add("Enter to select · Tab/Arrow keys to navigate · Esc to cancel")
    }.joinToString("\n")

    private val tab = "←  ${TAB_CURRENT_MARK}☐ Method  ☐ Timing  ☐ Review  ✔ Submit  →"

    @Test fun longTabbedQuestionRecoversChoicesAndDescriptions() = runBlocking {
        val history = frame(tab)
        val live = history.lines().takeLast(9).joinToString("\n")
        val rebuilt = completeTallDialog(live, true, null) { history }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude")).forCard()
        assertFalse(card.terminalReview)
        assertEquals(listOf("Method", "Timing", "Review", "Submit"), card.shownParts().tabs.map { it.title })
        assertEquals(listOf("up", "enter"), menuKeys(card, card.choices.first()))
        assertTrue(CardFormat.optionNotes(rebuilt, card.choices).getValue("1").contains("condition 6"))
        assertTrue(CardFormat.optionNotes(rebuilt, card.choices).getValue("2").contains("collecting feedback"))
    }

    @Test fun singleQuestionRestoresFromTheSameVerifiedShape() = runBlocking {
        val history = frame("☐ Method")
        val live = history.lines().takeLast(9).joinToString("\n")
        val rebuilt = completeTallDialog(live, true, null) { history }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude")).forCard()
        assertFalse(card.terminalReview)
        assertTrue(card.question.contains("Which method"))
        assertEquals(listOf("up", "enter"), menuKeys(card, card.choices.first()))
    }

    @Test fun mismatchedHistoryOrFocusAboveTheViewportCannotAuthorizeAnAnswer() = runBlocking {
        val history = frame(tab)
        val live = history.lines().takeLast(9).joinToString("\n")
        val mismatch = history.replace("collecting feedback", "collecting examples")
        assertEquals(live, completeTallDialog(live, true, null) { mismatch })
        val focusAbove = history.replace("  1. Check", "❯ 1. Check").replace("❯ 2. Keep", "  2. Keep")
        val rebuilt = completeTallDialog(focusAbove.lines().takeLast(9).joinToString("\n"), true, null) { focusAbove }
        assertTrue(checkNotNull(detectPrompt(rebuilt, true, "claude")).forCard().terminalReview)
    }

    @Test fun recoveredQuestionPillsUseVerifiedTabAndRefuseChangedHistory() = runBlocking {
        val history = frame(tab)
        val live = history.lines().takeLast(9).joinToString("\n")
        val rebuilt = completeTallDialog(live, true, null) { history }
        val card = checkNotNull(detectPrompt(rebuilt, true, "claude")).forCard()

        assertEquals(QuestionPills.Plan.Send(listOf("right", "right", "right"), 0, 3),
            QuestionPills.plan("claude", card, 3, "Submit", rebuilt, card))

        val changed = completeTallDialog(live, true, null) {
            history.replace("expected result for condition 1", "expected time for condition 1")
        }
        val replacement = checkNotNull(detectPrompt(changed, true, "claude")).forCard()
        assertFalse(cardAnswerStillFits(card, replacement))
        assertEquals(QuestionPills.Plan.Refuse("the question changed"),
            QuestionPills.plan("claude", card, 3, "Submit", changed, replacement))
    }
}
