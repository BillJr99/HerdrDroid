package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * 2.2.32 (the user, 2026-12-22: "It just told me the answer to the question wasn't sent and the question was still
 * there and to answer in terminal").
 *
 * One tap sends one set of keys: the app never presses Enter again by itself, and says when it can't tell.
 *
 * Real captures: reverify-2219/perm-before and perm-after2 are two reads of one Claude Code permission prompt;
 * only the tool row's dot differs, because Claude blinks it while it waits. hook-main and hook-main-down are one prompt
 * with the highlight on Yes and on No. scrolled-ask is a real tall prompt cut to a short screen. [question] is a real
 * Copilot question. SIMULATED: no capture holds two queued prompts, so the "next question" screens here are those same
 * captures with the command text changed, and a "twin" is the same capture again.
 */
@RunWith(AndroidJUnit4::class)
class SubmitReceipt2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(n: String) = checkNotNull(javaClass.getResource(n)) { n }.readText()
    private val dotOn = res("/reverify-2219/perm-before.visible.ansi")
    private val dotOff = res("/reverify-2219/perm-after2.visible.ansi")
    /** Simulated: the next queued prompt, with the same title and rows for another command. */
    private val nextQuestion = dotOff.replace("ls -1", "ls -2")
    /** Without its "always", a word the app asks about before it sends. */
    private val question = res("/captures/hd2215-tall/copilot/tall-134x47.visible.ansi").replace("always clean", "clean")
    private val tall = res("/screens/claude/derived-2.1.330-tall/scrolled-ask.txt")

    /** Simulated: helper rows under the prompt, as Claude draws them (hook-subagent-agent-list). */
    private fun helpers(screen: String, row: String) =
        screen.trimEnd() + "\r\n\r\n  ● main\r\n  ◯ general-purpose  Sample task   $row\r\n"

    private fun permission(frame: String = dotOn, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try { f.body() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun asking(body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("copilot", question)
        try { f.body() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.tapYes(): Prompt {
        readSelectedPane()
        val card = displayed()
        assertEquals("Yes", card.choices.first().label)
        answer(card)
        return card
    }

    /** Taps [label]; whether the app took it as delivered (what puts it in the history). */
    private fun SuccessiveCardAnswerTest.Fixture.delivers(label: String = "Yes"): Boolean {
        readSelectedPane()
        val card = displayed()
        val index = card.choices.indexOfFirst { it.label.startsWith(label) }
        var delivered = false
        vm.answerChoice("p1", card, card.choices[index], target = checkNotNull(vm.cardTarget("p1")), onDelivered = { delivered = true })
        // Not drainWithTime: it moves the clock 50 ms for each real one, which can use up the hold.
        drainUntil { !vm.answerInFlight("p1") }
        return delivered
    }

    private fun SuccessiveCardAnswerTest.Fixture.assertCannotTell() {
        assertTrue("${vm.notice}", "can't tell" in vm.notice.orEmpty())
        assertFalse("${vm.notice}", saysUnsent())
    }

    /** The hold stays at its full length: a tap three seconds later presses nothing. */
    private fun SuccessiveCardAnswerTest.Fixture.assertStillHeld() {
        val before = sent.toList()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        readSelectedPane()
        answer(displayed())
        assertEquals("${vm.notice}", before, sent)
    }

    /** Runs [step] at each pause between the receipt's reads, with its 1-based count. */
    private fun SuccessiveCardAnswerTest.Fixture.onPause(step: (Int) -> Unit) {
        var n = 0
        vm.submitReceiptPause = { step(++n) }
    }

    private fun SuccessiveCardAnswerTest.Fixture.saysUnsent() = "did not go through" in vm.notice.orEmpty()

    /** Taps [label] on the card, as the screen does, and waits until the app is done with the answer. */
    private fun SuccessiveCardAnswerTest.Fixture.tapCard(label: String): HeldAnswer? {
        readSelectedPane()
        val card = displayed()
        val choice = card.choices.first { it.label.startsWith(label) }
        vm.giveCardAnswer("p1", vm.pane("p1"), card, AnswerAct.Pick(choice), choice.label)
        drainUntil { !vm.answerInFlight("p1") && vm.heldAnswer("fixture", "p1")?.phase != AnswerPhase.SENDING }
        return vm.heldAnswer("fixture", "p1")
    }

    /** The app's own waits move the clock at once; [step] runs after each. */
    private fun SuccessiveCardAnswerTest.Fixture.waitsPass(step: () -> Unit = {}) {
        val pass: suspend (Long) -> Unit = { ms -> ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); step() }
        vm.submitReceiptPause = pass
        vm.heldAnswerPause = pass
    }

    // ---- one tap, one set of keys ----

    @Test fun aLostEnterOnAQuestionSendsNothingMore() = asking {
        var checks = 0
        beforeCheck = { checks++ }
        assertFalse(delivers("Rebuild nightly"))
        assertEquals("no Enter of the app's own", listOf("enter"), sent)
        assertEquals("nor a check for one", 1, checks)
        assertCannotTell()
    }

    @Test fun aLostEnterOnAPermissionSendsNothingMore() = permission {
        onPause { if (it == 2) frame = dotOff }
        assertFalse(delivers())
        assertEquals(listOf("enter"), sent)
        assertCannotTell()
        assertFalse("not sent to the terminal: ${vm.notice}", "erminal" in vm.notice.orEmpty())
        assertStillHeld()
    }

    /** 2.3.6 (the user: "Omp says the app can't tell if the answer went through"): omp drew the box on for many seconds. */
    @Test fun ompDrawingTheAnsweredBoxForTwentySecondsIsNoReasonToAsk() {
        val f = SuccessiveCardAnswerTest.Fixture("omp", res("/screens/omp/sim/question.ansi"))
        try { f.apply {
            val began = android.os.SystemClock.elapsedRealtime()
            waitsPass { if (android.os.SystemClock.elapsedRealtime() - began > 20_000) { frame = "Done.\n\n> "; status(Status.WORKING) } }
            readSelectedPane()
            val card = displayed()
            val choice = card.choices.first()
            vm.giveCardAnswer("p1", vm.pane("p1"), card, AnswerAct.Pick(choice), choice.label)
            drainUntil { !vm.answerInFlight("p1") && vm.heldAnswer("fixture", "p1")?.phase != AnswerPhase.SENDING }
            assertNull("${vm.heldAnswer("fixture", "p1")?.note}", vm.heldAnswer("fixture", "p1"))
            assertTrue("it waited", android.os.SystemClock.elapsedRealtime() - began > 20_000)
            assertEquals("one command, one Enter: $sent", 1, sent.sumOf { Regex("\\benter\\b").findAll(it).count() })
        } } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // ---- the note comes with the buttons ----

    @Test fun aTapLandsAsSoonAsTheCardShowsTheNote() = permission {
        var waits = 0
        val seen = mutableSetOf<Pair<AnswerPhase, String?>?>()
        waitsPass {
            waits++
            seen += vm.heldAnswer("fixture", "p1")?.let { it.phase to it.note }
        }
        val first = checkNotNull(tapCard("Yes"))
        assertEquals(listOf("enter"), sent)
        assertTrue("$waits", waits > 2)
        // While it waited the card's buttons were off and it said nothing yet.
        assertEquals(setOf(AnswerPhase.SENDING to null), seen)
        assertEquals(AnswerPhase.DROPPED, first.phase)
        assertTrue("${first.note}", "can't tell" in first.note.orEmpty() && "tap it again here" in first.note.orEmpty())
        afterKeys = { "Done." }
        assertNull("${vm.heldAnswer("fixture", "p1")?.note}", tapCard("Yes"))
        assertEquals("the second tap lands at once", listOf("enter", "enter"), sent)
    }

    @Test fun aSecondTapLandsWithTheHighlightAlreadyOnItsRow() = permission(res("/screens/claude/captured-2.1.329-hook/hook-main.ansi")) {
        waitsPass()
        afterKeys = { res("/screens/claude/captured-2.1.329-hook/hook-main-down.ansi") }
        assertNotNull(tapCard("No"))
        val before = sent.size
        afterKeys = { "Done." }
        assertNull("${vm.heldAnswer("fixture", "p1")?.note}", tapCard("No"))
        assertEquals("Enter alone, the row has the highlight", listOf("enter"), sent.drop(before))
    }

    @Test fun anotherQuestionDuringTheWaitIsAnswerableAtOnce() = permission {
        var waits = 0
        waitsPass { if (++waits == 4) { frame = nextQuestion; readsLater() } }
        assertNull("no note on the next question", tapCard("Yes"))
        assertEquals(listOf("enter"), sent)
        assertTrue("$waits", waits < 8)
        afterKeys = { "Done." }
        assertNull(tapCard("Yes"))
        assertEquals(listOf("enter", "enter"), sent)
    }

    /** What the pane's own read does when the next question comes up. */
    private fun SuccessiveCardAnswerTest.Fixture.readsLater() =
        vm.rememberCard("fixture", checkNotNull(vm.pane("p1")), shown(), frame)

    // ---- an answer that landed late takes its own note away ----

    /** The question closed: the agent works on and its screen shows no dialog, as the open pane's own reads see it. */
    private fun SuccessiveCardAnswerTest.Fixture.closes() {
        frame = "● Done.\n\n❯ "
        status(Status.WORKING)
        repeat(2) { readSelectedPane() }
    }

    @Test fun aLateCloseDuringTheWaitLeavesNoNoteAndKeepsTheHold() = permission {
        vm.submitReceiptPause = {}
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var waiting = false
        vm.heldAnswerPause = { waiting = true; gate.await() }
        readSelectedPane()
        val card = displayed()
        vm.giveCardAnswer("p1", vm.pane("p1"), card, AnswerAct.Pick(card.choices.first()), "Yes")
        drainUntil { waiting }
        closes()
        assertNull("${vm.heldAnswer("fixture", "p1")?.phase}", vm.heldAnswer("fixture", "p1"))
        gate.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("no note comes later", vm.heldAnswer("fixture", "p1"))
        frame = dotOn
        status(Status.NEEDS_YOU)
        assertStillHeld()
    }

    @Test fun aLateCloseTakesTheShownNoteAway() = permission {
        waitsPass()
        assertEquals(AnswerPhase.DROPPED, tapCard("Yes")?.phase)
        // A read in the middle of a redraw, while the agent still waits, and a blank one prove nothing.
        frame = "● Done.\n\n❯ "
        repeat(2) { readSelectedPane() }
        assertNotNull("one read without the question is not enough", vm.heldAnswer("fixture", "p1"))
        frame = ""
        status(Status.WORKING)
        repeat(2) { readSelectedPane() }
        assertNotNull("a blank read says nothing", vm.heldAnswer("fixture", "p1"))
        closes()
        assertNull(vm.heldAnswer("fixture", "p1")?.note)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun aLateCloseSeenFromAnotherPaneTakesTheNoteAway() = permission {
        waitsPass()
        assertEquals(AnswerPhase.DROPPED, tapCard("Yes")?.phase)
        status(Status.WORKING)
        val pane = checkNotNull(vm.pane("p1"))
        val now = android.os.SystemClock.elapsedRealtime()
        vm.onPaneText("fixture", pane, Occupant.of(pane), dotOn, now)
        assertNotNull("the question still shows", vm.heldAnswer("fixture", "p1"))
        vm.onPaneText("fixture", pane, Occupant.of(pane), "● Done.\n\n❯ ", now + 1)
        assertNull(vm.heldAnswer("fixture", "p1")?.note)
    }

    @Test fun aFirstReadThatShowsNothingIsNoProofOfADeliveredAnswer() = permission {
        afterKeys = { "" }
        onPause { frame = dotOn }
        assertFalse(delivers())
        assertEquals(listOf("enter"), sent)
        assertCannotTell()
    }

    /** Paid review, chat 7: a screen that is read but can't be checked (here a clipped dialog) proves nothing. */
    @Test fun aScreenThatCannotBeCheckedIsNoProofOfADeliveredAnswer() = permission {
        val clipped = listOf("     Final line of the option description.", "  3. Type something.", "─".repeat(32),
            "  4. Chat about this", "↑ 10 more lines", "Enter to select · Tab/Arrow keys to navigate · Esc to cancel").joinToString("\n")
        assertTrue(checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(clipped, true, "claude")).terminalReview)
        afterKeys = { clipped }
        assertFalse(delivers())
        assertEquals(listOf("enter"), sent)
        assertCannotTell()
    }

    /** Paid review, sending 7: the pane's own reads of the same question during the wait don't end it. */
    @Test fun theSameQuestionReadAgainDuringTheWaitKeepsTheNote() = permission {
        waitsPass { readsLater() }
        val first = checkNotNull(tapCard("Yes"))
        assertEquals(AnswerPhase.DROPPED, first.phase)
        assertTrue("${first.note}", "can't tell" in first.note.orEmpty())
        assertEquals(listOf("enter"), sent)
    }

    // ---- another question took its place: the first answer landed ----

    @Test fun theNextQuestionShowingAtTheSecondReadIsNotAnUnsentAnswer() = permission {
        assertNotEquals(dotOff, nextQuestion)
        onPause { if (it == 2) frame = nextQuestion }
        tapYes()
        assertEquals("the next question gets no key", listOf("enter"), sent)
        assertFalse("${vm.notice}", "can't tell" in vm.notice.orEmpty() || saysUnsent())
        repeat(2) { readSelectedPane() }
        val next = displayed()
        val text = next.shownParts().blocks.joinToString("\n") { it.text }
        assertTrue(text, "ls -2" in text)
        // Its own card, answerable at once.
        afterKeys = { "Done." }
        answer(next)
        assertEquals(listOf("enter", "enter"), sent)
    }

    @Test fun theNextQuestionShowingAtOnceIsNotAnUnsentAnswer() = permission {
        afterKeys = { nextQuestion }
        assertTrue(delivers())
        assertEquals(listOf("enter"), sent)
    }

    // ---- the same words still show: never "Sent", never "did not go through" ----

    @Test fun anIdenticalTwinIsNotCalledUnsent() = permission {
        // The first answer landed and a twin shows: the screen is the same to the last row.
        assertFalse(delivers())
        assertEquals("the twin gets no key", listOf("enter"), sent)
        assertCannotTell()
        assertStillHeld()
    }

    @Test fun aScreenThatMovedAndMovedBackIsNotCalledUnsent() = permission(helpers(dotOn, "Reading a.kt")) {
        afterKeys = { helpers(dotOn, "Running tests") }
        onPause { frame = helpers(dotOn, "Reading a.kt") }
        assertFalse(delivers())
        assertCannotTell()
    }

    @Test fun aNoThatNeverLandedIsNotRecordedBecauseAHelperMoved() {
        for (pause in 1..2) permission(helpers(dotOn, "Reading a.kt")) {
            onPause { if (it == pause) frame = helpers(dotOn, "Running tests") }
            assertFalse("pause $pause", delivers("No"))
            assertCannotTell()
        }
    }

    @Test fun anotherAgentInThePaneIsNoProofOfADeliveredAnswer() = permission {
        onPause { liveAgent = "codex"; terminal = "t2" }
        assertFalse(delivers())
        assertEquals(listOf("enter"), sent)
        assertCannotTell()
    }

    @Test fun aPromptWhoseTopIsOffScreenIsNotCalledUnsent() = permission(tall) {
        assertFalse(delivers())
        assertEquals("${vm.notice}", listOf("enter"), sent)
        assertCannotTell()
        assertStillHeld()
    }
}
