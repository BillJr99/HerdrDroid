package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.QuestionView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * 2.2.19 (the user, 2026-12-17: "didn't render fully in chat view and didn't respond to arrow keys in terminal view and
 * didn't show my answers in chat history afterward"): Chat view, Terminal view and the chat history on the screens
 * Claude Code 2.1.351 really draws (captures/hd2219/claude-ask): the multi-select step, its Next button, the
 * Submit review, the four-question bar that wraps at phone width, and the answers afterwards.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class ClaudeMultiAskReal2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun capture(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2219/claude-ask/$name")) { "missing fixture $name" }.readText()

    private fun mount(f: SuccessiveCardAnswerTest.Fixture) {
        f.reconnected()
        f.foreground(true)
        rule.runOnUiThread {
            AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
            f.vm.holdReconnectForTest()
            f.vm.openPane("p1")
        }
        f.readSelectedPane()
        f.readSelectedPane()
        checkNotNull(f.vm.cardTarget("p1"))
        checkNotNull(f.vm.paneTextTarget)
        rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.runOnIdle { f.reconnected() }
    }

    private fun chat(screen: String, after: String, test: (SuccessiveCardAnswerTest.Fixture) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            mount(f)
            f.afterSend = after
            rule.runOnIdle { f.reconnected() }
            test(f)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    private fun tap(f: SuccessiveCardAnswerTest.Fixture, text: String) {
        rule.onNode(hasText(text, substring = true) and hasClickAction()).performClick()
        f.drainWithTime { !f.vm.answerInFlight("p1") }
    }

    @Test fun chatViewShowsTheWholeMultiSelectStep() = chat(capture("q3-t3-60.visible.ansi"), capture("q3-t3-down-60.visible.ansi")) {
        for (text in listOf("Three tooling cards need a direction", "Start protect-tooling phase 1", "Stage approvals follow-ups",
            "Stage rm-wrapper lane check", "Offload A", "Disk v4", "Tooling")) rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().let {
            check(it.isNotEmpty()) { "Chat view does not show \"$text\"" }
        }
    }

    @Test fun chatViewTicksTheThirdBoxWithArrowsAndSpace() {
        val sim = ClaudeAskSim(simQuestions("q3.json"), 60).also { it.press("1"); it.press("1") }
        chat(capture("q3-t3-60.visible.ansi"), sim.screen()) { f ->
            // Claude redraws focus after the arrows. Only Space changes the tick.
            f.afterKeys = { keys ->
                keys.split(" ").forEach(sim::press)
                sim.screen()
            }
            tap(f, "Stage rm-wrapper lane check")
            val card = f.vm.tickCards.values.single()
            f.drainWithTime { card.display.sending.isEmpty() }
            assertEquals("notice=${f.vm.notice}", listOf("down down", "space"), f.sent)
            assertNull(card.display.note)
        }
    }

    @Test fun chatViewNextMovesToTheReview() = chat(capture("q3-t3-all-60.visible.ansi"), capture("q3-submit-60.visible.ansi")) { f ->
        // 2.3.5: the keys show only when asked for, in the card's menu.
        rule.onNodeWithTag("card-menu").performScrollTo().performClick()
        rule.onNodeWithTag("card-keys").performClick(); rule.waitForIdle()
        tap(f, "Enter -> Next")
        assertEquals("notice=${f.vm.notice}", listOf("down down down enter"), f.sent)
    }

    @Test fun chatViewShowsAndSubmitsTheReview() = chat(capture("q3-submit-60.visible.ansi"), capture("q3-after-60.visible.txt")) { f ->
        for (text in listOf("Yes, move them (Recommended)", "Yes, offline fix and retest (Recommended)",
            "Stage approvals follow-ups, Start protect-tooling phase 1, Stage rm-wrapper lane check"))
            check(rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()) {
                "review does not show \"$text\"\n" + rule.onRoot(useUnmergedTree = true).printToString()
            }
        tap(f, "Submit answers")
        assertEquals("notice=${f.vm.notice}", listOf("enter"), f.sent)
    }

    @Test fun chatViewShowsTheFourQuestionDialogWhoseBarWraps() = chat(capture("q4-t1-60.visible.ansi"), capture("q4-t2-60.visible.ansi")) { f ->
        for (text in listOf("Lift for these three (Recommended)", "Keep the hold", "Stale cards"))
            check(rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()) { "Chat view does not show \"$text\"" }
        tap(f, "Lift the hold entirely")
        assertEquals("notice=${f.vm.notice}", listOf("down enter"), f.sent)
    }

    private fun terminalKeys(screen: String, taps: List<String>): List<String> {
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            mount(f)
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Terminal view").performClick()
            rule.waitForIdle()
            rule.runOnIdle { f.reconnected() }
            f.readTerminal()
            rule.waitForIdle()
            taps.forEachIndexed { i, key ->
                rule.runOnIdle { f.reconnected() }
                if (key == "Space") rule.onNodeWithTag("key-space").assertIsDisplayed().performClick()
                else rule.onNodeWithText(key).assertIsDisplayed().performClick()
                f.drainWithTime { f.sent.size >= i + 1 }
            }
            return f.sent.toList()
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun terminalViewArrowsReachTheRealMultiSelect() {
        assertEquals(listOf("down", "up", "space", "right", "left", "enter"),
            terminalKeys(capture("q3-t3-60.visible.ansi"), listOf("↓", "↑", "Space", "→", "←", "Enter")))
    }

    @Test fun terminalViewArrowsReachTheWrappedFourQuestionDialog() {
        assertEquals(listOf("down", "up", "right"), terminalKeys(capture("q4-t1-60.visible.ansi"), listOf("↓", "↑", "→")))
    }

    @Test fun terminalViewArrowsReachTheReview() {
        assertEquals(listOf("down", "up"), terminalKeys(capture("q3-submit-60.visible.ansi"), listOf("↓", "↑")))
    }

    private fun simQuestions(json: String): List<SimQ> {
        val a = JSONObject(capture(json)).getJSONArray("questions")
        return (0 until a.length()).map { i ->
            val q = a.getJSONObject(i)
            val o = q.getJSONArray("options")
            SimQ(q.getString("header"), q.getString("question"), q.getBoolean("multiSelect"),
                (0 until o.length()).map { o.getJSONObject(it).let { x -> x.getString("label") to x.getString("description") } })
        }
    }

    private fun history(json: String, result: String) = checkNotNull(QuestionLog.fromTool(
        ToolItem("t", "c", "AskUserQuestion", "AskUserQuestion", "other", capture(json), null, null, result, ToolState.OK)))

    private fun question(json: String, i: Int) = JSONObject(capture(json)).getJSONArray("questions").getJSONObject(i).getString("question")

    /** The 3-question menu: every answer in the history, all three tooling boxes highlighted. */
    @Test fun historyHighlightsEveryAnswerIncludingEachTickedBox() {
        val result = "Your questions have been answered: \"${question("q3.json", 0)}\"=\"Yes, move them (Recommended)\", " +
            "\"${question("q3.json", 1)}\"=\"Yes, offline fix and retest (Recommended)\", \"${question("q3.json", 2)}\"=" +
            "\"Stage approvals follow-ups, Start protect-tooling phase 1, Stage rm-wrapper lane check\". You can now continue with these answers in mind."
        rule.setContent { QuestionView(history("q3.json", result), 15f) }
        rule.onAllNodesWithText("(your answer)", substring = true).assertCountEquals(5)
    }

    /** The 4-question menu: a question with its own quotes keeps its answer; the untouched multi-select says so. */
    @Test fun historyKeepsTheQuotedQuestionsAnswerAndMarksTheUntouchedStep() {
        val result = "Your questions have been answered: \"${question("q4.json", 0)}\"=\"Lift the hold entirely\", " +
            "\"${question("q4.json", 1)}\"=\"Only s3 and s4\", \"${question("q4.json", 2)}\"=\"Finish slim cuts first (Recommended)\". " +
            "You can now continue with these answers in mind."
        val item = history("q4.json", result)
        assertEquals(listOf("Lift the hold entirely", "Only s3 and s4", "Finish slim cuts first (Recommended)", null), item.parts.map { it.answer })
        rule.setContent { QuestionView(item, 15f) }
        rule.onAllNodesWithText("(your answer)", substring = true).assertCountEquals(2)
        rule.onNodeWithText("Your answer: Only s3 and s4").assertIsDisplayed()
        rule.onNodeWithText("Not answered").assertExists()
    }
}
