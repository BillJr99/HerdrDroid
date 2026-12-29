package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import android.os.SystemClock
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
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** dispatch-recovery-1229: the quiet stream's heartbeat reaches checkQuietTurn once, and sends nothing. */
@RunWith(AndroidJUnit4::class)
class StreamWatchdogIntegrationWrapperTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** A computer whose only `pane get` answers with the same occupant, working, and counts what it was asked. */
    private class Computer : Herdr.Commands {
        var reads = 0
        val commands = mutableListOf<String>()
        override var connection: Any? = Any()

        override suspend fun bulk(command: String): ExecResult {
            commands += command
            return ExecResult(0, "", "")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            if (!command.contains("'pane' 'get'")) return ExecResult(1, "", "made up")
            reads++
            val id = Regex("'pane' 'get' '([^']+)'").find(command)?.groupValues?.get(1) ?: "p1"
            val body = """
                {"result":{"pane":{"pane_id":"$id","tab_id":"t1","workspace_id":"w1","agent":"claude",
                "agent_status":"working","terminal_id":"term-$id","foreground_cwd":"/",
                "agent_session":{"kind":"id","agent":"claude","value":"s1"},"scroll":{"offset_from_bottom":0}}}}
            """.trimIndent()
            return ExecResult(0, body, "")
        }
    }

    private class Fixture(private val paneId: String, val computer: Computer) {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        private val server = Server(
            id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1,
            user = "fixture", herdrPath = "/fixture/herdr",
        )
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val reader = vm.paneReader

        init {
            state("current", server)
            state("panes", listOf(pane(paneId)))
            state("locked", false)
            vm.rawWorkPanes = listOf(pane(paneId))
            vm.herdr = Herdr(ssh, server.herdrPath, Backend.TUI, null, computer)
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** The stream last saw this pane print [QUIET_MS] ago, and a scan is due now. */
        fun quiet(now: Long = SystemClock.elapsedRealtime()) {
            reader.noteOutput("fixture", paneId, now - StreamWatchdog.QUIET_MS)
            reader.quietScanAt = -QUIET_SCAN_MS
        }

        fun scan() {
            vm.watchQuietTurns("fixture")
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun close() {
            vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }

        private fun pane(id: String) = Pane(
            id = id, tabId = "t1", workspaceId = "w1", agent = "claude", status = Status.WORKING,
            title = "t", cwd = "/", sessionId = "s1", terminalId = "term-$id",
        )

        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any?) {
            (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
        }
    }

    @Test fun aQuietWorkingPaneIsReadOnceAndNothingIsSent() {
        val computer = Computer()
        val fixture = Fixture("p1", computer)
        try {
            fixture.quiet()
            fixture.scan()
            assertEquals(1, computer.reads)
            assertTrue(computer.commands.none { it.contains("send") || it.contains("type") || it.contains("answer") })
        } finally {
            fixture.close()
        }
    }

    @Test fun aPaneWithNoRecordedOutputIsNeverRead() {
        val computer = Computer()
        val fixture = Fixture("p1", computer)
        try {
            fixture.reader.quietScanAt = -QUIET_SCAN_MS
            fixture.scan()
            assertEquals(0, computer.reads)
        } finally {
            fixture.close()
        }
    }

    @Test fun aScanInsideTheThrottleReadsNothing() {
        val computer = Computer()
        val fixture = Fixture("p1", computer)
        try {
            fixture.quiet()
            fixture.scan()
            assertEquals(1, computer.reads)
            fixture.reader.quietScanAt = SystemClock.elapsedRealtime()
            fixture.scan()
            assertEquals(1, computer.reads)
        } finally {
            fixture.close()
        }
    }
}
