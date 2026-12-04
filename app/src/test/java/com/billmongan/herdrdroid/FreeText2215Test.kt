package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.GROK_WRITE_IN
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardRegion
import com.billmongan.herdrdroid.herdr.grokAskQuestion
import com.billmongan.herdrdroid.herdr.copilotAskReceipt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.grokAskAnswered
import com.billmongan.herdrdroid.herdr.isCopilotOtherRow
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
        assertEquals(listOf("Red", "Green", "Blue", "Type your answer…"), p.choices.map { it.label })
        assertEquals(listOf("Prefer red", "Prefer green", "Prefer blue", null), p.choices.map { it.description })
        assertEquals(listOf("1", "2", "3", GROK_WRITE_IN), p.choices.map { it.keys })
        assertNull(p.grokWriteIn)
        // A digit selects and submits its row at once (keys.md); the write-in row is only typed into.
        assertEquals(listOf("2"), menuKeys(p, p.choice("Green")))
        val write = p.choice("Type your answer")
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
        assertEquals(listOf("Apple", "Pear", "Plum", "Type your answer…"), q3.choices.map { it.label })
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "05-after"))))
        assertFalse(grokAskAnswered(stripAnsi(screen("grok", "04-typed"))))
        // Right after a submit Grok shows "Waiting for response" under its composer: the dialog is gone, the answer taken.
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "09-pressed-2"))))
        assertFalse("the dialog is still open", grokAskAnswered(stripAnsi(screen("grok", "08-q3"))))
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
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer"), "purple") { delivered = true }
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
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer"), "purple") { delivered = true }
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

    // ---- Review of 5a4cd5fc (hd2215-review-claude.md), one regression test per finding ----

    // Finding 1a: Copilot's "○ Asking user … 18s" clock ticks above the dialog; the guard is the dialog's own rows.
    @Test fun f1CopilotGuardIgnoresTheAskingClock() {
        val raw = screen("copilot", "07-q2")
        val p = card("copilot", "07-q2")
        assertNotNull("the dialog rows guard the card", cardRegion(raw, p))
        val guard = cardGuardScreen(raw, p, "copilot")
        assertTrue(guard.startsWith("r:"))
        assertTrue("one second later", cardGuardScreenMatches(raw.replace(" 18s", " 19s"), guard, "copilot"))
        assertFalse("a changed option still refuses", cardGuardScreenMatches(raw.replace("Fox", "Fix"), guard, "copilot"))
        val on = card("copilot", "08-on-other")
        assertNotNull("also with the Other box drawn", cardRegion(screen("copilot", "08-on-other"), on))
    }

    @Test fun f1CopilotAnswerGoesThroughWhileTheClockTicks() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> when (keys) {
            "down down down" -> screen("copilot", "08-on-other")
            "enter" -> screen("copilot", "10-after-tiger")
            else -> null
        } }
        afterText = screen("copilot", "09-typed-direct")
        // Every check on the computer sees the clock one tick on from the app's read.
        beforeCheck = { frame = frame.replace(" 18s", " 28s").replace(" 19s", " 29s").replace(" 20s", " 30s") }
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger", "enter"), sent)
        assertTrue(vm.notice, delivered)
    }

    // Finding 1b: the box already holds exactly the answer (an earlier try stopped before Enter): Enter alone.
    @Test fun f1CopilotBoxHoldingTheAnswerTakesEnterOnly() = fixture("copilot", "09-typed-direct") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "enter") screen("copilot", "10-after-tiger") else null }
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
        assertTrue(vm.notice, delivered)
    }

    @Test fun f1CopilotBoxHoldingOtherTextIsLeftAlone() = fixture("copilot", "09-typed-direct") {
        readSelectedPane()
        val prompt = shown()
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "lion") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
    }

    @Test fun f1GrokFieldHoldingTheAnswerTakesEnterOnly() = fixture("grok", "04-typed") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "enter") screen("grok", "05-after") else null }
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer"), "purple") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
        assertTrue(vm.notice, delivered)
    }

    // Finding 2: Enter went and the question moved on with no exact receipt: the draft is consumed (delivered).
    @Test fun f2CopilotMovedOnWithoutTheReceiptStillCountsAsSent() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> when (keys) {
            "down down down" -> screen("copilot", "08-on-other")
            "enter" -> screen("copilot", "02-question")
            else -> null
        } }
        afterText = screen("copilot", "09-typed-direct")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger", "enter"), sent)
        assertTrue(delivered)
        assertEquals(FREE_TEXT_NO_RECEIPT, vm.notice)
    }

    @Test fun f2CopilotEnterThatDidNotTakeStillSpendsTheAnswer() = fixture("copilot", "09-typed-direct") {
        readSelectedPane()
        val prompt = shown()
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
        // Codex's review 4: Enter went, so the answer is spent (never offered for a second send); the note says so.
        assertTrue(delivered)
        assertEquals(FREE_TEXT_STILL_SHOWN, vm.notice)
    }

    @Test fun f2GrokNextQuestionCountsAsSent() = fixture("grok", "02-question") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> when (keys) {
            "z" -> screen("grok", "03-pressed-z")
            "enter" -> screen("grok", "08-q3")
            else -> null
        } }
        afterText = screen("grok", "04-typed")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer"), "purple") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("z", "text:purple", "enter"), sent)
        assertTrue(delivered)
    }

    // Finding 3: a second question's rows in the gutter: no card keys.
    @Test fun f3GrokTwoQuestionsInTheGutterGiveNoKeys() {
        val plain = stripAnsi(screen("grok", "02-question"))
        assertNotNull(grokAskQuestion(plain))
        val rows = plain.lines().toMutableList()
        val at = rows.indexOfFirst { it.trimStart().startsWith("┃") && it.contains("Which color do you prefer?") }
        assertTrue(at > 0)
        rows.addAll(at, listOf("  ┃  Which animal do you prefer?", "  ┃  1 (●) Cat", "  ┃  z (○) Type your answer here"))
        val two = rows.joinToString("\n")
        assertNull(grokAskQuestion(two))
        assertTrue(detectPrompt(two, blocked = true, agent = "grok")?.grokAsk != true)
        val radioRows = plain.lines().toMutableList()
        radioRows[at] = radioRows[at] + " (●)"
        val radio = radioRows.joinToString("\n")
        assertNull(grokAskQuestion(radio))
    }

    // Finding 4: an option the model wrote that looks like a typed row keeps its 2.2.14 tap keys.
    @Test fun f4CopilotModelWrittenRowIsTappedAsBefore() {
        val plain = stripAnsi(screen("copilot", "07-q2")).replace("   Fox", "   None of the above")
        val p = checkNotNull(detectPrompt(plain, blocked = true, agent = "copilot"))
        assertTrue(p.copilotAsk)
        val none = p.choice("None of the above")
        assertFalse(isCopilotOtherRow(p, none))
        assertEquals(listOf("down", "down", "enter"), menuKeys(p, none))
        assertNull(menuKeys(p, p.choice("Other")))
        assertTrue(isCopilotOtherRow(p, p.choice("Other")))
    }

    // Finding 5: no row is tapped while the Other box is open.
    @Test fun f5CopilotNoTapsWhileTheBoxIsOpen() {
        val on = card("copilot", "08-on-other")
        on.choices.forEach { assertNull(it.label, menuKeys(on, it)) }
    }

    @Test fun f5CopilotTapOnCatWithTheBoxOpenSendsNothing() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        answer(prompt, index = 0)
        assertEquals(emptyList<String>(), sent)
    }

    // Finding 6: "Type your answer here" is a typed row only as Grok's own write-in row.
    @Test fun f6TypeYourAnswerHereIsGrokOnly() {
        assertFalse(isTypedAnswerChoice("Type your answer here"))
        val p = card("grok", "02-question")
        assertTrue(isTypedAnswerChoice(p.choices.last().label))
        assertEquals(GROK_WRITE_IN, p.choices.last().keys)
    }

    // Finding 7: the receipt is the dialog gone with no new one; its scrollback mode is not a receipt.
    @Test fun f7GrokReceiptNeedsNoDialogAtAll() {
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "05-after"))))
        assertFalse("the next question", grokAskAnswered(stripAnsi(screen("grok", "08-q3"))))
        assertFalse("the dialog in scrollback mode", grokAskAnswered(stripAnsi(screen("grok", "10-after-esc"))))
    }

    // ---- 2215 additions: real captures of Grok's two-question ask and Copilot's narrow, wrapped screens ----

    private val longAnswer = "a very large striped jungle cat from far away India that hunts alone at night near rivers"

    @Test fun grokTwoQuestionsReadStepByStep() {
        val q1 = card("grok", "21-narrow-multi-q1")
        assertEquals("Question 1/2: Which color do you want?", q1.question)
        assertEquals(1 to 2, q1.grokStep)
        assertEquals(listOf("red", "green", "blue", "Type your answer…"), q1.choices.map { it.label })
        assertEquals(listOf("2"), menuKeys(q1, q1.choice("green")))
        assertNotNull(cardRegion(screen("grok", "21-narrow-multi-q1"), q1))
        val q2 = card("grok", "22-after-2")
        assertEquals("Question 2/2: Which animal do you want?", q2.question)
        assertEquals(2 to 2, q2.grokStep)
        val typed = card("grok", "24-q2-typed")
        assertEquals("tiger", typed.grokWriteIn)
        assertEquals(q2.choices, typed.choices)
        assertTrue("both answers in, the dialog gone", grokAskAnswered(stripAnsi(screen("grok", "25-after-enter"))))
        assertFalse(grokAskAnswered(stripAnsi(screen("grok", "22-after-2"))))
    }

    @Test fun grokTwoQuestionsDigitOnTheFirst() = fixture("grok", "21-narrow-multi-q1") {
        readSelectedPane()
        val prompt = shown()
        answer(prompt, index = 1)
        assertEquals(listOf("2"), sent)
    }

    @Test fun grokTwoQuestionsWriteInOnTheLastSubmitsOnce() = fixture("grok", "22-after-2") {
        readSelectedPane()
        val prompt = shown()
        val opened = screen("grok", "24-q2-typed").replace("tiger", "     ")
        afterKeys = { keys -> when (keys) {
            "z" -> opened
            "enter" -> screen("grok", "25-after-enter")
            else -> null
        } }
        afterText = screen("grok", "24-q2-typed")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("z", "text:tiger", "enter"), sent)
        assertTrue(vm.notice, delivered)
    }

    @Test fun grokTwoQuestionsNoTypedAnswerBeforeTheLast() = fixture("grok", "21-narrow-multi-q1") {
        readSelectedPane()
        val prompt = shown()
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer"), "purple") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
        assertEquals(GROK_TYPE_ON_LAST, vm.notice)
    }

    @Test fun copilotNarrowDialogWithWrappedFooterAndCheckMark() {
        val q = card("copilot", "30-narrow-question")
        assertTrue(q.copilotAsk)
        assertEquals("Which animal do you choose?", q.question)
        assertEquals(listOf("cat", "dog", "fox", "Other (type your answer)"), q.choices.map { it.label })
        assertEquals("1", q.selected)
        assertNotNull(cardRegion(screen("copilot", "30-narrow-question"), q))
        val typed = card("copilot", "31-narrow-typed")
        assertEquals("the ✓ row is still cat", q.choices, typed.choices)
        assertEquals("4", typed.selected)
        assertEquals("tiger", typed.copilotOtherInput)
        assertTrue(copilotAskReceipt(stripAnsi(screen("copilot", "32-narrow-receipt")), "tiger"))
    }

    @Test fun copilotWrappedBoxAndWrappedReceipt() {
        val long = card("copilot", "33-narrow-long-typed")
        assertEquals(listOf("cat", "dog", "Other (type your answer)"), long.choices.map { it.label })
        assertEquals(longAnswer, long.copilotOtherInput)
        assertTrue(copilotAskReceipt(stripAnsi(screen("copilot", "34-narrow-long-receipt")), longAnswer))
        assertFalse(copilotAskReceipt(stripAnsi(screen("copilot", "34-narrow-long-receipt")), "a very large striped jungle cat from"))
    }

    @Test fun copilotNarrowOtherMovesTypesAndSubmitsOnce() = fixture("copilot", "30-narrow-question") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> when (keys) {
            "down down down" -> screen("copilot", "31-narrow-typed").replace("❯ tiger", "❯ Type your answer...")
            "enter" -> screen("copilot", "32-narrow-receipt")
            else -> null
        } }
        afterText = screen("copilot", "31-narrow-typed")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger", "enter"), sent)
        assertTrue(vm.notice, delivered)
        assertTrue("the receipt was read: no unconfirmed note", vm.notice != FREE_TEXT_NO_RECEIPT)
    }

    @Test fun copilotLongWrappedAnswerTakesEnterAndReadsTheWrappedReceipt() = fixture("copilot", "33-narrow-long-typed") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "enter") screen("copilot", "34-narrow-long-receipt") else null }
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), longAnswer) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
        assertTrue(vm.notice, delivered)
        assertTrue(vm.notice != FREE_TEXT_NO_RECEIPT)
    }

    // ---- Codex's review of 5a4cd5fc (BLOCK 7): the findings not already closed above ----

    // Codex 1: the narrow capture's wrapped footer is read by the Copilot parser (no generic menu), and a
    // Copilot dialog in a shape the parser does not take gets no card at all.
    @Test fun c1NarrowCopilotIsTheVerifiedDialogAndAnUnknownShapeGetsNoKeys() {
        val narrow = card("copilot", "30-narrow-question")
        assertTrue("the wrapped footer is Copilot's dialog, not the generic menu", narrow.copilotAsk)
        assertNull(menuKeys(narrow, narrow.choice("Other")))
        val rewrapped = screen("copilot", "30-narrow-question")
            .replace(" ↑/↓ select · enter accept · ctrl+d decline · esc", " ↑/↓ select · enter accept · ctrl+d")
            .replace("\n cancel", "\n decline · esc cancel")
        assertTrue(rewrapped != screen("copilot", "30-narrow-question"))
        assertNull("an unknown wrap fails closed", detectPrompt(rewrapped, blocked = true, agent = "copilot"))
    }

    // Codex 2: Herdr Core gives no screen check: neither typed path nor a Grok digit sends a key there.
    @Test fun c2CopilotOtherOnHerdrCoreSendsNothing() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        setBackend(Backend.CORE)
        afterKeys = { keys -> if (keys == "down down down") screen("copilot", "08-on-other") else null }
        afterText = screen("copilot", "09-typed-direct")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
    }

    @Test fun c2GrokWriteInAndDigitOnHerdrCoreSendNothing() = fixture("grok", "02-question") {
        readSelectedPane()
        val prompt = shown()
        setBackend(Backend.CORE)
        afterKeys = { keys -> if (keys == "z") screen("grok", "03-pressed-z") else null }
        afterText = screen("grok", "04-typed")
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Type your answer"), "purple") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        vm.answerChoice("p1", prompt, prompt.choices[1], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
    }

    // Codex 3: two message-box Sends of the same answer while the first is in flight: one submission, no queue.
    @Test fun c3SecondComposerSendOfTheSameAnswerIsNotQueued() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val card = shown()
        afterKeys = { keys -> when (keys) {
            "down down down" -> screen("copilot", "08-on-other")
            "enter" -> screen("copilot", "10-after-tiger")
            else -> null
        } }
        afterText = screen("copilot", "09-typed-direct")
        val pane = checkNotNull(vm.pane("p1"))
        assertEquals(AppViewModel.ComposerRoute.ANSWERING, vm.sendComposerText(pane, "tiger", card, vm.cardTarget("p1"), terminalView = false))
        assertTrue("the first answer is held in flight", vm.answerInFlight("p1"))
        assertEquals(AppViewModel.ComposerRoute.ANSWERING, vm.sendComposerText(pane, "tiger", card, vm.cardTarget("p1"), terminalView = false))
        assertEquals(ANSWER_ALREADY_SENDING, vm.notice)
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger", "enter"), sent)
        assertEquals("nothing queued behind the question", 0, vm.queued.size)
    }

    // Codex 4: Grok's receipt needs positive evidence; a blank or bare redraw is not one.
    @Test fun c4GrokReceiptNeedsGroksOwnInputBar() {
        assertFalse(grokAskAnswered(""))
        assertFalse(grokAskAnswered("\n\n   \n"))
        assertFalse(grokAskAnswered("some text that is not grok"))
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "05-after"))))
        // After the one submit of a two-question ask: the dialog gone, Grok working, its input bar back.
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "25-after-enter"))))
        assertTrue(grokAskAnswered(stripAnsi(screen("grok", "09-pressed-2"))))
        assertFalse("the bar alone under an open dialog is no receipt", grokAskAnswered(stripAnsi(screen("grok", "24-q2-typed"))))
    }

    // Codex 7: the same field name and choices under a different question heading: nothing is sent.
    @Test fun c7CopilotHeadingSwapWithTheSameFieldSendsNothing() = fixture("copilot", "07-q2") {
        readSelectedPane()
        val prompt = shown()
        assertEquals("the question is the heading, not the field label", "Which animal do you prefer?", prompt.question)
        // Only the dialog's heading changes (the "Asking user" row above it keeps the old text).
        frame = frame.replace("\n Which animal do you prefer?", "\n Which animal do you fear?")
        assertTrue(frame.contains("\n Which animal do you fear?"))
        afterKeys = { keys -> if (keys == "down down down") screen("copilot", "08-on-other") else null }
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        answer(prompt, index = 1)
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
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
