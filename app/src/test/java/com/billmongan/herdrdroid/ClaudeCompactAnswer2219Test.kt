package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CLAUDE_CHECKBOX_ACTION
import com.billmongan.herdrdroid.herdr.LoggedAsk
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionCaptures
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.ui.ChatFallback
import com.billmongan.herdrdroid.ui.rawAnswerNote
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.19 (the user, 2026-12-17: "no refusals no failed renders"): a Claude question too tall for its pane hides some of
 * its options ("↑ 3 more lines · +3 more options", or "↓ 4 more" in the list). It is answered from Chat: the whole
 * question comes from the session log, the highlight is moved with the arrows and read again, and Enter or Space goes
 * only when the screen shows the chosen option highlighted. Card hd2219-compact-answer.
 *
 * Every screen is a capture of Claude Code 2.1.352 (captures/hd2219/compact-answer; c1.json to c3.json are the calls
 * it was asked to make): w1 and w2 at 92x13, n at 40x14, m at 40x17, f at 94x28. The fake pane answers each key with
 * the screen Claude really drew for it.
 */
@RunWith(AndroidJUnit4::class)
class ClaudeCompactAnswer2219Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd2219/compact-answer/$name")) { name }.readText()
    private fun raw(name: String) = res("$name.visible.ansi")
    private fun label(q: Int, o: Int) = "Option $q.$o with a fairly long label to wrap"
    private fun bare(s: String) = s.replace(Regex("""^\[[ ✔]] """), "")

    private fun card(name: String, log: String): Prompt? = runBlocking {
        QuestionCaptures.pipelineCard(raw(name), "claude", true, null, LoggedAsk.parse(res("$log.json"))) { null }
    }

    // ---- the card ----

    @Test fun everyHiddenOptionViewIsAWholeAnswerableCard() {
        data class Want(val name: String, val log: String, val q: Int, val multi: Boolean, val focus: String)
        val action = CLAUDE_CHECKBOX_ACTION
        val wants = listOf("n-t1-0" to "1", "n-t1-down1" to "2", "n-t1-down3" to "4", "n-t1-down4" to "5").map { Want(it.first, "c2", 0, false, it.second) } +
            listOf("w1-0" to "1", "w1-at2" to "2", "w1-at3" to "3", "w1-at4" to "4", "w1-at5" to "5").map { Want(it.first, "c1", 0, false, it.second) } +
            listOf("m-t2-at4" to "4", "m-t2-up1" to "3", "m-t2-at1-toggled" to "1", "m-t2-at5" to "5", "m-t2-next" to action,
                "w2-0" to "1", "w2-at3-toggled" to "3", "w2-at5" to "5", "w2-typed" to "5", "w2-typed-enter" to action, "w3-back" to "4")
                .map { Want(it.first, "c2", 1, true, it.second) } +
            listOf("f1-0" to "1", "f1-at2" to "2", "f1-at2-toggled" to "2", "f1-next" to action).map { Want(it.first, "c3", 0, true, it.second) } +
            listOf("f2-0" to "1", "f2-at3" to "3").map { Want(it.first, "c3", 1, false, it.second) }
        for (w in wants) {
            val q = checkNotNull(LoggedAsk.parse(res("${w.log}.json"))).questions[w.q]
            val p = checkNotNull(card(w.name, w.log)) { w.name }
            assertFalse("${w.name} answers in Chat", p.terminalReview)
            assertTrue("${w.name} claudeAsk", p.claudeAsk)
            assertEquals("${w.name} question", q.question, p.question)
            assertEquals("${w.name} options", q.labels + "Type something else", p.choices.map { bare(it.label) })
            assertEquals("${w.name} descriptions", q.descriptions, p.choices.dropLast(1).map { it.description })
            assertEquals("${w.name} multi", w.multi, p.multi)
            assertEquals("${w.name} action", if (w.multi) "Next" else null, p.claudeCheckboxAction?.label)
            assertEquals("${w.name} rows in Claude's order", p.choices.map { it.keys } + listOfNotNull(action.takeIf { w.multi }), p.answerRows().map { it.keys })
            assertEquals("${w.name} focus", w.focus, p.selected)
            assertEquals("${w.name} current tab", w.q, p.shownParts().tabs.indexOfFirst { it.current }.coerceAtLeast(0))
        }
    }

    /** A tick Claude shows is on the card; one it hides is not guessed. */
    @Test fun onlyTicksOnScreenAreShown() {
        val p = checkNotNull(card("w2-at3-toggled", "c2"))
        assertEquals(listOf(label(2, 1), "[ ] ${label(2, 2)}", "[✔] ${label(2, 3)}", label(2, 4)), p.choices.take(4).map { it.label })
    }

    /** With no highlighted option on screen, another question in the log, or no log, nothing is offered to tap. */
    @Test fun whatTheScreenDoesNotProveIsNeverAnswerable() {
        for (p in listOf(card("n-t2-0", "c2"), card("w1-0", "c3"), card("f1-0", "c2")))
            assertTrue("$p", p == null || p.terminalReview || p.choices.isEmpty())
        val noLog = runBlocking { listOf("n-t1-0", "w1-0", "w1-at5", "m-t2-at4", "f1-0", "f2-at3").map { n ->
            n to QuestionCaptures.pipelineCard(raw(n), "claude", true, null, null) { null } } }
        for ((n, p) in noLog) assertTrue("$n: ${p?.choices?.map { it.label }}", p == null || p.terminalReview && p.choices.isEmpty())
    }

    // ---- answering ----

    /** The pane as Claude draws it: [focus] maps the highlighted row (6 is Next) to its screen, [on] the other keys. */
    private inner class Sim(val focus: Map<Int, String>, var at: Int, val on: (String, Int) -> String?) {
        fun press(keys: String): String? {
            val step = keys.split(" ")
            if (step.all { it == "down" || it == "up" }) {
                at = (at + step.sumOf { if (it == "down") 1 as Int else -1 }).coerceIn(1, focus.keys.max())
                return focus[at]?.let(::raw)
            }
            return on(keys, at)?.let(::raw)
        }
    }

    private val single = mapOf(1 to "w1-0", 2 to "w1-at2", 3 to "w1-at3", 4 to "w1-at4", 5 to "w1-at5")
    private val multi = mapOf(1 to "w2-0", 4 to "w3-back", 5 to "w2-at5", 6 to "w2-typed-enter")

    private fun fixture(screen: String, log: String, sim: Sim, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", raw(screen))
        try {
            f.vm.transcriptPane = "p1"
            val items = listOf(ToolItem("ask", "ask", "AskUserQuestion", "AskUserQuestion", "ask", res("$log.json"),
                null, null, null, ToolState.RUNNING))
            val state = AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }.get(f.vm)
            @Suppress("UNCHECKED_CAST")
            (state as MutableState<List<Item>>).value = items
            f.status(Status.NEEDS_YOU)
            f.afterKeys = sim::press
            repeat(3) { f.readSelectedPane() }
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.chat(): Prompt =
        checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude")) { "no chat card" }
            .also { assertTrue("an answerable card: $it", it.choices.isNotEmpty() && !it.terminalReview) }

    private fun SuccessiveCardAnswerTest.Fixture.tap(p: Prompt, key: String): String? {
        var said: String? = null
        vm.answerChoice("p1", p, p.answerRows().single { it.keys == key }, target = checkNotNull(vm.cardTarget("p1")), feedback = { said = it })
        drainWithTime { !vm.answerInFlight("p1") }
        return said
    }

    private fun SuccessiveCardAnswerTest.Fixture.type(p: Prompt, text: String): Pair<Boolean, String?> {
        var said: String? = null
        var delivered = false
        vm.answerTyped(checkNotNull(vm.cardTarget("p1")), p, p.choices.single { it.keys == "5" }, text, feedback = { said = it }) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        return delivered to said
    }

    @Test fun aHiddenOptionIsReachedCheckedAndEntered() =
        fixture("w1-0", "c1", Sim(single, 1) { k, at -> "w1-after".takeIf { k == "enter" && at == 4 } }) {
            assertEquals(null, tap(chat(), "4"))
            assertEquals("the keys move, then Enter goes alone after the read", listOf("down down down", "enter"), sent)
        }

    @Test fun readingTheCardNeverMovesTheHighlight() =
        fixture("w1-0", "c1", Sim(single, 1) { _, _ -> null }) {
            chat()
            assertTrue("$sent", sent.isEmpty())
        }

    @Test fun theHighlightedOptionNeedsOnlyEnter() =
        fixture("w1-at3", "c1", Sim(single, 3) { k, _ -> "w1-after".takeIf { k == "enter" } }) {
            assertEquals(null, tap(chat(), "3"))
            assertEquals(listOf("enter"), sent)
        }

    /** The highlight moved at the computer after the card was drawn: the keys start from where it is now. */
    @Test fun theMoveStartsFromTheHighlightOnScreenNow() {
        val sim = Sim(single, 1) { k, _ -> "w1-after".takeIf { k == "enter" } }
        fixture("w1-0", "c1", sim) {
            val p = chat()
            sim.at = 4; frame = raw("w1-at4")
            assertEquals(null, tap(p, "2"))
            assertEquals(listOf("up up", "enter"), sent)
        }
    }

    /** One arrow of the batch is lost: the highlight is read, corrected, and only then Enter goes. */
    @Test fun aLostArrowIsCorrectedBeforeEnter() {
        var lost = true
        val sim = Sim(single, 1) { k, at -> "w1-after".takeIf { k == "enter" && at == 4 } }
        fixture("w1-0", "c1", sim) {
            afterKeys = { k -> if (k == "down down down" && lost) { lost = false; sim.press("down down") } else sim.press(k) }
            assertEquals(null, tap(chat(), "4"))
            assertEquals(listOf("down down down", "down", "enter"), sent)
        }
    }

    /** Claude redraws the same question between the read and the key: refused on the computer, read again, then sent. */
    @Test fun aHarmlessRedrawBeforeTheKeyIsReadAgain() =
        fixture("w1-at3", "c1", Sim(single, 3) { k, _ -> "w1-after".takeIf { k == "enter" } }) {
            val p = chat()
            var once = true
            beforeCheck = { if (once) { once = false; frame = raw("w1-at3").replace("\u276f", "\u001B[1m\u276f\u001B[0m") } }
            assertEquals(null, tap(p, "3"))
            assertEquals(1, cardChecksRefused)
            assertEquals(listOf("enter"), sent)
        }

    /** The highlight moved between the read and Enter: nothing is entered on the other option. */
    @Test fun aHighlightMovedBeforeEnterIsNeverEntered() =
        fixture("w1-at3", "c1", Sim(single, 3) { _, _ -> null }) {
            val p = chat()
            beforeCheck = { frame = raw("w1-at2") }
            tap(p, "3")
            assertTrue("$sent", sent.isEmpty())
        }

    /** Arrows that change nothing: no Enter, and the terminal's keys are offered in Chat. */
    @Test fun anUnconfirmedHighlightSendsNoEnterAndOffersTheRawKeys() =
        fixture("w1-0", "c1", Sim(single, 1) { _, _ -> null }) {
            afterKeys = { null }
            val said = tap(chat(), "4")
            assertEquals(listOf("down down down"), sent)
            assertTrue("$said", ChatFallback.isRefusal(said))
            assertNotNull("the raw-key panel is armed", vm.rawAnswerNote("p1"))
        }

    /** The move lands where Claude cuts the highlighted row off: nothing is picked blind. */
    @Test fun aHighlightCutOffScreenIsNeverEntered() {
        val rows = mapOf(1 to "n-t2-0", 2 to "n-t2-0", 3 to "n-t2-0", 4 to "n-t2-0", 5 to "m-t2-at5", 6 to "m-t2-next")
        fixture("m-t2-at5", "c2", Sim(rows, 5) { _, _ -> null }) {
            val said = tap(chat(), "2")
            assertTrue("only arrows went: $sent", sent.isNotEmpty() && sent.all { k -> k.split(" ").all { it == "up" || it == "down" } })
            assertTrue("$said", ChatFallback.isRefusal(said))
        }
    }

    /** Another question replaced it before the keys: nothing goes. */
    @Test fun anotherQuestionOnScreenGetsNoKeys() =
        fixture("w1-0", "c1", Sim(single, 1) { _, _ -> null }) {
            val p = chat()
            frame = raw("f2-0")
            tap(p, "4")
            assertTrue("$sent", sent.isEmpty())
        }

    @Test fun aMultiSelectOptionIsTickedWithSpaceOnceAndConfirmed() =
        fixture("m-t2-at4", "c2", Sim(mapOf(1 to "m-t2-at1-toggled", 3 to "m-t2-up1", 4 to "m-t2-at4"), 4) { _, _ -> null }) {
            // Option 1 before its tick: the captured screen with the box empty.
            val one = raw("m-t2-at1-toggled")
            afterKeys = { k -> when (k) { "up up up" -> one.replace("[✔]", "[ ]"); "space" -> one; else -> null } }
            assertEquals(null, tap(chat(), "1"))
            assertEquals(listOf("up up up", "space"), sent)
            assertTrue("${vm.notice}", vm.notice.orEmpty().startsWith("Ticked"))
        }

    @Test fun nextIsReachedAndEntered() =
        fixture("w2-0", "c2", Sim(multi, 1) { k, at -> "w3-submit".takeIf { k == "enter" && at == 6 } }) {
            assertEquals(null, tap(chat(), CLAUDE_CHECKBOX_ACTION))
            assertEquals(listOf("down down down down down", "enter"), sent)
        }

    /** The Submit step after it is the ordinary review card. */
    @Test fun submitAnswersAfterTheCompactQuestions() =
        fixture("w3-submit", "c2", Sim(mapOf(1 to "w3-submit"), 1) { _, _ -> null }) {
            val p = chat()
            assertEquals(listOf("Submit answers", "Cancel"), p.choices.map { it.label })
            vm.answerChoice("p1", p, p.choices[0], target = checkNotNull(vm.cardTarget("p1")))
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("enter", sent.first())
        }

    @Test fun aTypedAnswerIsReadBackBeforeEnter() {
        val sim = Sim(mapOf(1 to "n-t1-0", 2 to "n-t1-down1", 4 to "n-t1-down3", 5 to "n-t1-down4"), 1) { k, _ -> "n-t2-0".takeIf { k == "enter" } }
        fixture("n-t1-0", "c2", sim) {
            afterTextFn = { raw("n-t1-typed").takeIf { _ -> it == "my own typed answer" } }
            assertEquals(true to null, type(chat(), "my own typed answer"))
            assertEquals(listOf("down down down down", "text:my own typed answer", "enter"), sent)
        }
    }

    @Test fun aTypedAnswerOnAMultiSelectIsTickedAndLandsOnNext() =
        fixture("w2-at5", "c2", Sim(multi, 5) { k, _ -> "w2-typed-enter".takeIf { k == "enter" } }) {
            afterTextFn = { raw("w2-typed") }
            assertEquals(true to null, type(chat(), "another check"))
            assertEquals(listOf("text:another check", "enter"), sent)
        }

    /** The field shows something else than what was typed: no Enter, and the draft is kept. */
    @Test fun typedTextThatDoesNotShowIsNotEntered() =
        fixture("n-t1-down4", "c2", Sim(mapOf(5 to "n-t1-down4"), 5) { _, _ -> null }) {
            afterTextFn = { raw("n-t1-typed") }
            val (delivered, said) = type(chat(), "a different answer")
            assertFalse(delivered)
            assertEquals(listOf("text:a different answer"), sent)
            assertTrue("$said", ChatFallback.isRefusal(said))
        }

    /** A field that already holds other text is left alone. */
    @Test fun aFieldWithOtherTextIsLeftAlone() =
        fixture("n-t1-typed", "c2", Sim(mapOf(5 to "n-t1-typed"), 5) { _, _ -> null }) {
            val (delivered, said) = type(chat(), "a different answer")
            assertFalse(delivered)
            assertTrue("$sent", sent.isEmpty())
            assertTrue("$said", ChatFallback.isRefusal(said))
        }

    /** Enter went but the question still shows: said so, never pressed twice. */
    @Test fun anEnterThatChangesNothingIsReportedNotRepeated() =
        fixture("w1-at3", "c1", Sim(single, 3) { _, _ -> null }) {
            val said = tap(chat(), "3")
            assertEquals(listOf("enter"), sent)
            assertTrue("$said", ChatFallback.isRefusal(said))
        }
}
