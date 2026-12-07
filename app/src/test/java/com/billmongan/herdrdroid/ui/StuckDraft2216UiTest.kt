package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.withNeedsYouCard
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.16 Addendum 3 UI tests: hot-pink server-list attention state for stuck Vibe/pane drafts,
 * "Unsent text in the input box" copy and confirmed Send / Clear / Show terminal actions on
 * [PaneDraftCard], and visible-text fallback rendering on unrenderable question cards.
 */
@RunWith(AndroidJUnit4::class)
class StuckDraft2216UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private class Quiet : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    @Test
    fun serversScreenShowsHotPinkStuckDraftAttentionAndUnsentTextRow() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val srv = Server(id = "s-vibe", name = "DevServer", host = "127.0.0.1", port = 22, user = "fixture", herdrPath = "herdr")
        val stuckPane = Pane("p-vibe", "w1:t1", "w1", "vibe", Status.NEEDS_YOU, "vibe", "/workspace", tabLabel = "vibe", sessionId = "sv1", terminalId = "t1")
        try {
            val ssh = HerdrSsh(srv.host, srv.port, srv.user, Credentials(null, null), null, { null })
            vm.javaClass.getDeclaredField("herdr").apply { isAccessible = true }.set(
                vm, Herdr(ssh, srv.herdrPath, Backend.TUI, null, Quiet()),
            )
            state(vm, "servers", listOf(srv))
            state(vm, "current", srv)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(stuckPane))
            state(vm, "paneDrafts", setOf("p-vibe"))
            state(vm, "serverPaneDrafts", mapOf("s-vibe" to setOf("p-vibe")))

            rule.setContent { ServersScreen(vm) }
            rule.onNodeWithTag("server-draft-badge-s-vibe", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithTag("server-stuck-draft-s-vibe", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithText("Unsent text in the input box", substring = true).assertIsDisplayed()
            rule.onNodeWithTag("server-status-s-vibe", useUnmergedTree = true)
                .assertContentDescriptionEquals("DevServer: unsent chat draft")

            // Once cleared, hot-pink stuck-draft indicator disappears cleanly.
            rule.runOnIdle {
                state(vm, "paneDrafts", emptySet<String>())
                state(vm, "serverPaneDrafts", emptyMap<String, Set<String>>())
                state(vm, "panes", listOf(stuckPane.copy(status = Status.IDLE)))
            }
            rule.onAllNodesWithText("Unsent text in the input box", substring = true).assertCountEquals(0)
            rule.onNodeWithTag("server-status-s-vibe", useUnmergedTree = true)
                .assertContentDescriptionEquals("DevServer: up")
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test
    fun paneDraftCardShowsUnsentTextPromptAndConfirmedActions() {
        var sent = 0
        var cleared = 0
        var terminalOpened = 0
        val draftText = "> Check why the smoke test timed out?"
        rule.setContent {
            PaneDraftCard(
                agent = "Vibe",
                draft = draftText,
                text = draftText,
                canAct = true,
                canClear = true,
                busy = null,
                sendNote = null,
                onSend = { sent++ },
                onClear = { cleared++ },
                onShowTerminal = { terminalOpened++ },
            )
        }

        rule.onNodeWithText("Unsent text in the input box", substring = true).assertIsDisplayed()
        rule.onNodeWithText(draftText).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-terminal").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, terminalOpened)

        // Send asks for confirmation before invoking onSend.
        rule.onNodeWithTag("pane-draft-send").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(0, sent)
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(0, sent)
        rule.onNodeWithTag("pane-draft-send").performClick()
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        assertEquals(1, sent)

        // Clear asks for confirmation before invoking onClear.
        rule.onNodeWithTag("pane-draft-clear").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(0, cleared)
        rule.onNodeWithText("Clear the draft?").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-clear").performClick()
        assertEquals(1, cleared)
    }

    @Test
    fun unrenderableQuestionCardDisplaysVisibleTerminalFallbackTextInsteadOfEmptyCard() {
        val visible = "Step 1 complete.\nUnhandled binary approval banner [confirm in terminal]"
        val fallback = checkNotNull(
            withNeedsYouCard(Status.NEEDS_YOU, null, suppressed = false, agent = "Vibe", visibleScreen = visible, agentId = "vibe"),
        )
        var terminalOpened = 0
        rule.setContent {
            Column {
                PromptQuestion(p = fallback, agent = "Vibe")
                PromptCard(
                    p = fallback,
                    agent = "Vibe",
                    onChoice = {},
                    onKey = {},
                    onTypeAnswer = {},
                    onShowTerminal = { terminalOpened++ },
                )
            }
        }

        rule.onNodeWithTag("card-review-note").assertIsDisplayed()
        rule.onNodeWithTag("card-review-visible-text").assertIsDisplayed()
        rule.onNodeWithText("Unhandled binary approval banner [confirm in terminal]", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Show terminal").assertIsDisplayed().performClick()
        assertEquals(1, terminalOpened)
    }
}
