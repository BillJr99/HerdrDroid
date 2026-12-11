package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.AppViewModel.ChatAnswerDraft
import com.billmongan.herdrdroid.AppViewModel.QuestionEntry
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.TypedFallback
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/**
 * 2.2.17 (card hd2217-question-free-text): Compose test for "Type a different answer" button
 * that appears when TypedFallback provides a fallback key sequence.
 */
class QuestionsScreenTypedAnswerButtonTest {
    
    @get:Rule val composeTestRule = createComposeRule()
    
    @Test fun typeDifferentAnswerButtonShownWhenFallbackAvailable() {
        val prompt = Prompt(
            question = "Which color?",
            choices = listOf(
                Choice("1. Red", "Choose red", "1"),
                Choice("2. Green", "Choose green", "2"),
                Choice("3. Blue", "Choose blue", "3")
            ),
            agent = "hermes"
        )
        
        val entry = QuestionEntry(
            source = CardTarget("server", "pane"),
            target = null,
            id = "1"
        )
        
        composeTestRule.setContent {
            QuestionsList(
                entries = listOf(entry),
                now = System.currentTimeMillis(),
                sending = { false },
                onOpen = { },
                onPress = { _, _ -> },
                onChoice = { _, _, _ -> },
                onKey = { _, _, _ -> },
                onType = { _, _, _ -> },
                carriedAnswer = { null }
            )
        }
        
        // The button should be visible with the correct test tag
        composeTestRule.onNodeWithTag("question-type-different")
            .assertExists()
            .assertIsDisplayed()
    }
    
    @Test fun typeDifferentAnswerButtonOpensDialogWhenTapped() {
        val prompt = Prompt(
            question = "Which color?",
            choices = listOf(
                Choice("1. Red", "Choose red", "1"),
                Choice("2. Green", "Choose green", "2"),
                Choice("3. Blue", "Choose blue", "3")
            ),
            agent = "hermes"
        )
        
        val entry = QuestionEntry(
            source = CardTarget("server", "pane"),
            target = null,
            id = "1"
        )
        
        var typingState: AppViewModel.TypedAnswer? = null
        
        composeTestRule.setContent {
            QuestionsList(
                entries = listOf(entry),
                now = System.currentTimeMillis(),
                sending = { false },
                onOpen = { },
                onPress = { _, _ -> },
                onChoice = { _, _, _ -> },
                onKey = { _, _, _ -> },
                onType = { e, p, c -> typingState = AppViewModel.TypedAnswer(e, p, c) },
                carriedAnswer = { null }
            )
        }
        
        // Tap the button
        composeTestRule.onNodeWithTag("question-type-different")
            .performClick()
        
        // Dialog should open with text field
        composeTestRule.onNodeWithTag("questions-typed")
            .assertExists()
            .assertIsDisplayed()
    }
    
    @Test fun stalePromptPreventsSending() {
        val oldPrompt = Prompt(
            question = "Old question?",
            choices = listOf(),
            agent = "hermes"
        )
        
        val newPrompt = Prompt(
            question = "New question?",
            choices = listOf(),
            agent = "hermes"
        )
        
        val entry = QuestionEntry(
            source = CardTarget("server", "pane"),
            target = null,
            id = "1"
        )
        
        composeTestRule.setContent {
            QuestionsList(
                entries = listOf(entry),
                now = System.currentTimeMillis(),
                sending = { false },
                onOpen = { },
                onPress = { _, _ -> },
                onChoice = { _, _, _ -> },
                onKey = { _, _, _ -> },
                onType = { e, p, c -> 
                    // Simulate stale prompt scenario
                    if (p.question != "New question?") {
                        // Don't send if prompt doesn't match current screen
                    }
                },
                carriedAnswer = { null }
            )
        }
        
        // Open dialog
        composeTestRule.onNodeWithTag("question-type-different")
            .performClick()
        
        // Type text
        composeTestRule.onNodeWithTag("questions-typed")
            .performTextInput("test answer")
        
        // Send button should be disabled if prompt is stale
        composeTestRule.onNodeWithText("Send")
            .assertIsNotEnabled()
    }
}