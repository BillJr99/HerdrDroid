package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.ui.BangCommandCard
import com.billmongan.herdrdroid.ui.QuestionsList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.15: the "!" command card as drawn: the whole command, Approve or Copy, Dismiss, and its Questions view entry. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp")
class BangCard2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val long = "python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart " + "--flag value ".repeat(20).trim()

    private fun card(text: String, agent: String = "claude", name: String = "Claude") =
        BangCard("s", Pane("p1", "tab", "w1", agent, Status.IDLE, "", "."), BangCommands.find(text).single(), 1)

    @Test fun aRunnableCardShowsTheWholeCommandAndApprovesOncePerTap() {
        val c = card("Run `! $long` yourself.")
        var runs = 0
        var dismissed = 0
        rule.setContent { BangCommandCard(c, note = null, sending = false, onRun = { runs++ }, onCopy = {}, onDismiss = { dismissed++ }) }
        rule.onNodeWithTag("bang-title").assertTextEquals("Claude asks you to run a command")
        // Never cut: the text node holds every character (it scrolls sideways on screen).
        rule.onNodeWithTag("bang-command").assertTextEquals("! $long")
        rule.onNodeWithText("Approve").assertIsDisplayed()
        rule.onNodeWithTag("bang-run").performClick()
        assertEquals(1, runs)
        rule.onNodeWithTag("bang-dismiss").performClick()
        assertEquals(1, dismissed)
    }

    @Test fun aSecondApproveTapWhileSendingDoesNothing() {
        val c = card("`! make test`")
        var runs = 0
        val sending = androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            BangCommandCard(c, note = null, sending = sending.value,
                onRun = { runs++; sending.value = true }, onCopy = {}, onDismiss = {})
        }
        rule.onNodeWithTag("bang-run").performClick()
        assertEquals(1, runs)
        // The view model marks the card sending; the button goes off and a second tap is ignored.
        rule.runOnIdle { }
        rule.onNodeWithTag("bang-run").assertIsNotEnabled()
        rule.onNodeWithTag("bang-run").performClick()
        assertEquals(1, runs)
    }

    @Test fun whileSendingRunAndDismissAreOffAndANoteShows() {
        val c = card("`! make test`")
        rule.setContent { BangCommandCard(c, note = "Not sent: Claude's input box has text in it.", sending = true, onRun = {}, onCopy = {}, onDismiss = {}) }
        rule.onNodeWithTag("bang-run").assertIsNotEnabled()
        rule.onNodeWithTag("bang-dismiss").assertIsNotEnabled()
        rule.onNodeWithTag("bang-note").assertIsDisplayed()
    }

    @Test fun copyOnlyForAnAgentWithNoBangModeAndForSeveralCommands() {
        val vibe = card("`! make test`", agent = "vibe", name = "Vibe")
        val many = card("```\n! git status\n! git log -3\n```")
        var copies = 0
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                BangCommandCard(vibe, null, false, onRun = { error("no run") }, onCopy = { copies++ }, onDismiss = {})
                BangCommandCard(many, null, false, onRun = { error("no run") }, onCopy = { copies++ }, onDismiss = {})
            }
        }
        assertEquals(0, rule.onAllNodesWithTag("bang-run").fetchSemanticsNodes().size)
        assertEquals(2, rule.onAllNodesWithTag("bang-copy-why").fetchSemanticsNodes().size)
        rule.onAllNodesWithTag("bang-copy")[0].performClick()
        rule.onAllNodesWithTag("bang-copy")[1].performClick()
        assertEquals(2, copies)
        // A block keeps its lines as written.
        rule.onAllNodesWithTag("bang-command")[1].assertTextEquals("! git status\n! git log -3")
    }

    @Test fun proposedScriptShowsEveryLineAndTheTargetWithoutRunning() {
        val script = "pwd && date; ls | cat\nprintf $(pwd) `date`"
        val proposal = card("Run:\n```sh\n$script\n```", "pi")
        var runs = 0
        rule.setContent { BangCommandCard(proposal, null, false, { runs++ }, {}, {}) }
        rule.onNodeWithTag("bang-command").assertTextEquals(script)
        rule.onNodeWithText("Proposed by p1", substring = true).assertExists()
        rule.onNodeWithText("New terminal", substring = true).assertExists()
        rule.onNodeWithTag("bang-run").assertExists()
        assertEquals(0, runs)
    }

    @Test fun displayMasksAndMarksTokenLikeText() {
        val c = card("Please run `! echo token=" + "sampleValue`")
        rule.setContent { BangCommandCard(c, null, false, {}, {}, {}) }
        rule.onNodeWithTag("bang-command").assertTextEquals("! echo token=[redacted]")
        rule.onNodeWithText("Redacted", substring = true).assertExists()
        rule.onNodeWithTag("bang-copy").assertExists()
        assertEquals(0, rule.onAllNodesWithTag("bang-run").fetchSemanticsNodes().size)
    }

    @Test fun theQuestionsViewListsCommandsToRun() {
        val c = card("`! make test`")
        rule.setContent {
            QuestionsList(entries = emptyList(), now = 2, sending = { false }, onOpen = {}, onPress = { _, _ -> },
                onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
                bang = listOf(c), bangCard = { BangCommandCard(it, null, false, {}, {}, {}) })
        }
        rule.onNodeWithText("COMMANDS TO RUN").assertIsDisplayed()
        rule.onNodeWithTag("bang-card").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithTag("questions-empty").fetchSemanticsNodes().size)
    }
}
