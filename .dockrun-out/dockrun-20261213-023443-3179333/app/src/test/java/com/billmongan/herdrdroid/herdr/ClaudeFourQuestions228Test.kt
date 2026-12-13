package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeFourQuestions228Test {
    private fun screen(name: String): String = checkNotNull(javaClass.getResource(
        "/screens/claude/captured-2.1.332-four-questions/$name.txt"
    )).readText()

    private fun card(name: String): Prompt =
        checkNotNull(detectPrompt(screen(name), blocked = true, agent = "claude"))

    @Test fun completeStyledBatchesPreserveTheActiveTabAtBothWidths() {
        val names = listOf(
            "two-wide-q1", "two-wide-q2", "two-narrow-q1", "two-narrow-q2",
            "three-wide-q1", "three-wide-q2", "three-wide-q3", "three-narrow-q1", "three-narrow-q2-checked", "three-narrow-q3",
            "four-wide-q1", "four-wide-q2", "four-wide-q3", "four-wide-q4", "four-wide-review",
            "four-narrow-q1", "four-narrow-q2", "four-narrow-q3", "four-narrow-q4",
        )
        val failures = names.mapNotNull { name ->
            val raw = checkNotNull(javaClass.getResource("/captures/claude-2214-multi/$name.ansi")).readText()
            val card = detectPrompt(raw, blocked = false, agent = "claude")
            val index = name.substringAfterLast("-q", "").firstOrNull()?.digitToIntOrNull()?.minus(1)
            val tabs = card?.shownParts()?.tabs.orEmpty()
            val active = tabs.indexOfFirst { it.current }
            val max = when (name.substringBefore("-")) { "two" -> 2; "three" -> 3; else -> 4 }
            when {
                card == null || !card.claudeAsk || card.terminalReview -> "$name lacks a choice card"
                tabs.size != max + 1 || active != (index ?: max) -> "$name active tab $active: $tabs"
                !questionRead(raw, card, "claude", null, blocked = false).complete -> "$name lacked dialog proof"
                index == null && card.choices.map { it.label } != listOf("Submit answers", "Cancel") -> "$name has incorrect review choices"
                index != null && card.choices.count { !isTypedAnswerChoice(it.label) } !in 2..3 -> "$name lost a choice: ${card.choices}"
                else -> null
            }
        }
        assertEquals(failures.joinToString("\n"), emptyList<String>(), failures)
    }

    @Test fun narrowNativeFrameKeepsTheWholeQuestionAndProvesItsDialog() {
        val narrow = card("narrow-q1")
        val wide = card("q1")
        assertEquals(wide.question, narrow.question)
        assertEquals(wide.choices, narrow.choices)
        assertTrue(narrow.question.endsWith("This invented scenario compares?"))
        assertTrue(questionRead(screen("narrow-q1"), narrow, "claude", null, blocked = true).complete)
    }

    @Test fun nativeFourQuestionFlowKeepsCheckboxesAndReviewDistinct() {
        for (n in 1..3) {
            val question = card("q$n")
            assertFalse(question.multi)
            assertTrue(question.question.contains("Question $n"))
            assertEquals(5, question.shownParts().tabs.size)
            assertEquals(listOf("enter"), menuKeys(question, question.choices.first()))
        }

        val multi = card("q4")
        assertTrue(multi.multi)
        assertTrue(multi.question.contains("Question 4"))
        assertFalse(multi.terminalReview)
        assertEquals(5, multi.shownParts().tabs.size)
        val second = multi.choices.single { it.label == "[ ] Option 4.2" }
        assertEquals(listOf("down", "space"), menuKeys(multi, second))

        val toggled = card("q4-toggled")
        val checked = toggled.choices.single { it.label == "[✔] Option 4.2" }
        assertEquals(listOf("space"), menuKeys(toggled, checked))
        val next = checkNotNull(toggled.claudeCheckboxAction)
        assertEquals("Submit", next.label)
        assertEquals(listOf("down", "down", "down", "down", "enter"), menuKeys(toggled, next))
        val focused = card("q4-submit")
        assertEquals(listOf("enter"), menuKeys(focused, checkNotNull(focused.claudeCheckboxAction)))
        assertTrue(cardAnswerStillFits(toggled, focused))
        assertFalse(cardAnswerStillFits(multi, toggled))

        val review = card("review")
        val submit = review.choices.single { it.label == "Submit answers" }
        assertEquals(listOf("enter"), menuKeys(review, submit))
        assertFalse(cardAnswerStillFits(focused, review))
    }
}
