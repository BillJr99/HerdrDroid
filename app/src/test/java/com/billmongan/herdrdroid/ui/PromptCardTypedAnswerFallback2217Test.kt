package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.17 (card hd2217-question-free-text; card hd2217-safe-answers): a choice prompt offers no
 * unbound "Type a different answer" button on any harness: free text goes only into a prompt's
 * own typed-answer row. Permission and structured-approval prompts never offered it either.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class PromptCardTypedAnswerFallback2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun card(agent: String, agentId: String? = null, onTypeAnswer: () -> Unit, prompt: Prompt) {
        rule.setContent {
            PromptCard(prompt, agent, agentId = agentId, onChoice = {}, onKey = {}, onTypeAnswer = onTypeAnswer, onTypedChoice = {})
        }
    }

    private fun plain(agent: String, agentId: String? = null, onTypeAnswer: () -> Unit) {
        card(agent, agentId, onTypeAnswer, Prompt(
            question = "Which one?",
            choices = listOf(
                Choice("Yes", "1", pressEnter = false),
                Choice("No", "2", pressEnter = false),
            ),
        ))
    }

    private fun permission(agent: String, agentId: String? = null, onTypeAnswer: () -> Unit) {
        card(agent, agentId, onTypeAnswer, Prompt(
            question = "Allow the tool?",
            choices = listOf(
                Choice("Allow once", "1", pressEnter = false),
                Choice("Reject", "2", pressEnter = false),
            ),
            openCodePermission = true,
        ))
    }

    private fun approval(agent: String, agentId: String? = null, onTypeAnswer: () -> Unit) {
        card(agent, agentId, onTypeAnswer, Prompt(
            question = "Allow the tool?",
            choices = listOf(
                Choice("Allow once", "1", pressEnter = false),
                Choice("Deny", "2", pressEnter = false),
            ),
            ompApproval = true,
        ))
    }

    /** 2.2.17 safe-answers: a Claude choice prompt offers no unbound fallback button either. */
    @Test fun claudePlainQuestionOffersTheFallbackUnderItsRealLabel() {
        var typed = 0
        plain("Claude Code", agentId = "claude") { typed++ }
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
        assertEquals(0, typed)
    }

    /** OpenCode permission prompts must never offer an unbound typed fallback that presses Enter. */
    @Test fun openCodePermissionOffersNoTypeADifferentAnswer() {
        permission("OpenCode", agentId = "opencode") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }

    /** Unproven harnesses stay disabled for unbound raw text+Enter fallback. */
    @Test fun antigravityPlainQuestionOffersNoUnprovenFallback() {
        plain("Antigravity", agentId = "agy") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }

    @Test fun ohMyPiPlainQuestionOffersNoUnprovenFallback() {
        plain("Oh My Pi", agentId = "omp") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }

    @Test fun ompApprovalOffersNoTypeADifferentAnswer() {
        approval("Oh My Pi", agentId = "omp") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }

    @Test fun hermesApprovalOffersNoTypeADifferentAnswer() {
        approval("hermes") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }
}
