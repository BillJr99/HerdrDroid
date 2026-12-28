package com.billmongan.herdrdroid

import android.os.Looper
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.robolectric.Shadows.shadowOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.*
import com.billmongan.herdrdroid.transcript.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StructuredForms237Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private fun screen(path: String, agent: String) = checkNotNull(detectPrompt(
        checkNotNull(javaClass.getResource("/screens/$path")).readText(), true, agent))
    private fun call(name: String, input: String, state: ToolState = ToolState.RUNNING) =
        ToolItem("key", "id", name, name, "other", input, null, null, null, state)
    private val season = """{"questions":[{"question":"Which seasons do you like best?","multiple":true,
        "options":[{"label":"Spring","description":"Full spring note"},"Summer","Autumn"]}]}"""

    @Test fun openCodeLogOnlyChangesTheWordsShownOnTheMatchingTab() {
        val agent = "opencode-work"
        val p = screen("opencode/captured-2.3.2-dialogs/question-tab2-60.ansi", "opencode")
        assertTrue(StructuredQuestions.isStructuredAgent(agent))
        val state = StructuredQuestions.fromItems(agent, listOf(call("question", season))) as LogQuestionState.Open
        assertTrue(state.question.multi)
        val decorated = checkNotNull(StructuredQuestions.resolve(p, state, agent, true))
        assertEquals(p, decorated)
        assertTrue(cardAnswerStillFits(p, decorated))
        assertEquals("Full spring note", decorated.displayChoiceNote(p.choices.first()))
        assertEquals(p.choices.last().label, decorated.displayChoiceLabel(p.choices.last()))
        assertEquals(listOf("down", "enter"), menuKeys(decorated, p.choices[1]))
        assertNull(p.logDisplay)
        assertNull(StructuredQuestions.applyOpen(p.copy(question = "A different question"), state.question, agent).logDisplay)
        assertTrue(checkNotNull(StructuredQuestions.toCheckingCard(state.question, agent)).logChecking)
        val answered = StructuredQuestions.fromItems(agent, listOf(call("question", season, ToolState.OK)))
        assertNull(StructuredQuestions.resolve(p, answered, agent, false))
        assertSame(p, StructuredQuestions.resolve(p, answered, agent, true))
        assertSame(p, StructuredQuestions.resolve(p, LogQuestionState.Unavailable, agent, false))
    }

    @Test fun codexQueueAcknowledgmentDoesNotAnswerThePicker() {
        val p = screen("codex/derived-2.2.15-queued-question/picker.txt", "codex")
        val label = p.choices.first().label
        val input = """{"questions":[{"title":${JSONObject.quote(p.question)},"options":[
            {"label":${JSONObject.quote(label)},"description":"From the session"},${JSONObject.quote(p.choices[1].label)}]}]}"""
        val async = call("request_user_input_async", input, ToolState.OK)
        assertTrue(StructuredQuestions.isStructuredAgent("codex"))
        val open = StructuredQuestions.fromItems("codex", listOf(async)) as LogQuestionState.Open
        val decorated = checkNotNull(StructuredQuestions.resolve(p, open, "codex", true))
        assertEquals(p, decorated)
        assertTrue(cardAnswerStillFits(p, decorated))
        assertEquals("From the session", decorated.displayChoiceNote(p.choices.first()))
        assertEquals(setOf("1", "2"), decorated.logDisplay?.choices?.keys)
        assertTrue(StructuredQuestions.fromItems("codex", listOf(call("request_user_input", input))) is LogQuestionState.Open)
        // Any later message ends the log's part, but the picker still on the screen keeps its card.
        for (words in listOf(label, "Also update the notes")) {
            val later = StructuredQuestions.fromItems("codex", listOf(async, UserItem("reply", words)))
            assertTrue(later is LogQuestionState.Clear)
            assertSame(p, StructuredQuestions.resolve(p, later, "codex", false))
            assertSame(p, StructuredQuestions.resolve(p, later, "codex", true))
        }
    }

    @Test fun theLivePickerStillDeterminesWhichKeysAreSent() {
        fun raw(name: String) = checkNotNull(javaClass.getResource(
            "/screens/codex/derived-2.2.15-queued-question/$name.txt")).readText().trimEnd()
        val f = SuccessiveCardAnswerTest.Fixture("codex", raw("picker"))
        try {
            with(f) {
                val plain = shown()
                val input = """{"questions":[{"title":${JSONObject.quote(plain.question)},"options":[
                    ${JSONObject.quote(plain.choices[0].label)},
                    {"label":${JSONObject.quote(plain.choices[1].label)},"description":"Complete session note"}]}]}"""
                val item = JSONObject().put("k", "k").put("t", "tool").put("id", "call")
                    .put("name", "request_user_input_async").put("input", input).put("state", "ok")
                logRead = { JSONObject().put("ok", true).put("cur", JSONObject().put("off", 1))
                    .put("reset", true).put("items", org.json.JSONArray().put(item)).toString() }
                runBlocking { vm.readTranscript("p1") }
                shadowOf(Looper.getMainLooper()).idle()
                readSelectedPane()
                val card = checkNotNull(vm.cardParse("p1", vm.paneText))
                assertEquals("Complete session note", card.displayChoiceNote(card.choices[1]))
                assertTrue(cardAnswerStillFits(plain, card))
                afterKeys = { when (it) {
                    "down" -> raw("picker-row2")
                    "enter" -> raw("after")
                    else -> null
                } }
                vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.cardTarget("p1")))
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(listOf("down", "enter"), sent)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun noLogCanTurnAnApprovalOrReviewIntoAQuestion() {
        val state = StructuredQuestions.fromItems("opencode", listOf(call("question", season))) as LogQuestionState.Open
        val review = screen("opencode/captured-2.3.2-dialogs/question-submit-60.ansi", "opencode")
        assertSame(review, StructuredQuestions.resolve(review, state, "opencode", true))
        val approval = Prompt(state.question.question, listOf(Choice("Allow", "1", false)), openCodePermission = true)
        assertSame(approval, StructuredQuestions.resolve(approval, LogQuestionState.Clear(state.question), "opencode", false))
        assertEquals(LogQuestionState.Unavailable, StructuredQuestions.fromItems("codex", listOf(call("request_user_input", "{"))))
    }
}
