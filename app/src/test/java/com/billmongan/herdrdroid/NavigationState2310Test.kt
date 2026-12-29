package com.billmongan.herdrdroid

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.10 (hd2310-navigation): an agent's own place (its terminal draft, find filter and card state) is kept
 * while Settings or a detail screen shows, and comes back on return. The state is scoped by server, screen
 * and pane, so another pane or server never sees it.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class NavigationState2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val rig = AskRig()
    private val vm get() = rig.vm

    @org.junit.Before fun wireTmpStatus() {
        // Opening the agent overflow menu reads the temporary-pane registry; the fake answers it.
        rig.a.plugins.real = { command, _ ->
            when {
                " - status" in command -> com.billmongan.herdrdroid.ssh.ExecResult(0, """{"ok":true,"tmp":[]}""", "")
                " - probe" in command -> com.billmongan.herdrdroid.ssh.ExecResult(0, """{"ok":true,"launcher":true,"workspace":"w1","agents":[],"tmp":[]}""", "")
                else -> null
            }
        }
    }

    @After fun close() = rig.close()

    private fun openAgent() {
        rule.runOnUiThread { vm.screen = Screen.Agent("p1") }
        rule.setContent { AppScreens(vm) }
        rule.waitForIdle()
    }

    private fun typeTerminalDraft(text: String) {
        rule.onNodeWithContentDescription("More").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Terminal view").performClick()
        rule.waitForIdle()
        // The drawer's off-screen search field also takes text; the composer is the one with the
        // "Message Claude" placeholder.
        rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Message Claude")).performTextInput(text)
        rule.waitForIdle()
    }

    @Test fun theTerminalDraftComesBackFromSettingsAndADetailScreen() {
        openAgent()
        typeTerminalDraft("terminal thought")
        rule.onNodeWithText("terminal thought").assertExists()
        // Settings and back.
        rule.runOnUiThread { vm.screen = Screen.Settings(Screen.Agent("p1")) }
        rule.waitForIdle()
        rule.runOnUiThread { vm.screen = Screen.Agent("p1") }
        rule.waitForIdle()
        rule.onNodeWithText("terminal thought").assertExists()
        // A detail screen and back.
        rule.runOnUiThread { vm.screen = Screen.Work("p1") }
        rule.waitForIdle()
        rule.runOnUiThread { vm.screen = Screen.Agent("p1") }
        rule.waitForIdle()
        rule.onNodeWithText("terminal thought").assertExists()
    }

    @Test fun anotherPaneAndAnotherServerNeverSeeTheDraft() {
        rule.runOnUiThread {
            rig.state(
                "panes", listOf(
                    rig.a.pane(),
                    Pane("p2", "tab2", "w1", "codex", Status.IDLE, "", "/work", tabLabel = "worker2", terminalId = "t2"),
                ),
            )
        }
        openAgent()
        typeTerminalDraft("private to p1")
        rule.onNodeWithText("private to p1").assertExists()
        // Another pane: the draft is not there.
        rule.runOnUiThread { vm.screen = Screen.Agent("p2") }
        rule.waitForIdle()
        rule.onNodeWithText("private to p1").assertDoesNotExist()
        // Back to the first pane: its own draft returns.
        rule.runOnUiThread { vm.screen = Screen.Agent("p1") }
        rule.waitForIdle()
        rule.onNodeWithText("private to p1").assertExists()
        // Another server: a fresh agent screen, no draft.
        rule.runOnUiThread { rig.state("current", rig.b.server) }
        rule.waitForIdle()
        rule.onNodeWithText("private to p1").assertDoesNotExist()
    }
}
