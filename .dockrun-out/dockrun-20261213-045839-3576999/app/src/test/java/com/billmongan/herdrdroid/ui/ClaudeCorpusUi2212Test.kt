package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClaudeCorpusUi2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun promptCardRendersChoiceDescriptionsWithoutOptionNotes() {
        val screen = checkNotNull(javaClass.getResource("/claudecorpus/q1-4opt-longlabels/t1-60.visible.ansi")).readText()
        val prompt = checkNotNull(detectPrompt(screen, true, "claude")).forCard()

        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptQuestion(prompt, agent = "Claude", screen = screen)
                PromptCard(
                    prompt,
                    agent = "Claude",
                    onChoice = {},
                    onKey = {},
                    onTypeAnswer = {},
                )
            }
        }

        rule.onAllNodesWithTag("choice-note", useUnmergedTree = true).assertCountEquals(4)
        rule.onNodeWithText("One pass.").assertExists()
        rule.onNodeWithText("Lazy.").assertExists()
        rule.onNodeWithText("Shim.").assertExists()
        rule.onNodeWithText("Clean slate.").assertExists()
        rule.onNodeWithText("Migrate lazily, one profile at a time, when each profile is first opened").assertExists()
    }

    @Test fun promptQuestionRendersFocusedPreviewBox() {
        val screen = checkNotNull(javaClass.getResource("/claudecorpus/q1-preview-multiline/t1-134.visible.ansi")).readText()
        val prompt = checkNotNull(detectPrompt(screen, true, "claude")).forCard()

        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PromptQuestion(prompt, agent = "Claude", screen = screen)
                PromptCard(
                    prompt,
                    agent = "Claude",
                    onChoice = {},
                    onKey = {},
                    onTypeAnswer = {},
                )
            }
        }

        rule.onNodeWithTag("card-preview").assertExists()
        rule.onNodeWithText("Preview · Loop (Recommended)").assertExists()
        rule.onNodeWithText("fun <T> retry(n: Int, f: () -> T): T {", substring = true).assertExists()
        rule.onNodeWithText("Chat about this").assertExists()
    }
}
