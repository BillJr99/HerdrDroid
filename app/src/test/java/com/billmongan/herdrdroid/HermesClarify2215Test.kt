package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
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
 * 2.2.15 (the user, 2026-12-04: "Hermes has a question it won't let me answer in herdrdroid the button does nothing and
 * I can't hit down arrow with any effect in terminal view"). Real probe captures of Hermes's classic clarify panel
 * (captures/hd2215-submit/hermes, local paths and names replaced with ones of the same length): a short question,
 * and one as long as the user's, whose title Hermes cuts on the composer rule with "..." instead of the rule's last "─".
 * The probe showed at the keyboard: Down moves the highlight, Enter locks it ("? Clarify: ... → <answer>"); Enter on
 * Other opens "✎ ❯ type your answer here and press Enter", where typed text and Enter answer.
 */
@RunWith(AndroidJUnit4::class)
class HermesClarify2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun capture(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215-submit/hermes/$name.ansi")).readText()

    private fun card(name: String) =
        detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(capture(name))), blocked = false, agent = "hermes")

    /** The cause: the long title's rule kept its spinner and running time in the check, so every answer was refused. */
    @Test fun theLongTitlesRuleAndFooterTickWithoutChangingTheCheck() {
        for ((a, b) in listOf("long-1" to "long-2", "long-1" to "long-3", "fruit-1" to "fruit-3",
                "long-other-editor" to "long-other-editor-2")) {
            val guard = cardGuardScreen(capture(a), card(a), "hermes")
            assertTrue("$a guard holds on $b", cardGuardScreenMatches(capture(b), guard, "hermes"))
        }
        // A real change still refuses: the moved highlight, and text typed on the answer line.
        assertFalse(cardGuardScreenMatches(capture("long-after-down"), cardGuardScreen(capture("long-1"), card("long-1"), "hermes"), "hermes"))
        assertFalse(cardGuardScreenMatches(capture("long-other-typed"),
            cardGuardScreen(capture("long-other-editor"), card("long-other-editor"), "hermes"), "hermes"))
    }

    @Test fun cardKeysAreArrowsToTheOptionThenEnter() {
        val long = checkNotNull(card("long-1"))
        assertEquals(listOf("Anna captures the protected rollback copy himself at cutover and posts a credential-free manifest as the receipt (Recommended)",
            "Claude captures it under a reviewed one-time policy exception", "Skip the rollback copy entirely", "Other"), long.choices.map { it.label })
        assertEquals(listOf("enter"), menuKeys(long, long.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(long, long.choices[1]))
        assertEquals(listOf("down", "down", "down", "enter"), menuKeys(long, long.choices[3]))
        // From the highlight the card was read with, never a digit.
        val moved = checkNotNull(card("long-after-down"))
        assertEquals("2", moved.selected)
        assertEquals(listOf("up", "enter"), menuKeys(moved, moved.choices[0]))
        assertEquals(listOf("down", "down", "enter"), menuKeys(moved, moved.choices[3]))
        // The tenth option's digit is "0": it is the tenth row, below the ninth.
        val ten = long.copy(choices = (1..10).map { com.billmongan.herdrdroid.herdr.Choice("o$it", "${it % 10}", pressEnter = false) }, selected = "9")
        assertEquals(listOf("down", "enter"), menuKeys(ten, ten.choices[9]))
        // Other's answer line is a typed card, with no option keys.
        val editor = checkNotNull(card("long-other-editor"))
        assertTrue(editor.hermesTypedClarify)
        assertTrue(editor.choices.isEmpty())
        assertNull(card("long-after-enter"))
        assertNull(card("long-other-after"))
    }

    /** The user's case: the long question, its rule ticking between the card's read and the check on the computer. */
    @Test fun aLongQuestionsCardSendsArrowsAndEnterOnceAndTheDialogCloses() = fixture("long-1") {
        status(Status.DONE)
        readSelectedPane()
        val prompt = displayed()
        assertTrue(prompt.hermesClarify)
        beforeCheck = { ansiOverride = capture("long-2") }
        afterKeys = { keys -> if (keys == "down enter") capture("long-after-enter") else null }
        answer(prompt, index = 1)
        assertEquals(listOf("down enter"), sent)
        assertEquals(0, cardChecksRefused)
        ansiOverride = null
        assertNull("the dialog closed", detectPrompt(stripUntrustedAnsi(frame), blocked = false, agent = "hermes"))
    }

    @Test fun aShortQuestionsCardSendsArrowsAndEnter() = fixture("fruit-1") {
        status(Status.WORKING)
        readSelectedPane()
        val prompt = displayed()
        beforeCheck = { ansiOverride = capture("fruit-3") }
        afterKeys = { keys -> if (keys == "down down enter") capture("fruit-after-enter") else null }
        answer(prompt, index = 2)
        assertEquals(listOf("down down enter"), sent)
        assertEquals(0, cardChecksRefused)
    }

    /** Other: arrows and Enter open the answer line, the card shows it, then the typed answer and Enter go. */
    @Test fun otherOpensTheAnswerLineThenTheTypedAnswerGoesWithEnter() = fixture("long-other-before") {
        status(Status.DONE)
        readSelectedPane()
        val prompt = displayed()
        val other = prompt.choices.indexOfFirst { it.label == "Other" }
        afterKeys = { keys -> if (keys == "down down down enter") capture("long-other-editor") else null }
        answer(prompt, index = other)
        assertEquals(listOf("down down down enter"), sent)
        readSelectedPane()
        val typed = displayed()
        assertTrue("the card shows the answer line", typed.hermesTypedClarify)
        val pane = checkNotNull(vm.pane("p1"))
        val route = vm.sendComposerText(pane, "Follow up", typed, vm.cardTarget("p1"), terminalView = false)
        assertEquals(AppViewModel.ComposerRoute.QUEUED, route)
        assertEquals("Follow up", vm.queued.single().text)
        assertEquals(listOf("down down down enter"), sent)
        assertFalse(vm.answerInFlight("p1"))
        beforeCheck = { ansiOverride = capture("long-other-editor-2") }
        afterTextFn = { capture("long-other-after") }
        vm.answerTyped(checkNotNull(vm.cardTarget("p1")), typed, null, "Anna does it", delivered = {})
        drainUntil { !vm.answerInFlight("p1") && sent.size > 1 }
        assertEquals(listOf("down down down enter", "text:Anna does it", "enter"), sent.take(3))
        assertEquals(0, cardChecksRefused)
    }

    /** Terminal view: Down reaches the pane while the clarify panel is open and its rule ticks. */
    @Test fun terminalDownReachesThePaneUnderAnOpenClarify() = fixture("long-1") {
        status(Status.DONE)
        val terminal = readTerminal()
        afterSend = capture("long-after-down")
        ansiOverride = capture("long-2")
        vm.sendTerminalKeys("p1", terminal, "down")
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("down"), sent)
        assertNotNull(vm.terminalFrame("p1"))
    }

    /**
     * The card's own key buttons on a card shown for reading (here the answer line with text typed on it, which the
     * app leaves to Terminal) did nothing for Hermes before; now they go to the pane as Terminal's keys, once, only
     * while the pane still shows that very dialog.
     */
    @Test fun aReviewCardsKeyButtonsReachThePane() = fixture("long-other-typed") {
        status(Status.DONE)
        readSelectedPane()
        val card = displayed()
        assertTrue(card.terminalReview && card.hermesClarify)
        assertTrue(com.billmongan.herdrdroid.herdr.cardKeysGoToTerminal(card, "enter"))
        assertFalse(com.billmongan.herdrdroid.herdr.cardKeysGoToTerminal(card, "ctrl+c"))
        afterSend = capture("long-other-after")
        // As the chat passes it: the occupant of the read that drew the card.
        vm.sendCardReviewKey("p1", card, "enter", checkNotNull(vm.paneTextTarget).pane)
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("enter"), sent)
    }

    @Test fun aReviewCardsKeyNeverGoesToAnotherDialog() = fixture("long-other-typed") {
        status(Status.DONE)
        readSelectedPane()
        val card = displayed()
        // The pane now shows another question: the key the card's button names is not sent there.
        frame = capture("fruit-1")
        vm.sendCardReviewKey("p1", card, "down")
        drainUntil { vm.sendNoticeFor("p1") != null }
        assertEquals("Couldn't send terminal input: wait for a verified read and try again.", vm.sendNoticeFor("p1"))
        assertTrue(sent.isEmpty())
    }

    // ---- Final review of 2.2.15 (agy findings 3 and 4) ----------------------------------------------------------------

    /** The review dialog closed before the key (answered at the computer): an idle pane gets no Enter. */
    @Test fun aReviewCardsKeyNeverGoesToAPaneWhoseDialogClosed() = fixture("long-other-typed") {
        status(Status.DONE)
        readSelectedPane()
        val card = displayed()
        frame = "hermes> All done.\n\n❯ \n"
        assertNull(detectPrompt(frame, blocked = false, agent = "hermes"))
        vm.sendCardReviewKey("p1", card, "enter", vm.pane("p1"))
        drainUntil { vm.sendNoticeFor("p1") != null }
        assertEquals("Couldn't send terminal input: wait for a verified read and try again.", vm.sendNoticeFor("p1"))
        assertTrue(sent.isEmpty())
    }

    /** A dialog only a waiting pane shows replaced the review dialog: it is not taken for "no dialog". */
    @Test fun aReviewCardsKeyNeverGoesToADialogSeenOnlyAsWaiting() {
        fun text(name: String) = sanitizeLivePaneText(stripUntrustedAnsi(capture(name)))
        val card = checkNotNull(card("long-other-typed"))
        val live = com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "hermes", Status.NEEDS_YOU, "", "/fixture", terminalId = "t1")
        val candidates = listOf(text("fruit-1"), "Allow this command?\n❯ 1. Yes\n  2. No\n", "Do you want to proceed?\n❯ 1. Yes\n  2. No\n")
        for (other in candidates) assertFalse(other, com.billmongan.herdrdroid.herdr.reviewKeyFits(card, live, live, other, null))
        // The seen-only-as-waiting case itself, whichever candidate is one.
        val blockedOnly = candidates.firstOrNull { detectPrompt(it, false, "hermes") == null && detectPrompt(it, true, "hermes") != null }
        if (blockedOnly != null) assertFalse(com.billmongan.herdrdroid.herdr.reviewKeyFits(card, live, live, blockedOnly, null))
        // An idle screen (no dialog at all) is not the review dialog either.
        assertFalse(com.billmongan.herdrdroid.herdr.reviewKeyFits(card, live, live, "hermes> All done.\n", null))
        // The very dialog, under the same occupant: fits; under another occupant: not.
        assertTrue(com.billmongan.herdrdroid.herdr.reviewKeyFits(card, live, live, text("long-other-typed"), null))
        assertFalse(com.billmongan.herdrdroid.herdr.reviewKeyFits(card, live.copy(terminalId = "t2"), live, text("long-other-typed"), null))
    }

    /** The key is bound to the occupant the card was drawn for. */
    @Test fun aReviewCardsKeyNeverGoesToAnotherOccupant() = fixture("long-other-typed") {
        status(Status.DONE)
        readSelectedPane()
        val card = displayed()
        val drawnFor = checkNotNull(vm.pane("p1")).copy(terminalId = "an-earlier-terminal")
        vm.sendCardReviewKey("p1", card, "enter", drawnFor)
        drainUntil { vm.sendNoticeFor("p1") != null }
        assertEquals("Couldn't send terminal input: wait for a verified read and try again.", vm.sendNoticeFor("p1"))
        assertTrue(sent.isEmpty())
    }

    /** Questions view: a card shown for reading opens its pane for its keys (no false "could not be verified"). */
    @Test fun theQuestionsViewOpensThePaneForReviewKeys() {
        val card = checkNotNull(card("long-other-typed"))
        assertTrue(card.terminalReview)
        assertEquals(com.billmongan.herdrdroid.ui.QuestionsKeyRoute.OPEN_PANE, com.billmongan.herdrdroid.ui.questionsKeyRoute(card, "enter"))
        assertEquals(com.billmongan.herdrdroid.ui.QuestionsKeyRoute.OPEN_PANE, com.billmongan.herdrdroid.ui.questionsKeyRoute(card, "down"))
        assertEquals(com.billmongan.herdrdroid.ui.QuestionsKeyRoute.ANSWER, com.billmongan.herdrdroid.ui.questionsKeyRoute(card, "ctrl+c"))
    }

    private fun fixture(name: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("hermes", capture(name))
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
