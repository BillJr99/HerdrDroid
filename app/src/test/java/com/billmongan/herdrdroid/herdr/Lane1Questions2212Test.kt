package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.CardFormat
import org.junit.Assert.*
import org.junit.Test

class Lane1Questions2212Test {
    private fun screen(path: String): String =
        checkNotNull(javaClass.getResource("/screens/$path")) { path }.readText()

    @Test fun qC1NarrowClaudeAskAndMultiselectWrapTwoOrThreeRows() {
        val narrow60 = screen("claude/captured-2.1.332-ask3-long/tab1-60.visible.ansi")
        val narrowCard = checkNotNull(detectPrompt(narrow60, false, "claude", "2.1.332")).forCard()
        assertFalse(narrowCard.terminalReview)
        assertEquals(
            listOf("Local SQLite file", "Hosted Postgres", "Plain JSON files", "Type something.", "Chat about this"),
            narrowCard.choices.map { it.label },
        )
        assertEquals("1", narrowCard.selected)
        assertTrue(showsQuestionDialog(stripAnsi(narrow60)))

        val multi134 = screen("claude/captured-2.1.332-ask2-multiselect/tab1-134.visible.txt")
        val multi134Card = checkNotNull(detectPrompt(multi134, true, "claude", "2.1.332")).forCard()
        assertFalse(multi134Card.terminalReview)
        assertEquals(6, multi134Card.choices.size)

        val multi60 = screen("claude/captured-2.1.332-ask2-multiselect/tab1-60.visible.txt")
        val multi60Card = checkNotNull(detectPrompt(multi60, false, "claude", "2.1.332")).forCard()
        assertFalse(multi60Card.terminalReview)
        assertEquals(6, multi60Card.choices.size)

        val wrapped3 = stripAnsi(narrow60).replace(
            "Enter to select · Tab/Arrow keys to navigate · Esc to\ncancel",
            "Enter to select · Tab/Arrow keys\nto navigate · Esc to\ncancel",
        )
        val wrapped3Card = checkNotNull(detectPrompt(wrapped3, false, "claude", "2.1.332")).forCard()
        assertFalse(wrapped3Card.terminalReview)
        assertEquals(5, wrapped3Card.choices.size)
        assertTrue(showsQuestionDialog(wrapped3))
        assertTrue(questionRead(wrapped3, wrapped3Card, "claude", "2.1.332", false).complete)
    }

    @Test fun qC2ClaudeVisibleQuestionWithOnlyTabBarOffTopParsesDirectly() {
        val visible = screen("claude/captured-2.1.332-ask3-long/tab1-134x21.visible.txt")
        val card = checkNotNull(detectPrompt(visible, true, "claude", "2.1.332")).forCard()
        assertFalse("Q-C2 should render directly when question and options are visible", card.terminalReview)
        assertFalse(card.topOffScreen)
        assertEquals("1", card.selected)
        assertEquals(
            listOf("Local SQLite file", "Hosted Postgres", "Plain JSON files", "Type something.", "Chat about this"),
            card.choices.map { it.label },
        )
        assertTrue(card.question.contains("Where should this project keep its persistent data?"))
        assertTrue(CardFormat.optionNotes(visible, card.choices).getValue("1").contains("Stores everything in one file"))
        assertTrue(questionRead(visible, card, "claude", "2.1.332", true).complete)

        // Clipped question text or hidden option 1 remains Terminal review.
        val cutQuestion = screen("claude/captured-2.1.332-single-long-question-clipped/screen.txt")
        assertTrue(checkNotNull(detectPrompt(cutQuestion, true, "claude", "2.1.332")).forCard().terminalReview)
        val cutOption = screen("claude/captured-2.1.332-single-described-clipped/screen.txt")
        assertTrue(checkNotNull(detectPrompt(cutOption, true, "claude", "2.1.332")).forCard().terminalReview)
    }

    @Test fun claudeTrustFolderUsesSafetyCheckHeadingNotSecurityGuide() {
        val trust = screen("claude/captured-2.1.332-trust-folder/screen.txt")
        val card = checkNotNull(detectPrompt(trust, false, "claude", "2.1.332")).forCard()
        assertFalse(card.terminalReview)
        assertEquals(listOf("No, exit", "Yes, I trust this folder"), card.choices.map { it.label })
        assertTrue("expected trust prompt heading, got ${card.question}", card.question.contains("Quick safety check"))
        assertFalse(card.question.contains("Security guide"))
    }

