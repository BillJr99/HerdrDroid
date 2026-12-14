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
 * Junie 26.12.1's ask_user question as a card (card hd2217-junie-questions). The chat card and the
 * terminal bar wrap the same [PromptCard], so its option buttons and Esc are the answer.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class JunieQuestionCard2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun questionCardShowsTheOptionsTheTypeOwnRowAndEsc() {
        val raw = checkNotNull(javaClass.getResource("/captures/hd2217-junie/fixture-question-single.txt")).readText()
        val p = checkNotNull(detectPrompt(raw, blocked = true, agent = "junie"))
        val tapped = mutableListOf<String>()
        val typed = mutableListOf<String>()
        val keys = mutableListOf<String>()
        rule.setContent {
            PromptCard(p, "Junie", onChoice = { tapped += it.label }, onKey = { keys += it }, onTypeAnswer = {},
                onTypedChoice = { typed += it.label })
        }
        rule.onNodeWithText("Red (recommended)").assertExists()
        rule.onNodeWithText("Green").assertExists()
        rule.onNodeWithText("Blue").assertExists()
        rule.onNodeWithText("Or type your own answer…").assertExists()
        rule.onNodeWithText("Esc").assertExists()
        rule.onNodeWithText("Blue").performClick()
        assertEquals(listOf("Blue"), tapped)
        assertTrue("no typed answer: $typed", typed.isEmpty())
        assertTrue("no raw key: $keys", keys.isEmpty())
    }
}
