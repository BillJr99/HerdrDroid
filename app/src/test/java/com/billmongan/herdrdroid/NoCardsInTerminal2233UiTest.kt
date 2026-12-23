package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.runBlocking
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * 2.2.33 (asked for: "don't show question cards in terminal view"): Terminal view has the terminal and its keys, and
 * "Back to chat" while a card waits there. Every card is in Chat and the Questions view, as it was left.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h900dp")
class NoCardsInTerminal2233UiTest {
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

    @Test fun anOpenCodePermission() = onlyInChat(openCode, "opencode", "Allow once")
    @Test fun aClaudePermission() = onlyInChat(res("reverify-2219/perm-before.visible.ansi"), "claude", "Yes")
    @Test fun aTallClaudePermission() = onlyInChat(res("screens/claude/derived-2.1.330-tall/scrolled-ask.txt"), "claude", "Yes")
    @Test fun aMultiSelect() = onlyInChat(multi, "claude", "Option A")
    @Test fun aLongTabbedQuestion() = onlyInChat(res("captures/hd2233-ask/dotted-tabs-94.ansi"), "claude", "Type something else")
    @Test fun anOhMyPiForm() = onlyInChat(res("screens/omp/live-2026-11-24-ask/ask-open-other.ansi"), "omp", "Submit")

    private fun count(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size
    private val cardTags = listOf("card-title", "card-body-scroll", "question-place", "raw-answer", "terminal-question", "terminal-permission", "bang-card")
    private fun noCards() = assertEquals("cards in Terminal view", emptyList<String>(), cardTags.filter { count(it) > 0 })
    private fun back() { rule.onNodeWithText("Back to chat").performScrollTo().performClick(); rule.waitForIdle() }

    private fun onlyInChat(frame: String, agent: String, label: String) = run(frame, agent) {
        terminal()
        noCards()
        assertTrue(vm.paneText.isNotBlank())
        back()
        assertEquals("one card in Chat", 1, count("card-title"))
        rule.onNode(hasText(label, substring = true) and hasClickAction()).performScrollTo().assertIsDisplayed()
        assertEquals("nothing was sent", emptyList<String>(), sent)
    }

    private val unknown = "● Built it.\n────────────\n Choose how it folds\n\n   <inward>\n\n Enter to select · Esc to cancel"

    /** The raw keys are in Chat only, and a card that can be read later does not come up over the terminal. */
    @Test fun aQuestionReadLateIsOfferedBackInChat() = run(unknown, "claude") {
        repeat(3) { readSelectedPane() }
        show()
        assertEquals("the raw card in Chat", 1, count("raw-answer"))
        rule.onNodeWithTag("raw-answer-text").performTextInput("half an ans")
        rule.onNodeWithTag("raw-answer-terminal").performScrollTo().performClick()
        rule.waitForIdle()
        noCards()
        back()
        rule.onNodeWithTag("raw-answer-text").assertTextContains("half an ans")
        rule.onNodeWithTag("raw-answer-terminal").performScrollTo().performClick()
        rule.waitForIdle()
        frame = res("reverify-2219/perm-before.visible.ansi")
        repeat(3) { readSelectedPane() }
        rule.waitForIdle()
        noCards()
        back()
        // The menu is another one now: what was typed for the first is still there, but does not go to this one.
        rule.onNodeWithTag("raw-answer-text").assertTextContains("half an ans")
        rule.onNodeWithTag("raw-answer-other-menu").assertExists()
        rule.onNodeWithTag("raw-answer-send").assertIsNotEnabled()
        assertEquals("nothing was sent", emptyList<String>(), sent)
        rule.onNodeWithTag("raw-answer-clear").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("the card replaced the raw keys", 1 to 0, count("card-title") to count("raw-answer"))
    }

    /** A reply begun under one question is still there under the next, but goes there only when that is asked for. */
    @Test fun aReplyToOneQuestionNeverGoesToTheNext() {
        val terminal = androidx.compose.runtime.mutableStateOf(false)
        val menu = androidx.compose.runtime.mutableStateOf("Red or green?\n 1. Red\n 2. Green")
        val texts = mutableListOf<String>()
        rule.setContent {
            com.billmongan.herdrdroid.ui.CardsInChat(terminal.value, "p1", androidx.compose.runtime.saveable.rememberSaveableStateHolder()) {
                com.billmongan.herdrdroid.ui.RawAnswerPanel(menu.value, "why", onKey = {}, onText = { texts += it }, onShowTerminal = null)
            }
        }
        fun look(next: String) {
            rule.runOnIdle { terminal.value = true }
            rule.runOnIdle { menu.value = next; terminal.value = false }
            rule.waitForIdle()
        }
        rule.onNodeWithTag("raw-answer-text").performTextInput("half an ans")
        look(menu.value)
        rule.onNodeWithTag("raw-answer-text").assertTextContains("half an ans")
        rule.onNodeWithTag("raw-answer-send").assertIsEnabled()
        look("Keep the files?\n 1. Keep\n 2. Delete")
        rule.onNodeWithTag("raw-answer-text").assertTextContains("half an ans")
        rule.onNodeWithTag("raw-answer-other-menu").assertExists()
        rule.onNodeWithTag("raw-answer-send").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(emptyList<String>(), texts) }
    }

    /** A typed answer that was begun in Chat is still there after a look at the terminal. */
    @Test fun aHalfTypedAnswerStays() = run(multi, "claude") {
        show()
        rule.onNode(hasText("Type something else", substring = true) and hasClickAction()).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("chat-typed-answer-input").performTextInput("half an ans")
        rule.onNodeWithText("Show terminal").performScrollTo().performClick()
        rule.waitForIdle()
        noCards()
        back()
        rule.onNodeWithTag("chat-typed-answer-input").assertTextContains("half an ans")
    }

    /** Hermes's own picks live in the card alone, so they are the ones a view switch could lose. */
    @Test fun picksInACardStayAfterALookAtTheTerminal() {
        val p = com.billmongan.herdrdroid.hermes.GatewayPrompt("s1", "telegram", "q1", "clarify", 1, choices = listOf("Red", "Green", "Blue"),
            question = "Which colours?", multiSelect = true, digest = "d")
        val terminal = androidx.compose.runtime.mutableStateOf(false)
        val answers = mutableListOf<String?>()
        rule.setContent {
            com.billmongan.herdrdroid.ui.CardsInChat(terminal.value, "p1", androidx.compose.runtime.saveable.rememberSaveableStateHolder()) {
                com.billmongan.herdrdroid.ui.HermesGatewayCard(p, sending = false) { _, a, _ -> answers += a }
            }
        }
        rule.onNodeWithText("Red").performClick(); rule.onNodeWithText("Blue").performClick()
        rule.onNodeWithTag("gateway-typed-answer").performTextInput("half an ans")
        rule.runOnIdle { terminal.value = true }
        rule.onNodeWithText("Red").assertDoesNotExist()
        rule.runOnIdle { terminal.value = false }
        rule.onNodeWithTag("gateway-typed-answer").assertTextContains("half an ans")
        rule.onNodeWithText("Answer").performClick()
        rule.runOnIdle { assertTrue("$answers", answers.single()!!.let { "Red" in it && "Blue" in it && "Green" !in it }) }
    }
}
