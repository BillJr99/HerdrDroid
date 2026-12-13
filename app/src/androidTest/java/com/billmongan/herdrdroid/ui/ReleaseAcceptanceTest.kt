package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.billmongan.herdrdroid.MainActivity
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.menuKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises production composables and parsers loaded from the installed release APK. */
@RunWith(AndroidJUnit4::class)
class ReleaseAcceptanceTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Before fun onlyWhenRunningTheExactApkSuite() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("releaseAcceptance") == "true")
    }

    private fun capture(name: String): String =
        InstrumentationRegistry.getInstrumentation().context.assets.open(name)
            .bufferedReader().use { it.readText() }

    private fun present(content: @Composable () -> Unit): ActivityScenario<MainActivity> {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { content() }
                }
            })
        }
        return scenario
    }

    @Test fun claudeCaptureShowsTabsAndRoutesTypeSomethingToTheComposer() {
        val prompt = checkNotNull(detectPrompt(capture("claude-2214-multi/three-wide-q1.ansi"), true, "claude"))
        val composer = mutableStateOf(false)
        val draft = mutableStateOf("")
        val sent = mutableListOf<String>()
        present {
            PromptQuestion(prompt, agent = "Claude")
            PromptCard(prompt, agent = "Claude", onChoice = { error("Typed answer was treated as a preset") },
                onKey = {}, onTypeAnswer = { composer.value = true },
                onTypedChoice = { composer.value = true })
            if (composer.value) {
                ChatComposer(draft.value, { draft.value = it }, "Type an answer", draft.value.isNotBlank(),
                    onSend = { sent += draft.value })
            }
        }.use {
            compose.onNodeWithText("Sort").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Type something", substring = true).performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("A fixture answer")
            compose.onNodeWithContentDescription("Send").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf("A fixture answer"), sent) }
        }
    }

    @Test fun claudeCapturedCheckboxAndSubmitProduceMenuKeys() {
        val checkbox = checkNotNull(detectPrompt(capture("claude-2214-multi/three-narrow-q2-checked.ansi"), true, "claude"))
        val submit = checkNotNull(detectPrompt(capture("claude-2214-multi/four-wide-review.ansi"), true, "claude"))
        val reviewing = mutableStateOf(false)
        val keys = mutableListOf<List<String>>()
        present {
            val prompt = if (reviewing.value) submit else checkbox
            PromptCard(prompt, agent = "Claude", onChoice = { keys += checkNotNull(menuKeys(prompt, it)) },
                onKey = {}, onTypeAnswer = {})
        }.use {
            compose.onNodeWithText("Name").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(listOf(listOf("space")), keys)
                reviewing.value = true
            }
            compose.onNodeWithText("Submit answers").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf("enter"), keys.last()) }
        }
    }

    @Test fun capturedClaudeTerminalShowsAllFourArrowControls() {
        val terminal = capture("claude-2214-multi/three-wide-q1.ansi")
        val keys = mutableListOf<String>()
        present {
            KeyPad(Hold.OFF, Hold.OFF, {}, {}, { keys += it }, {})
            TerminalView(terminal, null, 12f)
        }.use {
            listOf("←", "↑", "↓", "→").forEach { arrow ->
                compose.onNodeWithText(arrow).performScrollTo().performClick()
            }
            compose.runOnIdle { assertEquals(listOf("left", "up", "down", "right"), keys) }
        }
    }

    @Test fun capturedVibeApprovalHasSeparateAllowAndDenyActions() {
        val prompt = checkNotNull(detectPrompt(capture("hd2215-submit/vibe/probe-deny-before.ansi"), true, "vibe"))
        val choices = mutableListOf<String>()
        present {
            PromptCard(prompt, agent = "Vibe", onChoice = { choices += it.keys },
                onKey = {}, onTypeAnswer = {})
        }.use {
            compose.onNodeWithText("Allow once").performScrollTo().performClick()
            compose.onNodeWithText("Deny").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(2, choices.size)
                assertTrue(choices[0] != choices[1])
            }
        }
    }
}
