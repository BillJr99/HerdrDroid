package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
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
            .replaceFirst(" ☐ Storage ", "\u001B[0m\u001B[38;2;0;0;0m\u001B[48;2;177;185;249m ☐ Storage \u001B[0m")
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

    @Test fun singleLongQuestionRendersHeaderChipFullQuestionAndAllFourDescriptionsInChatCard() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single-longq/longq-60.visible.ansi")).readText()
        val prompt = checkNotNull(detectPrompt(screen, false, "claude", "2.1.332")).forCard()
        val picked = mutableListOf<Choice>()
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptQuestion(prompt, agent = "Claude", screen = screen)
                PromptCard(
                    prompt,
                    agent = "Claude",
                    onChoice = { picked += it },
                    onKey = {},
                    onTypeAnswer = {},
                    optionNotes = CardFormat.optionNotes(screen, prompt.choices),
                )
            }
        }

        rule.onAllNodesWithTag("question-pill-tappable").assertCountEquals(0)
        rule.onAllNodesWithTag("question-pill").assertCountEquals(1)
        rule.onNodeWithText("Disk cleanup").assertExists()
        rule.onNodeWithTag("card-headline").assertTextEquals(
            "Disk usage on the build host reached 88% (412 GB of 468 GB used): 94 GB sits in old scratch folders " +
                "from completed runs (148 directories older than 7 days), and 62 GB sits in unused build caches " +
                "(3 stale layers plus 18 GB of archived Gradle outputs). Leaving less than 60 GB free risks failing " +
                "overnight builds (typical job peak is 28 GB) and slows container startup. Two cleanup sets are " +
                "ready: (1) moving expired scratch runs to archive storage (reclaims ~85 GB), and (2) pruning the " +
                "unreferenced build cache copy (reclaims ~54 GB). Which cleanup action should proceed right now?"
        )
        rule.onNodeWithTag("choice-label-focused", useUnmergedTree = true).assertTextEquals("Approve both (Recommended)")
        rule.onNodeWithText("Approve both + cache copy").assertExists()
        rule.onNodeWithText("Scratch only").assertExists()
        rule.onNodeWithText("Keep everything").assertExists()
        rule.onNodeWithText("148 expired scratch folders", substring = true).assertExists()
        rule.onNodeWithText("Gradle dependency store", substring = true).assertExists()
        rule.onNodeWithText("94 GB of expired scratch directories", substring = true).assertExists()
        rule.onNodeWithText("next scheduled nightly job.", substring = true).assertExists()
        rule.onNodeWithText("Type your answer").assertExists()
        rule.onAllNodesWithTag("choice-note", useUnmergedTree = true).assertCountEquals(4)
        rule.onNodeWithText("Scratch only").performScrollTo().performClick()
        assertEquals(listOf("3"), picked.map { it.keys })
    }
}
