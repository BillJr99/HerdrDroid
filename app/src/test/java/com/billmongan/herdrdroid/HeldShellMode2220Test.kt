package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneDispatch
import com.billmongan.herdrdroid.herdr.PaneDraftAction
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.WriteGate
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.clearableDraft
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.20: a "!" left in the input box of Codex, Grok, Antigravity, Muse or OpenCode runs what comes behind it in the
 * shell. No message goes there, whichever way it is sent; it waits, and Clear draft in the chat takes the "!" away.
 */
@RunWith(AndroidJUnit4::class)
class HeldShellMode2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val agents = listOf("codex", "grok", "agy", "muse", "opencode")
    private val server = Server(id = "fixture-shell", name = "FixtureShell", host = "127.0.0.1", port = 1, user = "fixshell", herdrPath = "/fixture/herdr")
    private val open = mutableListOf<AppViewModel>()

    @After fun close() {
        open.forEach { it.clearForTest() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun screen(agent: String, name: String) =
        checkNotNull(javaClass.getResource("/screens/$agent/run-as-command-2219/$name.ansi")) { "$agent $name" }.readText()

    private inner class Case(val agent: String, first: String, exit: Int = 0) {
        val pane = Pane("w1:p1", "w1:t1", "w1", agent, Status.IDLE, "", "/fixture", terminalId = "t1", scrollOffset = 0)
        val fake = Fake(agent, screen(agent, first))
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>()).also { open += it }
        val row get() = vm.pendingSends.single { it.text == "hello" }

        init {
            fake.exits += exit
            field(vm, "herdr").set(vm, fake.client)
            state(vm, "servers", listOf(server))
            state(vm, "current", server)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane))
            idle()
            vm.sendMessage(pane, "hello")
            idle()
        }
    }

    /** Runs [test] for each agent and names every one that fails. */
    private fun each(first: String, exit: Int = 0, test: Case.() -> Unit) {
        val wrong = agents.mapNotNull { a ->
            val case = Case(a, first, exit)
            try { case.test(); null } catch (e: Throwable) { "$a: ${e.message} writes=${case.fake.writes} rows=${case.vm.pendingSends}" }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun aMessageWaitsWhileTheBoxIsInShellModeAndGoesOnceItIsNot() = each("bang") {
        assertTrue("held, and nothing typed", row.waiting && fake.writes.isEmpty())
        assertTrue("the row says why: ${row.held}", vm.isPaneDraftHold(row.held))
        wait(seconds = 6)
        assertTrue("still held", row.waiting && fake.writes.isEmpty())
        fake.screen = screen(agent, "idle")
        wait(seconds = 10)
        assertEquals("goes once", 1, fake.writes.size)
    }

    @Test fun forceSendTypesNothingBehindTheBang() = each("bang") {
        val waiting = row
        vm.forceSendPending(waiting.id)
        wait(seconds = 6)
        assertTrue("nothing typed", fake.writes.isEmpty())
        assertTrue("it still waits", row.waiting)
    }

    @Test fun resendTypesNothingBehindTheBang() = each("idle", exit = -2) {
        assertEquals("the first try", 1, fake.writes.size)
        vm.screen = Screen.Agent(pane.id)
        fake.screen = screen(agent, "bang")
        vm.askPendingResend(row.id)
        vm.confirmResend()
        wait(seconds = 6)
        assertEquals("only the first try", 1, fake.writes.size)
    }

    /** The chat's Draft card shows the "!", and its Clear draft is the way out. */
    @Test fun theDraftCardShowsTheBangAndClearDraftLeavesShellMode() {
        val wrong = agents.mapNotNull { a ->
            val draft = paneDraftOf(screen(a, "bang"), a)
            val keys = mutableListOf<String>()
            val outcome = if (draft == null) null else runBlocking {
                val pane = Pane("w1:p1", "w1:t1", "w1", a, Status.IDLE, "", "/fixture", terminalId = "t1", scrollOffset = 0)
                PaneDraftAction(PaneDispatch(), WriteGate()).clear("s", pane, draft.text, { true }, object : PaneDraftAction.Port {
                    override suspend fun pane(id: String) = pane
                    override suspend fun viewport(id: String) = screen(a, if (keys.isEmpty()) "bang" else "idle")
                    override suspend fun checkedKeys(id: String, typed: List<String>, viewport: String, permit: WritePermit): Boolean { keys += typed; return true }
                    override suspend fun pause(ms: Long) {}
                })
            }
            "$a: $draft $outcome $keys".takeUnless {
                draft?.text == "!" && clearableDraft(a, draft) && outcome == PaneDraftAction.Outcome.CLEARED && keys == listOf("backspace")
            }
        }
        assertEquals(emptyList<String>(), wrong)
        for (a in agents) for (name in listOf("idle", "after")) assertEquals("$a $name", null, paneDraftOf(screen(a, name), a))
    }

    @Test fun aCommandTypedBehindTheBangIsShownWhole() {
        val rows = screen("opencode", "bang").split('\n').toMutableList()
        val mode = rows.indices.last { com.billmongan.herdrdroid.herdr.stripAnsi(rows[it]).trim().trim('┃').trim() == "Shell" }
        rows[mode - 2] = "  ┃  ls -la"
        assertEquals("! ls -la", paneDraftOf(rows.joinToString("\n"), "opencode")?.text)
        val codex = screen("codex", "bang").split('\n').map { if (com.billmongan.herdrdroid.herdr.stripAnsi(it).trim() == "!") "! ls -la" else it }
        assertEquals("! ls -la", paneDraftOf(codex.joinToString("\n"), "codex")?.text)
    }

    @Test fun aDraftIsNotPutAsideInShellMode() {
        val wrong = agents.filter { a -> Case(a, "bang").let { it.vm.stashAllowed(it.row, server.id, screen(a, "bang")) } }
        assertEquals(emptyList<String>(), wrong)
        assertFalse(Case("codex", "bang").let { it.vm.pendingSends.isEmpty() })
    }

    private fun wait(seconds: Int) = repeat(seconds * 2) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        idle()
    }

    private fun idle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        (field(vm, "$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    /** One idle pane of [agent]. Each write of the message takes the next of [exits], then succeeds. */
    private class Fake(agent: String, @Volatile var screen: String) : Herdr.Commands {
        private val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override val connection: Any = Any()
        val exits = ArrayDeque<Int>()
        val writes = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val paneJson = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"$agent","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)

        private fun answer(command: String): ExecResult = when {
            "'hello'" in command -> {
                writes += command
                val exit = exits.removeFirstOrNull() ?: 0
                ExecResult(exit, "", if (exit == 0) "" else "no answer")
            }
            "'pane' 'list'" in command -> ok("{\"result\":{\"panes\":[$paneJson]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}")
            "'pane' 'get'" in command -> ok("{\"result\":{\"pane\":$paneJson}}")
            "'pane' 'read'" in command -> ok(screen)
            else -> ExecResult(1, "", "not in the fake")
        }

        private fun ok(out: String) = ExecResult(0, out, "")
    }
}
