package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.OmpAskWhole
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.TextQuestion
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * 2.3.7 slice 1: question cards built from Claude's AskUserQuestion and Oh My Pi's ask session log
 * records, with screen reading kept for highlight, verified key sending, and fallback.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class StructuredQuestions237Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun setUp() {
        ShadowTrace.setEnabled(false)
        OmpAskWhole.clear()
        PromptMemo.clear()
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun tearDown() {
        OmpAskWhole.clear()
        PromptMemo.clear()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun res(path: String): String =
        checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()

    private fun <T> AppViewModel.putState(name: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<T>).value = value
    }

    private fun transcriptJson(vararg items: JSONObject): String =
        JSONObject()
            .put("ok", true)
            .put("cur", JSONObject().put("off", items.size))
            .put("reset", true)
            .put("items", JSONArray(items.toList()))
            .toString()

    private fun toolJson(key: String, id: String, name: String, input: String, state: String): JSONObject =
        JSONObject()
            .put("k", key)
            .put("t", "tool")
            .put("id", id)
            .put("name", name)
            .put("input", input)
            .put("state", state)

    private fun textJson(key: String, text: String): JSONObject =
        JSONObject().put("k", key).put("t", "text").put("text", text)

    private fun ompColorHtml(): String = JSONObject().put(
        "html",
        "<form><fieldset><legend>Which color?</legend>" +
            "<label><input type=\"radio\" name=\"c\">Red</label>" +
            "<label><input type=\"radio\" name=\"c\">Green</label>" +
            "<label><input type=\"radio\" name=\"c\">Blue</label>" +
            "</fieldset></form>",
    ).toString()

    private fun ompColorJson(): String = JSONObject().put(
        "questions",
        JSONArray().put(
            JSONObject()
                .put("question", "Which color?")
                .put("multi", false)
                .put(
                    "options",
                    JSONArray()
                        .put(JSONObject().put("label", "Red").put("description", "Warm alert tint from log."))
                        .put(JSONObject().put("label", "Green").put("description", "Calm success tint from log."))
                        .put(JSONObject().put("label", "Blue").put("description", "Default theme tint from log.")),
                ),
        ),
    ).toString()

    private fun withFixture(agent: String, frame: String, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.body()
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.loadLiveLog(vararg items: JSONObject) {
        logRead = { transcriptJson(*items) }
        runBlocking { vm.readTranscript("p1") }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(TranscriptMode.ON, vm.transcriptState)
        assertFalse(vm.transcriptSaved)
    }

    /** Point 2 (Claude): open AskUserQuestion in log supplies full question text, option labels and notes while keeping live highlight and keys. */
    @Test fun point2ClaudeOpenLogSuppliesWordsAndNotesOverScreen() {
        // Real capture where the screen omits or truncates option descriptions; the log has the full notes.
        val screen = res("claudecorpus/q1-basic/t1-60.visible.txt")
            .replace("Matches the existing theme.", "")
            .replace("Signals success more strongly.", "")
            .replace("Stands out on dark backgrounds.", "")
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", screen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_color_1", "AskUserQuestion", askJson, "run"))
            readSelectedPane()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            assertEquals("Which color should the status badge use?", card.question)
            assertEquals("Blue (Recommended)", card.choices[0].label)
            assertEquals("Matches the existing theme.", card.choices[0].description)
            assertEquals("Green", card.choices[1].label)
            assertEquals("Signals success more strongly.", card.choices[1].description)
            assertEquals("Orange", card.choices[2].label)
            assertEquals("Stands out on dark backgrounds.", card.choices[2].description)
            assertEquals("1", card.selected)
        }
    }

    /** Point 2 (Oh My Pi): open ask call in log supplies full question words and option notes while keeping live highlight. */
    @Test fun point2OmpOpenLogSuppliesWordsAndNotesOverScreen() {
        val screen = res("captures/hd2215/omp/30-narrow-question.txt")
        withFixture("omp", screen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "call_omp_1", "ask", ompColorJson(), "run"))
            readSelectedPane()
            val card = checkNotNull(vm.cardParse("p1", vm.paneText))
            assertEquals("Which color?", card.question)
            assertEquals("Red", card.choices[0].label)
            assertEquals("Warm alert tint from log.", card.choices[0].description)
            assertEquals("Green", card.choices[1].label)
            assertEquals("Calm success tint from log.", card.choices[1].description)
            assertEquals("Blue", card.choices[2].label)
            assertEquals("Default theme tint from log.", card.choices[2].description)
            assertEquals("1", card.selected)
        }
    }

    /** Point 3: open call in log while screen is unreadable for a moment keeps the card with options and Checking badge. */
    @Test fun point3OpenLogWithUnreadableScreenShowsCheckingCard() {
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", "") {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_check_1", "AskUserQuestion", askJson, "run"))
            rule.runOnUiThread { vm.putState("paneReadProblem", "timed out after 3 s") }
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.waitForIdle()
            assertTrue(
                "Checking badge must be shown while screen is unreadable",
                rule.onAllNodesWithTag("card-checking", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue(
                "Logged question must stay shown",
                rule.onAllNodes(hasText("Which color should the status badge use?", substring = true), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue(
                "Logged option must stay shown",
                rule.onAllNodes(hasText("Blue (Recommended)", substring = true), useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty(),
            )
        }
    }

    /** Point 4: call answered in the log suppresses any card even while the old dialog text remains on screen. */
    @Test fun point4AnsweredLogSuppressesStaleScreenCard() {
        val claudeScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
        val askJson = res("asklog/q1-basic.json")
        withFixture("claude", claudeScreen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_done_1", "AskUserQuestion", askJson, "ok"))
            readSelectedPane()
            assertNull("answered Claude AskUserQuestion must show no card", vm.cardParse("p1", vm.paneText))
        }

        val ompScreen = res("captures/hd2215/omp/30-narrow-question.txt")
        withFixture("omp", ompScreen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "call_done_1", "ask", ompColorHtml(), "ok"))
            readSelectedPane()
            assertNull("answered Oh My Pi ask must show no card", vm.cardParse("p1", vm.paneText))
        }
    }

    /**
     * Point 5: question-like text on screen with readable log, no open call, and agent not blocked
     * produces no card; approvals and plain-message questions remain unchanged.
     */
    @Test fun point5UnblockedFalseQuestionSuppressedButApprovalsAndPlainTextUnchanged() {
        val staleQuestionScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
        withFixture("claude", staleQuestionScreen) {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "Finished the work."))
            readSelectedPane()
            assertNull(
                "unblocked Claude pane with readable log and no open call must not show a question card",
                vm.cardParse("p1", vm.paneText),
            )
        }

        val staleOmpScreen = res("captures/hd2215/omp/30-narrow-question.txt")
        withFixture("omp", staleOmpScreen) {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "Done with the task."))
            readSelectedPane()
            assertNull(
                "unblocked Oh My Pi pane with readable log and no open call must not show a question card",
                vm.cardParse("p1", vm.paneText),
            )
        }

        // Exception 1: real approval capture on Claude stays intact even with readable log and no open AskUserQuestion.
        val claudeApproval = res("claudecorpus/perm-bash/t1-60.visible.txt")
        withFixture("claude", claudeApproval) {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "Running command next."))
            readSelectedPane()
            val approvalCard = vm.cardParse("p1", vm.paneText)
            assertNotNull("Claude approval card must remain intact", approvalCard)
            assertTrue("Claude approval keeps its choices", approvalCard!!.choices.isNotEmpty())
        }

        // Exception 2: question asked in a plain message stays intact.
        withFixture("claude", "● Which branch should I deploy?\n\n❯ ") {
            status(Status.IDLE)
            loadLiveLog(textJson("t1", "Which branch should I deploy?"))
            val prose = TextQuestion.inLog(vm.liveItems, "claude")
            assertNotNull("plain-message question stays unchanged", prose)
        }
    }

    /** Point 6: when the log is missing or unreadable, screen parsing works as today. */
    @Test fun point6MissingOrUnreadableLogFallsBackToScreen() {
        val claudeScreen = res("claudecorpus/q1-basic/t1-60.visible.txt")
        withFixture("claude", claudeScreen) {
            status(Status.NEEDS_YOU)
            logRead = { """{"ok":false,"why":"no log","items":[]}""" }
            runBlocking { vm.readTranscript("p1") }
            readSelectedPane()
            val card = vm.cardParse("p1", vm.paneText)
            assertNotNull("Claude falls back to screen when log is unreadable", card)
            assertTrue(card!!.choices.isNotEmpty())
        }

        val ompScreen = res("captures/hd2215/omp/30-narrow-question.txt")
        withFixture("omp", ompScreen) {
            status(Status.NEEDS_YOU)
            logRead = { """{"ok":false,"why":"no log","items":[]}""" }
            runBlocking { vm.readTranscript("p1") }
            readSelectedPane()
            val card = vm.cardParse("p1", vm.paneText)
            assertNotNull("Oh My Pi falls back to screen when log is unreadable", card)
            assertTrue(card!!.choices.isNotEmpty())
        }
    }

    /** Point 7: no key goes out from log data alone; a fresh live screen read must prove the same question. */
    @Test fun point7NoKeySentFromLogAloneRequiresFreshMatchingScreen() {
        val askJson = res("asklog/q1-basic.json")
        val unrelatedScreen = "● Working on another task.\n\n❯ "
        withFixture("claude", unrelatedScreen) {
            status(Status.NEEDS_YOU)
            loadLiveLog(toolJson("k1", "toolu_guard_1", "AskUserQuestion", askJson, "run"))
            rule.runOnUiThread { vm.putState("paneReadProblem", "timed out") }
            // Even if a caller holds a card and tries to answer while the live screen shows no matching question:
            val logCard = vm.cardParse("p1", res("claudecorpus/q1-basic/t1-60.visible.txt"))
            assertNotNull(logCard)
            sent.clear()
            answer(logCard!!, index = 0)
            assertTrue("0 keys may be sent when live screen does not show the question: $sent", sent.isEmpty())
        }
    }
}
