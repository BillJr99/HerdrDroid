package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlinx.coroutines.runBlocking

/**
 * 2.3.8 (hd238-answer-note): a free note beside a picked option, through the dialog's own note
 * affordance. Scope is claude (`n`), codex (Tab) and muse (Tab); grok and junie reasons go with a
 * rejection and stay as they are. Every screen here is simulated from the captured shapes.
 */
@RunWith(AndroidJUnit4::class)
class AnswerNote238Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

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
                "tab" -> musePretzels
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
                "n" -> claudeFocused()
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

    @Test fun debugClaudeFrames() {
        fixture("claude", claudeOpen) { f ->
            val c = card("claude", f.frame)
            val choice = c.choices[1]
            val frames = mutableListOf<String>()
            f.frame = claudeFocused()
            val h = f.vm.javaClass.getDeclaredField("herdr").apply { isAccessible = true }.get(f.vm)
                as com.billmongan.herdrdroid.herdr.Herdr
            val t = checkNotNull(f.vm.paneTextTarget)
            val live = runBlocking { t.freshAnswerGuarded(h, c, fits = { _, _ -> true }) }
            assertTrue(
                "live=${live?.first?.let { "codex=${it.codexQuestion} claude=${it.claudeAsk} muse=${it.museAsk} sel=${it.selected}" }}",
                live != null && !live.first.codexQuestion && live.first.claudeAsk,
            )
            f.frame = claudeOpen
            f.afterKeys = { keys -> frames.add(keys); when (keys) {
                "down" -> claudeFocused()
                "n" -> claudeFocused()
                "enter" -> "❯ "
                else -> null
            } }
            f.afterTextFn = { claudeNotes(it) }
            f.vm.answerNote(f.vm.paneTextTarget, c, choice, "a tiger") {}
            drain { !f.vm.answerInFlight("p1") }
            assertEquals("frames=$frames sent=${f.sent}", listOf("down", "n", "enter"), frames)
        }
    }
}
