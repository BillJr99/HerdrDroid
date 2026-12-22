package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.32: question boxes that newer versions of two agents draw, from live captures of made-up questions: Oh My Pi 19.6.1
 * (checkbox lists, and a wrapped question once it is answered) and Muse Code 1.5.1 (its question dialog and review).
 */
class NewAskBoxes2232Test {
    private fun raw(name: String) = checkNotNull(javaClass.getResource("/captures/hd2232-render/$name.ansi")).readText()
    private fun card(name: String, blocked: Boolean = true) = detectPrompt(raw(name), blocked, name.substringBefore('/'))
    private fun labels(p: Prompt?) = p?.choices.orEmpty().map { it.label }
    private val snack = "Which snack should the sample picnic have, given that the made-up guests like both sweet and salty things"

    @Test fun ohMyPiShowsTheQuestionAfterAWrappedAnsweredOne() {
        for (blocked in listOf(true, false)) {
            val p = card("omp/two-q2", blocked)
            assertNotNull(p)
            assertEquals("Which games should we bring?", p!!.question)
            assertEquals(listOf("[ ] Chess", "[ ] Cards", "[ ] Kites", "[ ] Other: type your own"), labels(p).take(4))
            assertTrue(p.multi)
            assertEquals("1", p.selected)
            assertEquals("$snack and nobody minds waiting?", p.ompAsk!!.questions[0].substringAfter("1. "))
            assertEquals(listOf("down", "space"), menuKeys(p, p.choices[1]))
        }
    }

    @Test fun ohMyPiTicksKeepTheirPlacesAndCanBeSubmitted() {
        val ticked = card("omp/two-q2-ticked")!!
        assertEquals("[x] Chess", ticked.choices[0].label)
        assertEquals(OmpAsk.SUBMIT, ticked.choices.last { it.keys != "esc" }.keys)
        val onSubmit = card("omp/two-submit")!!
        assertTrue(onSubmit.ompAsk!!.onSubmit)
        assertTrue("the ticked list and its folded row are the same answers", OmpAsk.sameAnswers(ticked.ompAsk!!, onSubmit.ompAsk!!))
        val more = card("omp/two-submit-typed")!!.ompAsk!!
        assertEquals("Chess\nOther: Marbles", more.answers[1])
        assertEquals(listOf(0, 3), more.picksAt[1])
        assertFalse("one more tick is another answer", OmpAsk.sameAnswers(ticked.ompAsk!!, more))
        assertFalse("typed text is submitted in the terminal", more.verifiable)
    }

    @Test fun ohMyPiReadsATypedAnswerBackFromACheckboxRow() {
        val open = card("omp/two-q2-other-open")!!
        assertTrue(OmpAsk.isFreeOther(open.choices[3].label))
        assertTrue(isTypedAnswerChoice(open.choices[3].label))
        val typed = card("omp/two-q2-other-typed")!!
        assertTrue(OmpAsk.holds(typed.ompAsk!!, 3, "Other: Marbles"))
        assertFalse(OmpAsk.holds(typed.ompAsk!!, 3, "Other: Marble"))
        assertFalse(OmpAsk.holds(open.ompAsk!!, 3, "Other: Marbles"))
    }

    @Test fun museQuestionIsACard() {
        for (blocked in listOf(true, false)) {
            val p = card("muse/two-q1", blocked)!!
            assertEquals("$snack?", p.question)
            assertEquals(listOf("Apples (Recommended)", "Pretzels", "Popcorn", "None of the above", "Tell Muse what to do instead"), labels(p))
            assertEquals("Crisp and easy to pack", p.choices[0].description)
            assertEquals("1", p.selected)
            assertFalse(p.multi)
            assertEquals(listOf("down", "down", "enter"), menuKeys(p, p.choices[2]))
            assertTrue("Enter waits for the row to be highlighted", p.movesThenConfirms)
        }
        val down = card("muse/two-q1-down")!!
        assertEquals("2", down.selected)
        assertTrue(chosenRowFocused(card("muse/two-q1")!!, down, down.choices[1]))
        assertNotNull(extraScreenNeedsYouReason(raw("muse/two-q1"), "muse"))
    }

    @Test fun museCheckboxesToggleAndSubmit() {
        val p = card("muse/two-q2")!!
        assertEquals("Which games should we bring?", p.question)
        assertEquals(listOf("[ ] Cards (Recommended)", "[ ] Chess", "[ ] Kites", "[ ] None of the above", "Submit answer", "Tell Muse what to do instead"), labels(p))
        assertTrue(p.multi)
        assertEquals(listOf("down", "space"), menuKeys(p, p.choices[1]))
        assertEquals(List(4) { "down" } + "enter", menuKeys(p, p.choices[4]))
        assertEquals("[x] Cards (Recommended)", card("muse/two-q2-ticked")!!.choices[0].label)
        assertEquals("5", card("muse/two-q2-submit-row")!!.selected)
    }

    @Test fun museInANarrowPaneKeepsLabelsApartFromDescriptions() {
        val p = card("muse/narrow-q1")!!
        assertEquals("Pretzels with a long name that needs two rows", p.choices[1].label)
        assertEquals("Salty and crunchy", p.choices[1].description)
        assertEquals("the read before an answer has no colours", p.choices, detectPrompt(stripAnsi(raw("muse/narrow-q1")), true, "muse")!!.choices)
        assertEquals("Crisp and easy to pack for a long walk in the park", p.choices[0].description)
        assertEquals("5", card("muse/narrow-q2-submit")!!.selected)
        assertEquals(listOf("Snack: Apples", "Games: Chess", "Submit answers", "Interrupt turn"), labels(card("muse/narrow-review")))
    }

