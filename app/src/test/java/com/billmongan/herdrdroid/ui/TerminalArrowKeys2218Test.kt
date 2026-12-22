package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.billmongan.herdrdroid.openCardText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.18 (card hd2218-terminal-arrow-keys): every arrow on the terminal key bar
 * reaches the pane as a guarded send-keys write. The bare key-bar test pins
 * onKey names; the full-terminal test pins the wire through the real
 * AgentScreen fake harness, like TerminalSendUi2215Test.shiftThenLeft.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TerminalArrowKeys2218Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "tarrow", name = "T", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    /** An idle Claude pane with an empty composer; every write is recorded. */
    internal class Idle(private val app: Application) : Herdr.Commands {
        override val connection: Any? = Any()
        var screen = "──\n❯ \n──"
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        /** The agent a live `pane get` reports; a test sets another one to replace the occupant. */
        @Volatile var agent = "claude"
        @Volatile var cwd = "/fixture"
        private val pane get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"idle","cwd":"$cwd","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@ 0
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.contains("@@herdrdroid-tabs@@") -> {
                bulk(command)
            }
            command.endsWith("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":$pane}}""", "")
            command.contains("'pane' 'read'") -> ExecResult(0, screen, "")
            command.contains("'agent' 'prompt'") || command.contains("'pane' 'send-text'") ||
                command.contains("'pane' 'send-keys'") || command.contains("'pane' 'run'") -> {
                writes += command
                ExecResult(0, "", "")
            }
            else -> ExecResult(0, "", "")
        }
        val unexpectedInputs = java.util.Collections.synchronizedList(mutableListOf<String>())
        // Both menu and send tests use this pane. Record unexpected calls even if the caller catches the error.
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
            return when {
                isTmpStatus -> ExecResult(0, """{"ok":true,"tmp":[]}""", "")
                isTranscriptReceipt -> ExecResult(0, """{"ok":true,"cursor":"c1","items":[],"live":false}""", "")
                else -> { unexpectedInputs += command; error("Unexpected command with stdin") }
            }
        }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    @Test fun arrowButtonsDispatchTheirKeyNames() {
        val sent = mutableListOf<String>()
        var shiftState = Hold.OFF
        var ctrlState = Hold.OFF
        var altState = Hold.OFF
        rule.setContent {
            HerdrTheme(dark = false) {
                KeyPad(
                    ctrl = ctrlState, alt = altState, shift = shiftState,
                    onCtrl = { ctrlState = it }, onAlt = { altState = it },
                    onShift = { shiftState = it },
                    onKey = { sent += chord(ctrlState, altState, shiftState, it) },
                    onCtrlC = {},
                )
            }
        }
        rule.onNodeWithText("↑").performClick()
        rule.onNodeWithText("↓").performClick()
        rule.onNodeWithText("←").performClick()
        rule.onNodeWithText("→").performClick()
        assertEquals(listOf("up", "down", "left", "right"), sent)
    }

    @Test fun arrowTapsInFullTerminalReachThePaneAsSendKeys() {
        val idle = Idle(app)
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, idle))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                // canPoll needs the watching watcher (or foreground) for a frame read to run.
                state(v, "watching", true)
                state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")))
                v.openPane("p1")
            }
        }
        vm = v
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithText("↑").performClick()
        rule.onNodeWithText("↓").performClick()
        rule.onNodeWithText("←").performClick()
        rule.onNodeWithText("→").performClick()
        val deadline = System.currentTimeMillis() + 10_000
        fun keyWrites() = idle.writes.filter { it.contains("'pane' 'send-keys'") }
        while (System.currentTimeMillis() < deadline && keyWrites().size < 4) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val sent = runCatching { rule.runOnIdle { keyWrites().toList() } }.getOrElse { emptyList() }
        assertEquals("all four arrows went out guarded: ${idle.writes}", 4, sent.size)
        listOf("'up'", "'down'", "'left'", "'right'").forEachIndexed { i, key ->
            assertTrue("$key in ${sent.getOrNull(i)}", (sent.getOrNull(i) ?: "").contains(key))
        }
    }

    /**
     * A generic terminal key that cannot be verified (no painted frame, and a tall-Ask scan holds the
     * fresh read) is refused, and the refusal shows on the agent screen where the key was pressed, not
     * only in vm.error, which this screen does not draw.
     */
    @Test fun refusedTerminalInputShowsOnTheAgentScreen() {
        val (idle, v) = scanHeldHarness()
        rule.onNodeWithText("↓").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("an unverified key went out: $sent", sent.isEmpty())
        rule.runOnIdle {
            assertEquals("the refusal is the pane's send notice", com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL, v.sendNoticeFor("p1"))
        }
        rule.onNodeWithText(com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL).assertIsDisplayed()
    }

    /**
     * A key that is verified and reaches the pane takes down an earlier generic terminal refusal, so the
     * banner never says input failed after input went through. (The held-scan harness above never
     * paints a frame again once the scan ends, so delivery is shown here on the pane the full-terminal
     * arrow test drives.)
     */
    @Test fun deliveredKeyClearsAnEarlierTerminalRefusal() {
        val idle = Idle(app)
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, idle))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "watching", true)
                state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")))
                v.openPane("p1")
                // An earlier key was refused.
                v.noteSendProblem(server.id, "p1", com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL)
            }
        }
        vm = v
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithText(com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL).assertIsDisplayed()
        rule.onNodeWithText("↓").performClick()
        val deadline = System.currentTimeMillis() + 10_000
        fun keyWrites() = idle.writes.filter { it.contains("'pane' 'send-keys'") }
        while (System.currentTimeMillis() < deadline && keyWrites().isEmpty()) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val delivered = runCatching { rule.runOnIdle { keyWrites().toList() } }.getOrElse { emptyList() }
        assertTrue("the key reaches the pane: ${idle.writes}", delivered.isNotEmpty())
        rule.runOnIdle { assertNull("a delivered key clears the refusal", v.sendNoticeFor("p1")) }
        rule.onNodeWithText(com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL).assertDoesNotExist()
    }

    /**
     * The pane keeps one send notice. A refused terminal key must not replace a message-send warning
     * already there (the user may be checking that delivery in Terminal), or the warning is lost.
     */
    @Test fun refusedTerminalInputKeepsAnEarlierSendWarning() {
        val warning = "Your message may not have been delivered: check the terminal."
        val (idle, v) = scanHeldHarness()
        rule.runOnIdle { v.noteSendProblem(server.id, "p1", warning) }
        rule.onNodeWithText("↓").performClick()
        assertTrue("an unverified key went out", settledKeyWrites(idle).isEmpty())
        rule.runOnIdle { assertEquals("the send warning is kept", warning, v.sendNoticeFor("p1")) }
        rule.onNodeWithText(warning).assertIsDisplayed()
    }

    /** An idle pane in Terminal view while a tall-Ask scan holds it: no frame is painted and a fresh read is refused. */
    private fun scanHeldHarness(): Pair<Idle, AppViewModel> {
        val idle = Idle(app)
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, idle))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "watching", true)
                state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")))
                v.openPane("p1")
                v.terminalScanWaitMs = 0L
                scanning(v).add("${server.id}|p1")
            }
        }
        vm = v
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        rule.runOnIdle { state(v, "link", Link.CONNECTED); v.clearTerminalFrame() }
        return idle to v
    }

    @Suppress("UNCHECKED_CAST")
    private fun scanning(v: AppViewModel) = field(v, "scanningTallAsk").get(v) as MutableSet<String>

    private fun askHarness(): Pair<Idle, AppViewModel> {
        val idle = Idle(app)
        idle.screen = "Do you want to proceed?\n❯ 1. Yes\n  2. No\nEsc to cancel · Tab to amend\n"
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, idle))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                // canPoll needs the watching watcher (or foreground) for a frame read to run.
                state(v, "watching", true)
                state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")))
                v.openPane("p1")
            }
        }
        vm = v
        return idle to v
    }

    private fun openTerminalView() {
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
    }

    @Test fun askKeyBarShowsDownArrow() {
        askHarness()
        rule.setContent { AgentScreen(vm!!, "p1", readScreen = {}) }
        openTerminalView()
        rule.onNodeWithText("↓").assertIsDisplayed()
    }

    @Test fun shiftDownWithAskOnScreenSendsShiftDown() {
        val (idle, v) = askHarness()
        // Production reads the screen (default vm::readPane): the card text must be known.
        rule.setContent { AgentScreen(v, "p1") }
        openTerminalView()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithTag("key-shift").performClick()
        rule.onNodeWithText("↓").performClick()
        val deadline = System.currentTimeMillis() + 10_000
        fun keyWrites() = idle.writes.filter { it.contains("'pane' 'send-keys'") }
        while (System.currentTimeMillis() < deadline && keyWrites().isEmpty()) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val sent = runCatching { rule.runOnIdle { keyWrites().toList() } }.getOrElse { emptyList() }
        assertTrue("shift+down with Ask on screen: ${idle.writes}", sent.any { it.contains("'shift+down'") })
    }

    /**
     * The review a key bar arrow takes when the painted frame is gone must name the card's occupant: a
     * fresh read that shows the same dialog on a pane that replaced the card's occupant (same id,
     * another agent) gets no key. The press fallback is the one path that did not pass the occupant.
     */
    @Test fun arrowFallbackRefusesWhenThePaneReplacedItsOccupant() {
        val (idle, v) = askHarness()
        // Production reads the screen (default vm::readPane): the Ask card is known.
        rule.setContent { AgentScreen(v, "p1") }
        openTerminalView()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        // A tall-Ask scan clears the painted frame while the dialog shows, so the key bar takes the
        // card path; the pane a fresh read resolves has replaced the card's occupant (same id, other agent).
        val replaced = Pane("p1", "tab", "w1", "codex", Status.IDLE, "", "/fixture", terminalId = "t1")
        rule.runOnIdle {
            v.clearTerminalFrame()
            state(v, "panes", listOf(replaced))
            v.openPane("p1")
        }
        rule.onNodeWithText("↓").performClick()
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val sent = runCatching { rule.runOnIdle { idle.writes.filter { it.contains("'pane' 'send-keys'") }.toList() } }.getOrElse { emptyList() }
        assertTrue("an arrow reached a pane that replaced the card's occupant: $sent", sent.isEmpty())
    }

    /**
     * The key bar must name the occupant its card was read for, not whoever holds the pane id at tap
     * time. The card is read for Claude; then the pane is replaced (same id, Codex, in both the pane
     * list and a fresh read) and shows the same dialog. No re-read happens before the tap, so the screen
     * still shows Claude's card: the tap must be refused and nothing sent.
     */
    @Test fun arrowRefusedWhenThePaneWasReplacedAfterTheCardWasRead() {
        val (idle, v) = askHarness()
        readClaudeCard(v)
        replaceOccupant(idle, v)
        rule.onNodeWithText("↓").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("an arrow reached the agent that replaced the card's occupant: $sent", sent.isEmpty())
    }

    /**
     * A card on screen with no verified read behind it (the latest read could not confirm the card's
     * occupant) must not fall back to whoever holds the pane id now: the tap is refused, nothing is
     * sent, and the app says why in words of its own (not the generic terminal refusal), so the two
     * causes can be told apart. The occupant is left unchanged on purpose: the missing verified read is
     * the only reason for the refusal, not a changed pane.
     */
    @Test fun arrowRefusedWhenTheCardHasNoVerifiedRead() {
        val (idle, v) = askHarness()
        readClaudeCard(v)
        rule.runOnIdle { v.clearTerminalFrame(); v.paneTextTarget = null }
        rule.runOnIdle { assertNotNull("the card text is still on screen", v.openCardText("p1")) }
        rule.onNodeWithText("↓").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("an arrow went out with no verified read for its card: $sent", sent.isEmpty())
        rule.runOnIdle {
            val shown = v.sendNoticeFor("p1")
            assertTrue("the refusal names the missing verified read: $shown", shown?.contains("verified read") == true)
            assertNotEquals(com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL, shown)
        }
        // The refusal shows on the agent screen, where the key was pressed, and Dismiss clears it.
        rule.onNodeWithText("no verified read", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").performClick()
        rule.runOnIdle { assertNull("Dismiss clears the refusal", v.sendNoticeFor("p1")) }
        rule.onNodeWithText("no verified read", substring = true).assertDoesNotExist()
    }

    /**
     * When the card's read failed (a read problem, not a missing read), the refusal says so instead of
     * telling the user to wait for a read that already came back with a problem.
     */
    @Test fun arrowRefusalNamesAFailedRead() {
        val (idle, v) = askHarness()
        readClaudeCard(v)
        rule.runOnIdle { v.clearTerminalFrame(); v.paneReadProblem = "Couldn't read the pane." }
        rule.onNodeWithText("↓").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("an arrow went out after a failed read: $sent", sent.isEmpty())
        rule.runOnIdle {
            val shown = v.sendNoticeFor("p1")
            assertTrue("the refusal names the failed read: $shown", shown?.contains("read of this pane failed") == true)
        }
        rule.onNodeWithText("read of this pane failed", substring = true).assertIsDisplayed()
    }

    /**
     * A refusal banner must not outlive the problem: once the card has a verified read again, the next
     * arrow is accepted and the stale "Couldn't send the key" banner is gone.
     */
    @Test fun acceptedArrowClearsAnEarlierRefusal() {
        val (idle, v) = askHarness()
        readClaudeCard(v)
        rule.runOnIdle { v.clearTerminalFrame(); v.paneTextTarget = null }
        rule.onNodeWithText("↓").performClick()
        assertTrue("the first arrow is refused", settledKeyWrites(idle).isEmpty())
        rule.runOnIdle { assertNotNull("the refusal shows first", v.sendNoticeFor("p1")) }
        // The dialog is answered elsewhere: the pane is back at its empty prompt and no card is open, so
        // the key bar accepts the next arrow (the frame-less send). Whether that send then reaches the
        // fake pane is the frame-less path's own concern, pinned by the full-terminal arrow test; here the
        // accepted tap alone must take the stale refusal down.
        idle.screen = "──\n❯ \n──"
        rule.runOnIdle { state(v, "paneText", "") }
        rule.runOnIdle { assertNull("no card is open", v.openCardText("p1")) }
        rule.onNodeWithText("↓").performClick()
        // The send itself may still be refused later with the generic terminal refusal; the arrow
        // refusal must be gone either way.
        rule.runOnIdle {
            val shown = v.sendNoticeFor("p1")
            assertNotEquals("an accepted arrow clears the refusal", com.billmongan.herdrdroid.ARROW_UNVERIFIED_CARD_REFUSAL, shown)
            assertNotEquals("an accepted arrow clears the refusal", com.billmongan.herdrdroid.ARROW_FAILED_READ_REFUSAL, shown)
        }
        rule.onNodeWithText("Couldn't send the key", substring = true).assertDoesNotExist()
    }

    /** Reads Claude's Ask once with no polling after it, so the card and its read target stay as read. */
    private fun readClaudeCard(v: AppViewModel) {
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        openTerminalView()
        rule.runOnIdle { v.screen = com.billmongan.herdrdroid.Screen.Agent("p1"); state(v, "link", Link.CONNECTED) }
        val read = v.viewModelScope.launch { v.readPane("p1") }
        val readBy = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < readBy && !read.isCompleted) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        assertTrue("the card read must complete", read.isCompleted)
        rule.runOnIdle {
            assertNotNull("the Ask card text is known", v.openCardText("p1"))
            assertEquals("the card was read for Claude", "claude", v.paneTextTarget?.pane?.agent)
        }
    }

    /** Another agent in another folder now holds the same pane id, in the pane list and in a fresh read. */
    private fun replaceOccupant(idle: Idle, v: AppViewModel) {
        val replaced = Pane("p1", "tab", "w1", "codex", Status.IDLE, "", "/elsewhere", terminalId = "t1")
        idle.agent = "codex"
        idle.cwd = "/elsewhere"
        rule.runOnIdle {
            v.clearTerminalFrame()
            state(v, "panes", listOf(replaced))
        }
    }

    private fun settledKeyWrites(idle: Idle): List<String> {
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        return runCatching { rule.runOnIdle { idle.writes.filter { it.contains("'pane' 'send-keys'") }.toList() } }.getOrElse { emptyList() }
    }

    @Test fun downArrowWithClaudeAskOnScreenReachesThePaneAsSendKeys() {
        val (idle, v) = askHarness()
        // Production reads the screen (default vm::readPane): the card text must be known.
        rule.setContent { AgentScreen(v, "p1") }
        openTerminalView()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithText("↓").performClick()
        val deadline = System.currentTimeMillis() + 10_000
        fun keyWrites() = idle.writes.filter { it.contains("'pane' 'send-keys'") }
        while (System.currentTimeMillis() < deadline && keyWrites().isEmpty()) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val sent = runCatching { rule.runOnIdle { keyWrites().toList() } }.getOrElse { emptyList() }
        assertTrue("down with Ask on screen: ${idle.writes}", sent.any { it.contains("'down'") })
    }

    /**
     * 2.2.19 (the user: "I couldn't down arrow in terminal view for that question"): the card was read with the
     * highlight on Yes; an earlier key moved it to No, and a tall-Ask scan cleared the painted frame. The card
     * path checked the fresh read against the card exactly, highlight included, so every further arrow was
     * refused. Arrows and Space only move the highlight or tick a box: they need the same occupant, not the same
     * highlight. Enter still needs the exact dialog the card shows.
     */
    private fun movedHighlight(): Pair<Idle, AppViewModel> {
        val (idle, v) = askHarness()
        readClaudeCard(v)
        idle.screen = "Do you want to proceed?\n  1. Yes\n❯ 2. No\nEsc to cancel · Tab to amend\n"
        rule.runOnIdle { v.clearTerminalFrame() }
        return idle to v
    }

    @Test fun downArrowReachesTheDialogAfterItsHighlightMoved() {
        val (idle, _) = movedHighlight()
        rule.onNodeWithText("↓").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("down after the highlight moved: $sent", sent.any { it.contains("'down'") })
    }

    @Test fun spaceReachesTheDialogAfterItsHighlightMoved() {
        val (idle, _) = movedHighlight()
        rule.onNodeWithText("Space").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("space after the highlight moved: $sent", sent.any { it.contains("'space'") })
    }

    @Test fun enterStillNeedsTheDialogTheCardShows() {
        val (idle, _) = movedHighlight()
        rule.onNodeWithText("Enter").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("enter went to a dialog whose highlight moved: $sent", sent.none { it.contains("'enter'") })
    }

    @Test fun downArrowStillRefusedWhenAnotherAgentHoldsThePane() {
        val (idle, v) = movedHighlight()
        replaceOccupant(idle, v)
        rule.onNodeWithText("↓").performClick()
        val sent = settledKeyWrites(idle)
        assertTrue("an arrow reached another occupant: $sent", sent.isEmpty())
    }
}
