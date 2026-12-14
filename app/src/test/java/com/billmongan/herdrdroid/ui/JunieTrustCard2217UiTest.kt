package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Junie 26.12.1's trust prompt as a card (card hd2217-junie, fix note 4). The same [PromptCard]
 * the chat shows is the card the terminal bar wraps, so its three buttons are the answer.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class JunieTrustCard2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun trustCardShowsThreeButtonsAndAnswersWithAChoice() {
        val raw = checkNotNull(javaClass.getResource("/captures/hd2217-junie/fixture-trust.txt")).readText()
        val p = checkNotNull(detectPrompt(raw, blocked = true, agent = "junie"))
        val tapped = mutableListOf<String>()
        val typed = mutableListOf<String>()
        val keys = mutableListOf<String>()
        rule.setContent {
            PromptCard(p, "Junie", onChoice = { tapped += it.label }, onKey = { keys += it }, onTypeAnswer = {},
                onTypedChoice = { typed += it.label })
        }
        rule.onNodeWithText("Trust this project").assertExists()
        rule.onNodeWithText("Trust all projects in", substring = true).assertExists()
        rule.onNodeWithText("Keep untrusted").assertExists()
        rule.onNodeWithText("Keep untrusted").performClick()
        assertEquals(listOf("Keep untrusted"), tapped)
        assertTrue("no typed answer: $typed", typed.isEmpty())
        assertTrue("no raw key: $keys", keys.isEmpty())
    }
}
