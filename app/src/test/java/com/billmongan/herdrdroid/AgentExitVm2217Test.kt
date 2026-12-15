package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.17: the exited banner's wiring. A pane that had an agent and whose next raw herdr list has none is
 * remembered, so the banner shows as soon as the open pane's screen is at its shell prompt; a pane that
 * never had an agent, or whose agent came back, shows nothing.
 */
@RunWith(AndroidJUnit4::class)
class AgentExitVm2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val vm by lazy { AppViewModel(ApplicationProvider.getApplicationContext<Application>()) }
    private var vmMade = false
    private val a = Server(id = "fixture-a", name = "FixtureA", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
    private val shell = checkNotNull(javaClass.getResource("/captures/hd2217-agent-exited/fixture-copilot-shell.txt")).readText()

    @After fun close() {
        if (vmMade) {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun aPaneThatHadAnAgentAndNowReadsNoneShowsTheExitAtItsShellPrompt() = runBlocking {
        vmMade = true
        val fake = Fake(agent = "copilot")
        open(a, fake)
        vm.refreshPanes()
        assertNull(vm.agentExitFor("w1:p1"))

        // The agent quit: herdr now reports no agent for this pane, and the open pane reads a shell prompt.
        fake.agent = null
        state("paneText", shell)
        state("paneTextPane", "w1:p1")
        vm.refreshPanes()
        val exit = vm.agentExitFor("w1:p1")
        assertNotNull(exit)
        assertEquals("copilot", exit!!.agent)
        assertEquals("Copilot", exit.agentName)

        // The agent comes back: no banner.
        fake.agent = "copilot"
        vm.refreshPanes()
        assertNull(vm.agentExitFor("w1:p1"))
    }

    @Test fun aPaneThatNeverHadAnAgentHasNoBanner() = runBlocking {
        vmMade = true
        val fake = Fake(agent = null)
        open(a, fake)
        state("paneText", shell)
        state("paneTextPane", "w1:p1")
        vm.refreshPanes()
        assertNull(vm.agentExitFor("w1:p1"))
    }

    private fun open(server: Server, fake: Fake) {
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
    }

    /** A herdr pane-list reply for one pane, with the agent present or gone. */
    private class Fake(@Volatile var agent: String?) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        override val connection: Any? = Any()
        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)
        private fun answer(command: String): ExecResult {
            if ("'pane' 'list'" !in command) return ExecResult(0, "", "")
            val pane = if (agent == null) {
                """{"agent":null,"agent_status":"idle","cwd":"/fixture","foreground_cwd":"/fixture","pane_id":"w1:p1",""" +
                    """"tab_id":"w1:t1","terminal_id":"t1","terminal_title":"shell","terminal_title_stripped":"shell","workspace_id":"w1",""" +
                    """"scroll":{"offset_from_bottom":0}}"""
            } else {
                """{"agent":"$agent","agent_session":{"agent":"$agent","kind":"id","value":"0199abcdef-1234"},"agent_status":"idle",""" +
                    """"cwd":"/fixture","foreground_cwd":"/fixture","pane_id":"w1:p1","tab_id":"w1:t1","terminal_id":"t1",""" +
                    """"terminal_title":"$agent fixture","terminal_title_stripped":"$agent fixture","workspace_id":"w1",""" +
                    """"scroll":{"offset_from_bottom":0}}"""
            }
            return ExecResult(
                0,
                """{"result":{"panes":[$pane]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"w1:t1","label":"copilot"}]}}
""",
                "",
            )
        }
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }
}