    /** At 40 columns the first word of the description has no room after Muse's own two rows either. */
    @Test fun musesOwnRowsNeverTakeTheirDescriptionIntoTheLabel() {
        val rule = "─".repeat(40)
        val screen = "◆ Request user input Lamp\n\n  Which lamp?\n\n  ⟩ 1. [ ] None of the above\n           Optionally, add details\n" +
            "    2. Tell Muse what to do instead\n       Type a direct instruction\n\n  Enter to toggle · Submit row to continue\n" +
            "  · ↑/↓ to move · Esc to interrupt\n\n$rule\n❯\n$rule"
        assertEquals(listOf("[ ] None of the above", "Tell Muse what to do instead"), detectMuseAsk(screen)!!.choices.map { it.label })
    }

    @Test fun museReviewAndOpenNote() {
        val review = card("muse/two-review")!!
        assertEquals(listOf("Snack: Pretzels", "Games: Kites", "Submit answers", "Interrupt turn"), labels(review))
        assertEquals(listOf("enter"), menuKeys(review, review.choices[2]))
        // A note being typed takes the keys: its rows show, with no buttons.
        val note = card("muse/two-q2-note")!!
        assertTrue(note.choices.isEmpty())
        assertTrue(note.region!!.any { "Kites" in it })
    }

    @Test fun theDialogsRowsGuardTheAnswerWhateverTicksOverIt() {
        for (n in listOf("muse/two-q1", "muse/two-q2", "muse/two-review", "muse/narrow-q1", "muse/narrow-q2", "omp/two-q2")) assertNotNull(n, cardRegion(raw(n), card(n)!!))
    }

    @Test fun anAnsweredOrQuotedMuseQuestionIsNoCard() {
        val live = raw("muse/two-q1")
        val rows = live.lines()
        val rule = rows.indexOfFirst { "────" in stripAnsi(it) }
        val after = (rows.take(rule) + listOf("◆ You chose Pretzels.", "") + rows.drop(rule)).joinToString("\n")
        assertNull(detectMuseAsk(stripAnsi(after)))
        assertNull(detectMuseAsk("  Which one?\n\n    1. Red\n    2. Blue\n\n❯"))
    }
}

/** 2.2.32: a question the app can't read always offers the terminal's keys beside its text. */
class UnreadKeys2232Test {
    private fun state(screen: String, agent: String, card: Prompt?, waits: Boolean): QuestionState {
        val reads = QuestionReads()
        return (1..10).map { reads.onRead("p", screen, agent, card, confirmed = true, waits = waits) }.last()
    }

    @Test fun anOpenCodeFormWithoutButtonsOffersTheKeys() {
        val review = Prompt("Which color do you prefer?", emptyList(), terminalReview = true, openCodeForm = true)
        val screen = "  ┃  Questions\n  ┃\n  ┃  Which color do you prefer?\n  ┃\n  ┃  1. Red\n  ┃  2. Green\n  ┃\n  ┃  ↑↓ select  enter submit  esc dismiss"
        assertEquals(QuestionState.FAILED, state(screen, "opencode", review, waits = true))
        // Its own "Review answers" step with a tab still open keeps its tabs and no keys.
        val unanswered = Prompt("Review answers", emptyList(), openCodeForm = true, openCodeQuestionFrame = "x")
        assertEquals(QuestionState.READ, state(screen, "opencode", unanswered, waits = true))
    }

    @Test fun aMenuOnAWorkingPaneOffersTheKeys() {
        val menu = "  Which one next?\n\n  › 1. The first\n    2. The second\n\n  enter to submit answer | tab to add\n  notes | esc to interrupt"
        assertTrue(showsOpenMenu(menu, "codex"))
        assertEquals(QuestionState.FAILED, state(menu, "codex", null, waits = false))
    }

    @Test fun questionsWithoutKeyHintsAreFoundByTheirOwnBox() {
        assertTrue(showsOpenMenu("╭─ Ask · 0 of 1 answered ───╮\n│ Which one? │\n│   ☐ A new kind of row │\n│   Submit      │\n╰──╯\n  A notice", "omp"))
        assertTrue(showsOpenMenu("Do you want to use this API key?\n  Yes\n❯ No (recommended)", "claude"))
        assertTrue(showsOpenMenu(" Run this?\n → Yes\n   No\n ↑↓ navigate  enter select\n escape cancel\n────\n~/sample", "pi"))
    }

    @Test fun outputAndAQueuedMessageAreNoMenu() {
        val quoted = "• The menu says:\n  1. First\n  2. Second\n  Enter to select · Esc to cancel\n\n❯ \n  ⏵⏵ auto mode on"
        assertFalse(showsOpenMenu(quoted, "claude"))
        assertFalse(showsOpenMenu("• Working (28s • esc to interrupt)\n\n› Ask for a change\n\n  ? for shortcuts", "codex"))
        assertFalse(showsOpenMenu("1. First\n2. Second\nAll done.", "pi"))
    }
}
