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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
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
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            compose.onNodeWithText("Type your answer").performScrollTo().performClick()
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
            KeyPad(ctrl = Hold.OFF, alt = Hold.OFF, shift = Hold.OFF, onCtrl = {}, onAlt = {}, onShift = {},
                onKey = { keys += it }, onCtrlC = {})
            TerminalView(terminal, null, 12f)
        }.use {
            listOf("←", "↑", "↓", "→").forEach { arrow ->
                compose.onNodeWithText(arrow).performScrollTo().performClick()
            }
            compose.runOnIdle { assertEquals(listOf("left", "up", "down", "right"), keys) }
        }
    }

    @Test fun actualFullAndClippedClaudeCheckboxScreensRouteDownAndSpace() {
        val full = checkNotNull(detectPrompt(capture("hd2217-release-acceptance/claude-multiselect-full.txt"), true, "claude")).forCard()
        val clipped = checkNotNull(detectPrompt(capture("hd2217-release-acceptance/claude-multiselect-clipped.txt"), true, "claude")).forCard()
        val action = checkNotNull(full.claudeCheckboxAction)
        assertEquals("Submit", action.label)
        assertEquals(listOf("down", "down", "space"), menuKeys(full, full.choices[2]))
        assertEquals(listOf("down", "space"), menuKeys(clipped, clipped.choices[2]))
        assertEquals(listOf("up", "space"), menuKeys(clipped, clipped.choices[0]))
        val keys = mutableListOf<List<String>>()
        present {
            PromptCard(clipped, agent = "Claude", onChoice = { keys += checkNotNull(menuKeys(clipped, it)) },
                onKey = {}, onTypeAnswer = {})
        }.use {
            compose.onNodeWithText("Browser flasher").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(listOf("down", "space")), keys) }
        }
    }

    /** The card's button, not the dialog tab of the same name above it. */
    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    @Test fun claudeMultiSelectFullFourCheckboxesTypeSomethingAndSubmitReachAgent() {
        val full = checkNotNull(detectPrompt(capture("hd2217-release-acceptance/claude-multiselect-full.txt"), true, "claude")).forCard()
        val withType = checkNotNull(detectPrompt(capture("hd2217-release-acceptance/claude-submit-multi.ansi"), true, "claude")).forCard()
        val fullAction = checkNotNull(full.claudeCheckboxAction)
        val multiAction = checkNotNull(withType.claudeCheckboxAction)
        assertEquals("Submit", fullAction.label)
        assertEquals("Next", multiAction.label)

        val step = mutableStateOf(0)
        val composerOpen = mutableStateOf(false)
        val draft = mutableStateOf("")
        val keys = mutableListOf<List<String>>()
        val typed = mutableListOf<String>()
        present {
            val prompt = if (step.value == 0) full else withType
            PromptQuestion(prompt, agent = "Claude")
            PromptCard(
                prompt,
                agent = "Claude",
                onChoice = { keys += checkNotNull(menuKeys(prompt, it)) },
                onKey = {},
                onTypeAnswer = { composerOpen.value = true },
                onTypedChoice = { composerOpen.value = true },
            )
            if (composerOpen.value) {
                ChatComposer(
                    draft.value,
                    { draft.value = it },
                    "Type an answer",
                    draft.value.isNotBlank(),
                    onSend = { typed += draft.value },
                )
            }
        }.use {
            listOf("Backup before flash", "RX self-calibration", "Browser flasher", "RX-only tools", "Submit").forEach { label ->
                button(label).performScrollTo().assertIsDisplayed()
            }
            compose.onNodeWithText("Browser flasher").performScrollTo().performClick()
            button("Submit").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(listOf("down", "down", "space"), keys[0])
                assertTrue("Submit must send navigation and enter: ${keys[1]}", keys[1].last() == "enter")
                keys.clear()
                step.value = 1
            }
            listOf("Ribbon", "Tassel", "Next").forEach { label ->
                button(label).performScrollTo().assertIsDisplayed()
            }
            compose.onNode(hasText("Type something else", substring = true) and hasClickAction()).performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("Gold fringe")
            compose.onNodeWithContentDescription("Send").performScrollTo().performClick()
            button("Next").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(listOf("Gold fringe"), typed)
                assertTrue("Next must send navigation and enter: $keys", keys.isNotEmpty() && keys.last().last() == "enter")
            }
        }
    }

    @Test fun capturedApprovalChoicesRouteKeysAndTheirReceiptsClearTheCard() {
        val allow = checkNotNull(detectPrompt(capture("hd2215-submit/vibe/probe-allow-once-before.ansi"), true, "vibe"))
        val deny = checkNotNull(detectPrompt(capture("approval-receipts-2214/claude-approval.ansi"), true, "claude"))
        val allowed = capture("hd2215-submit/vibe/probe-allow-once-after.ansi")
        val denied = capture("approval-receipts-2214/claude-denied.ansi")
        assertTrue(stripAnsi(allowed).contains("Ran echo probe1 > out1.txt"))
        assertTrue(stripAnsi(denied).contains("Did not run 1 call"))
        assertNull(detectPrompt(allowed, false, "vibe"))
        assertNull(detectPrompt(denied, false, "claude"))

        val showingDeny = mutableStateOf(false)
        val sent = mutableListOf<List<String>>()
        present {
            val (agent, prompt) = if (showingDeny.value) "Claude" to deny else "Vibe" to allow
            PromptCard(prompt, agent = agent, onChoice = {
                sent += checkNotNull(menuKeys(prompt, it))
            }, onKey = {}, onTypeAnswer = {})
        }.use {
            compose.onNodeWithText("Allow once").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(listOf(listOf("enter")), sent)
                showingDeny.value = true
            }
            compose.onNodeWithText("No").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(listOf("enter"), listOf("down", "enter")), sent) }
        }
    }
}
