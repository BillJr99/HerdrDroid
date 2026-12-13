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
 * 2.2.17 (card hd2217-question-free-text): the card's "Type a different answer" fallback for a harness
 * that has no typed row of its own. The check keys on the pane's stable agent id, so a real label
 * ("Antigravity", "Oh My Pi") still offers it where typing is possible, and a prompt whose unbound text
 * [com.billmongan.herdrdroid.AppViewModel.answerTyped] refuses (Oh My Pi's approval box most of all)
 * offers no button that could not send.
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
        // A question with no typed row of its own: the fallback is the only way to type there.
        card(agent, agentId, onTypeAnswer, Prompt(
            question = "Which one?",
            choices = listOf(
                Choice("Yes", "1", pressEnter = false),
                Choice("No", "2", pressEnter = false),
            ),
        ))
    }

    /** OpenCode's permission row: the card's own typed answer is refused, so the fallback branch decides. */
    private fun permission(agent: String, agentId: String? = null, onTypeAnswer: () -> Unit) {
        card(agent, agentId, onTypeAnswer, Prompt(
            question = "Allow the tool?",
            choices = listOf(
                Choice("Allow once", "1", pressEnter = false),
                Choice("Deny", "2", pressEnter = false),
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

    /** The production label of Antigravity must not hide the fallback: its stable id does the check. */
    @Test fun antigravityPlainQuestionOffersTheFallbackUnderItsRealLabel() {
        var typed = 0
        plain("Antigravity", agentId = "agy") { typed++ }
        rule.onNodeWithText("Type a different answer").performClick()
        assertEquals(1, typed)
    }

    /** Oh My Pi's display name is not its stable id: the fallback must still be offered for a plain question. */
    @Test fun ohMyPiPlainQuestionOffersTheFallbackUnderItsRealLabel() {
        var typed = 0
        plain("Oh My Pi", agentId = "omp") { typed++ }
        rule.onNodeWithText("Type a different answer").performClick()
        assertEquals(1, typed)
    }

    /** The fallback branch itself, under a production label: OpenCode's permission row has no typed row. */
    @Test fun openCodePermissionOffersTheFallbackUnderItsProductionLabel() {
        var typed = 0
        permission("OpenCode", agentId = "opencode") { typed++ }
        rule.onNodeWithText("Type a different answer").performClick()
        assertEquals(1, typed)
    }

    /** Oh My Pi's approval box refuses unbound text, so it offers no button that could not send. */
    @Test fun ompApprovalOffersNoTypeADifferentAnswer() {
        approval("Oh My Pi", agentId = "omp") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }

    /** Hermes' approval box is Oh My Pi's, which refuses unbound text, so it offers no button that could not send. */
    @Test fun hermesApprovalOffersNoTypeADifferentAnswer() {
        approval("hermes") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }

    /** The display name alone still resolves through the helper's canonicalization. */
    @Test fun theFallbackResolvesTheDisplayNameWhenNoStableIdIsGiven() {
        var typed = 0
        plain("Antigravity") { typed++ }
        rule.onNodeWithText("Type a different answer").performClick()
        assertEquals(1, typed)
    }
}
