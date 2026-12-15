package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
 * 2.2.18 (Bill, 2026-12-15, card hd2218-question-type-other):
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

    @Test fun claudeMultiSelectTypeSomethingElseOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")
        val onOther = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-typed-134.ansi")
        val f = SuccessiveCardAnswerTest.Fixture("claude", before)
        try {
            f.readSelectedPane()
            f.afterSend = onOther
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNodeWithText("Type something else", substring = true).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Custom tab two")
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            f.drainWithTime { f.sent.size >= 3 && !f.vm.answerInFlight("p1") }
            assertEquals(listOf("down", "text:Custom tab two", "enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun claudeSingleQuestionTypeSomethingElseOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2217/claude/multi-q1.txt")
        val onOther = fixture("captures/hd2217/claude/multi-q1-on-type-row.txt")
        val f = SuccessiveCardAnswerTest.Fixture("claude", before)
        try {
            f.readSelectedPane()
            f.afterSend = onOther
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNodeWithText("Type something else", substring = true).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Purple")
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            f.drainWithTime { f.sent.size >= 3 && !f.vm.answerInFlight("p1") }
            assertEquals(listOf("down down", "text:Purple", "enter"), f.sent)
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
            f.readSelectedPane()
            f.afterSend = onOther
            f.afterText = afterText
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNodeWithText("Other: type your own", substring = true).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("tiger")
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            f.drainWithTime { f.sent.size >= 3 && !f.vm.answerInFlight("p1") }
            assertEquals(listOf("down down down", "text:tiger", "enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
