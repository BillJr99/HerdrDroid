package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeQuestionLane32212Test {
    private fun screen(agent: String, group: String, name: String): String =
        checkNotNull(javaClass.getResource("/screens/$agent/captured-$group/$name")).readText()

    private fun openCode(name: String) = screen("opencode", "2.3.2-dialogs", name)

    @Test fun wideGettingStartedSidebarDoesNotHidePermissionsOrQuestions() {
        val raw = openCode("perm-134.ansi")
        assertTrue(stripAnsi(raw).contains("Getting started"))
        for (name in listOf("perm-134.ansi", "perm-60.ansi", "perm-reject-sel-60x21.ansi")) {
            val p = checkNotNull(detectPrompt(openCode(name), false, "opencode"))
            assertTrue(name, p.openCodePermission && !p.terminalReview)
            assertEquals(name, listOf("Allow once", "Always allow", "Reject"), p.choices.map(Choice::label))
        }
        for (name in listOf("question-single-134.ansi", "question-single-60.ansi")) {
            val p = checkNotNull(detectPrompt(openCode(name), false, "opencode"))
            assertFalse(name, p.terminalReview)
            assertEquals(name, 3, p.choices.size)
        }
    }

    @Test fun openCodeUsesNativeFormKeysOnlyWhenTheTabAndFocusAreProven() {
        for (width in listOf(60, 134)) {
            val first = checkNotNull(detectPrompt(openCode("question-tab1-$width.ansi"), false, "opencode"))
            val second = checkNotNull(detectPrompt(openCode("question-tab2-$width.ansi"), false, "opencode"))
            assertEquals(listOf("Favorite color", "Favorite season", "Submit"), first.shownParts().tabs.map(QTab::title))
            assertEquals(listOf("down", "enter"), menuKeys(first, first.choices[1]))
            assertEquals(listOf("down", "enter"), menuKeys(second, second.choices[1]))
            assertTrue(second.multi)
            assertEquals(QuestionPills.Plan.Send(listOf("tab"), 0, 1),
                QuestionPills.plan("opencode", first, 1, "Favorite season", openCode("question-tab1-$width.ansi"), first))
            assertFalse(cardAnswerStillFits(first, second))
        }
        val submit = checkNotNull(detectPrompt(openCode("question-submit-60.ansi"), false, "opencode"))
        assertTrue(submit.shownParts().tabs.last().current)
        assertTrue("No answers yet: no submit action", submit.choices.isEmpty())
        val answered = openCode("question-submit-60.ansi").replace("(not answered)", "Example choice")
        val review = checkNotNull(detectPrompt(answered, false, "opencode"))
        assertEquals(listOf("enter"), menuKeys(review, review.choices.single()))

        val clipped = openCode("question-tab1-60x21.txt")
        val fallback = checkNotNull(detectPrompt(clipped, false, "opencode"))
        assertTrue(fallback.terminalReview)
        assertEquals(Status.NEEDS_YOU,
            markScreenNeedsYou(listOf(pane("opencode", Status.DONE)), mapOf("pane" to clipped)).single().status)
        assertTrue(checkNotNull(detectPrompt(stripAnsi(openCode("question-tab1-60.ansi")), false, "opencode")).terminalReview)
    }

    @Test fun shortOmpBoxDoesNotExposeAnIncompleteChoiceList() {
        val fixture = screen("omp", "19.1.1-ask", "ask2-q1-60x21.txt")
        val p = checkNotNull(detectPrompt(fixture, false, "omp"))
        assertTrue(p.terminalReview)
        assertTrue(p.choices.isEmpty())
        assertFalse(p.region.orEmpty().any { '█' in it || it.endsWith("│") })
        for (name in listOf("ask2-q1-60.txt", "ask2-q1-134.txt", "ask2-q2-60.txt", "ask2-q2-134.txt")) {
            val full = checkNotNull(detectPrompt(screen("omp", "19.1.1-ask", name), false, "omp"))
            assertFalse(name, full.terminalReview)
            assertEquals(name, listOf("1. Which fruit?", "2. Which drink?"), full.ompAsk?.questions)
            val expected = if ("q1" in name) listOf("Apple", "Pear", "Plum") else listOf("Tea", "Coffee", "Water")
            assertEquals(name, expected, full.choices.take(3).map { it.label.substringBefore(" - ").trim() })
            assertTrue(name, full.choices[3].label.startsWith("Other:"))
        }
    }

    @Test fun openCodeTabsWithOverlappingNamesKeepFocusAndShowCustomRow() {
        val viewport = openCode("question-tab1-60.ansi").replace("Favorite season", "Favorite")
        val p = checkNotNull(detectPrompt(viewport, false, "opencode"))
        assertFalse(p.terminalReview)
        assertEquals(listOf("Favorite color", "Favorite", "Submit"), p.shownParts().tabs.map(QTab::title))
        assertTrue(p.shownParts().tabs.first().current)
        assertEquals("A bold, warm hue associated with energy and passion.", p.choices.first().description)
        assertEquals("A calm, natural hue associated with growth and balance.", p.choices[1].description)
        assertTrue(p.shownParts().blocks.none { "A bold, warm hue" in it.text })
        val custom = p.choices.last()
        assertEquals("Type your own answer", custom.label)
        assertNotNull(blockedChoiceReason(custom))
        assertNull(menuKeys(p, custom))
    }

    @Test fun clippedOpenCodeFormIsDetectedWithStatusUnderTheFrame() {
        val viewport = openCode("question-tab1-60x21.txt").trimEnd() + "\n /work/demo  12K (6%)  ctrl+p commands"
        val p = checkNotNull(detectPrompt(viewport, false, "opencode"))
        assertTrue(p.terminalReview && p.openCodeForm)
        assertEquals(Status.NEEDS_YOU,
            markScreenNeedsYou(listOf(pane("opencode", Status.DONE)), mapOf("pane" to viewport)).single().status)
    }

    @Test fun ompScrollbarOrMissingSubmitKeepsTruncatedOptionsInTerminalReview() {
        val viewport = screen("omp", "19.1.1-ask", "ask2-q1-60x21.txt")
        for (partial in listOf(viewport.replace("█ │", "█│"), viewport.replace('█', ' '))) {
            val p = checkNotNull(detectPrompt(partial, false, "omp"))
            assertTrue(p.terminalReview)
            assertTrue(p.choices.isEmpty())
        }
    }

    @Test fun hermesNarrowTypingUsesTheLiveEditorEvenWhenStatusChromeDiffers() {
        val viewport = screen("hermes", "0.23.3-clarify", "clarify-free-60.txt")
        val altered = viewport.replace(Regex("(?m)^── [^\n]*❓ "), "── ❓ ")
            .replace(Regex("(?m)^ *☤[^\n]*$"), " ☤ Ready")
        val p = checkNotNull(detectPrompt(altered, false, "hermes"))
        assertTrue(p.hermesTypedClarify && !p.terminalReview)
        assertTrue(checkNotNull(screenWakeRegex("hermes")).let(::Regex)
            .containsMatchIn("  type your answer and press Enter  (45s)"))
        assertNull(hermesClassicClarify("$altered\n❯ another prompt"))
    }

    @Test fun hermesNarrowTypingKeepsOnlyTheQuestionInTheHeading() {
        val viewport = screen("hermes", "0.23.3-clarify", "clarify-free-60.txt")
        val card = checkNotNull(detectPrompt(viewport, false, "hermes"))
        assertTrue(card.hermesTypedClarify)
        assertEquals("What name should I give the test file?", card.question)
        assertEquals(listOf(card.question), card.region)
    }

    @Test fun hermesGivesEmptyTypingEditorsAnAnswerCardAndKeepsOtherAtBothWidths() {
        for (name in listOf("clarify-free-134.txt", "clarify-free-60.txt", "clarify-other-134.txt")) {
            val raw = screen("hermes", "0.23.3-clarify", name)
            val p = checkNotNull(detectPrompt(raw, false, "hermes"))
            assertTrue(name, p.hermesClarify && !p.terminalReview && cardAnswerStillFits(p, p))
            val edited = raw.replace("type your answer here and press Enter", "draft")
            assertFalse(name, cardAnswerStillFits(p, detectPrompt(edited, false, "hermes")))
        }
        for (name in listOf("clarify-134.txt", "clarify-60.txt", "clarify-60x21.txt")) {
            val p = checkNotNull(detectPrompt(screen("hermes", "0.23.3-clarify", name), false, "hermes"))
            assertEquals(name, 4, p.choices.size)
            assertEquals(name, "Other", p.choices.last().label)
            // 2.2.15: clarify rows are answered with arrows then Enter, as Hermes itself does.
            assertEquals(name, listOf("down", "down", "down", "enter"), menuKeys(p, p.choices.last()))
            assertTrue(name, p.choices.first().label.startsWith("Red:"))
        }
    }

    @Test fun piWorkingStatusIsPromotedOnlyForALiveNativeApproval() {
        val working = pane("pi", Status.WORKING)
        for (name in listOf("gate-134.txt", "gate-60.txt", "gate-60x21.txt")) {
            val raw = screen("pi", "1.6.0-gate", name)
            val waiting = markScreenNeedsYou(listOf(working), mapOf("pane" to raw)).single()
            assertEquals(name, Status.NEEDS_YOU, waiting.status)
            assertEquals(name, Status.WORKING, waiting.screenNeedsYouFrom)
            assertEquals(name, working, markScreenNeedsYou(listOf(working), mapOf("pane" to "$raw\nTurn finished")).single())
        }
    }

    @Test fun recoveredApprovalRequiresSameVisibleSuffixAndKeepsFullCommandIdentity() = runBlocking {
        val options = listOf("› 1. Yes, proceed (y)", "  2. No, and tell Codex what to do differently (esc)",
            "  Press enter to confirm or esc to cancel")
        fun history(tag: String) = listOf("  Would you like to run the following command?",
            "  \$ printf 'sample $tag' &&", "    printf 'last line'") + options
        val viewport = history("first").takeLast(4).joinToString("\n")
        suspend fun recovered(tag: String) = completeClippedDialog(viewport, true, "codex", null) {
            history(tag).joinToString("\n")
        }
        val first = checkNotNull(detectPrompt(recovered("first"), true, "codex"))
        val replacement = checkNotNull(detectPrompt(recovered("changed"), true, "codex"))
        assertFalse(first.historyReviewOnly)
        assertFalse(replacement.historyReviewOnly)
        assertFalse(cardAnswerStillFits(first, replacement))
        val rejected = completeClippedDialog(viewport, true, "codex", null) {
            history("first").joinToString("\n").replace("last line", "rotated line")
        }
        assertEquals(viewport, rejected)
    }

    private fun pane(agent: String, status: Status) =
        Pane("pane", "tab", "window", agent, status, "", "/work", terminalId = "terminal")
}
