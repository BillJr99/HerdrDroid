package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.18 (the user, 2026-12-15, card hd2218-question-type-other):
 * tapping "Type something else" (or omp Ask's "Other: type your own") on a question card in Chat
 * must open a visible text field, and tapping Send must type the answer into the agent.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class QuestionTypeOther2218UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun fixture(path: String): String =
        checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()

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
        checkNotNull(f.vm.cardTarget("p1")) {
            "cardTarget null: screen=${f.vm.screen} locked=${f.vm.locked} link=${f.vm.link} current=${f.vm.current} pane=${f.vm.pane("p1")}"
        }
        checkNotNull(f.vm.paneTextTarget) { "paneTextTarget null after readSelectedPane" }
        rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.runOnIdle { f.reconnected() }
    }

    @Test fun claudeMultiSelectTypeSomethingElseOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")
        val onOther = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-typed-134.ansi")
        val f = SuccessiveCardAnswerTest.Fixture("claude", before)
        try {
            mount(f)
            // Claude ticks the row as the text goes in, and Enter moves on to Next (captures/hd2232/typed-answer/c3).
            val typed = onOther.replace("Type something else", "[✔] Custom tab two")
            require(typed != onOther) { "the typed row replacement did not apply" }
            f.afterTextFn = { typed }
            f.afterKeys = { k -> if (k == "enter") typed.replace("❯", " ").replace("       Next", "  ❯    Next") else onOther }
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNode(hasText("Type something else", substring = true) and hasClickAction()).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Custom tab two")
            rule.runOnIdle { f.reconnected() }
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals("notice=${f.vm.notice} draft=${f.vm.chatAnswerDraft("fixture", "p1")}", listOf("down", "text:Custom tab two", "enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun claudeSingleQuestionTypeSomethingElseOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2217/claude/multi-q1.txt")
        val onOther = before
            .replace("  ❯ 1. Red", "    1. Red")
            .replace("    3. Type something else", "  ❯ 3. Type something else")
            .replace("Enter to select · Esc", "Enter to submit · ctrl+g to edit in Vim · Esc")
            .replace("↑/↓ to navigate · ←/→ to switch · Enter", "↑/↓ to navigate · Enter")
        // The fixture edits must actually land: a silently no-op replace would assert against the
        // unmodified screen.
        require(onOther.contains("  ❯ 3. Type something else")) {
            "the multi-q1 fixture lost its Type something else row"
        }
        require(onOther.contains("Enter to submit")) { "the multi-q1 footer changed" }
        val typed = onOther.replace("3. Type something else", "3. Purple")
        require(typed != onOther) { "the typed row replacement did not apply" }
        val nextTab = fixture("captures/hd2217/claude/tabbar-q2.ansi")
        val f = SuccessiveCardAnswerTest.Fixture("claude", before)
        try {
            mount(f)
            f.afterKeys = { k -> if (k == "enter") nextTab else onOther }
            f.afterText = typed
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNode(hasText("Type something else", substring = true) and hasClickAction()).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Purple")
            rule.runOnIdle { f.reconnected() }
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals("notice=${f.vm.notice} draft=${f.vm.chatAnswerDraft("fixture", "p1")}", listOf("down down", "text:Purple", "enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun ompAskOtherOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2215/omp/30-narrow-question.txt")
        val onOther = before
            .replace("│ ❯ ◉ Red ", "│   ◉ Red ")
            .replace("│   ○ Other: type your own", "│ ❯ ○ Other: type your own")
        val afterText = fixture("captures/hd2215/omp/31-direct-text-no-space.txt")
        val f = SuccessiveCardAnswerTest.Fixture("omp", before)
        try {
            mount(f)
            f.afterSend = onOther
            f.afterText = afterText
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNode(hasText("Other: type your own", substring = true) and hasClickAction()).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("tiger")
            rule.runOnIdle { f.reconnected() }
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals("notice=${f.vm.notice} draft=${f.vm.chatAnswerDraft("fixture", "p1")}", listOf("down down down", "text:tiger", "enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
