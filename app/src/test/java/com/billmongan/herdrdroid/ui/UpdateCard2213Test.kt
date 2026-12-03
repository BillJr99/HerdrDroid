package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.13 (codex review ee8433f8 BLOCK 1): the question card itself says "Update available" for an agent's update
 * prompt, from the parsed flag, for both captures; any other question keeps "Your answer".
 */
@RunWith(AndroidJUnit4::class)
class UpdateCard2213Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)).readText()

    private fun show(p: Prompt, agent: String) = rule.setContent {
        PromptCard(p, agent = agent, onChoice = {}, onKey = {}, onTypeAnswer = {})
    }

    @Test fun codexUpdatePromptRendersAsAnUpdateCardWithItsOptions() {
        val p = checkNotNull(detectPrompt(stripAnsi(res("/screens/update-2.2.13/codex-0.172-update.ansi")), blocked = true, agent = "codex"))
        show(p, "Codex")
        rule.onNodeWithTag("card-title").assertTextEquals("Update available")
        rule.onNodeWithText("Skip until next version", substring = true).assertIsDisplayed()
    }

    @Test fun vibeReleasePromptRendersAsAnUpdateCard() {
        val p = checkNotNull(detectPrompt(res("/screens/vibe/derived-2.2.11/release.ansi"), blocked = true, agent = "vibe"))
        show(p, "Vibe")
        rule.onNodeWithTag("card-title").assertTextEquals("Update available")
    }

    @Test fun anOrdinaryQuestionKeepsYourAnswer() {
        val p = checkNotNull(detectPrompt(res("/screens/claude/captured-2026-11-13/multi-question.txt"), true, "claude"))
        show(p, "Claude")
        rule.onNodeWithTag("card-title").assertTextEquals("Your answer")
    }
}
