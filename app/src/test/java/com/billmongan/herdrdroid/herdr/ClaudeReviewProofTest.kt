package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeReviewProofTest {
    private fun capture(path: String) = checkNotNull(javaClass.getResource("/captures/$path")).readText()
    private fun review(screen: String) = checkNotNull(detectPrompt(screen, blocked = true, agent = "claude"))
    private val boxed = capture("hd2218/claude-ask/multiselect-nav-submit-134.txt")
    private val choices = listOf("Option A", "Option B", "Option C", "Option D")
    private val steps = listOf("Tab one", "Tab two", "Tab three").map { title ->
        StructuredStep(title, "Pick for $title", choices.map { StructuredOption(it) }, multi = true)
    }
    private val ask = StructuredQuestion("test-call", steps.first().question, steps.first().options, true, true, steps)
    private val answers = mapOf(0 to choices.take(2), 1 to choices, 2 to listOf("Option C"))

    @Test fun boxedReviewRequiresEveryAnswerOnceOnTheCorrectTab() {
        val card = review(boxed)
        assertTrue(claudeReviewMatches(card, ask, answers))
        assertFalse(claudeReviewMatches(card, ask, answers - 1))
        assertFalse(claudeReviewMatches(card, ask, answers + (3 to choices)))
        assertFalse(claudeReviewMatches(card, ask, answers + (0 to emptyList())))
        assertFalse(claudeReviewMatches(card, ask, answers + (1 to choices.reversed())))
        assertFalse(claudeReviewMatches(card, ask, answers + (0 to choices) + (1 to choices.take(2))))
        assertFalse(claudeReviewMatches(card, ask.copy(steps = steps.reversed()), answers))
        assertFalse(claudeReviewMatches(card, ask.copy(open = false), answers))
        assertFalse(claudeReviewMatches(card.copy(clipped = true), ask, answers))
        assertFalse(claudeReviewMatches(card.copy(terminalReview = true), ask, answers))
        assertFalse(claudeReviewMatches(card.copy(approvalIdentity = null), ask, answers))
    }

    @Test fun plainReviewMatchesTypedTextAndRejectsEditsAndUnansweredRows() {
        val raw = capture("hd2219/claude-other/q8-submit.visible.ansi")
        val card = review(raw)
        val options = listOf(StructuredOption("Internal testers only"), StructuredOption("All"))
        val items = listOf(StructuredStep("Channel", "Choose channel", options),
            StructuredStep("Notes", "Choose priority", listOf(StructuredOption("Cost"), StructuredOption("Quality"))))
        val call = StructuredQuestion("test-call", items.first().question, options, false, true, items)
        val picks = mapOf(0 to listOf("Internal testers only"), 1 to listOf("Speed first"))
        assertTrue(claudeReviewMatches(card, call, picks))
        assertFalse(claudeReviewMatches(card, call, picks + (1 to listOf("Speed"))))
        assertFalse(claudeReviewMatches(card, call, picks + (1 to listOf("speed first"))))
        assertFalse(claudeReviewMatches(card, call, picks + (1 to listOf("Speed", "first"))))
        assertFalse(claudeReviewMatches(review(raw.replace("Speed first", "Not answered")), call,
            picks + (1 to listOf("Not answered"))))
    }

    @Test fun joinedLabelsMustIdentifyAUniqueCombination() {
        val conflicting = steps.first().copy(options = steps.first().options + StructuredOption("Option A, Option B"))
        assertFalse(claudeReviewMatches(review(boxed), ask.copy(steps = listOf(conflicting) + steps.drop(1)), answers))
    }
}
