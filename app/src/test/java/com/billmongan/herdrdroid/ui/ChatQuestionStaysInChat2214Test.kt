package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.completeTallDialog
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.unreadQuestionCard
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatQuestionStaysInChat2214Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun recoveredWriteInRoutesToTheChatAnswerAndNeverNavigates() {
        val capture = "/screens/claude/captured-2.1.332-ask3-long/tab1-60x21"
        val visible = resource("$capture.visible.txt")
        val history = resource("$capture.recent.txt")
            .replaceFirst(" ☐ Storage ", "\u001B[0m\u001B[38;2;0;0;0m\u001B[48;2;177;185;249m ☐ Storage \u001B[0m")
        val rebuilt = runBlocking { completeTallDialog(visible, true, "2.1.332") { history } }
        val prompt = checkNotNull(detectPrompt(rebuilt, true, "claude", "2.1.332")).forCard()
        assertTrue(prompt.recoveredClaudeAsk)
        val typed = mutableListOf<Choice>()
        var navigated = 0

        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptCard(prompt, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {},
                    onTypedChoice = { typed += it }, onShowTerminal = { navigated++ })
            }
        }

        rule.onNodeWithText("Type an answer or chat about this").performScrollTo().performClick()
        rule.onNodeWithText("opens an answer field in Chat").assertExists()
        rule.onNodeWithText("opens Terminal").assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(listOf("Type something."), typed.map { it.label })
            assertEquals(0, navigated)
        }
    }

    @Test fun unreadQuestionRefreshesInChatAndTerminalNavigationRemainsExplicit() {
        var refreshed = 0
        var navigated = 0
        val sent = mutableListOf<String>()

        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptCard(unreadQuestionCard("Claude"), agent = "Claude",
                    onChoice = { sent += it.keys }, onKey = { sent += it }, onTypeAnswer = { sent += "type" },
                    onRefreshQuestion = { refreshed++ }, onShowTerminal = { navigated++ })
            }
        }

        rule.onNodeWithText("The app couldn't read this question from the screen.").assertExists()
        rule.onNodeWithText("Refresh question").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, refreshed)
            assertEquals(0, navigated)
            assertTrue(sent.isEmpty())
        }

        rule.onNodeWithText("Show terminal").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, navigated)
            assertTrue(sent.isEmpty())
        }
    }

    private fun resource(path: String) = checkNotNull(javaClass.getResource(path)).readText()
}
