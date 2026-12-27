package com.billmongan.herdrdroid.herdr

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.17 (the user, 2026-12-10: "Herdrdroid doesn't let me send control b from the subshell screen
 * says the screen changed"): Ctrl+B asked for from the terminal/subshell screen goes as a raw
 * terminal key, occupant- and frame-checked like every terminal key, never through the chat
 * page's guarded "move a task" check ([claudeKeyOffer] / BACKGROUND_CHECK), which a subshell
 * screen can never pass.
 *
 * SIMULATED, no capture: no real Claude subshell screen exists in this repo. The fixture below
 * is built from the shapes the chat guard rejects: a shells list footer ("1 shell · ↓ to
 * manage"), panel hints ("esc to close", "↑/↓ to navigate"), no "(ctrl+b to run in background)"
 * task row and no "❯" input box.
 */
@RunWith(AndroidJUnit4::class)
class SubshellCtrlB2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private companion object {
        val subshell = """
            Background shells
            ⏵⏵ bash -lc "sleep 60" · running 20s
              esc to shift focus · ↑/↓ to navigate · esc to close
            ⏵⏵ 1 shell · ↓ to manage
        """.trimIndent()
    }

    @Test fun theChatGuardRefusesASubshellScreen() {
        // Documents why the old route could never pass here: no task row, a panel, no input box.
        assertTrue(claudeKeyOffer(subshell, null, false) is ClaudeOffer.Refused)
    }

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try { f.test() } finally {
            SendAnyway.dismiss()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var frame: String = subshell
        var remoteAgent: String? = null
        /** Keys sent as raw terminal keys (occupant digest checked by the fake computer). */
        val keys = mutableListOf<String>()
        /** How often the chat guard's BACKGROUND_CHECK ran on the computer's screen. */
        var checks = 0

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            status(Status.WORKING)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun status(s: Status) {
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", s, "", "/fixture", terminalId = "t1")))
        }

        fun drain(ms: Long = 30, rounds: Int = 60) = repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            Thread.sleep(2)
        }

        fun shownFrame(): AppViewModel.TerminalFrame {
            val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(read.isCompleted)
            return checkNotNull(vm.terminalFrame("p1"))
        }

        override suspend fun bulk(command: String): ExecResult = ok("{\"result\":{\"panes\":[${paneOn()}]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}")

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            check(expectedConnection == null || expectedConnection === connection) { "write or read used a replaced connection" }
            if (BACKGROUND_REFUSED_MARK in command) {
                checks++
                return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("{\"result\":{\"pane\":${paneOn()}}}")
                command.endsWith("'pane' 'list'") -> ok("{\"result\":{\"panes\":[${paneOn()}]}}")
                command.contains("'pane' 'read' 'p1'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    // The raw terminal-key command: the computer first verifies the occupant
                    // digest in the same command, then types the keys.
                    val digest = Regex("""'p1' '([0-9a-f]{64})'""").find(command)?.groupValues?.get(1)
                    val now = cardOccupantDigest(org.json.JSONObject(paneOn()))
                    if (digest != null && digest != now)
                        return ExecResult(OCCUPANT_CHANGED_EXIT, "$OCCUPANT_REFUSED_MARK\n", "")
                    keys += Regex("""'pane' 'send-keys' 'p1' '([^']+)'""").find(command)?.groupValues?.get(1).orEmpty()
                    ok("$OCCUPANT_PASSED_MARK\n")
                }
                else -> ok("")
            }
        }

        private fun paneOn(): String {
            val a = remoteAgent ?: "claude"
            val word = when (Status.WORKING) { Status.IDLE -> "idle"; Status.NEEDS_YOU -> "blocked"; else -> "working" }
            return """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$a","agent_status":"$word","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        }

        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    @Test fun terminalCtrlBOnASubshellScreenSendsTheRawKeyWithoutTheChatGuard() = fixture {
        val shown = shownFrame()
        vm.backgroundTerminalTask("p1", shown)
        drain()
        assertEquals(listOf("ctrl+b"), keys)
        assertEquals(0, checks)
    }

    @Test fun terminalCtrlBStillRefusesWithoutTheShownFrameOrWhenTheAgentWasReplaced() = fixture {
        vm.backgroundTerminalTask("p1", null)
        drain(rounds = 10)
        assertTrue(keys.isEmpty())
        assertTrue(vm.notice.orEmpty().contains("Wait for a verified read"))

        val shown = shownFrame()
        remoteAgent = "grok"
        state("panes", listOf(Pane("p1", "tab", "w1", "grok", Status.WORKING, "", "/fixture", terminalId = "t1")))
        vm.backgroundTerminalTask("p1", shown)
        drain(rounds = 10)
        assertTrue("a replaced agent gets no key: $keys", keys.isEmpty())
        assertEquals(0, checks)
    }
}
