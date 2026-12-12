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
 * that has no typed row of its own. Oh My Pi's approval offers no Other row, so the fallback is the only
 * way to type there; Hermes has no proven typed path and keeps no button.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class PromptCardTypedAnswerFallback2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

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

    @Test fun ompApprovalOffersTypeADifferentAnswer() {
        var typed = 0
        approval("omp") { typed++ }
        rule.onNodeWithText("Type a different answer").performClick()
        assertEquals(1, typed)
    }

    @Test fun hermesApprovalOffersNoTypeADifferentAnswer() {
        approval("hermes") {}
        rule.onAllNodesWithText("Type a different answer").assertCountEquals(0)
    }
}