    @Test fun qX2CodexRequestUserInputRendersSingleSelectAtBothWidthsAndNavigates() {
        val q1Wide = screen("codex/captured-0.172.0-request-user-input/q1-134.visible.txt")
        val q1WideCard = checkNotNull(detectPrompt(q1Wide, true, "codex", "0.172.0")).forCard()
        assertFalse(q1WideCard.terminalReview)
        assertTrue(q1WideCard.codexQuestion)
        assertEquals("Which color do you prefer?", q1WideCard.question)
        assertEquals(listOf("Q1", "Q2"), q1WideCard.shownParts().tabs.map { it.title })
        assertEquals(listOf("Red (Recommended)", "Green", "Blue", "None of the above"), q1WideCard.choices.map { it.label })
        assertEquals("1", q1WideCard.selected)
        assertEquals(listOf("down", "enter"), menuKeys(q1WideCard, q1WideCard.choices[1]))
        assertEquals(listOf("down", "down", "down", "enter"), menuKeys(q1WideCard, q1WideCard.choices[3]))
        val q1WideNotes = CardFormat.optionNotes(q1Wide, q1WideCard.choices)
        assertTrue(q1WideNotes.getValue("1").contains("Red is a warm, vivid color"))
        assertTrue(q1WideNotes.getValue("1").contains("cold winter evening."))
        assertTrue(questionRead(q1Wide, q1WideCard, "codex", "0.172.0", true).complete)

        val q1Narrow = screen("codex/captured-0.172.0-request-user-input/q1-60.visible.txt")
        val q1NarrowCard = checkNotNull(detectPrompt(q1Narrow, true, "codex", "0.172.0")).forCard()
        assertFalse(q1NarrowCard.terminalReview)
        assertEquals(q1WideCard.choices.map { it.label }, q1NarrowCard.choices.map { it.label })
        val q1NarrowNotes = CardFormat.optionNotes(q1Narrow, q1NarrowCard.choices)
        assertTrue(q1NarrowNotes.getValue("3").contains("clear morning sky"))
        assertTrue(questionRead(q1Narrow, q1NarrowCard, "codex", "0.172.0", true).complete)

        val q2Wide = screen("codex/captured-0.172.0-request-user-input/q2-134.visible.txt")
        val q2WideCard = checkNotNull(detectPrompt(q2Wide, true, "codex", "0.172.0")).forCard()
        assertFalse(q2WideCard.terminalReview)
        assertEquals("Which size do you prefer?", q2WideCard.question)
        assertEquals(listOf("Small (Recommended)", "Large", "None of the above"), q2WideCard.choices.map { it.label })
        assertEquals("1", q2WideCard.selected)

        assertTrue(QuestionPills.tappable("codex", q1WideCard))
        assertEquals(
            QuestionPills.Plan.Send(listOf("right"), 0, 1),
            QuestionPills.plan("codex", q1WideCard, 1, "Q2", q1Wide, q1WideCard),
        )
        assertTrue(QuestionPills.landed(listOf("Q1", "Q2"), 1, q2Wide, q2WideCard, q1WideCard.question, null))
        assertEquals(
            QuestionPills.Plan.Send(listOf("left"), 1, 0),
            QuestionPills.plan("codex", q2WideCard, 0, "Q1", q2Wide, q2WideCard),
        )
    }

    @Test fun qX3CodexModelPickerHasCleanHeadingAndOptionLabels() {
        val picker = screen("codex/captured-0.172.0-model-picker/screen-134.visible.txt")
        val card = checkNotNull(detectPrompt(picker, false, "codex", "0.172.0")).forCard()
        assertEquals("Select Model and Effort", card.shownParts().heading)
        assertEquals("Select Model and Effort", card.question)
        assertEquals(
            listOf("GPT-6.2-Sol (current)", "GPT-6.2-Astra", "GPT-6.1 Terra", "GPT-6.1-Sol"),
            card.choices.take(4).map { it.label },
        )
        assertTrue(CardFormat.optionNotes(picker, card.choices).getValue("1").contains("Fast, go-to model"))
    }

    @Test fun s1ClaudeAndCodexNeedsYouScreenMarksPromoteAndClearCleanly() {
        val claudeNarrow = Pane("c1", "t1", "w1", "claude", Status.DONE, "", "/repo")
        val claudeTrust = Pane("c2", "t2", "w1", "claude", Status.IDLE, "", "/repo")
        val codexInput = Pane("x1", "t3", "w1", "codex", Status.DONE, "", "/repo")
        val codexPicker = Pane("x2", "t4", "w1", "codex", Status.DONE, "", "/repo")

        val tails = mapOf(
            "c1" to screen("claude/captured-2.1.332-ask3-long/tab1-60.visible.txt"),
            "c2" to screen("claude/captured-2.1.332-trust-folder/screen.txt"),
            "x1" to screen("codex/captured-0.172.0-request-user-input/q1-60.visible.txt"),
            "x2" to screen("codex/captured-0.172.0-model-picker/screen-134.visible.txt"),
        )
        val marked = markScreenNeedsYou(listOf(claudeNarrow, claudeTrust, codexInput, codexPicker), tails)
        assertEquals(Status.NEEDS_YOU, marked[0].status)
        assertEquals(Status.NEEDS_YOU, marked[1].status)
        assertEquals(Status.NEEDS_YOU, marked[2].status)
        assertEquals(Status.DONE, marked[2].screenNeedsYouFrom)
        assertEquals(Status.DONE, marked[3].status)

        val claudeWake = Regex(checkNotNull(screenWakeRegex("claude")))
        val codexWake = Regex(checkNotNull(screenWakeRegex("codex")))
        assertTrue(claudeWake.containsMatchIn(tails.getValue("c1")))
        assertTrue(claudeWake.containsMatchIn(tails.getValue("c2")))
        assertTrue(codexWake.containsMatchIn(tails.getValue("x1")))
    }
}
