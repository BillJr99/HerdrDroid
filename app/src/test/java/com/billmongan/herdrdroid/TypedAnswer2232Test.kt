package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.isClaudeWriteInChoice
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.32 (the user, 2026-12-22: "I tried to type that as an answer to the first question but it said that it couldn't
 * verify the pane and wouldn't submit"): one tap on Send submits a typed answer to any question of a Claude menu.
 *
 * Every screen is a capture of Claude Code 2.1.355 (captures/hd2232/typed-answer): b and s at 94x28, c a four-question
 * menu there, n at 58x28, t at 42x28 where the menu hides rows, r a question answered before. For each question: 0open as asked, 1focus with the
 * typed row highlighted, 2typed with the text in it, 3after once Enter took it.
 */
@RunWith(AndroidJUnit4::class)
class TypedAnswer2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val short = "it was a separate allotment, because the shop's plan changed for a week"
    private val long = "$short, so please count both of them"

    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd2232/typed-answer/$name")) { name }.readText()
    private fun raw(name: String) = res("$name.ansi")

    private class Said(val delivered: Boolean, val why: String?, val sent: List<String>)

    /** Types [text] into question [set] of the call [log], the pane drawing what Claude drew for each key. */
    private fun type(set: String, log: String, text: String, downs: Int = 3,
        frame: String = raw("$set-0open"), keys: ((String) -> String?)? = null, typed: ((String) -> String)? = null,
        change: SuccessiveCardAnswerTest.Fixture.() -> Unit = {}): Said {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try {
            f.vm.transcriptPane = "p1"
            val state = AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }.get(f.vm)
            @Suppress("UNCHECKED_CAST")
            (state as MutableState<List<Item>>).value = listOf(ToolItem("ask", "ask", "AskUserQuestion", "AskUserQuestion", "ask",
                res("$log.json"), null, null, null, ToolState.RUNNING))
            f.status(Status.NEEDS_YOU)
            f.afterKeys = keys ?: { k -> when (k) {
                List(downs) { "down" }.joinToString(" ") -> raw("$set-1focus")
                "enter" -> raw("$set-3after")
                else -> null
            } }
            f.afterTextFn = typed ?: { raw("$set-2typed") }
            repeat(3) { f.readSelectedPane() }
            val card: Prompt = checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Claude")) { "$set: no card" }
            assertTrue("$set answers in Chat: $card", card.choices.isNotEmpty() && !card.terminalReview)
            val row = card.choices.single { card.isClaudeWriteInChoice(it) || isTypedAnswerChoice(it.label) }
            f.change()
            var why: String? = null
            var delivered = false
            f.vm.answerTyped(checkNotNull(f.vm.cardTarget("p1")), card, row, text, feedback = { why = it }) { delivered = true }
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            return Said(delivered, why, f.sent.map { it.replace("'\"'\"'", "'") })
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun submits(set: String, log: String, text: String, downs: Int = 3, frame: String = raw("$set-0open")) {
        val s = type(set, log, text, downs, frame)
        assertEquals("$set: ${s.why}", listOf(List(downs) { "down" }.joinToString(" "), "text:$text", "enter"), s.sent)
        assertTrue("$set: ${s.why}", s.delivered)
    }

    @Test fun aOneRowAnswerToTheFirstOfTwoQuestions() = submits("b1", "ask2", short)
    @Test fun aWrappedAnswerToTheSecondOfTwoQuestions() = submits("b2", "ask2", long)
    @Test fun aWrappedAnswerToTheFirstOfFourQuestions() = submits("c1", "ask4", long)
    @Test fun aWrappedAnswerToTheSecondOfFourQuestions() = submits("c2", "ask4", long)
    /** Claude ticks the row as the text goes in; Enter moves on to Next and keeps the tick. */
    @Test fun aWrappedAnswerToAMultiSelect() = submits("c3", "ask4", long)
    @Test fun aWrappedAnswerToTheLastQuestion() = submits("c4", "ask4", long, downs = 2)
    @Test fun aWrappedAnswerToAMenuOfOneQuestion() = submits("s1", "ask1", long)
    @Test fun aWrappedAnswerInANarrowPane() { submits("n1", "ask2", long); submits("n2", "ask2", long) }
    /** The menu fits its pane until the text wraps. (The top rows are put back by hand: the capture had lost them already.) */
    @Test fun aWrappedAnswerThatPushesTheMenuOffTheScreen() = submits("t1", "ask2", long, frame =
        "─".repeat(40) + "\n  Ask  Budget \$240   Expiry date \n   Submit\n" + raw("t1-0open").lines().joinToString("\n") { if ("↑" in it) "" else it })

    /** Back on a question answered with a long text: the old words go row by row, then the new ones are typed. */
    @Test fun aWrappedAnswerCanBeReplaced() {
        fun at(typed: String, tick: Boolean, second: String = "") = raw("r1-0open").let { it.substringBeforeLast("❯") + " " + it.substringAfterLast("❯") }.lines().let { rows ->
            val row = rows.indexOfLast { "4. " in it }
            (rows.take(row) + "  ❯ 4. $typed${if (tick) " ✔" else ""}" + listOfNotNull(second.takeIf(String::isNotEmpty)?.let { "       $it" }) +
                "" + "  ↑/↓ to navigate · enter to submit · ctrl+g to edit in Vim · esc to cancel").joinToString("\n")
        }
        val first = "it was a separate allotment, because the shop's plan changed for a week, so please"
        var clears = 0
        val s = type("r1", "ask2", short, frame = raw("r1-0open"), typed = { at(it.replace("'\"'\"'", "'"), false) }, keys = { k -> when (k) {
            "down down down" -> at(first, true, "count both of them")
            "ctrl+u" -> if (clears++ == 0) at(first, true) else at("Type something else", false)
            "enter" -> raw("b1-3after")
            else -> null
        } })
        assertEquals("${s.why}", listOf("down down down", "ctrl+u", "ctrl+u", "text:$short", "enter"), s.sent)
        assertTrue("${s.why}", s.delivered)
    }

    /** Half of the text on screen is not the answer: no Enter. */
    @Test fun halfTheTextIsNeverSubmitted() {
        val s = type("c1", "ask4", long) { afterTextFn = { raw("c1-2typed").replace("count both of them", "count both") } }
        assertFalse("${s.sent}", s.delivered)
        assertFalse("${s.sent}", "enter" in s.sent)
    }

    /** Another question on screen when the answer goes: nothing is typed into it. */
    @Test fun anotherQuestionGetsNothing() {
        val s = type("c1", "ask4", long) { frame = raw("c2-0open") }
        assertFalse(s.delivered)
        assertEquals(emptyList<String>(), s.sent)
    }
}
