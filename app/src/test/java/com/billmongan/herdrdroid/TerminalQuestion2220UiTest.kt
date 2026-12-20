package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import kotlinx.coroutines.runBlocking
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.TerminalQuestion
import com.billmongan.herdrdroid.ui.terminalCardMaxDp
import androidx.compose.material3.Text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * 2.2.20: a question has its answers under the terminal too, for every agent, and not only a permission taller than
 * its pane. The OpenCode capture is a live one: a command wrapped over three rows, the buttons in one row.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h900dp")
class TerminalQuestion2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()
    private val openCode get() = res("reverify-2220/opencode-permission.visible.ansi")
    private val multi get() = res("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")

    private fun run(frame: String, agent: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.readSelectedPane()
            f.readSelectedPane()
            f.test()
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.show() {
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.runOnIdle { reconnected() }
    }

    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
        rule.waitForIdle()
    }

    private fun inTerminal(label: String) = rule.onNode(hasText(label, substring = true) and hasClickAction() and hasAnyAncestor(hasTestTag("terminal-question")))

    private fun SuccessiveCardAnswerTest.Fixture.terminal() {
        show()
        rule.onNodeWithText("Show terminal").performScrollTo().performClick()
        rule.waitForIdle()
    }

    @Test fun theOpenCodePermissionHasItsCardInChat() = run(openCode, "opencode") {
        assertEquals(listOf("Allow once", "Always allow", "Reject"), shown().choices.map { it.label })
        show()
        for (label in listOf("Allow once", "Reject")) rule.onNode(hasText(label, substring = true) and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun andInTheQuestionsView() = run(openCode, "opencode") {
        rule.runOnUiThread { vm.screen = Screen.Questions }
        runBlocking { vm.questionsFeed.refreshNow(); vm.questionsFeed.refreshNow() }
        val e = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, e.state)
        assertEquals(3, e.prompt?.choices?.size)
    }

    @Test fun andUnderTheTerminalWhereItAnswers() = run(openCode, "opencode") {
        terminal()
        inTerminal("Allow once").assertIsDisplayed()
        inTerminal("Reject").performScrollTo().assertIsDisplayed()
        afterSend = "Done."
        inTerminal("Allow once").performScrollTo().performClick()
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(1, sent.size)
    }

    @Test fun claudesPermissionToo() = answersUnderTheTerminal(res("reverify-2219/perm-before.visible.ansi"), "claude", "Yes")
    @Test fun aMultiSelectToo() = answersUnderTheTerminal(multi, "claude", "Option A")

    /** The card cap is the screen minus the keyboard, the keys, the message box, terminal rows and permission headroom. */
    @Test fun terminalCardMaxLeavesRoomForKeysBoxAndTerminal() {
        assertEquals(900 - (96 + 64 + 64 + 150), terminalCardMaxDp(900, false))
        assertEquals(900 - 250 - (96 + 64 + 64 + 150), terminalCardMaxDp(900, true))
        assertEquals(0, terminalCardMaxDp(320, true))
        assertEquals(640 - 250 - (96 + 64 + 64 + 150), terminalCardMaxDp(640, true))
    }

    /** Too little room for one answer on a small phone with a big keyboard: the one-line fallback instead of the card. */
    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun tinyRoomShowsTheFallbackLine() {
        rule.setContent { TerminalQuestion(keyboardUp = true) { Text("answers") } }
        rule.onNodeWithText("Question: open in Chat").assertIsDisplayed()
    }
    @Test fun ohMyPisFormToo() = answersUnderTheTerminal(res("screens/omp/live-2026-11-24-ask/ask-open-other.ansi"), "omp", "Submit")

    private fun answersUnderTheTerminal(frame: String, agent: String, label: String) = run(frame, agent) {
        terminal()
        inTerminal(label).performScrollTo().assertIsDisplayed()
        assertTrue("one card only", rule.onAllNodesWithTag("card-title", useUnmergedTree = true).fetchSemanticsNodes().size == 1)
    }

    /** Back with the agent: its answers are there before anything is read again. */
    @Test fun atOnceFromMemory() = run(openCode, "opencode") {
        terminal()
        rule.runOnUiThread { vm.put("paneText", ""); vm.put("link", Link.RECONNECTING) }
        rule.waitForIdle()
        inTerminal("Allow once").assertIsDisplayed()
    }

    /** Words for an answer go to the question: its box is in Chat. */
    @Test fun aTypedAnswerOpensItsBoxInChat() = run(multi, "claude") {
        terminal()
        inTerminal("Type something else").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
        rule.onNodeWithTag("terminal-question").assertDoesNotExist()
    }

    private fun <T> AppViewModel.put(name: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<T>).value = value
    }
}
