package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneNews
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.2 ("Terminal view keeps no earlier rows. It should."): a full-screen agent whose rows all fit on the phone. Nothing can
 * be scrolled there, so the rows above must come by themselves, and stay after a look at the chat. Invented rows.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class EarlierRowsShown232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "rows", name = "T", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val pane = Pane("p1", "tab", "w1", "claude", Status.WORKING, "", "/fixture", terminalId = "t1")
    private lateinit var vm: AppViewModel

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() = rule.runOnUiThread { vm.clearForTest() }

    private fun rows(range: IntRange) = range.map { "row number $it" }
    private val secret = "API_TOKEN=" + "abcd1234".repeat(4)

    /** A pane that is all alternate screen: its history is as long as what shows. */
    private inner class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        var historyReads = 0
        private val json = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"working","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        private fun ok(out: String) = ExecResult(0, out, "")
        override suspend fun bulk(command: String) = ok("{\"result\":{\"panes\":[$json]}}\n@@herdrdroid-tabs@@ 0\n{\"result\":{\"tabs\":[]}}")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            "pane.selection.read" in command -> {
                historyReads++
                ok(JSONObject().put("total", 10).put("viewport", 10).put("cols", 80).put("first", 0).put("end", 10)
                    .put("text", rows(11..20).joinToString("\n")).toString())
            }
            "@@herdrdroid-tabs@@" in command -> bulk(command)
            command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$json}}""")
            "'pane' 'read'" in command -> ok(rows(11..20).joinToString("\n"))
            else -> ok("")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) = ExecResult(1, "", "")
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun screen(all: List<String>, digest: String) =
        PaneNews.Screen("p1", "t1", "", "working", digest, 0, 0, all, all.size, null, false, agent = "claude")

    private fun open(computer: Computer, seen: Boolean) = rule.runOnUiThread {
        vm = AppViewModel(app)
        field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, computer))
        state("current", server)
        state("link", Link.CONNECTED)
        vm.holdReconnectForTest()
        state("panes", listOf(pane))
        if (seen) vm.paneReader.screens.take("rows", screen(listOf(secret) + rows(7..15), "a"), 1)
        vm.paneReader.screens.take("rows", screen(rows(11..20), "b"), 2)
        vm.openPane("p1")
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!done()) {
            assertTrue("timed out: $what", System.currentTimeMillis() < end)
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
    }
    private fun shows(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun terminal() {
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
    }

    @Test fun whatTheAppSawShowsWithoutAScrollOrATap() {
        val computer = Computer()
        open(computer, seen = true)
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        terminal()
        until("the rows above") { shows("row number 7") }
        assertTrue("said over them", shows("The app saw the rows below itself"))
        assertTrue("a secret in them is masked", !shows(secret))
        repeat(40) { rule.mainClock.advanceTimeBy(100); Thread.sleep(2) }
        assertEquals("read once", 1, computer.historyReads)
    }

    @Test fun withNothingSeenItSaysSo() {
        open(Computer(), seen = false)
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        terminal()
        until("the note") { shows("Earlier rows are not available") }
    }

    /** A phone turn or a look at the chat: what was read stays for the place it was left at, and a lock drops it. */
    @Test fun whatWasReadStaysUntilTheLock() {
        open(Computer(), seen = true)
        val there = mutableStateOf(true)
        rule.setContent { if (there.value) AgentScreen(vm, "p1", readScreen = {}) }
        terminal()
        until("the rows above") { shows("row number 7") }
        rule.runOnIdle {
            vm.clearTerminalFrame(keepHistory = true)
            assertNotNull(vm.terminalHistory("p1"))
            state("panes", listOf(pane.copy(terminalId = "t2")))
            assertNull("another terminal in the pane", vm.terminalHistory("p1"))
            state("panes", listOf(pane))
            assertNotNull(vm.terminalHistory("p1"))
            there.value = false
            vm.refreshAppLock(needsUnlock = true)
            assertNull(vm.terminalHistory("p1"))
        }
    }
}
