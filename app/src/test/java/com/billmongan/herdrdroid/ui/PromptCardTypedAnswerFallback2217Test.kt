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
 * ("Antigravity", "Oh My Pi") still offers it where typing is possible, and Oh My Pi's approval box,
 * which refuses unbound text, offers none.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class PromptCardTypedAnswerFallback2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun plain(agent: String, onTypeAnswer: () -> Unit) {
        // A question with no typed row of its own: the fallback is the only way to type there.
        val p = Prompt(
            question = "Which one?",
            choices = listOf(
                Choice("Yes", "1", pressEnter = false),
                Choice("No", "2", pressEnter = false),
            ),
        )
        rule.setContent {
            PromptCard(p, agent, onChoice = {}, onKey = {}, onTypeAnswer = onTypeAnswer, onTypedChoice = {})
        }
    }

    private fun approval(agent: String, onTypeAnswer: () -> Unit) {
        val p = Prompt(
            question = "Allow the tool?",
            choices = listOf(
                Choice("Allow once", "1", pressEnter = false),
                Choice("Deny", "2", pressEnter = false),
            ),
            ompApproval = true,
        )
        rule.setContent {
            PromptCard(p, agent, onChoice = {}, onKey = {}, onTypeAnswer = onTypeAnswer, onTypedChoice = {})
        }
    }

    /** The production label of Antigravity must not hide the fallback: its stable id does the check. */
    @Test fun antigravityPlainQuestionOffersTheFallbackUnderItsRealLabel() {
        var typed = 0
        plain("Antigravity") { typed++ }
        rule.onNodeWithText("Type a different answer").performClick()
        assertEquals(1, typed)
    }

    /** Oh My Pi's approval box refuses unbound text, so it offers no button that could not send. */
    @Test fun ompApprovalOffersNoTypeADifferentAnswer() {
        approval("omp") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }

    @Test fun hermesApprovalOffersNoTypeADifferentAnswer() {
        approval("hermes") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }
}
