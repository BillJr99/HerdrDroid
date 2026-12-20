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
import com.billmongan.herdrdroid.herdr.isCardTypedRow
import com.billmongan.herdrdroid.herdr.copilotBoxHolds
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

    /** 2.2.20: the text went in, then the computer had no free channel for Enter: it says where the text is, and a second Send presses Enter only. */
    @Test fun anEnterWithNoFreeChannelSaysTheTextIsInTheBox() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        afterText = screen("copilot", "09-typed-direct")
        afterKeys = { keys -> if (keys == "enter") screen("copilot", "10-after-tiger") else null }
        noChannelFor = "'send-keys' 'p1' 'enter'"
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("text:tiger"), sent)
        assertFalse(delivered)
        assertEquals("Your text is in the answer box on the computer, but Enter was not pressed. Check the pane, then answer again.", vm.notice)
        readSelectedPane()
        vm.answerTyped(vm.paneTextTarget, shown(), shown().choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("text:tiger", "enter"), sent)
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

    @Test fun grokWrappedWindowStaysReadableWhenTheOptionListCannotBeProvedComplete() {
        val plain = stripAnsi(screen("grok", "21-narrow-multi-q1"))
        val rows = plain.lines().toMutableList()
        val green = rows.indexOfFirst { "2 (○) green" in it }
        rows.add(green + 1, "  ┃            with a longer description")
        val full = rows.joinToString("\n")
        assertNull(grokAskQuestion(full))
        val prompt = checkNotNull(detectPrompt(full, blocked = true, agent = "grok"))
        assertTrue(prompt.terminalReview)
        assertTrue(prompt.choices.isEmpty())
        val text = prompt.question + " " + prompt.parts?.blocks.orEmpty().joinToString(" ") { it.text }
        assertTrue(text, text.contains("Which color do you want?"))
        assertTrue(text, text.contains("green"))
        assertTrue(text, text.contains("with a longer description"))
        rows.removeAt(green)
        assertNull(grokAskQuestion(rows.joinToString("\n")))
    }

    @Test fun grokTall44x21StaysAReviewOfEveryVisibleRow() {
        for (name in listOf("tall-44x21.recent.txt", "tall-44x21-down.recent.txt")) {
            val plain = checkNotNull(javaClass.getResource("/captures/hd2215-tall/grok/$name")) { name }.readText()
            assertNull(name, grokAskQuestion(plain))
            val review = checkNotNull(detectPrompt(plain, blocked = true, agent = "grok")) { name }
            assertTrue(name, review.terminalReview)
            assertTrue(name, review.choices.isEmpty())
            assertTrue(name, review.question.startsWith("Before I change the release"))
            val text = review.question + " " + review.parts?.blocks.orEmpty().joinToString(" ") { it.text }
            assertTrue(name, text.contains("Named volume") || text.contains("Rebuild nightly"))
            assertTrue(name, text.contains("Type your answer"))
        }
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

    // PR #31 re-review 1 changed this: a box that already holds a wrapped answer cannot prove it (the wrap hides
    // whether a space was typed there), so it is left untouched and the note says the field holds text. The
    // wrapped receipt is still read after this app types the answer (r1LongAnswerTypedIntoTheEmptyBoxIsReadBackAcrossTheWrap).
    @Test fun copilotLongWrappedPrefillIsLeftUntouched() = fixture("copilot", "33-narrow-long-typed") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "enter") screen("copilot", "34-narrow-long-receipt") else null }
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), longAnswer) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
        assertEquals(FREE_TEXT_FIELD_HOLDS_TEXT, vm.notice)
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

    // ---- Codex's review of PR #31 (49fad94c, BLOCK 8) ----

    /** Sends [text] through a Chat answer draft for [choice]; true once the draft is gone. */
    private fun SuccessiveCardAnswerTest.Fixture.sendDraft(prompt: Prompt, choice: com.billmongan.herdrdroid.herdr.Choice, text: String): Pair<Boolean, Boolean> {
        val target = checkNotNull(vm.paneTextTarget)
        val draft = AppViewModel.ChatAnswerDraft(target, prompt, choice, text)
        vm.setChatAnswerDraft(target.server, "p1", draft)
        var delivered = false
        vm.sendChatAnswerDraft(target, prompt, draft) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        return delivered to (vm.chatAnswerDraft(target.server, "p1") == null)
    }

    // PR #31 review 1: the read right after an acknowledged Enter fails: the answer is still spent.
    @Test fun p1CopilotFailedReadAfterEnterSpendsTheAnswer() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> if (keys == "enter") { afterGuardedVisibleRead = { throw IllegalStateException("read failed after Enter") }; null } else null }
        afterText = screen("copilot", "09-typed-direct")
        val (delivered, gone) = sendDraft(prompt, prompt.choice("Other"), "tiger")
        assertEquals(listOf("text:tiger", "enter"), sent)
        assertTrue("the Enter went: spent", delivered)
        assertTrue("the draft is never offered again", gone)
    }

    @Test fun p1GrokFailedReadAfterEnterSpendsTheAnswer() = fixture("grok", "02-question") {
        readSelectedPane()
        val prompt = shown()
        afterKeys = { keys -> when (keys) {
            "z" -> screen("grok", "03-pressed-z")
            "enter" -> { afterGuardedVisibleRead = { throw IllegalStateException("read failed after Enter") }; null }
            else -> null
        } }
        afterText = screen("grok", "04-typed")
        val (delivered, gone) = sendDraft(prompt, prompt.choice("Type your answer"), "purple")
        assertEquals(listOf("z", "text:purple", "enter"), sent)
        assertTrue(delivered)
        assertTrue(gone)
    }

    @Test fun p1NoEnterNoSpend() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        afterText = screen("copilot", "08-on-other")
        val (delivered, gone) = sendDraft(prompt, prompt.choice("Other"), "tiger")
        assertEquals(listOf("text:tiger"), sent)
        assertFalse("no Enter: the answer is kept", delivered)
        assertFalse(gone)
    }

    // PR #31 review 2: Send, then When idle with the same answer while it waits for its read-back: queued never.
    @Test fun p2WhenIdleDuringAnInFlightAnswerIsNotQueued() = fixture("copilot", "07-q2") {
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
        assertTrue(vm.answerInFlight("p1"))
        assertFalse(vm.queueComposerWhenIdle(pane, "tiger", card, preview = false))
        assertEquals(ANSWER_ALREADY_SENDING, vm.notice)
        assertEquals(0, vm.queued.size)
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger", "enter"), sent)
        assertEquals("nothing queued to send after the question closes", 0, vm.queued.size)
    }

    // PR #31 review 4: the Chat button and the dispatch both use Copilot's structural Other row.
    @Test fun p4CopilotModelWrittenRowIsNotATypedRowAndItsTypedAnswerSendsNothing() = fixture("copilot", "07-q2") {
        frame = frame.replace("   Fox", "   None of the above")
        readSelectedPane()
        val prompt = shown()
        val none = prompt.choice("None of the above")
        assertTrue("the generic label rule would take it", isTypedAnswerChoice(none.label))
        assertFalse("the Chat button does not open a field for it", isCardTypedRow(prompt, none))
        assertTrue(isCardTypedRow(prompt, prompt.choice("Other")))
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, none, "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("no generic text plus Enter on a Copilot ask", emptyList<String>(), sent)
        assertFalse(delivered)
        val grok = card("grok", "02-question")
        assertTrue("other agents keep the label rule", isCardTypedRow(grok, grok.choice("Type your answer")))
    }

    // PR #31 review 6: a prefilled box differing only in spacing is not the answer: never submitted.
    @Test fun p6CopilotPrefilledBoxWithOtherSpacingIsNotSubmitted() = fixture("copilot", "09-typed-direct") {
        frame = frame.replace("❯ tiger", "❯ big  cat")
        readSelectedPane()
        val prompt = shown()
        assertEquals("big  cat", prompt.copilotOtherInput)
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "big cat") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
        assertEquals(FREE_TEXT_FIELD_HOLDS_TEXT, vm.notice)
    }

    @Test fun p6CopilotBoxComparisonIsExactExceptProvenWraps() {
        val one = card("copilot", "09-typed-direct")
        assertTrue(copilotBoxHolds(one, "tiger"))
        assertFalse(copilotBoxHolds(one, "tiger "))
        assertFalse(copilotBoxHolds(one, "Tiger"))
        val spaced = checkNotNull(detectPrompt(screen("copilot", "09-typed-direct").replace("❯ tiger", "❯ big  cat"), blocked = true, agent = "copilot"))
        assertFalse(copilotBoxHolds(spaced, "big cat"))
        assertTrue(copilotBoxHolds(spaced, "big  cat"))
        // The real wrapped capture: the wrap boundaries are the only places a space may be taken.
        val wrapped = card("copilot", "33-narrow-long-typed")
        assertTrue(checkNotNull(wrapped.copilotOtherRows).size > 1)
        assertTrue("read back right after this app typed it", copilotBoxHolds(wrapped, longAnswer, typedHere = true))
        assertFalse(copilotBoxHolds(wrapped, longAnswer.replace("jungle cat", "jungle  cat"), typedHere = true))
        assertFalse(copilotBoxHolds(wrapped, longAnswer.replace(" ", ""), typedHere = true))
    }

    // ---- Codex's re-review of fix round 1 (dd1b7196, BLOCK 3) ----

    // PR #31 re-review 1: the real wrapped capture holds "... far away" / "India ...". The wrap cannot show
    // whether that space was typed, so a prefilled wrapped box proves neither answer.
    @Test fun r1WrappedPrefillDiffersOnlyAtTheWrapIsNotTheAnswer() {
        val wrapped = card("copilot", "33-narrow-long-typed")
        assertEquals(listOf("a very large striped jungle cat from far away", "India that hunts alone at night near rivers"), wrapped.copilotOtherRows)
        val joined = longAnswer.replace("away India", "awayIndia")
        assertFalse("the boundary-only difference", copilotBoxHolds(wrapped, joined))
        assertFalse("not even the observed text, as a prefill", copilotBoxHolds(wrapped, longAnswer))
    }

    @Test fun r1WrappedPrefillIsLeftUntouchedForEitherSpelling() {
        for (answer in listOf(longAnswer.replace("away India", "awayIndia"), longAnswer)) fixture("copilot", "33-narrow-long-typed") {
            readSelectedPane()
            val prompt = shown()
            var delivered = false
            vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), answer) { delivered = true }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("no Enter on a box the wrap leaves ambiguous: $answer", emptyList<String>(), sent)
            assertFalse(delivered)
            assertEquals(FREE_TEXT_FIELD_HOLDS_TEXT, vm.notice)
        }
    }

    // PR #31 re-review 1: a single-row box with a leading space the user typed is not the trimmed answer.
    @Test fun r1LeadingSpaceInTheBoxIsObservedAndNotSubmitted() = fixture("copilot", "09-typed-direct") {
        frame = frame.replace("❯ tiger", "❯  tiger")
        readSelectedPane()
        val prompt = shown()
        assertEquals(" tiger", prompt.copilotOtherInput)
        assertFalse(copilotBoxHolds(prompt, "tiger"))
        var delivered = false
        vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(emptyList<String>(), sent)
        assertFalse(delivered)
        assertEquals(FREE_TEXT_FIELD_HOLDS_TEXT, vm.notice)
    }

    // The wrapped read-back after this app typed into the empty box still matches (the real capture 33).
    @Test fun r1LongAnswerTypedIntoTheEmptyBoxIsReadBackAcrossTheWrap() {
        val wrappedRows = Regex("""❯ a very large striped jungle cat from far away\r?\n  India that hunts alone at night near rivers""")
        val typedScreen = screen("copilot", "33-narrow-long-typed")
        val empty = typedScreen.replace(wrappedRows, "❯ Type your answer...")
        assertTrue("the box rows were replaced", empty != typedScreen)
        fixture("copilot", "33-narrow-long-typed") {
            frame = empty
            readSelectedPane()
            val prompt = shown()
            assertEquals("", prompt.copilotOtherInput)
            afterText = typedScreen
            afterKeys = { keys -> if (keys == "enter") screen("copilot", "34-narrow-long-receipt") else null }
            var delivered = false
            vm.answerTyped(vm.paneTextTarget, prompt, prompt.choice("Other"), longAnswer) { delivered = true }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("text:$longAnswer", "enter"), sent)
            assertTrue(vm.notice, delivered)
        }
    }

    // PR #31 re-review 2: the link drops at the final Enter after its exec went out (no ExecResult, a LinkDown):
    // the Enter may have reached the pane, so the answer is spent and a later Send after reconnect sends nothing.
    @Test fun r2LostAckAfterTheEnterStartedSpendsTheAnswer() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        afterText = screen("copilot", "09-typed-direct")
        dropLinkOnKeys = "enter"
        dropLinkAfterStart = true
        val (delivered, gone) = sendDraft(prompt, prompt.choice("Other"), "tiger")
        assertEquals(listOf("text:tiger", "enter"), sent)
        assertTrue("the Enter may have gone in: spent", delivered)
        assertTrue("the draft is never offered again", gone)
        reconnected()
        val target = checkNotNull(vm.paneTextTarget)
        assertNull("nothing left for a later Send", vm.chatAnswerDraft(target.server, "p1"))
        assertEquals("nothing was sent again", listOf("text:tiger", "enter"), sent)
    }

    // The other side: the link drops before the Enter's exec went out (nothing reached the pane). The draft stays,
    // and after the reconnect a later Send presses Enter on the box that holds exactly the answer, once.
    @Test fun r2LinkDownBeforeTheEnterStartedKeepsTheDraftForALaterSend() = fixture("copilot", "08-on-other") {
        readSelectedPane()
        val prompt = shown()
        afterText = screen("copilot", "09-typed-direct")
        dropLinkOnKeys = "enter"
        dropLinkAfterStart = false
        val (delivered, gone) = sendDraft(prompt, prompt.choice("Other"), "tiger")
        assertEquals("the Enter never went", listOf("text:tiger"), sent)
        assertFalse("not spent", delivered)
        assertFalse("the draft is kept", gone)
        reconnected()
        readSelectedPane()
        val again = shown()
        assertEquals("tiger", again.copilotOtherInput)
        afterKeys = { keys -> if (keys == "enter") screen("copilot", "10-after-tiger") else null }
        val target = checkNotNull(vm.paneTextTarget)
        assertEquals("the kept draft", "tiger", checkNotNull(vm.chatAnswerDraft(target.server, "p1")).text)
        // The later Send: Other picked again on the refreshed card, with the kept text.
        val (delivered2, gone2) = sendDraft(again, again.choice("Other"), "tiger")
        assertEquals("Enter only, once: the box already holds exactly the answer (${vm.notice})", listOf("text:tiger", "enter"), sent)
        assertTrue(vm.notice, delivered2)
        assertTrue(gone2)
    }

    @Test fun `grok 1_0_106 two-question ask reads as a keyed card`() {
        fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

        val q1Plain = res("/captures/hd2217-grok-ask/grok-1.0.106-ask2-q1.txt")
        val q1 = checkNotNull(grokAskQuestion(q1Plain)) { "q1 plain should parse" }
        assertTrue(q1.grokAsk)
        assertEquals(1 to 2, q1.grokStep)
        assertEquals("Question 1/2: Which database should demo-box use?", q1.question)
        assertEquals(listOf("SQLite", "Postgres", "Type your answer…"), q1.choices.map { it.label })
        assertEquals(listOf("1", "2", GROK_WRITE_IN), q1.choices.map { it.keys })
        assertEquals("Use SQLite for demo-box.", q1.choices[0].description)
        assertEquals("Use Postgres for demo-box.", q1.choices[1].description)

        val q2Plain = res("/captures/hd2217-grok-ask/grok-1.0.106-ask2-q2.txt")
        val q2 = checkNotNull(grokAskQuestion(q2Plain)) { "q2 plain should parse" }
        assertTrue(q2.grokAsk)
        assertEquals(2 to 2, q2.grokStep)
        assertEquals("Question 2/2: Which port should demo-box listen on?", q2.question)
        assertEquals(listOf("8080", "9090", "Type your answer…"), q2.choices.map { it.label })
        assertEquals(listOf("1", "2", GROK_WRITE_IN), q2.choices.map { it.keys })
        assertEquals("Listen on port 8080.", q2.choices[0].description)
        assertEquals("Listen on port 9090.", q2.choices[1].description)

        val c6 = checkNotNull(grokAskQuestion(res("/qcorpus/grok/06-two-questions/scrollback.txt"))) { "qcorpus 06 should parse" }
        assertTrue(c6.grokAsk)
        assertEquals(1 to 2, c6.grokStep)
        assertEquals("Question 1/2: What size should the new dashboard card be?", c6.question)
        assertEquals(listOf("Small", "Large", "Type your answer…"), c6.choices.map { it.label })
        assertEquals("One row tall.", c6.choices[0].description)
        assertEquals("Four rows tall with a chart.", c6.choices[1].description)

        val c7 = checkNotNull(grokAskQuestion(res("/qcorpus/grok/07-four-questions/scrollback.txt"))) { "qcorpus 07 should parse" }
        assertTrue(c7.grokAsk)
        assertEquals(1 to 4, c7.grokStep)
        assertEquals("Question 1/4: What size should the card be?", c7.question)
        assertEquals(listOf("Small", "Large", "Type your answer…"), c7.choices.map { it.label })
        assertEquals("One row.", c7.choices[0].description)
        assertEquals("Four rows.", c7.choices[1].description)

        val q1Ansi = res("/captures/hd2217-grok-ask/grok-1.0.106-ask2-q1.ansi")
        val detected = checkNotNull(detectPrompt(q1Ansi, blocked = true, agent = "grok")) { "detectPrompt on q1 ansi" }
        assertTrue(detected.grokAsk)
        assertEquals(1 to 2, detected.grokStep)
        assertEquals(q1.question, detected.question)
        assertEquals(q1.choices, detected.choices)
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
