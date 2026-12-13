package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QTab
import com.billmongan.herdrdroid.herdr.QuestionParts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class NativeEmptyChoice2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun hermesTypedQuestionOffersTypeAndCancelWithoutGenericKeypad() {
        val actions = mutableListOf<String>()
        val prompt = Prompt(
            "What should we call this?", emptyList(), region = listOf("What should we call this?"),
            hermesClarify = true, hermesTypedClarify = true,
        )
        rule.setContent {
            PromptCard(prompt, "Hermes", onChoice = { actions += it.keys }, onKey = { actions += it },
                onTypeAnswer = { actions += "type" })
        }
        assertNoGenericKeypad()
        rule.onNodeWithText("Type your answer").performClick()
        rule.onNodeWithText("Ctrl+C").performClick()
        rule.runOnIdle { assertEquals(listOf("type", "ctrl+c"), actions) }
    }

    @Test fun openCodeIncompleteSubmitShowsSummaryAndAllowsReturningToUnansweredTab() {
        val summaries = listOf("Color: (not answered)", "Size: Large")
        val tabs = listOf(QTab("Color", false, false), QTab("Size", true, false), QTab("Submit", false, true, true))
        val prompt = Prompt(
            "Review answers", emptyList(), region = summaries,
            parts = QuestionParts(tabs, summaries.map { QBlock(QKind.TEXT, it) }),
            openCodeForm = true, openCodeQuestionFrame = "verified-review",
        )
        val actions = mutableListOf<String>()
        rule.setContent {
            Column {
                PromptQuestion(prompt, "OpenCode", onStep = { i, _ -> actions += "step:$i" })
                PromptCard(prompt, "OpenCode", onChoice = { actions += it.keys }, onKey = { actions += it },
                    onTypeAnswer = { actions += "type" })
            }
        }

        assertNoGenericKeypad()
        rule.onNodeWithText("Color: (not answered)").assertExists()
        rule.onNodeWithText("Size: Large").assertExists()
        rule.onNodeWithText("Answer the remaining questions", substring = true).assertExists()
        rule.onNodeWithText("Submit answers").assertDoesNotExist()
        rule.onNodeWithText("Type a different answer").assertDoesNotExist()
        rule.onNodeWithText("Color").performClick()
        rule.onNodeWithText("Esc").performClick()
        rule.runOnIdle { assertEquals(listOf("step:0", "esc"), actions) }
    }

    @Test fun parsedOptionDescriptionTakesPrecedenceOverTheGenericScreenNote() {
        val choice = Choice("Sample choice", "1", false, description = "Joined option description")
        rule.setContent {
            PromptCard(Prompt("Choose one", listOf(choice)), "OpenCode", onChoice = {}, onKey = {},
                onTypeAnswer = {}, optionNotes = mapOf("1" to "Unrelated screen note"))
        }
        rule.onNodeWithText("Joined option description").assertExists()
        rule.onNodeWithText("Unrelated screen note").assertDoesNotExist()
    }

    private fun assertNoGenericKeypad() {
        rule.onNodeWithText("The app couldn't read this question's options", substring = true).assertDoesNotExist()
        listOf("↑", "↓", "Space", "Enter").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
    }
}
