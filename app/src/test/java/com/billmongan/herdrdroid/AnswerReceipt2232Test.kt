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
 * captures with the command text changed.
 */
@RunWith(AndroidJUnit4::class)
class AnswerReceipt2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(n: String) = checkNotNull(javaClass.getResource(n)) { n }.readText()
    private val dotOn = res("/reverify-2219/perm-before.visible.ansi")
    private val dotOff = res("/reverify-2219/perm-after2.visible.ansi")
    /** Simulated: the next queued prompt, with the same title and rows for another command. */
    private val nextQuestion = dotOff.replace("ls -1", "ls -2")
    private val tall = res("/screens/claude/derived-2.1.330-tall/scrolled-ask.txt")

    private fun permission(frame: String = dotOn, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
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

    /** Runs [step] at each pause between the receipt's reads, with its 1-based count. */
    private fun SuccessiveCardAnswerTest.Fixture.onPause(step: (Int) -> Unit) {
        var n = 0
        vm.submitReceiptPause = { step(++n) }
    }

    private fun SuccessiveCardAnswerTest.Fixture.saysUnsent() = "did not go through" in vm.notice.orEmpty()

    // ---- the same prompt, and the Enter was lost ----

    @Test fun aLostEnterIsPressedAgainWhileClaudesToolDotBlinks() = permission {
        onPause { if (it == 2) frame = dotOff }
        afterKeys = { if (sent.size == 2) "Done." else null }
        tapYes()
        assertEquals("${vm.notice}", listOf("enter", "enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
    }

    @Test fun aLostEnterIsNotTakenForDeliveredBecauseTheDotBlinked() = permission {
        afterKeys = { if (sent.size == 2) "Done." else dotOff }
        tapYes()
        assertEquals("${vm.notice}", listOf("enter", "enter"), sent)
    }

    @Test fun anAnswerThatNeverLandsIsReportedAndCanBeGivenAgainInTheApp() = permission {
        val card = tapYes()
        assertEquals(listOf("enter", "enter"), sent)
        assertTrue("${vm.notice}", saysUnsent())
        assertFalse("not sent to the terminal: ${vm.notice}", "Terminal" in vm.notice.orEmpty())
        assertFalse(vm.answerInFlight("p1"))
        // A tap a moment after the note goes, instead of "Already answered".
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        afterKeys = { "Done." }
        answer(card)
        assertEquals("${vm.notice}", listOf("enter", "enter", "enter"), sent)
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

    @Test fun theNextQuestionShowingAtTheLastCheckGetsNoEnterAndNoFalseNote() = permission {
        var checks = 0
        beforeCheck = { if (++checks == 2) frame = nextQuestion }
        tapYes()
        assertEquals(1, cardChecksRefused)
        assertEquals("the next question gets no key", listOf("enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
    }

    @Test fun theSameCommandAskedAgainAfterTheExtraEnterIsNotAnUnsentAnswer() = permission {
        // Simulated: the first run's output is above the second, identical prompt.
        val again = dotOn.replaceFirst("\$ ls -1", "\$ ls -1 (ran)")
        assertNotEquals(dotOn, again)
        afterKeys = { if (sent.size == 2) again else null }
        tapYes()
        assertEquals(listOf("enter", "enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
    }

    // ---- prompts the app cannot tell apart ----

    @Test fun aPromptWhoseTopIsOffScreenNeverGetsTheExtraEnter() = permission(tall) {
        tapYes()
        // What shows may be the next prompt with the same end, so nothing is pressed and nothing is claimed.
        assertEquals("${vm.notice}", listOf("enter"), sent)
        assertFalse("${vm.notice}", saysUnsent())
        assertTrue("${vm.notice}", "can't tell" in vm.notice.orEmpty())
    }

    private fun card(raw: String) = checkNotNull(detectPrompt(sanitizeStyledLivePaneText(raw), true, "claude")).forCard()

    private fun receipt(before: String, after: String, shown: Prompt = card(before)) =
        submitReceipt(before, after, shown, card(after), shown.choices.first(), listOf("enter"))

    @Test fun aWholeTextRebuiltFromHistoryDoesNotProveTheCutScreenIsTheSamePrompt() {
        val shown = card(tall)
        assertTrue(shown.topOffScreen)
        assertEquals(SubmitReceipt.WAITING, receipt(tall, tall))
        for (whole in listOf(shown.copy(rebuiltTallDialog = true), shown.copy(recoveredClippedApproval = true)))
            assertNotEquals(SubmitReceipt.LOST_ENTER, receipt(tall, tall, whole))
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
            assertEquals(SubmitReceipt.LOST_ENTER, receipt(a, a))
            assertEquals(SubmitReceipt.GONE, receipt(a, b))
        }
    }

    @Test fun runningHelpersUnderThePromptDoNotHideALostEnter() {
        // The helper rows as Claude draws them (hook-subagent-agent-list), with the counters moved on.
        fun helpers(row: String) = dotOn.trimEnd() + "\r\n\r\n  ● main\r\n  ◯ general-purpose  Sample task   $row\r\n"
        assertEquals(SubmitReceipt.LOST_ENTER, receipt(helpers("  9s · ↓ 3.1k tokens"), helpers(" 10s · ↓ 12.9k tokens")))
    }
}
