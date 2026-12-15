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
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.18 scope (Bill 2026-12-15): arrow keys must work in the Terminal view on question boxes
 * too (Claude multi-question/multi-select Ask, omp Ask). Direct herdr send-keys down/down/enter
 * works there, so the Terminal view must send exactly those keys. Lane
 * hd2218-claude-multiselect-nav handles the card side; this pins the Terminal-view key mapping.
 */
@RunWith(AndroidJUnit4::class)
class TerminalQuestionBox2218Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(
        id = "qbox", name = "Question boxes", host = "127.0.0.1", port = 1, user = "bill",
        herdrPath = "herdr",
    )

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    internal class Idle(private val app: Application) : Herdr.Commands {
        override val connection: Any? = Any()
        var screen = ""
        var agent = "claude"
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        private fun pane() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[${pane()}]}}""", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (command.contains("'pane' 'list'")) return ExecResult(0, """{"result":{"panes":[${pane()}]}}""", "")
            if (command.contains("'pane' 'read'")) return ExecResult(0, screen, "")
            if (command.contains("'pane' 'get' 'p1'")) return ExecResult(0, """{"result":{"pane":${pane()}}}""", "")
            recorded(command)
            return ExecResult(0, "", "")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            recorded(command)
            return ExecResult(0, "", "")
        }

        private fun recorded(command: String) {
            val keys = listOf("'pane' 'send-keys'", "'pane' 'run'", "'pane' 'send-text'", "'pane' 'get'", "agent prompt").filter { command.contains(it) }
            if (keys.isNotEmpty()) writes += keys.joinToString("+") + " :: " + command.take(220)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun field(v: AppViewModel, name: String): java.lang.reflect.Field =
        AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value
    }

    private val multiSelect = """
        |←  ☒ Old jobs ☐ Hiram ideas ✔ Submit  →
        |
        || From the Hiram firmware site (same radio,
        || built on Ferrite, same noncommercial
        || license): which ideas should go into the
        || Lodestone plan? Transmit features stay out
        || under the no-RF rule?
        |
        |❯ 1. [ ] Backup before flash
        |         Save the radio's stock flash and factory
        |  2. [ ] RX self-calibration
        |         A short startup calibration that corrects
        |  3. [ ] Browser flasher
        |         Flash from Chrome over the USB programming
        |  4. [ ] RX-only tools
        |         RFI hunter and solar-flare (SID) monitor;
        |     Submit
        |────────────────────────────────────────────────────
        |  5. Chat about this
        |
        |Enter to select · Tab/Arrow keys to navigate · Esc to cancel
    """.trimMargin()

    private val ompAsk = """
        | Ask me the review questions
        |╭─ Ask · 5 of 5 answered ─╮
        || ✓ 1. What should I do with the SAFE-TO-MOVE items?
        ||    Nothing yet, report…   Move only the large…
        || ✓ 2. Course-named items (demo-a, demo-b): 40 items
        ||    ✓ Keep them SAFE-TO-M…   Make all of them CH…
        || ❯ Submit
        ||╰─ Ask · 5 of 5 ─╯
        |  ⎋ Asking review decisions
    """.trimMargin()

    private fun harness(agent: String, screen: String): Pair<Idle, AppViewModel> {
        val idle = Idle(app)
        idle.screen = screen
        idle.agent = agent
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, idle))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                // canPoll needs the watching watcher (or foreground) for a frame read to run.
                state(v, "watching", true)
                state(v, "panes", listOf(Pane("p1", "tab", "w1", agent, Status.IDLE, "", "/fixture", terminalId = "t1")))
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

    private fun keyWrites(idle: Idle) = idle.writes.filter { it.contains("'pane' 'send-keys'") }

    private fun drainKeys(idle: Idle) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && keyWrites(idle).isEmpty()) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
    }

    @Test fun multiSelectQuestionBoxSendsDownDownEnter() {
        val (idle, v) = harness("claude", multiSelect)
        rule.setContent { AgentScreen(v, "p1") }
        openTerminalView()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithText("↓").performClick()
        drainKeys(idle)
        rule.onNodeWithText("↓").performClick()
        rule.onNodeWithText("Enter").performClick()
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && keyWrites(idle).size < 3) {
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        val sent = runCatching { rule.runOnIdle { keyWrites(idle).toList() } }.getOrElse { emptyList() }
        assertTrue("down,down,enter on multi-select box: ${idle.writes}", sent.size >= 3 &&
            sent[0].contains("'down'") && sent[1].contains("'down'") && sent[2].contains("'enter'"))
    }

    @Test fun ompAskBoxSendsDown() {
        val (idle, v) = harness("omp", ompAsk)
        rule.setContent { AgentScreen(v, "p1") }
        openTerminalView()
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithText("↓").performClick()
        drainKeys(idle)
        val sent = runCatching { rule.runOnIdle { keyWrites(idle).toList() } }.getOrElse { emptyList() }
        assertTrue("down on omp Ask box: ${idle.writes}", sent.any { it.contains("'down'") })
    }
}
