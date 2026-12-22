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
 * 2.2.17 (the user, 2026-12-08, on 2.2.16: "It wouldn't let me type an answer in chat view the button did nothing"):
 * the card's "Type something else" row, from a real Claude Code 2.1.339 multi-question capture, opens the answer
 * field and never sends a key.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1200dp")
class OtherAnswerUi2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun tappingTypeSomethingElseOpensTheAnswerFieldAndSendsNothing() {
        val raw = checkNotNull(javaClass.getResource("/captures/hd2217/claude/multi-q1.txt")).readText()
        val p = checkNotNull(detectPrompt(raw, blocked = true, agent = "claude"))
        val tapped = mutableListOf<String>()
        val typed = mutableListOf<String>()
        val keys = mutableListOf<String>()
        rule.setContent {
            PromptCard(p, "Claude", onChoice = { tapped += it.label }, onKey = { keys += it }, onTypeAnswer = {},
                onTypedChoice = { typed += it.label })
        }
        rule.onNodeWithText("Type something else", substring = true).performClick()
        assertEquals(listOf("Type something else"), typed)
        assertTrue("nothing is tapped as a plain option: $tapped", tapped.isEmpty())
        assertTrue(keys.isEmpty())
    }
}
