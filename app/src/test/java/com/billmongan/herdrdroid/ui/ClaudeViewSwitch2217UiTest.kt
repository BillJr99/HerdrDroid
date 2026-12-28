package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.claudeViews
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** The words a refused view switch shows on the agent screen. */
private const val VIEW_SWITCH_REFUSAL = "Couldn't switch view: the screen changed; try again."

/**
 * 2.2.17 (hd2217-claude-view-switch, Codex H1/L1): exercises the AgentScreen view-switch chip
 * and dropdown through a fake Herdr transport, verifying exact movement keys on a clean screen
 * and zero writes on drafts, incomplete captures, changed occupants, dialogs, and vanished lists.
 */
@RunWith(AndroidJUnit4::class)
class ClaudeViewSwitch2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun screen(name: String): String =
        checkNotNull(javaClass.classLoader?.getResource("screens/claude/view-switch-2.1.341/$name")) { name }.readText()

    private class Harness(var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        override var connection: Any? = Any()
        var terminalId = "term-1"
        val sentKeyCommands: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        val observedCommands: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

        init {
            field("herdr").set(vm, client)
            field("lastContextTry").set(vm, System.currentTimeMillis())
            state("servers", listOf(server))
            state("current", server)
            state("link", Link.CONNECTED)
            vm.holdReconnectForTest()
            state("foreground", true)
            state("locked", false)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = terminalId)))
            vm.openPane("p1")
        }

        fun readFrame(): AppViewModel.TerminalFrame {
            val job = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain()
            assertTrue("readTerminalPane must complete", job.isCompleted)
            return checkNotNull(vm.terminalFrame("p1"))
        }

        fun drain(rounds: Int = 40) = repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            Thread.sleep(2)
        }

        fun drainUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (!predicate() && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                Thread.sleep(5)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun close() {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }

        private fun paneJson() =
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"$terminalId","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String): ExecResult = ExecResult(
            0,
            """{"result":{"panes":[${paneJson()}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[]}}""",
            "",
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            observedCommands += command.take(120)
            return when {
                command.endsWith("'pane' 'list'") -> ExecResult(0, """{"result":{"panes":[${paneJson()}]}}""", "")
                command.endsWith("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":${paneJson()}}}""", "")
                command.contains("'pane' 'read' 'p1'") -> ExecResult(0, frame, "")
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    sentKeyCommands += command.substringAfter("'send-keys' 'p1' ").replace("'", "").trim()
                    ExecResult(0, "", "")
                }
                else -> ExecResult(0, "", "")
            }
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            ExecResult(0, "", "")

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    @Test fun chipDropdownSendsExactSwitchKeysThroughFakeTransport() {
        val sub = screen("subagent-view.txt")
        val h = Harness(sub)
        try {
            val shown = h.readFrame()
            assertNotNull(shown)
            h.state("paneTextPane", "p1")
            h.state("paneText", sub)
            // Keep foreground false during initial AgentScreen composition so its background
            // refreshWork LaunchedEffect enters delay(5_000) instead of calling real SSH.
            h.state("foreground", false)
            rule.setContent {
                HerdrTheme(dark = false) {
                    AgentScreen(h.vm, "p1", readScreen = {})
                }
            }
            rule.onNodeWithContentDescription("Input: general-purpose").assertIsDisplayed().performClick()
            h.state("foreground", true)
            rule.onNodeWithText("main").assertIsDisplayed().performClick()
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline && h.sentKeyCommands.isEmpty() && h.vm.error == null) {
                rule.mainClock.advanceTimeBy(50)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                Thread.sleep(10)
            }
            val liveAfter = h.vm.terminalFrame("p1")
            val promptAfter = liveAfter?.let { com.billmongan.herdrdroid.herdr.detectPrompt(it.text, blocked = false, it.live.agent, null)?.forCard() }
            val keysAfter = liveAfter?.let { com.billmongan.herdrdroid.herdr.claudeViewSwitchKeys(it.text, "main") }
            assertEquals(
                "error=${h.vm.error} link=${h.vm.link} screen=${h.vm.screen} readProb=${h.vm.terminalReadProblem} live=${liveAfter != null} prompt=$promptAfter keys=$keysAfter cmds=${h.observedCommands}",
                listOf("up", "up", "enter"),
                h.sentKeyCommands.flatMap { it.split(" ") }.filter { it.isNotEmpty() },
            )
        } finally {
            rule.runOnUiThread { h.close() }
        }
    }

    @Test fun viewSwitchRefusesWithZeroWritesOnDraftIncompleteCaptureOccupantChangeDialogAndVanishedList() {
        val sub = screen("subagent-view.txt")

        // 1. Draft ("! Message @team please review") on fresh read -> zero writes.
        Harness(sub).let { h ->
            try {
                val shown = h.readFrame()
                h.frame = sub.replace("! Message @general-purpose…", "! Message @team please review")
                h.vm.sendClaudeViewSwitch("p1", shown, "main")
                h.drain()
                assertTrue("draft must send zero keys: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
                assertEquals("the refusal shows on the agent screen", VIEW_SWITCH_REFUSAL, h.vm.sendNoticeFor("p1"))
            } finally {
                h.close()
            }
        }

        // 2. Incomplete/cropped capture missing opening rule with "! draft" -> zero writes.
        Harness(sub).let { h ->
            try {
                val shown = h.readFrame()
                val withDraft = sub.replace("! Message @general-purpose…", "! draft")
                h.frame = withDraft.substring(withDraft.indexOf("! draft"))
                h.vm.sendClaudeViewSwitch("p1", shown, "main")
                h.drain()
                assertTrue("cropped capture must send zero keys: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
                assertEquals("the refusal shows on the agent screen", VIEW_SWITCH_REFUSAL, h.vm.sendNoticeFor("p1"))
            } finally {
                h.close()
            }
        }

        // 3. Changed occupant (terminalId changed) -> zero writes.
        Harness(sub).let { h ->
            try {
                val shown = h.readFrame()
                h.terminalId = "term-2"
                h.vm.sendClaudeViewSwitch("p1", shown, "main")
                h.drain()
                assertTrue("changed occupant must send zero keys: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
                assertEquals("the refusal shows on the agent screen", VIEW_SWITCH_REFUSAL, h.vm.sendNoticeFor("p1"))
            } finally {
                h.close()
            }
        }

        // 4. Detected dialog present on BOTH shown and fresh screens (matching non-null dialog) -> zero writes.
        val withDialog = sub + "\n" + """
            Do you want to proceed?
            ❯ 1. Yes
              2. No
            Esc to cancel · Tab to amend
        """.trimIndent()
        assertTrue("fixture must still expose views", claudeViews(withDialog).isNotEmpty())
        assertNotNull("fixture must parse as a dialog", detectPrompt(withDialog, blocked = false, "claude")?.forCard())
        Harness(withDialog).let { h ->
            try {
                val shown = h.readFrame()
                h.vm.sendClaudeViewSwitch("p1", shown, "main")
                h.drain()
                assertTrue("detected dialog must send zero keys: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
                assertEquals("the refusal shows on the agent screen", VIEW_SWITCH_REFUSAL, h.vm.sendNoticeFor("p1"))
            } finally {
                h.close()
            }
        }

        // 5. Vanished view list on fresh read -> zero writes.
        Harness(sub).let { h ->
            try {
                val shown = h.readFrame()
                h.frame = "❯ \n  ? for shortcuts\n"
                h.vm.sendClaudeViewSwitch("p1", shown, "main")
                h.drain()
                assertTrue("vanished list must send zero keys: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
                assertEquals("the refusal shows on the agent screen", VIEW_SWITCH_REFUSAL, h.vm.sendNoticeFor("p1"))
            } finally {
                h.close()
            }
        }
    }

    /** A switch that goes through takes down the note an earlier refused switch left on the agent screen. */
    @Test fun successfulViewSwitchClearsAnEarlierRefusal() {
        val sub = screen("subagent-view.txt")
        val h = Harness(sub)
        try {
            val first = h.readFrame()
            h.frame = sub.replace("! Message @general-purpose…", "! Message @team please review")
            h.vm.sendClaudeViewSwitch("p1", first, "main")
            h.drain()
            assertTrue("the draft refuses the switch: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
            assertEquals("the refusal shows first", VIEW_SWITCH_REFUSAL, h.vm.sendNoticeFor("p1"))
            // The draft is gone: the next switch goes through.
            h.frame = sub
            val shown = h.readFrame()
            h.vm.sendClaudeViewSwitch("p1", shown, "main")
            h.drainUntil { h.sentKeyCommands.isNotEmpty() }
            assertTrue("the switch goes through: ${h.sentKeyCommands}", h.sentKeyCommands.isNotEmpty())
            assertNull("a switch that goes through clears the refusal", h.vm.sendNoticeFor("p1"))
        } finally {
            h.close()
        }
    }

    @Test fun nullFrameChatRefusesWhenInventoryOccupantChangesBeforeTap() {
        val sub = screen("subagent-view.txt")
        val h = Harness(sub)
        try {
            // Null terminalFrame (Chat view): only paneText + paneTextTarget pin session A (term-1).
            h.state("paneTextPane", "p1")
            h.state("paneText", sub)
            h.state("paneTextTarget", h.vm.cardTarget("p1"))
            h.state("foreground", false)
            rule.setContent {
                HerdrTheme(dark = false) {
                    AgentScreen(h.vm, "p1", readScreen = {})
                }
            }
            rule.onNodeWithContentDescription("Input: general-purpose").assertIsDisplayed().performClick()
            // L1: verify the dropdown actually opened in null-frame chat before swapping occupants.
            rule.onNodeWithText("main").assertIsDisplayed()
            // Inventory and transport both switch to session B (term-2) before the user taps main.
            h.terminalId = "term-2"
            h.state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "term-2")))
            h.state("foreground", true)
            rule.waitForIdle()
            if (rule.onAllNodesWithText("main").fetchSemanticsNodes().isNotEmpty()) {
                rule.onNodeWithText("main").performClick()
            }
            h.drain()
            assertTrue("occupant change in null-frame chat must send zero keys: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
            // Direct call with null shown and no explicit occupant must also refuse with zero writes.
            h.vm.sendClaudeViewSwitch("p1", null, "main")
            h.drain()
            assertTrue("null shown without pinned occupant must send zero keys: ${h.sentKeyCommands}", h.sentKeyCommands.isEmpty())
        } finally {
            rule.runOnUiThread { h.close() }
        }
    }

    @Test fun chipLabelsAndOwnerComeFromOneReadWhenPaneTextLagsBehindTerminalFrame() {
        val sub = screen("subagent-view.txt")
        val screenA = sub.replace("general-purpose", "helper-a")
        val screenB = sub.replace("general-purpose", "helper-b")
        val h = Harness(screenB)
        try {
            // Inventory and terminalFrame have already advanced to session B (term-2, helper-b),
            // while chat paneText still shows session A (helper-a) with shared "main".
            val targetA = h.vm.cardTarget("p1")
            h.terminalId = "term-2"
            h.state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "term-2")))
            h.readFrame()
            h.state("paneTextPane", "p1")
            h.state("paneText", screenA)
            h.state("paneTextTarget", targetA)
            h.state("foreground", false)
            rule.setContent {
                HerdrTheme(dark = false) {
                    AgentScreen(h.vm, "p1", readScreen = {})
                }
            }
            // Labels must come from the same read as the owner (session B's terminalFrame), never A's stale paneText.
            assertTrue(
                "stale session A chip must not render with session B as owner",
                rule.onAllNodesWithContentDescription("Input: helper-a").fetchSemanticsNodes().isEmpty(),
            )
            rule.onNodeWithContentDescription("Input: helper-b").assertIsDisplayed()
        } finally {
            rule.runOnUiThread { h.close() }
        }
    }
}
