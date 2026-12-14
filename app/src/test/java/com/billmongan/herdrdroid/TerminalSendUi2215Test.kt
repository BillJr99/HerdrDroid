package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.15 (card hd2215-terminal-send; Bill: "I seem to have to hit enter myself on the virtual keyboard after
 * hitting the blue send button which just queues into the window"): the exact flow. Terminal view, type in the
 * message box, one tap of the blue Send: the message is typed and submitted (Enter), not left in the composer.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class TerminalSendUi2215Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "tsend", name = "T", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    /** An idle Claude pane with an empty composer; every write is recorded. */
    private inner class Idle : Herdr.Commands {
        override val connection: Any? = Any()
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val pane = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.endsWith("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":$pane}}""", "")
            command.contains("'pane' 'read'") -> ExecResult(0, "──\n❯ \n──", "")
            command.contains("'agent' 'prompt'") || command.contains("'pane' 'send-text'") ||
                command.contains("'pane' 'send-keys'") || command.contains("'pane' 'run'") -> {
                writes += command
                ExecResult(0, if (command.contains("@@herdrdroid-text-pasted@@")) "@@herdrdroid-text-pasted@@" else "", "")
            }
            else -> ExecResult(0, "", "")
        }
        val unexpectedInputs = java.util.Collections.synchronizedList(mutableListOf<String>())
        // The chat menu's temporary-close probe sends tmp_pane.py status on stdin when the menu
        // opens; this pane is not a registered temporary one, so the registry reads as unknown
        // and no close item is offered. The pending send's transcript receipt read (never
        // __workcounts__) also arrives here; its empty reply is what the send expects. Any other
        // stdin command (including unrelated empty-stdin probes or __workcounts__) is recorded
        // and failed so the test catches accidental extra calls.
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            // The new-pane menu reads launcher availability with the packaged helper.
            if (command.startsWith("HERDR_BIN_PATH=") && command.endsWith(" -I -B - probe") &&
                input.contentEquals(app.assets.open("tmp_pane.py").use { it.readBytes() })) {
                return ExecResult(0, """{"ok":true,"launcher":false,"agents":[],"tmp":[]}""", "")
            }
            val isTmpStatus = (command.endsWith("- status") || command.contains("- status --label")) && input.isNotEmpty()
            val isTranscriptReceipt = command.contains("\"transcript.py\"") &&
                !command.contains("__workcounts__") &&
                command.contains(" 'claude' '/fixture'") &&
                input.isNotEmpty()
            return if (isTmpStatus || isTranscriptReceipt) ExecResult(0, "", "")
            else { unexpectedInputs += command; error("Unexpected command with stdin") }
        }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    @Test fun oneTapOfSendInTerminalViewSubmitsTheMessage() {
        val idle = Idle()
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, idle))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")))
                v.openPane("p1")
            }
        }
        vm = v
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("hello")
        rule.onNodeWithContentDescription("Send").performClick()
        // Before the fix the Terminal view pasted the text with no Enter (one bare send-text, no pending send).
        // Now the tap goes the Chat view's way: one send with Enter (or herdr's agent prompt), through a
        // tracked send that reads the pane first.
        val deadline = System.currentTimeMillis() + 10_000
        fun submitted() = idle.writes.any { it.contains("hello") && (it.contains("'agent' 'prompt'") || it.contains("'enter'")) }
        fun tracked() = rule.runOnIdle { v.pendingSends.any { it.text == "hello" } }
        while (System.currentTimeMillis() < deadline && !submitted() && !tracked()) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val why = rule.runOnIdle { "writes=${idle.writes} notice=${v.notice} error=${v.error} pending=${v.pendingSends.map { it.text to it.held }} queued=${v.queued.map { it.text }}" }
        assertTrue("one tap goes as a submitted send: $why", submitted() || tracked())
        assertTrue("never pasted without Enter: $why", idle.writes.none { it.contains("'send-text'") && it.contains("hello") && !it.contains("'enter'") })
        assertTrue("no unexpected stdin command: ${idle.unexpectedInputs}", idle.unexpectedInputs.isEmpty())
        rule.runOnIdle { assertEquals("the Chat view's draft is untouched", "", v.composerDraft("p1")) }
        // The message box is empty again (the pending send's own row still names it).
        rule.onNode(hasSetTextAction() and hasText("hello")).assertDoesNotExist()
    }

    @Test fun idleFakeRejectsUnrelatedEmptyInputAndWorkcountsCommands() {
        val idle = Idle()
        val conn = checkNotNull(idle.connection)
        val boardProbe = "HERDR_BIN_PATH=herdr python3 -I -B -c 'pass' probe"
        val wrongScript = "HERDR_BIN_PATH=herdr python3 -I -B - probe"
        val emptyTmpStatus = "python3 - status"
        val workcounts = "python3 -c 'import sys,zlib;exec(compile(zlib.decompress(sys.stdin.buffer.read()),\"transcript.py\",\"exec\"))' __workcounts__ '[]'"
        assertTrue(runCatching { kotlinx.coroutines.runBlocking { idle.input(boardProbe, ByteArray(0), conn) } }.isFailure)
        assertTrue(runCatching { kotlinx.coroutines.runBlocking { idle.input(emptyTmpStatus, ByteArray(0), conn) } }.isFailure)
        assertTrue(runCatching { kotlinx.coroutines.runBlocking { idle.input(workcounts, byteArrayOf(1), conn) } }.isFailure)
        assertTrue(runCatching { kotlinx.coroutines.runBlocking { idle.input(wrongScript, byteArrayOf(1), conn) } }.isFailure)
        assertEquals(listOf(boardProbe, emptyTmpStatus, workcounts, wrongScript), idle.unexpectedInputs)
    }

    /**
     * HD2217 virtual Shift through the real guarded key send: tap Shift, then Left, through the
     * full AgentScreen. The fake wire must see exactly one guarded `shift+left` write (the
     * occupant-checked send-keys command), and the next plain Left proves the one-shot latch
     * cleared. No live keys: every write lands in the fake's recorded list only.
     */
    @Test fun shiftThenLeftSendsOneGuardedShiftLeftThenPlainLeft() {
        val idle = Idle()
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, idle))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")))
                v.openPane("p1")
            }
        }
        vm = v
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        // Enter full Terminal through the real overflow affordance, as oneTapOfSend does.
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        // The virtual keyboard is on the surface in full Terminal: Shift is displayed and tappable.
        rule.onNodeWithTag("key-shift").assertIsDisplayed().performClick()
        rule.onNodeWithText("←").performClick()
        val deadline = System.currentTimeMillis() + 10_000
        fun keyWrites() = idle.writes.filter { it.contains("'pane' 'send-keys'") }
        while (System.currentTimeMillis() < deadline && keyWrites().isEmpty()) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val first = runCatching { rule.runOnIdle { keyWrites().toList() } }.getOrElse { emptyList() }
        assertEquals("one guarded shifted Left went out: ${idle.writes}", 1, first.size)
        assertTrue(first[0], first[0].contains("'shift+left'"))
        // The tap-latch clears after that one key: the next Left is plain.
        rule.onNodeWithText("←").performClick()
        val deadline2 = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline2 && keyWrites().size < 2) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val all = runCatching { rule.runOnIdle { keyWrites().toList() } }.getOrElse { emptyList() }
        assertEquals("second Left is plain after the reset: ${idle.writes}", 2, all.size)
        assertTrue(all[0], all[0].contains("'shift+left'"))
        assertTrue(all[1], all[1].contains("'left'") && !all[1].contains("'shift+left'"))
        assertTrue("no unexpected stdin command: ${idle.unexpectedInputs}", idle.unexpectedInputs.isEmpty())
    }
}
