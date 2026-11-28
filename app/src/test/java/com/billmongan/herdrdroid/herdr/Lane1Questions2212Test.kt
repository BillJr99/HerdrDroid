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
        val partialCard = checkNotNull(detectPrompt(picker, false, "codex", "0.172.0")).forCard()
        assertTrue("picker with ↓ overflow must stay terminal review", partialCard.terminalReview)
        assertTrue(partialCard.choices.isEmpty())
        assertEquals("Select Model and Effort", partialCard.shownParts().heading)
        assertEquals("Select Model and Effort", partialCard.question)
        val blockText = partialCard.shownParts().blocks.joinToString("\n") { it.text }
        assertTrue(blockText.contains("1. GPT-6.2-Sol (current)"))
        assertTrue(blockText.contains("8. GPT-5.6-Sol"))
        assertFalse(blockText.contains("Fast, go-to model"))
        assertTrue(blockText.contains("More models are available in Terminal."))

        val complete = picker.replace("\n↓\n", "\n")
        val card = checkNotNull(detectPrompt(complete, false, "codex", "0.172.0")).forCard()
        assertFalse(card.terminalReview)
        assertFalse(card.shortcuts)
        assertEquals("Select Model and Effort", card.shownParts().heading)
        assertEquals(8, card.choices.size)
        assertEquals(
            listOf("GPT-6.2-Sol (current)", "GPT-6.2-Astra", "GPT-6.1 Terra", "GPT-6.1-Sol"),
            card.choices.take(4).map { it.label },
        )
        assertEquals(listOf("down", "enter"), menuKeys(card, card.choices[1]))
        assertTrue(CardFormat.optionNotes(complete, card.choices).getValue("1").contains("Fast, go-to model"))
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

    @Test fun claudeSingleLongQuestionWithFourDescribedOptionsRendersAt134And60AndRecoversClipped() {
        val expectedQuestion = "Disk usage on the build host reached 88% (412 GB of 468 GB used): 94 GB sits in old " +
            "scratch folders from completed runs (148 directories older than 7 days), and 62 GB sits in unused build " +
            "caches (3 stale layers plus 18 GB of archived Gradle outputs). Leaving less than 60 GB free risks " +
            "failing overnight builds (typical job peak is 28 GB) and slows container startup. Two cleanup sets are " +
            "ready: (1) moving expired scratch runs to archive storage (reclaims ~85 GB), and (2) pruning the " +
            "unreferenced build cache copy (reclaims ~54 GB). Which cleanup action should proceed right now?"
        val expectedChoices = listOf(
            "Approve both (Recommended)",
            "Approve both + cache copy",
            "Scratch only",
            "Keep everything",
            "Type something.",
            "Chat about this",
        )
        val unclipped = listOf(
            "claude/captured-2.1.332-single-longq/longq-134.visible.ansi",
            "claude/captured-2.1.332-single-longq/longq-134.visible.txt",
            "claude/captured-2.1.332-single-longq/longq-134.recent-unwrapped.txt",
            "claude/captured-2.1.332-single-longq/longq-60.visible.ansi",
            "claude/captured-2.1.332-single-longq/longq-60.visible.txt",
            "claude/captured-2.1.332-single-longq/longq-60.recent-unwrapped.txt",
        )
        for (path in unclipped) {
            val raw = screen(path)
            val card = checkNotNull(detectPrompt(raw, false, "claude", "2.1.332")) { path }.forCard()
            assertFalse("$path must be answerable", card.terminalReview)
            assertTrue("$path must flag claudeAsk", card.claudeAsk)
            assertEquals("$path choices", expectedChoices, card.choices.map { it.label })
            assertEquals("$path selected", "1", card.selected)
            val parts = card.shownParts()
            assertEquals("$path chip", listOf(QTab("Disk cleanup", done = false, current = true)), parts.tabs)
            assertNull("$path single question has no step label", parts.step)
            assertFalse("$path single chip must not be tappable", QuestionPills.tappable("claude", card))
            assertEquals("$path heading", expectedQuestion, parts.heading)
            val notes = CardFormat.optionNotes(raw, card.choices)
            assertTrue("$path note 1", notes.getValue("1").contains("148 expired scratch folders"))
            assertTrue("$path note 2", notes.getValue("2").contains("Gradle dependency store"))
            assertTrue("$path note 3", notes.getValue("3").contains("94 GB of expired scratch directories"))
            assertTrue("$path note 4", notes.getValue("4").contains("next scheduled nightly job."))
            assertTrue("$path complete", questionRead(raw, card, "claude", "2.1.332", false).complete)
        }

        // Unrecovered 60x21 where Claude's viewport omitted option 1 and the question must stay terminal-review.
        for (clippedPath in listOf(
            "claude/captured-2.1.332-single-longq/longq-60x21.visible.ansi",
            "claude/captured-2.1.332-single-longq/longq-60x21.visible.txt",
            "claude/captured-2.1.332-single-longq/longq-60x21.recent.txt",
        )) {
            val raw = screen(clippedPath)
            val card = checkNotNull(detectPrompt(raw, true, "claude", "2.1.332")) { clippedPath }.forCard()
            assertTrue("$clippedPath without full scrollback must stay terminal review", card.terminalReview)
            assertTrue("$clippedPath must expose no partial choices", card.choices.isEmpty())
            assertTrue("$clippedPath must mark topOffScreen", card.topOffScreen)
        }

        // When scrollback retains the top of the single long-question dialog above the clipped 60x21 frame,
        // tall-dialog recovery rebuilds the full answerable card cleanly.
        val visible60x21 = screen("claude/captured-2.1.332-single-longq/longq-60x21.visible.ansi")
        val fullLines = screen("claude/captured-2.1.332-single-longq/longq-60.visible.ansi").lines()
        val headLines = fullLines.subList(9, 28) // " ☐ Disk cleanup" .. "     and prune the unreferenced build cache layers,"
        val history = (headLines + visible60x21.lines()).joinToString("\n")
        val rebuilt = kotlinx.coroutines.runBlocking { completeTallDialog(visible60x21, true, "2.1.332") { history } }
        val recovered = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertFalse("recovered single long question at 60x21 must be answerable", recovered.terminalReview)
        assertTrue(recovered.recoveredClaudeAsk)
        assertEquals(listOf(QTab("Disk cleanup", done = false, current = true)), recovered.shownParts().tabs)
        assertEquals(expectedQuestion, recovered.shownParts().heading)
        assertEquals(expectedChoices, recovered.choices.map { it.label })
        assertEquals("1", recovered.selected)
        val recNotes = CardFormat.optionNotes(rebuilt, recovered.choices)
        assertTrue(recNotes.getValue("1").contains("148 expired scratch folders"))
        assertTrue(recNotes.getValue("4").contains("next scheduled nightly job."))
    }
}
