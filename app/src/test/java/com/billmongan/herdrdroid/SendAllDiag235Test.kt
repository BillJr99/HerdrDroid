package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.BackgroundStep
import com.billmongan.herdrdroid.herdr.Backgrounder
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.backgroundCheckPasses
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Temporary link-by-link diagnostics for the send-all stall. Deleted once the cause is fixed. */
@RunWith(AndroidJUnit4::class)
class SendAllDiag235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private companion object {
        fun res(path: String) = checkNotNull(SendAllDiag235Test::class.java.getResource(path)).readText().replace("\r", "")
        val grokRunning = res("/screens/grok/live-2026-11-25-probe/grok-running.ansi")
    }

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try { f.test() } finally {
            f.vm.viewModelScope.cancel()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private class Fixture(val agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        val keys = mutableListOf<String>()
        var afterKey: (() -> Unit)? = null
        var statusNow = Status.WORKING

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            panes("p1")
            vm.screen = Screen.Agent("p1")
            vm.pushLimits = Backgrounder.Limits(maxPresses = 3, maxReads = 10, pollMs = 10)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        fun panes(vararg ids: String) {
            state("panes", ids.map {
                com.billmongan.herdrdroid.herdr.Pane(it, "tab", "w1", agent, statusNow, "", "/fixture", terminalId = "t1")
            })
        }

        fun pending(id: Long, text: String, paneId: String = "p1"): AppViewModel.PendingSend {
            val p = AppViewModel.PendingSend(id, paneId, text, System.currentTimeMillis() + id, 0, serverId = "fixture")
            state("pendingSends", vm.pendingSends + p)
            return p
        }

        fun takeOldest(paneId: String = "p1") {
            vm.pendingSendsShown(paneId).minByOrNull { it.at }?.let { take(it.id) }
        }

        fun take(id: Long) {
            state("pendingSends", vm.pendingSends.filter { it.id != id })
        }

        fun drain(ms: Long = 30, rounds: Int = 60) = repeat(rounds) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            Thread.sleep(2)
        }

        private fun ok(out: String) = ExecResult(0, out, "")
        private val statusWord get() = when (statusNow) {
            Status.IDLE -> "idle"
            Status.NEEDS_YOU -> "blocked"
            else -> "working"
        }

        private fun paneOn(t: String) =
            "{\"pane_id\":\"p1\",\"workspace_id\":\"w1\",\"tab_id\":\"tab\",\"agent\":\"$agent\",\"agent_status\":\"$statusWord\",\"cwd\":\"/fixture\",\"terminal_id\":\"$t\",\"scroll\":{\"offset_from_bottom\":0}}"

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if ("BACKGROUND_REFUSED_MARK" in command) {
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(paneOn("t1")))
                val occupant = Regex(""""'p1' '([0-9a-f]{64})' '-'"""").find(command)?.groupValues?.get(1)
                if (now != occupant) return ExecResult(1, "OCCUPANT_REFUSED\n", "")
                val step = BackgroundStep.entries.single {
                    Regex(""""'p1' '${it.check}'(?: (?:[0-9a-f]{64}|-)){0,2} && """").containsMatchIn(command)
                }
                if (!backgroundCheckPasses(step, frame)) return ExecResult(1, "BACKGROUND_REFUSED\n", "")
                keys += command.trimEnd().substringAfterLast("'send-keys' 'p1 ").split("' ")
                    .joinToString(" ") { it.trim('\'') }
                afterKey?.invoke()
                return ok(OCCUPANT_PASSED_MARK + "\n")
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("{\"result\":{\"pane\":${paneOn("t1")}}}")
                "@@herdrdroid-tabs@@" in command -> ok("{\"result\":{\"panes\":[${paneOn("t1")}]}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}")
                command.endsWith("'pane' 'list'") -> ok("{\"result\":{\"panes\":[${paneOn("t1")}]}}")
                command.contains("'pane' 'read' 'p1'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> ok("")
                else -> ok("")
            }
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            ok("{\"ok\":true,\"cur\":{\"off\":1},\"reset\":false,\"items\":[]}")

        override suspend fun bulk(command: String): ExecResult =
            ok("{\"result\":{\"panes\":[${paneOn("t1")}]}\n@@herdrdroid-tabs@@ 0\n{\"result\":{\"tabs\":[]}}")

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    @Test fun diag01_menuEntryShown() = fixture("grok", grokRunning) {
        pending(1, "one")
        assertEquals("Send all immediately (1)", vm.sendAllMenuEntry("p1"))
    }

    @Test fun diag02_runRegisters() = fixture("grok", grokRunning) {
        pending(1, "one")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        drain(10, 2)
        assertTrue("the run registered", vm.sendingAll.containsKey("p1"))
    }

    @Test fun diag03_pressFires() = fixture("grok", grokRunning) {
        pending(1, "one")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        for (i in 0 until 100) {
            drain(10, 2)
            if (keys.isNotEmpty()) break
        }
        assertTrue("a Ctrl+B press went out, keys=$keys", keys.isNotEmpty())
    }

    @Test fun diag04_takeRemovesWithoutCoroutines() = fixture("grok", grokRunning) {
        pending(1, "one")
        pending(2, "two")
        takeOldest()
        assertEquals(listOf(2L), vm.pendingSendsShown("p1").map { it.id })
    }

    @Test fun diag05_singleDeliveryMarksDone() = fixture("grok", grokRunning) {
        pending(1, "one")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        for (i in 0 until 200) {
            drain(10, 2)
            if (vm.sendAllDone("p1") == listOf(1L)) break
        }
        assertEquals(listOf(1L), vm.sendAllDone("p1"))
    }
}
