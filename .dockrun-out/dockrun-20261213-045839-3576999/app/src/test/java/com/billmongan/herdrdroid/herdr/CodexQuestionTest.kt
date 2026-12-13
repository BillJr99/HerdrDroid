package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

// From rust-v0.169.0 request_user_input snapshots (right padding omitted), not an incident capture:
// https://github.com/openai/codex/tree/rust-v0.169.0/codex-rs/tui/src/bottom_pane/request_user_input/snapshots
internal val codexFreeformQuestion = """
    Question 1/1 (1 unanswered)
    Share details.

    › Type your answer (optional)

    enter to submit answer | esc to interrupt
""".trimIndent()

internal val codexWrappedQuestion = """
    Question 1/2 (2 unanswered)
    Choose an option.

      1. Option 1  First choice.
    › 2. Option 2  Second choice.
      3. Option 3  Third choice.

    tab to add notes | enter to submit answer
    ←/→ to navigate questions | esc to interrupt
""".trimIndent()

// rust-v0.169.0 request_user_input_unanswered_confirmation snapshot, without padding.
internal val codexUnansweredConfirmation = """
    Submit with unanswered questions?
    2 unanswered questions

    › 1. Proceed  Submit with 2 unanswered questions
      2. Go back  Return to the first unanswered question

    Press enter to confirm or esc to go back
""".trimIndent()

class CodexQuestionTest {
    @Test fun clippedProgressHeadingDoesNotExposeGenericKeys() {
        val clipped = codexWrappedQuestion.substringAfter('\n')
        val card = checkNotNull(detectPrompt(clipped, false, "codex"))
        assertTrue(card.terminalReview)
        assertTrue(card.codexQuestion)
        assertTrue(card.answerRows().isEmpty())
        assertNull(menuKeys(card, Choice("Option 2", "2", false)))
    }

    @Test fun unansweredConfirmationIsTerminalOnlyEvenWhenClipped() {
        for (frame in listOf(codexUnansweredConfirmation, codexUnansweredConfirmation.substringAfter('\n'))) {
            val card = checkNotNull(detectPrompt(frame, true, "codex"))
            assertTrue(card.terminalReview)
            assertTrue(card.codexQuestion)
            assertTrue(card.answerRows().isEmpty())
        }
    }
    @Test fun nativeQuestionIsVisibleWithoutBlockedStatusAndAnswersSingleSelect() {
        val freeform = checkNotNull(detectPrompt(codexFreeformQuestion, false, "codex"))
        assertEquals("Share details.", freeform.question)
        assertTrue(freeform.terminalReview)
        assertTrue(freeform.choices.isEmpty())
        assertNull(menuKeys(freeform, Choice("Option 2", "2", false)))

        val wrapped = checkNotNull(detectPrompt(codexWrappedQuestion, false, "codex"))
        assertEquals("Choose an option.", wrapped.question)
        assertFalse(wrapped.terminalReview)
        assertTrue(wrapped.codexQuestion)
        assertEquals(listOf("Option 1", "Option 2", "Option 3"), wrapped.choices.map { it.label })
        assertEquals("2", wrapped.selected)
        assertEquals(listOf("up", "enter"), menuKeys(wrapped, wrapped.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(wrapped, wrapped.choices[2]))
    }

    @Test fun oldNativeQuestionDoesNotHideNewerApprovalOrBecomeActionableWithoutItsFooter() {
        val approval = checkNotNull(javaClass.getResource(
            "/screens/codex/synthetic-2.0/multiline-command-approval.txt")).readText()
        val expected = checkNotNull(detectPrompt(approval, false, "codex"))
        assertTrue(expected.choices.isNotEmpty())
        for (old in listOf(codexWrappedQuestion, codexWrappedQuestion.substringBefore("\ntab to add notes"),
            codexWrappedQuestion.substringAfter('\n'), codexUnansweredConfirmation,
            codexUnansweredConfirmation.substringBefore("\nPress enter"))) {
            assertEquals(expected, detectPrompt("$old\n\n$approval", false, "codex"))
            assertNull(detectPrompt("$old\n\n› Next request", false, "codex"))
        }
        assertTrue(detectPrompt(codexWrappedQuestion.substringBefore("\ntab to add notes"), false, "codex")
            ?.choices.orEmpty().isEmpty())
    }
}