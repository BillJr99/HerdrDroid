package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.AgentUse
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.channels.ReceiveChannel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** hd238 B: Try again over a failed context read reads the same pane's session, not an unknown one. */
@RunWith(AndroidJUnit4::class)
class UsageScreen238UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "srv238", name = "Srv", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")

    @After fun tearDown() { vm.clearForTest() }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    @Test fun tryAgainReadsTheSameSessionsLog() {
        val seen = mutableListOf<String>()
        var replies = 0
        val side = object : com.billmongan.herdrdroid.herdr.Herdr.Commands {
            override var connection: Any? = Any()
            override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
                seen += String(input)
                replies++
                val r = if (replies == 1) null else """{"ok":true,"agent":"claude","total":7,"parts":[]}"""
                return if (r == null) ExecResult(1, "", "no answer") else ExecResult(0, r, "")
            }
            override suspend fun bulk(command: String) = ExecResult(0, "", "")
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
            override suspend fun terminal(command: String, expectedConnection: Any, typed: ReceiveChannel<String>, onText: (String) -> Unit) = 0
        }
        val client = com.billmongan.herdrdroid.herdr.Herdr(
            HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null }),
            server.herdrPath, Backend.TUI, null, side,
        )
        val pane = Pane(id = "p238", tabId = "t238", workspaceId = "w", agent = "claude",
            status = Status.IDLE, title = "", cwd = "/work", sessionId = "sess-238")
        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, { })
        fleet.seedForTest(server, client.ssh, client, FleetState(server, listOf(pane), null, System.currentTimeMillis()))
        vm.javaClass.getDeclaredField("fleet").apply { isAccessible = true }.set(vm, fleet)
        state("current", null)
        state("servers", listOf(server))
        vm.agentUse.took("srv238", "claude|/work", AgentUse("claude", emptyList(), true, null))

        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Tokens today", substring = true).performClick()
        val tapped = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < tapped) {
            Thread.sleep(50)
            rule.waitForIdle()
        }
        assertTrue(
            "tap read: seen=$seen client=${vm.clientFor(server.id) != null} sessions=${vm.sessions().map { it.pane.cwd }}" +
                " loading=${vm.contextParts.loading} failed=${vm.contextParts.failed} parts=${vm.contextParts.parts.keys}",
            seen.isNotEmpty(),
        )
        rule.waitUntil(timeoutMillis = 10_000) {
            rule.onAllNodesWithText("Could not read the log.").fetchSemanticsNodes().isNotEmpty()
        }
        // The read has answered by now; the retry is a new read, not a second one while the first runs.
        rule.waitUntil(timeoutMillis = 10_000) { !vm.contextParts.loading }
        rule.onNodeWithText("Try again").performClick()
        val end = System.currentTimeMillis() + 10_000
        while (seen.count { it.contains("\"parts\"") } < 2 && System.currentTimeMillis() < end) {
            Thread.sleep(50)
            rule.waitForIdle()
        }
        val parts = seen.filter { it.contains("\"parts\"") }
        assertTrue(
            "retry reads=${parts.size} all=$seen loading=${vm.contextParts.loading} failed=${vm.contextParts.failed} parts=${vm.contextParts.parts.keys}",
            parts.size >= 2,
        )
        assertTrue("the retry kept the session: ${parts[1]}", parts[1].contains("\"session\":\"sess-238\""))
    }
}
