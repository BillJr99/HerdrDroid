package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.ui.PromptCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.8 (hd238-answer-note): a free note beside a picked option, through the dialog's own note
 * affordance. Scope is claude (`n`), codex (Tab) and muse (Tab); grok and junie reasons go with a
 * rejection and stay as they are. Every screen here is simulated from the captured shapes.
 */
@RunWith(AndroidJUnit4::class)
class AnswerNote238Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = androidx.compose.ui.test.junit4.createComposeRule()

    private val codexOpen = listOf(
        "Question 1/1 (1 unanswered)",
        "Which color do you prefer?",
        "",
        "  › 1. Red",
        "    2. Green",
        "    3. Blue",
        "",
        "  tab to add notes | enter to submit answer | esc to interrupt",
    ).joinToString("\n")

    private val codexGreen = codexOpen.replace("  › 1. Red\n    2. Green", "    1. Red\n  › 2. Green")

    private val codexNotesOpen = listOf(
        "Question 1/1 (1 unanswered)",
        "Which color do you prefer?",
        "",
        "    1. Red",
        "  › 2. Green",
        "    3. Blue",
        "",
        "  › Add notes",
        "",
        "  tab or esc to clear notes | enter to submit answer",
    ).joinToString("\n")

    private val museOpen = listOf(
        "  ◆ Request user input Sample - running (1s)",
        "",
        "    Which snack should we bring?",
        "",
        "    ⟩ 1. Apples",
        "    2. Pretzels",
        "",
        "    1 of 2",
        "    Enter to select · ↑/↓ to move · ←/→ to switch question · Tab for an optional note · Esc to interrupt",
    ).joinToString("\n")

    private val musePretzels = museOpen.replace("    ⟩ 1. Apples\n    2. Pretzels", "    1. Apples\n    ⟩ 2. Pretzels")

    /** A different question with the same option keys: H1's takeover case. */
    private val codexOther = listOf(
        "Question 1/1 (1 unanswered)",
        "Which animal do you prefer?",
        "",
        "  › 1. Red",
        "    2. Green",
        "    3. Blue",
        "",
        "  tab to add notes | enter to submit answer | esc to interrupt",
    ).joinToString("\n")
    private val museOther = museOpen.replace("Which snack should we bring?", "Which game should we bring?")
    private fun claudeOther() = claudeOpen.replace("Which neutral sample layout should we use?", "Which other layout do you want?")

    private fun museTyped(text: String) =
        musePretzels.replace("    ⟩ 2. Pretzels", "    ⟩ 2. Pretzels\n      Note (optional): $text")

    private val claudeOpen = checkNotNull(javaClass.getResource(
        "/screens/claude/captured-2.1.332-preview/screen.ansi")).readText()

    private fun claudeFocused() =
        claudeOpen.replace("❯ 1. Wide", "  1. Wide").replace("  2. Tall", "❯ 2. Tall")

    private fun claudeNotes(text: String) =
        claudeFocused().replace("Notes: press n to add notes", "Notes: $text")

    private fun card(agent: String, screen: String) =
        checkNotNull(detectPrompt(screen, blocked = true, agent = agent)) { "$agent card" }

    private fun drain(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            if (done()) return
            Thread.sleep(1)
        } while (System.nanoTime() < deadline)
        throw AssertionError("answer handler did not finish")
    }

    private fun fixture(agent: String, frame: String, body: (SuccessiveCardAnswerTest.Fixture) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.foreground(true)
            f.status(com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            body(f)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun eachDialogShowsItsOwnNoteAffordance() {
        val codex = card("codex", codexOpen)
        assertTrue("codex hint", codex.noteWithChoice)
        assertEquals(listOf("1", "2", "3"), codex.choices.map { it.keys })
        assertNull("no note yet", codex.noteText)

        val muse = card("muse", museOpen)
        assertTrue("muse hint", muse.noteWithChoice)
        assertEquals(listOf("Apples", "Pretzels"), muse.choices.map { it.label })

        val claude = card("claude", claudeOpen)
        assertTrue("claude hint", claude.noteWithChoice)
        assertTrue("claude choices", claude.choices.size >= 2)
        val focused = card("claude", claudeFocused())
        assertTrue(
            "focused codex=${focused.codexQuestion} claude=${focused.claudeAsk} muse=${focused.museAsk} " +
                "sel=${focused.selected} keys=${focused.choices.map { it.keys}} note=${focused.noteText}",
            !focused.codexQuestion && focused.claudeAsk && focused.selected == "2",
        )
    }

    @Test fun ignoredTabNeverTypesIntoTheNumberedMenu() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            f.afterKeys = { codexGreen }
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], "1", {}) {}
            drain { !f.vm.answerInFlight("p1") }
            assertEquals(listOf("down", "tab"), f.sent)
        }
    }

    @Test fun codexTypesTheNoteOntoThePickedOptionAndSubmits() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            val choice = c.choices[1]
            f.afterKeys = { keys -> when (keys) {
                "down" -> codexGreen
                "tab" -> codexNotesOpen
                "enter" -> "• Questions 1/1 answered\n  • Which color do you prefer?\n    answer: Green\n\n❯ "
                else -> null
            } }
            f.afterTextFn = { codexNotesOpen.replace("› Add notes", "› $it") }
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, choice, "a tiger", { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("sent=${f.sent} said=$said", listOf("down", "tab", "text:a tiger", "enter"), f.sent)
            assertTrue("delivered", delivered)
            assertNull("nothing refused", said)
        }
    }

    @Test fun codexKeepsDigitsQuotesAndComparisonsInTheNote() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            val words = "2x \"quoted\" and 3 > 2"
            f.afterKeys = { keys -> when (keys) {
                "down" -> codexGreen
                "tab" -> codexNotesOpen
                else -> null
            } }
            f.afterTextFn = { codexNotesOpen.replace("› Add notes", "› $it") }
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], words, { said = it }) {}
            drain { !f.vm.answerInFlight("p1") }
            assertTrue("sent=${f.sent} said=$said", f.sent.any { it == "text:$words" })
        }
    }

    @Test fun museTypesTheNoteAndSubmits() {
        fixture("muse", museOpen) { f ->
            val c = card("muse", f.frame)
            val choice = c.choices[1]
            f.afterKeys = { keys -> when (keys) {
                "down" -> musePretzels
                "tab" -> museTyped("")
                "enter" -> "❯ "
                else -> null
            } }
            f.afterTextFn = { museTyped(it) }
            var delivered = false
            f.vm.answerNote(f.vm.paneTextTarget, c, choice, "a tiger") { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("sent=${f.sent}", listOf("down", "tab", "text:a tiger", "enter"), f.sent)
            assertTrue(delivered)
        }
    }

    @Test fun claudeTypesTheNoteAndSubmits() {
        fixture("claude", claudeOpen) { f ->
            val c = card("claude", f.frame)
            val choice = c.choices[1]
            f.afterKeys = { keys -> when (keys) {
                "down" -> claudeFocused()
                "n" -> claudeNotes("")
                "enter" -> "● Answered Claude's questions:\n  ⎿  · ${c.question} → Tall\n\n❯ "
                else -> null
            } }
            f.afterTextFn = { claudeNotes(it) }
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, choice, "a tiger", { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("codex=${c.codexQuestion} muse=${c.museAsk} claude=${c.claudeAsk} sent=${f.sent} said=$said",
                listOf("down", "n", "text:a tiger", "enter"), f.sent)
            assertTrue(delivered)
        }
    }

    @Test fun nothingIsSubmittedWhenTheDialogGoesAwayMidway() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            f.afterKeys = { keys -> when (keys) {
                "down" -> codexGreen
                "tab" -> "● Something else entirely.\n\n❯ "
                else -> null
            } }
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], "a tiger", { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertFalse("no submit", delivered)
            assertFalse("no Enter", f.sent.any { it == "enter" })
            assertNotNull("it says why", said)
        }
    }

    @Test fun aNoteTooLongForTheDialogIsRefusedBeforeAnyKey() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            val tooLong = "x".repeat(c.noteMax.coerceAtLeast(1) + 1)
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], tooLong, { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertFalse(delivered)
            assertTrue(f.sent.isEmpty())
            assertNotNull(said)
        }
    }

    @Test fun codexStopsWhenAnotherQuestionTakesOverAfterTheMove() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            f.afterKeys = { keys -> when (keys) { "down" -> codexOther; else -> null } }
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], "a tiger", { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("sent=${f.sent} said=$said", listOf("down"), f.sent)
            assertFalse(delivered)
            assertNotNull(said)
        }
    }

    @Test fun codexTypesNoNoteWhenAnotherQuestionTakesOverAfterTheText() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            f.afterKeys = { keys -> when (keys) {
                "down" -> codexGreen
                "tab" -> codexNotesOpen
                else -> null
            } }
            f.afterTextFn = { codexOther }
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], "a tiger", { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("sent=${f.sent} said=$said", listOf("down", "tab", "text:a tiger"), f.sent)
            assertFalse(delivered)
            assertNotNull(said)
        }
    }

    @Test fun claudeTypesNoNoteWhenAnotherQuestionTakesOverAfterTheText() {
        fixture("claude", claudeOpen) { f ->
            val c = card("claude", f.frame)
            f.afterKeys = { keys -> when (keys) {
                "down" -> claudeFocused()
                "n" -> claudeNotes("")
                else -> null
            } }
            f.afterTextFn = { claudeOther() }
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], "a tiger", { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("sent=${f.sent} said=$said", listOf("down", "n", "text:a tiger"), f.sent)
            assertFalse(delivered)
            assertNotNull(said)
        }
    }

    @Test fun theNoteFieldPicksAnotherOptionAndSendsIt() {
        val p = card("codex", codexOpen)
        val got = mutableListOf<Pair<Choice, String>>()
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptCard(p, "Codex", noteChoice = p.choices[0], noteDraft = { "a tiger" },
                    onNoteDraft = { _, _ -> }, onSendNote = { c -> got += c to "a tiger" },
                    onChoice = {}, onKey = {}, onTypeAnswer = {})
            }
        }
        rule.onNodeWithTag("question-add-note").performScrollTo().performClick()
        rule.onNodeWithTag("question-note-option-2").performScrollTo().performClick()
        rule.onNodeWithTag("question-note-send").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf(p.choices[1] to "a tiger"), got) }
    }

    @Test fun museTypesNoNoteWhenAnotherQuestionTakesOverAfterTheText() {
        fixture("muse", museOpen) { f ->
            val c = card("muse", f.frame)
            f.afterKeys = { keys -> when (keys) {
                "down" -> musePretzels
                "tab" -> museTyped("")
                else -> null
            } }
            f.afterTextFn = { museOther }
            var delivered = false
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], "a tiger", { said = it }) { delivered = true }
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("sent=${f.sent} said=$said", listOf("down", "tab", "text:a tiger"), f.sent)
            assertFalse(delivered)
            assertNotNull(said)
        }
    }

    @Test fun theRecordedAnswerNamesThePickedOptionAndTheNote() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame)
            val choice = c.choices[1]
            f.afterKeys = { keys -> when (keys) {
                "down" -> codexGreen
                "tab" -> codexNotesOpen
                "enter" -> "• Questions 1/1 answered\n  • Which color do you prefer?\n    answer: Green\n\n❯ "
                else -> null
            } }
            f.afterTextFn = { codexNotesOpen.replace("› Add notes", "› $it") }
            f.vm.answerNote(f.vm.paneTextTarget, c, choice, "a tiger") {}
            drain { !f.vm.answerInFlight("p1") }
            val answers = checkNotNull(f.vm.loadedQuestions("fixture", "p1")).flatMap { it.parts }.mapNotNull { it.answer }
            assertTrue("answers=$answers", answers.any { "Green" in it && "a tiger" in it })
        }
    }

    @Test fun aDialogWithNoNoteSaysSoInsteadOfReturningSilently() {
        fixture("codex", codexOpen) { f ->
            val c = card("codex", f.frame).copy(noteWithChoice = false)
            var said: String? = null
            f.vm.answerNote(f.vm.paneTextTarget, c, c.choices[1], "a tiger", { said = it }) {}
            drain { !f.vm.answerInFlight("p1") }
            assertNotNull("no feedback for a dialog with no note", said)
            assertTrue(f.sent.isEmpty())
        }
    }
}
