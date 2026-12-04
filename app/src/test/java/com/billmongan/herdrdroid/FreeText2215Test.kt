package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.GROK_WRITE_IN
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardRegion
import com.billmongan.herdrdroid.herdr.copilotAskReceipt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.grokAskAnswered
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.stripAnsi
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
 * 2.2.15 (card hd2215-copilot-grok-freetext): typed answers from the question card for Copilot's
 * ask_user "Other" row and Grok's "z" write-in row, on the real screens captured for 2.2.14
 * (captures/hd2215-keys, local paths shortened to ~/work). Each answer goes exactly once, in the order
 * the captures proved, and nothing is submitted unless a fresh read shows the text in the field.
 */
@RunWith(AndroidJUnit4::class)
class FreeText2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215-keys/$h/$n.ansi")) { "$h/$n" }.readText().trimEnd()

    private fun card(h: String, n: String): Prompt =
        checkNotNull(detectPrompt(screen(h, n), blocked = true, agent = h)) { "$h/$n did not parse" }

    private fun Prompt.choice(label: String) = choices.single { it.label.startsWith(label) }

    // ---- Copilot: parsing ----

    @Test fun copilotQuestionIsAnAskWithItsOtherRowNeverTapped() {
        val p = card("copilot", "07-q2")
        assertTrue(p.copilotAsk)
        assertEquals(listOf("Cat", "Dog", "Fox", "Other (type your answer)"), p.choices.map { it.label })
        assertNull("no Other box drawn yet", p.copilotOtherInput)
        val other = p.choice("Other")
        assertTrue(isTypedAnswerChoice(other.label))
        // Enter on the empty Other row submits the row highlighted before it: no tap sends it.
        assertNull(menuKeys(p, other))
        assertEquals(listOf("down", "down", "down"), moveKeys(p, other))
        // The other rows still answer with arrows and Enter.
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choice("Dog")))
    }

    @Test fun copilotOnOtherReadsTheSameRowsAndAnEmptyBox() {
        val before = card("copilot", "07-q2")
        val on = card("copilot", "08-on-other")
        assertTrue(on.copilotAsk)
        assertEquals(before.choices, on.choices)
        assertEquals(on.choice("Other").keys, on.selected)
        assertEquals("the placeholder reads as an empty box", "", on.copilotOtherInput)
        assertEquals(emptyList<String>(), moveKeys(on, on.choice("Other")))
        assertTrue(on.freeTextMax > 20)
        // Same card apart from the highlight and the box: the answer's fresh reads match it.
        assertEquals(before.question, on.question)
    }

    @Test fun copilotTypedTextIsReadBackFromTheBox() {
        val typed = card("copilot", "09-typed-direct")
        assertEquals("tiger", typed.copilotOtherInput)
        assertEquals(typed.choice("Other").keys, typed.selected)
    }

    @Test fun copilotReceiptIsTheAnswerUnderTheNewestAskedRow() {
        assertTrue(copilotAskReceipt(stripAnsi(screen("copilot", "10-after-tiger")), "tiger"))
        assertFalse("an older answer is not this one", copilotAskReceipt(stripAnsi(screen("copilot", "10-after-tiger")), "Blue"))
        assertFalse("the dialog is still open", copilotAskReceipt(stripAnsi(screen("copilot", "09-typed-direct")), "tiger"))
    }

    // ---- Grok: parsing ----

    @Test fun grokQuestionReadsItsRowsAndTheWriteInRowApart() {
        val p = card("grok", "02-question")
        assertTrue(p.grokAsk)
        assertEquals("Which color do you prefer?", p.question)
        assertEquals(listOf("Red", "Green", "Blue", "Type your answer here"), p.choices.map { it.label })
        assertEquals(listOf("Prefer red", "Prefer green", "Prefer blue", null), p.choices.map { it.description })
        assertEquals(listOf("1", "2", "3", GROK_WRITE_IN), p.choices.map { it.keys })
        assertNull(p.grokWriteIn)
        // A digit selects and submits its row at once (keys.md); the write-in row is only typed into.
        assertEquals(listOf("2"), menuKeys(p, p.choice("Green")))
        val write = p.choice("Type your answer here")
        assertTrue(isTypedAnswerChoice(write.label))
        assertNull(menuKeys(p, write))
        assertNull(moveKeys(p, write))
        assertNull(moveKeys(p, p.choice("Red")))
        // The card's guard is the dialog's own rows, not the whole screen (its running clock ticks above it).
        assertNotNull(cardRegion(screen("grok", "02-question"), p))
    }

    @Test fun grokWriteInOpenAndTypedAreReadBackAndBlockDigits() {
        val open = card("grok", "03-pressed-z")
        assertEquals("", open.grokWriteIn)
        assertEquals(GROK_WRITE_IN, open.selected)
        assertNull("a digit would be typed into the open field", menuKeys(open, open.choice("Red")))
        val typed = card("grok", "04-typed")
        assertEquals("purple", typed.grokWriteIn)
        assertEquals(card("grok", "02-question").choices, typed.choices)
        assertNotNull(cardRegion(screen("grok", "04-typed"), typed))
    }

    @Test fun grokOtherQuestionAndReceipt() {
        val q3 = card("grok", "08-q3")
        assertEquals("Which fruit do you prefer?", q3.question)
        assertEquals(listOf("Apple", "Pear", "Plum", "Type your answer here"), q3.choices.map { it.label })
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "05-after")), "Which color do you prefer?"))
        assertFalse(grokAskAnswered(stripAnsi(screen("grok", "04-typed")), "Which color do you prefer?"))
        // Right after a submit Grok shows "Waiting for response" under its composer: the dialog is gone, the answer taken.
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "09-pressed-2")), "Which fruit do you prefer?"))
        assertFalse("the dialog is still open", grokAskAnswered(stripAnsi(screen("grok", "08-q3")), "Which fruit do you prefer?"))
        assertTrue(detectPrompt(screen("grok", "09-pressed-2"), blocked = false, agent = "grok")?.grokAsk != true)
    }

    // ---- The answers, end to end through the view model ----

    @Test fun copilotOtherMovesTypesThenOneEnterAndReadsTheReceipt() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        val other = prompt.choice("Other")
        afterKeys = { keys -> when (keys) {
            "down down down" -> screen("copilot", "08-on-other")
            "enter" -> screen("copilot", "10-after-tiger")
            else -> null
        } }
        afterText = screen("copilot", "09-typed-direct")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, other, "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger", "enter"), sent)
        assertTrue(vm.notice, delivered)
    }

    @Test fun copilotAlreadyOnOtherTypesWithoutMoving() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "enter") screen("copilot", "10-after-tiger") else null }
        afterText = screen("copilot", "09-typed-direct")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("text:tiger", "enter"), sent)
        assertTrue(vm.notice, delivered)
    }

    @Test fun copilotNeverPressesEnterWhenTheTextIsNotInTheBox() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "down down down") screen("copilot", "08-on-other") else null }
        afterText = screen("copilot", "08-on-other")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger"), sent)
        assertFalse(delivered)
    }

    @Test fun copilotNeverTypesWhenTheMoveDidNotOpenTheBox() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("the arrows went, then the read showed no box: nothing typed", listOf("down down down"), sent)
        assertFalse(delivered)
    }

    @Test fun copilotTapOnOtherSendsNothing() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        answer(prompt, index = prompt.choices.indexOf(prompt.choice("Other")))
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun copilotPlaceholderTextIsRefusedBeforeAnyKey() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "Type your answer...") {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun grokWriteInOpensWithZTypesAndSubmitsOnce() = fixture("grok", "02-question") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> when (keys) {
            "z" -> screen("grok", "03-pressed-z")
            "enter" -> screen("grok", "05-after")
            else -> null
        } }
        afterText = screen("grok", "04-typed")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer here"), "purple") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("z", "text:purple", "enter"), sent)
        assertTrue(vm.notice, delivered)
    }

    @Test fun grokNeverPressesEnterWhenTheTextIsNotInTheField() = fixture("grok", "02-question") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "z") screen("grok", "03-pressed-z") else null }
        afterText = screen("grok", "03-pressed-z")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer here"), "purple") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("z", "text:purple"), sent)
        assertFalse(delivered)
    }

    @Test fun grokNumberedRowIsOneDigit() = fixture("grok", "02-question") {
        readSelectedPane()
        val prompt = shown()
        answer(prompt, index = 1)
        assertEquals(listOf("2"), sent)
    }

    @Test fun grokTapOnTheWriteInRowSendsNothing() = fixture("grok", "02-question") {
        readSelectedPane()
        val prompt = shown()
        answer(prompt, index = 3)
        assertEquals(emptyList<String>(), sent)
    }

    private fun fixture(agent: String, name: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, screen(agent, name))
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
