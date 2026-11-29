package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.LiveSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.12, through the view model: a stale "herdr out of date" reading re-reads the pane list and the log by
 * itself. Reopening a pane whose cached reading is stale and unchanged restarts the retry, and a server that
 * changes while the pane list read is suspended never lets the old loop read the log.
 */
@RunWith(RobolectricTestRunner::class)
class StaleHerdrPollVm2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun reopeningAPaneWithAnUnchangedStaleReadingRetries() = fixture {
        staleReading()
        vm.staleDelayMs = { 20L }
        vm.openPane("p1")
        waitFor { listReads >= 1 && logReads >= 1 }
        assertTrue("pane list re-read: $listReads", listReads >= 1)
        assertTrue("log re-read: $logReads", logReads >= 1)
    }

    @Test fun aServerChangeWhileThePaneListReadIsSuspendedNeverReadsTheLog() = fixture {
        staleReading()
        vm.staleDelayMs = { 0L }
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdList = held to release
        vm.openPane("p1")
        withTimeout(5_000) { while (!held.isCompleted) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(30)); kotlinx.coroutines.delay(5) } }
        val logsBefore = logReads
        // Another server becomes current while the loop waits for the pane list. Nothing reopens the pane, so
        // the held loop is not cancelled: only the check after the pane list read can stop it (pane id p1 is
        // still the open pane, now another server's).
        holdList = null
        state("current", Server("other", "Other", "other.invalid", 22, "reader", "herdr"))
        release.complete(Unit)
        repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(30)); kotlinx.coroutines.delay(5) }
        assertEquals("the old loop must not read the log after the server changed", logsBefore, logReads)
    }

    private fun fixture(test: suspend Fixture.() -> Unit) {
        val f = Fixture()
        try {
            runBlocking { withTimeout(15_000) { f.test() } }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        override var connection: Any = Any()
        @Volatile var listReads = 0
        @Volatile var logReads = 0
        @Volatile var holdList: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null

        init {
            val server = Server("example", "Example", "example.invalid", 22, "reader", "herdr")
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "hermes", Status.IDLE, "", "/demo",
                sessionId = "session-a", scrollOffset = 0, terminalId = "terminal-a")))
            vm.screen = Screen.Agent("p1")
            field("transcriptPane").set(vm, "p1")
            vm.transcriptApplyDispatcher = Dispatchers.Unconfined
        }

        /** The cached reading for the open pane: herdr is behind the terminal's session. */
        @Suppress("UNCHECKED_CAST")
        fun staleReading() {
            val live = LiveSession("session-b", null, "db", "hermes-db", herdrStale = true)
            (field("liveSessions\$delegate").get(vm) as MutableState<Map<String, LiveSession>>).value = mapOf("example|p1" to live)
        }

        suspend fun waitFor(done: () -> Boolean) {
            val deadline = System.nanoTime() + 8_000_000_000L
            while (!done() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(30))
                kotlinx.coroutines.delay(5)
            }
        }

        /** The pane list read: fails after the hold, so the cached pane stays and the loop goes on to the log. */
        override suspend fun bulk(command: String): ExecResult {
            listReads++
            holdList?.let { (held, release) -> held.complete(Unit); release.await() }
            return ExecResult(1, "", "list unavailable")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            logReads++
            return ExecResult(0, """{"ok":false,"why":"no log"}""", "")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }
}
