package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.CLIPPED_TOP_UNAVAILABLE_NOTE
import com.billmongan.herdrdroid.herdr.LoggedToolUse
import com.billmongan.herdrdroid.herdr.completeTallDialogStyled
import com.billmongan.herdrdroid.herdr.detectPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class TallDialogCard2216UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun visibleBashScreen(cmdLines: List<String>): String = buildList {
        cmdLines.takeLast(8).forEach { add(" │ $it") }
        add("╌".repeat(60))
        add("Do you want to proceed?")
        add("❯ 1. Yes")
        add("  2. No")
        add("Esc to cancel")
    }.joinToString("\n")

    @Test
    fun recoveredLongBashShowsFullScrollableCommandAndChatAnswerButtons() {
        val cmdLines = (1..210).map { i -> "echo 'cmd-line-$i'" }
        val visible = visibleBashScreen(cmdLines)
        val toolJson = """{"command":${org.json.JSONObject.quote(cmdLines.joinToString("\n"))},"description":"Run 210 commands"}"""
        val tool = checkNotNull(LoggedToolUse.fromToolItem("Bash", toolJson, null, null, null))
        val rebuilt = runBlocking {
            checkNotNull(completeTallDialogStyled(visible, blocked = true, version = null, tool = tool) { visible })
        }
        val prompt = checkNotNull(detectPrompt(rebuilt.plain, blocked = true, agent = "claude")).forCard()

        var chosenLabel: String? = null
        rule.setContent {
            Column {
                PromptQuestion(p = prompt, agent = "Claude")
                PromptCard(
                    p = prompt,
                    agent = "Claude",
                    onChoice = { chosenLabel = it.label },
                    onKey = {},
                    onTypeAnswer = {},
                    onShowTerminal = {},
                )
            }
        }

        rule.onNodeWithTag("card-code").assertIsDisplayed()
        rule.onAllNodesWithText("above what the app can read", substring = true).assertCountEquals(0)
        rule.onNodeWithText("Yes").assertIsDisplayed().assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals("Yes", chosenLabel) }
    }

    @Test
    fun clippedFallbackWithoutLogShowsUnavailableNoteAndKeepsChatButtons() {
        val cmdLines = (1..40).map { i -> "echo 'row-$i'" }
        val visible = visibleBashScreen(cmdLines)
        val fallback = checkNotNull(detectPrompt(visible, blocked = true, agent = "claude")).forCard()

        var chosenLabel: String? = null
        rule.setContent {
            Column {
                PromptQuestion(p = fallback, agent = "Claude")
                PromptCard(
                    p = fallback,
                    agent = "Claude",
                    onChoice = { chosenLabel = it.label },
                    onKey = {},
                    onTypeAnswer = {},
                    onShowTerminal = {},
                )
            }
        }

        rule.onNodeWithText(CLIPPED_TOP_UNAVAILABLE_NOTE, substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("above what the app can read", substring = true).assertCountEquals(0)
        rule.onNodeWithText("Yes").assertIsDisplayed().assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals("Yes", chosenLabel) }
    }

    @Test
    fun realTallAskUserQuestionRendersFullTextDescriptionsAndChatButtons() {
        val rawJson = checkNotNull(javaClass.getResource("/fixtures/askuserquestion-tall.json")).readText()
        val inputJson = org.json.JSONObject(rawJson).getJSONObject("tool_use").getJSONObject("input").toString()
        val ask = checkNotNull(com.billmongan.herdrdroid.herdr.LoggedAsk.parse(inputJson))
        val screen = listOf(
            "│ How should this kind of command be handled for all agents?",
            "❯ 1. Keep ask; redirect (Rec.)",
            "     Keep asking for any piped downloaded script. I tell opencode to build",
            "     through host-dockrun instead, and add a line to the rules saying never",
            "     install toolchains on devbox2.",
            "  2. Allow official installers only",
            "     Allow just an exact list of official HTTPS installers (rustup, uv, nvm",
            "     and the like) for all agents; anything else piped to sh still asks.",
            "     Vault update, push, X pull.",
            "  3. Allow all curl | sh",
            "     Allow any downloaded script piped to a shell, for all agents. Not",
            "     recommended: it runs whatever the server sends.",
            "  4. Type something.",
            "─".repeat(72),
            "  5. Chat about this",
            "↑ 6 more lines",
            "Enter to select · ↑/↓ to navigate · Esc to cancel",
        ).joinToString("\n")
        val rebuilt = runBlocking {
            checkNotNull(completeTallDialogStyled(screen, blocked = true, version = null, ask = ask) { screen })
        }
        val prompt = checkNotNull(detectPrompt(rebuilt.styled ?: rebuilt.plain, blocked = true, agent = "claude")).forCard()

        var chosenLabel: String? = null
        var typedTriggered = 0
        rule.setContent {
            Column {
                PromptQuestion(p = prompt, agent = "Claude")
                PromptCard(
                    p = prompt,
                    agent = "Claude",
                    onChoice = { chosenLabel = it.label },
                    onKey = {},
                    onTypeAnswer = { typedTriggered++ },
                    onTypedChoice = { typedTriggered++ },
                    onShowTerminal = {},
                )
            }
        }

        rule.onAllNodesWithText("above what the app can read", substring = true).assertCountEquals(0)
        rule.onNodeWithText("opencode asked to download and run the Rust installer", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Allow official installers only").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("official HTTPS installers (rustup, uv, nvm", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Keep ask; redirect (Rec.)").performClick()
        rule.runOnIdle { assertEquals("Keep ask; redirect (Rec.)", chosenLabel) }
        rule.onNodeWithText("Type an answer or chat about this").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, typedTriggered) }
    }
}
