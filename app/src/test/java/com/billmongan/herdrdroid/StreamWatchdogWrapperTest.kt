package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** dispatch-recovery-1229 wrapper: cancellation and link replacement around the pinned read. */
@RunWith(AndroidJUnit4::class)
class StreamWatchdogWrapperTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun pane(id: String) = Pane(
        id = id, tabId = "t1", workspaceId = "w1", agent = "claude", status = Status.WORKING,
        title = "t", cwd = "/", sessionId = "s1", terminalId = "term-$id",
    )

    /** A computer whose `pane get` answers, fails, or swaps the link while the read is in flight. */
    private class Computer(var failGet: Boolean = false, var onGet: (() -> Unit)? = null) : Herdr.Commands {
        override var connection: Any? = Any()

        override suspend fun bulk(command: String) = ExecResult(0, "", "")

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (!command.contains("'pane' 'get'")) return ExecResult(1, "", "made up")
            onGet?.invoke()
            if (failGet) throw CancellationException("made up cancellation")
            val id = Regex("'pane' 'get' '([^']+)'").find(command)?.groupValues?.get(1) ?: "p1"
            val body = """
                {"result":{"pane":{"pane_id":"$id","tab_id":"t1","workspace_id":"w1","agent":"claude",
                "agent_status":"working","terminal_id":"term-$id","foreground_cwd":"/",
                "agent_session":{"kind":"id","agent":"claude","value":"s1"},"scroll":{"offset_from_bottom":0}}}}
            """.trimIndent()
            return ExecResult(0, body, "")
        }
    }

    private inner class Fixture(private val paneId: String, private val computer: Computer) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        private val server = Server(
            id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1,
            user = "fixture", herdrPath = "/fixture/herdr",
        )
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })

        init {
            state("current", server)
            state("panes", listOf(pane(paneId)))
            vm.herdr = link(computer)
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun link(with: Computer): Herdr = Herdr(ssh, server.herdrPath, Backend.TUI, null, with)

        fun close() {
            vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }

        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any?) {
            (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
        }
    }

    @Test fun repeatedChannelRefusalsDoNotDisconnectTheServer() = runBlocking {
        val computer = Computer()
        val fixture = Fixture("busy", computer)
        try {
            var calls = 0
            computer.onGet = {
                calls++
                throw com.billmongan.herdrdroid.herdr.HerdrError("busy", com.billmongan.herdrdroid.herdr.NO_CHANNEL)
            }
            repeat(4) { i ->
                val now = StreamWatchdog.QUIET_MS + i * StreamWatchdog.RECHECK_MS
                assertEquals(StreamWatchdog.Verdict.KeepWatching,
                    fixture.vm.checkQuietTurn("fixture", "busy", lastOutputAt = 0L, now = now))
            }
            assertEquals(4, calls)
        } finally {
            fixture.close()
        }
    }

    @Test fun aCancelledPinnedReadPropagatesInsteadOfBecomingAFailedRead() {
        val fixture = Fixture("p-cancel", Computer(failGet = true))
        try {
            val failure = assertThrows(CancellationException::class.java) {
                runBlocking {
                    fixture.vm.checkQuietTurn("fixture", "p-cancel", lastOutputAt = 0L, now = StreamWatchdog.QUIET_MS)
                }
            }
            assertEquals("made up cancellation", failure.message)
        } finally {
            fixture.close()
        }
    }

    @Test fun aLinkReplacedDuringTheReadKeepsWatchingAndAppliesNoVerdict() = runBlocking {
        val old = Computer()
        val fixture = Fixture("p-replace", old)
        try {
            old.onGet = { fixture.vm.herdr = fixture.link(Computer()) }
            // Same occupant and WORKING: without the post-read pin check this
            // would be LongLiveWork; the stale old link must keep watching.
            assertEquals(
                StreamWatchdog.Verdict.KeepWatching,
                fixture.vm.checkQuietTurn("fixture", "p-replace", lastOutputAt = 0L, now = StreamWatchdog.QUIET_MS),
            )
        } finally {
            fixture.close()
        }
    }
}
