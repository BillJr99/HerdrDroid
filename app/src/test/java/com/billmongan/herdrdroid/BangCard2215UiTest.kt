package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangRun
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.ui.BangCommandCard
import com.billmongan.herdrdroid.ui.HeldCommands
import com.billmongan.herdrdroid.ui.QuestionsList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.15: the "!" command card as drawn: the whole command, Run, Copy and Dismiss, and its Questions view entry. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp")
class BangCard2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val long = "python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart " + "--flag value ".repeat(20).trim()

    private fun card(text: String, agent: String = "claude", name: String = "Claude") =
        BangCard("s", Pane("p1", "tab", "w1", agent, Status.IDLE, "", "."), BangCommands.find(text).single(), 1)

    @Test fun aRunnableCardShowsTheWholeCommandAndRunsOncePerTap() {
        val c = card("Run `! $long` yourself.")
        var runs = 0
        var dismissed = 0
        rule.setContent { BangCommandCard(c, BangRun(BangState.READY), onRun = { runs++ }, onCopy = {}, onDismiss = { dismissed++ }) }
        rule.onNodeWithTag("bang-title").assertTextEquals("Claude asks you to run a command")
        // Never cut: the text node holds every character.
        rule.onNodeWithTag("bang-command").assertTextEquals("! $long")
        rule.onNodeWithText("Run").assertIsDisplayed()
        rule.onNodeWithTag("bang-run").performClick()
        assertEquals(1, runs)
        rule.onNodeWithTag("bang-dismiss").performClick()
        assertEquals(1, dismissed)
    }

    /** 2.2.33: what Claude Code holds until its turn ends is said in the chat, one line a command, with no button. */
    @Test fun commandsTheAgentHoldsAreNamed() {
        rule.setContent { androidx.compose.foundation.layout.Column { HeldCommands("Claude", listOf("! make a", "! echo token=" + "sampleValue")) } }
        val lines = rule.onAllNodesWithTag("bang-held")
        assertEquals(2, lines.fetchSemanticsNodes().size)
        lines[0].assertTextEquals("Waits for Claude to finish: ! make a")
        lines[1].assertTextEquals("Waits for Claude to finish: ! echo token=[redacted]")
        assertEquals(0, rule.onAllNodesWithTag("bang-run").fetchSemanticsNodes().size)
    }

    @Test fun aSecondRunTapWhileSendingDoesNothing() {
        val c = card("`! make test`")
        var runs = 0
        val sending = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            BangCommandCard(c, BangRun(if (sending.value) BangState.SENDING else BangState.READY),
                onRun = { runs++; sending.value = true }, onCopy = {}, onDismiss = {})
        }
        val run = rule.onNodeWithTag("bang-run")
        val position = run.fetchSemanticsNode().boundsInRoot.center
        run.performClick()
        rule.onNodeWithTag("bang-run").assertDoesNotExist()
        rule.onNodeWithTag("bang-pending").assertIsDisplayed()
        rule.onNodeWithTag("bang-state").assertTextEquals("Sending…")
        rule.onNodeWithTag("bang-stop").assertIsDisplayed().assertIsNotEnabled()
        rule.onRoot().performTouchInput { click(position) }
        rule.runOnIdle { assertEquals(1, runs) }
    }

    @Test fun queuedCommandShowsCancelInsteadOfRunAndDismiss() {
        val c = card("`! make test`")
        var cancelled = 0
        rule.setContent {
            BangCommandCard(c, BangRun(BangState.QUEUED), onRun = {}, onCopy = {}, onDismiss = {},
                onStop = { cancelled++ })
        }
        rule.onNodeWithTag("bang-run").assertDoesNotExist()
        rule.onNodeWithTag("bang-dismiss").assertDoesNotExist()
        rule.onNodeWithTag("bang-pending").assertIsDisplayed()
        rule.onNodeWithTag("bang-stop").assertTextEquals("Cancel").performClick()
        rule.runOnIdle { assertEquals(1, cancelled) }
    }

    @Test fun anAgentWithNoShellModeAndAScriptRunInACommandTab() {
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                BangCommandCard(card("`! make test`", agent = "vibe", name = "Vibe"), BangRun(BangState.READY), {}, {}, {})
                BangCommandCard(card("```\n! git status\n! git log -3\n```"), BangRun(BangState.READY), {}, {}, {})
            }
        }
        assertEquals(2, rule.onAllNodesWithTag("bang-run").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithTag("bang-copy-why").fetchSemanticsNodes().size)
        rule.onAllNodesWithTag("bang-command")[0].assertTextEquals("make test")
        rule.onAllNodesWithTag("bang-command")[1].assertTextEquals("! git status\n! git log -3")
        rule.onAllNodesWithTag("bang-where")[1].assertTextEquals("Folder . · runs in Claude's own shell (! in its input box, one at a time)")
    }

    @Test fun proposedScriptShowsEveryLineAndTheTargetWithoutRunning() {
        val script = "pwd && date; ls | cat\nprintf $(pwd) `date`"
        val proposal = card("Run:\n```sh\n$script\n```", "pi")
        var runs = 0
        rule.setContent { BangCommandCard(proposal, BangRun(BangState.READY), { runs++ }, {}, {}) }
        rule.onNodeWithTag("bang-command").assertTextEquals(script)
        rule.onNodeWithTag("bang-where").assertTextEquals("Folder . · runs in a new Command tab")
        rule.onNodeWithText("Proposed by ${proposal.pane.tabName}").assertExists()
        rule.onNodeWithTag("bang-run").assertExists()
        assertEquals(0, runs)
    }

    @Test fun displayMasksAndMarksTokenLikeText() {
        val c = card("Please run `! echo token=" + "sampleValue`")
        rule.setContent { BangCommandCard(c, BangRun(BangState.READY), {}, {}, {}) }
        rule.onNodeWithTag("bang-command").assertTextEquals("! echo token=[redacted]")
        rule.onNodeWithText("Part of this is hidden here", substring = true).assertExists()
        rule.onNodeWithTag("bang-copy").assertExists()
        assertEquals(0, rule.onAllNodesWithTag("bang-run").fetchSemanticsNodes().size)
    }

    @Test fun theQuestionsViewListsCommandsToRun() {
        val c = card("`! make test`")
        rule.setContent {
            QuestionsList(entries = emptyList(), now = 2, sending = { false }, onOpen = {}, onPress = { _, _ -> },
                onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
                bang = listOf(c), bangCard = { BangCommandCard(it, BangRun(BangState.READY), {}, {}, {}) })
        }
        rule.onNodeWithText("COMMANDS TO RUN").assertIsDisplayed()
        rule.onNodeWithTag("bang-card").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithTag("questions-empty").fetchSemanticsNodes().size)
    }
}
