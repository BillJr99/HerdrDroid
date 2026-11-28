package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.TAB_CURRENT_MARK
import com.billmongan.herdrdroid.herdr.completeTallDialog
import com.billmongan.herdrdroid.herdr.detectPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClaudeRecoveredAskUi2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun recoveredClaudeAskCardShowsDescriptionsAndOpensTerminalForCustomAnswer() {
        val visible = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-ask3-long/tab1-60x21.visible.txt")).readText()
        val history = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-ask3-long/tab1-60x21.recent.txt")).readText()
            .replaceFirst("☐ Storage", "$TAB_CURRENT_MARK☐ Storage")
        val rebuilt = runBlocking { completeTallDialog(visible, true, "2.1.332") { history } }
        val prompt = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertTrue(prompt.recoveredClaudeAsk)
        assertFalse(prompt.terminalReview)

        var terminalOpened = 0
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptQuestion(prompt, agent = "Claude", screen = rebuilt)
                PromptCard(
                    prompt,
                    agent = "Claude",
                    onChoice = {},
                    onKey = {},
                    onTypeAnswer = {},
                    onShowTerminal = { terminalOpened++ },
                    optionNotes = CardFormat.optionNotes(rebuilt, prompt.choices),
                )
            }
        }

        rule.onNodeWithText("Local SQLite file").assertExists()
        rule.onNodeWithText("Stores everything in one file", substring = true).assertExists()
        rule.onAllNodesWithText("moves there, then you type your answer", substring = true).fetchSemanticsNodes().let {
            assertTrue("recovered typed choice must not claim cursor moves to type", it.isEmpty())
        }
        rule.onNodeWithText("opens Terminal", substring = true).assertExists()
        rule.onNodeWithText("Open Terminal to enter a custom answer.", substring = true).assertExists()
        rule.onNodeWithText("Type your answer").performScrollTo().performClick()
        assertEquals(1, terminalOpened)
    }
}
