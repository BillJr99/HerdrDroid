package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.SubmitReceipt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText
import com.billmongan.herdrdroid.herdr.submitReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.32 (the user, 2026-12-22: "It just told me the answer to the question wasn't sent and the question was still
 * there and to answer in terminal").
 *
 * Real captures: reverify-2219/perm-before and perm-after2 are two reads of one Claude Code permission prompt;
 * only the tool row's dot differs, because Claude blinks it while it waits. scrolled-ask is a real tall prompt cut to
 * a short screen. SIMULATED: no capture holds two queued prompts, so the "next question" screens here are those same
 * captures with the command text changed, and the identical ones ("twins") are the same capture again. The capture has
 * six rows above its prompt, too few to know a prompt by, so [older] adds simulated older rows. [question] is a real
 * Copilot question: only a question ever gets the extra Enter, a permission never does.
 */
@RunWith(AndroidJUnit4::class)
class SubmitReceipt2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(n: String) = checkNotNull(javaClass.getResource(n)) { n }.readText()
    private val fewRows = res("/reverify-2219/perm-before.visible.ansi")
    private val dotOn = older(fewRows)
    private val dotOff = older(res("/reverify-2219/perm-after2.visible.ansi"))
    /** Simulated: the next queued prompt, with the same title and rows for another command. */
    private val nextQuestion = dotOff.replace("ls -1", "ls -2")
    /** Without its "always", a word the app asks about before it sends. */
    private val question = res("/captures/hd2215-tall/copilot/tall-134x47.visible.ansi").replace("always clean", "clean")
    private val tall = res("/screens/claude/derived-2.1.330-tall/scrolled-ask.txt")

    private fun String.eachRow(change: (String) -> List<String>) = split("\r\n").flatMap(change).joinToString("\r\n")

    /** Simulated older rows over the capture's own. */
    private fun older(screen: String) = screen.eachRow {
        if ("Use the Bash tool" in it) listOf("❯ Read the notes", "", "● The notes name two folders.", "  Both are empty.", "  Nothing to clean up.", "", it)
        else listOf(it)
    }.also { assertNotEquals(screen, it) }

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

    // ---- a permission: the app never presses Enter by itself ----

    @Test fun aLostEnterOnAPermissionIsReportedAndASecondTapLands() = permission {
        var checks = 0
        beforeCheck = { checks++ }
        onPause { if (it == 2) frame = dotOff }
        assertFalse(delivers())
        assertEquals("no Enter of the app's own", listOf("enter"), sent)
        assertEquals("nor a check for one", 1, checks)
        assertTrue("${vm.notice}", saysUnsent())
        assertTrue("${vm.notice}", "Tap it again here" in vm.notice.orEmpty())
        assertFalse("not sent to the terminal: ${vm.notice}", "erminal" in vm.notice.orEmpty())
        // A tap a moment after the note goes, instead of "Already answered", under its own check.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        afterKeys = { "Done." }
        assertTrue("${vm.notice}", delivers())
        assertEquals("${vm.notice}", listOf("enter", "enter"), sent)
        assertEquals(2, checks)
    }

    @Test fun aLostEnterIsNotTakenForDeliveredBecauseTheDotBlinked() = permission {
        afterKeys = { dotOff }
        assertFalse(delivers())
        assertEquals(listOf("enter"), sent)
        assertTrue("${vm.notice}", saysUnsent())
    }

    @Test fun anIdenticalTwinAfterTheLastReadGetsNoEnter() = permission {
        // Simulated: the first answer lands late, and a twin with the same rows shows once the reads are over. The
        // screen is the same to the last row, so only pressing nothing is safe.
        var twin = false
        var keyForTwin = false
        onPause { if (it == 2) twin = true }
        beforeCheck = { keyForTwin = keyForTwin || twin }
        assertFalse(delivers())
        assertFalse(keyForTwin)
        assertEquals(listOf("enter"), sent)
    }

    // ---- a question: the one extra Enter, with proof ----

    @Test fun aLostEnterOnAQuestionIsPressedAgain() = asking {
        afterKeys = { if (sent.size == 2) "Done." else null }
        assertTrue("${vm.notice}", delivers("Rebuild nightly"))
        assertEquals(listOf("enter", "enter"), sent)
    }

    @Test fun theNextQuestionShowingAtTheLastCheckGetsNoEnterAndNoFalseNote() = asking {
        var checks = 0
        beforeCheck = { if (++checks == 2) frame = question.replace("nightly build cache", "weekly build cache") }
        assertTrue("${vm.notice}", delivers("Rebuild nightly"))
        assertEquals(1, cardChecksRefused)
        assertEquals("the next question gets no key", listOf("enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
    }

    @Test fun anotherAgentInThePaneAtTheLastCheckIsNotADeliveredAnswer() = asking {
        var checks = 0
        beforeCheck = { if (++checks == 2) { liveAgent = "codex"; terminal = "t2" } }
        assertFalse(delivers("Rebuild nightly"))
        assertEquals(listOf("enter"), sent)
        assertCannotTell()
    }

    @Test fun aRowMovingAfterTheExtraEnterIsNotADeliveredAnswer() = asking {
        onPause { if (it == 3) frame = question.replace("Read q.txt", "Read r.txt") }
        assertFalse(delivers("Rebuild nightly"))
        assertEquals(listOf("enter", "enter"), sent)
        assertCannotTell()
    }

    @Test fun aQuestionTheRowsCannotTellFromItsTwinGetsNoEnter() {
        val rows = question.split("\n")
        val call = rows.indexOfFirst { "Asking user" in it }
        assertTrue(call > 8)
        assertEquals(SubmitReceipt.LOST_ENTER, receipt(question, question, agent = "copilot"))
        val short = rows.drop(call).joinToString("\n")
        assertEquals(SubmitReceipt.UNSURE, receipt(short, short, agent = "copilot"))
        val twins = (rows.take(call) + rows[call] + rows.drop(call)).joinToString("\n")
        assertEquals(SubmitReceipt.UNSURE, receipt(twins, twins, agent = "copilot"))
    }

    @Test fun aQuestionWithARowThatRefusesCountsAsAPermission() {
        val yesNo = question.replace("Remote cache", "No, keep it")
        assertNotEquals(question, yesNo)
        assertEquals(SubmitReceipt.WAITING, receipt(yesNo, yesNo, agent = "copilot"))
    }

    // ---- another question took its place: the first answer landed ----

    @Test fun theNextQuestionShowingAtTheSecondReadIsNotAnUnsentAnswer() = permission {
        assertNotEquals(dotOff, nextQuestion)
        onPause { if (it == 2) frame = nextQuestion }
        tapYes()
        assertEquals("the next question gets no key", listOf("enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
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
        tapYes()
        assertEquals(listOf("enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
    }

    // ---- the same question is still open: never "Sent" ----

    @Test fun aHelperMovingBeforeTheSecondReadIsNotADeliveredYes() = permission(helpers(dotOn, "Reading a.kt")) {
        onPause { if (it == 2) frame = helpers(dotOn, "Running tests") }
        assertFalse(delivers())
        assertEquals("no key without proof", listOf("enter"), sent)
        assertCannotTell()
    }

    @Test fun aHelperMovingAtOnceIsNotADeliveredYes() = permission(helpers(dotOn, "3 tool uses")) {
        afterKeys = { helpers(dotOn, "4 tool uses") }
        assertFalse(delivers())
        assertEquals(listOf("enter"), sent)
        assertCannotTell()
    }

    @Test fun aNoThatNeverLandedIsNotRecordedBecauseAHelperMoved() {
        for (pause in 1..2) permission(helpers(dotOn, "Reading a.kt")) {
            onPause { if (it == pause) frame = helpers(dotOn, "Running tests") }
            assertFalse("pause $pause", delivers("No"))
            assertCannotTell()
        }
    }

    // ---- two identical queued prompts (simulated) ----

    @Test fun anIdenticalPromptWithTooFewRowsAboveItGetsNoEnter() = permission(fewRows) {
        // The first answer landed and its twin shows: the screen is the same to the last row.
        assertFalse(delivers())
        assertEquals("the twin gets no key", listOf("enter"), sent)
        assertCannotTell()
        assertStillHeld()
    }

    @Test fun twoIdenticalCallsAboveThePromptGetNoEnter() {
        val twins = dotOn.eachRow { if ("\$ ls -1" in it) listOf(it, it) else listOf(it) }
        assertNotEquals(dotOn, twins)
        permission(twins) {
            assertFalse(delivers())
            assertEquals("the twin gets no key", listOf("enter"), sent)
            assertCannotTell()
        }
    }

    @Test fun anIdenticalPromptUnderTheFirstOnesOutputGetsNoEnter() {
        val again = dotOn.replaceFirst("\$ ls -1", "\$ ls -1 (ran)")
        assertNotEquals(dotOn, again)
        for (pause in 1..2) permission {
            onPause { if (it == pause) frame = again }
            assertFalse(delivers())
            assertEquals("the twin gets no key", listOf("enter"), sent)
            assertCannotTell()
            assertStillHeld()
        }
    }

    // ---- prompts the app cannot tell apart ----

    @Test fun aPromptWhoseTopIsOffScreenNeverGetsTheExtraEnter() = permission(tall) {
        tapYes()
        // What shows may be the next prompt with the same end, so nothing is pressed and nothing is claimed.
        assertEquals("${vm.notice}", listOf("enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
        assertTrue("${vm.notice}", "can't tell" in vm.notice.orEmpty())
        assertStillHeld()
    }

    private fun card(raw: String, agent: String) = checkNotNull(detectPrompt(sanitizeStyledLivePaneText(raw), true, agent)).forCard()

    private fun receipt(before: String, after: String, agent: String = "claude", shown: Prompt = card(before, agent)) =
        submitReceipt(before, after, shown, card(after, agent), shown.choices.single { it.keys == shown.selected }, listOf("enter"))

    @Test fun aWholeTextRebuiltFromHistoryDoesNotProveTheCutScreenIsTheSamePrompt() {
        val shown = card(tall, "claude")
        assertTrue(shown.topOffScreen)
        assertEquals(SubmitReceipt.UNSURE, receipt(tall, tall))
        for (whole in listOf(shown.copy(rebuiltTallDialog = true), shown.copy(recoveredClippedApproval = true)))
            assertNotEquals(SubmitReceipt.LOST_ENTER, receipt(tall, tall, shown = whole))
    }

    @Test fun commandsThatDifferOnlyWhereTheScreenCheckLooksAwayAreDifferentQuestions() {
        // Simulated commands. A running time, a token count, a leading dot and a numbered row are what the screen
        // comparison leaves out; inside a command each one still makes another question.
        val rule = "\u001b\\[0m\u001b\\[38;2;80;80;80m╌+"
        fun ask(vararg command: String) = dotOn.replace("\r\n ls -1\r\n", command.joinToString("") { "\r\n $it" } + "\r\n").also {
            assertTrue(Regex(rule).containsMatchIn(it))
            assertNotEquals(dotOn, it)
        }
        val long = "for x in " + "a-long-name-that-wraps ".repeat(3)
        for ((a, b) in listOf(
            ask("sleep 5s") to ask("sleep 6s"),
            ask("echo ↓ 12k tokens") to ask("echo ↓ 13k tokens"),
            ask("cat <<X", "1. keep", "X") to ask("cat <<X", "1. drop", "X"),
            ask(long, "do echo one; done") to ask(long, "do echo two; done"),
        )) {
            assertEquals(SubmitReceipt.WAITING, receipt(a, a))
            assertEquals(SubmitReceipt.GONE, receipt(a, b))
        }
    }

    @Test fun runningHelpersUnderThePromptDoNotHideALostEnter() {
        fun at(row: String) = helpers(dotOn, row)
        assertEquals(SubmitReceipt.WAITING, receipt(at("  9s · ↓ 3.1k tokens"), at(" 10s · ↓ 12.9k tokens")))
        assertEquals(SubmitReceipt.UNSURE, receipt(at("Reading a.kt"), at("Running tests")))
    }

    @Test fun theDotClaudeDrawsOnAMacBlinksToo() {
        assertEquals(SubmitReceipt.WAITING, receipt(dotOn.replace('●', '⏺'), dotOff.replace('●', '⏺')))
    }
}
