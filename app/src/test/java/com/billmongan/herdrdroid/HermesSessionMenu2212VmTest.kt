package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PastSession
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.LiveSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class HermesSessionMenu2212VmTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun refreshedListDropsVanishedAndUnresumableRowsAndRejectsStaleSelection() = fixture {
        val previous = vm.pastSessions("p1").getOrThrow().single()
        assertEquals("session-a", previous.ref)
        rows = listOf("session-b", "42", "--option")
        assertEquals(listOf("session-b", "42", "--option"), vm.pastSessions("p1").getOrThrow().map { it.ref })
        assertEquals(listOf("session-b"), vm.resumableSessions("p1").getOrThrow().map { it.ref })
        val denied = vm.resumeHermesSession("p1", previous)
        val gone = denied.exceptionOrNull() as HermesSessionGone
        assertTrue(gone.message.orEmpty().contains("no longer available"))
        assertEquals(listOf("session-b"), gone.rows.map { it.ref })
        // The first read, the refreshed list, the resumable list, and the resume's own re-read.
        assertEquals(4, listReads)
        assertFalse(vm.herdrOutOfDate("p1"))
        assertNull(vm.error)
    }

    @Test fun aSessionIdReportedDuringAListReadDoesNotBlankTheList() = fixture {
        driftTo = "session-z"
        assertEquals(listOf("session-a"), vm.pastSessions("p1").getOrThrow().map { it.ref })
        assertEquals("session-z", vm.pane("p1")?.sessionId)
        setPanes("session-a")
        driftTo = "session-z"
        assertEquals(listOf("session-a"), vm.resumableSessions("p1").getOrThrow().map { it.ref })
        setPanes("session-a")
        driftTo = "session-z"
        val denied = vm.resumeHermesSession("p1", PastSession("session-a", "/demo/state.db", 1, "First", 0))
        assertTrue(denied.exceptionOrNull()?.message.orEmpty().contains("changed"))
        assertTrue(sent.isEmpty())
    }

    @Test fun aBusyResumeStaysInTheDialog() = fixture {
        vm.error = "already shown"
        setPanes("session-a", Status.WORKING)
        val denied = vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 1, "Next", 0))
        assertEquals("already shown", vm.error)
        assertTrue(denied.exceptionOrNull()?.message.orEmpty().contains("working"))
        assertEquals(0, listReads)
    }

    @Test fun resumeMarksTheRequestedSessionUntilHerdrReportsAnother() = fixture {
        allowSend = true
        rows = listOf("session-a", "session-b")
        val resumed = vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0))
        assertEquals("session-b", resumed.getOrThrow())
        assertTrue(sent.any { it.contains("resume") && it.contains("session-b") })
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        assertEquals("session-b", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        state("liveSessions", mapOf("example|p1" to LiveSession("session-a", null, "/demo/state.db", "herdr", false)))
        setPanes("session-c")
        assertEquals("session-c", vm.hermesPendingSession("p1"))
        assertEquals("session-c", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        vm.noteHermesResumeReported("p1")
        assertEquals("session-c", vm.hermesPendingSession("p1"))
        state("liveSessions", mapOf("example|p1" to LiveSession("session-c", null, "/demo/state.db", "herdr", false)))
        vm.noteHermesResumeReported("p1")
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-c", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertNull(vm.error)
    }

    @Test fun anUnchangedHerdrReportAloneIsNotAHermesSessionWarning() = fixture {
        state("sessionAsked", mapOf("example|p1" to ("session-a" to System.currentTimeMillis())))
        assertFalse(vm.herdrOutOfDate("p1"))
    }

    private fun fixture(test: suspend Fixture.() -> Unit) {
        val f = Fixture()
        try {
            runBlocking { f.test() }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        override val connection = Any()
        var rows = listOf("session-a")
        var listReads = 0
        var driftTo: String? = null
        var allowSend = false
        val sent = mutableListOf<String>()

        init {
            val server = Server("example", "Example", "example.invalid", 22, "reader", "herdr")
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            setPanes("session-a")
            vm.screen = Screen.Agent("p1")
        }

        fun setPanes(sessionId: String?, status: Status = Status.IDLE) {
            state("panes", listOf(Pane("p1", "tab", "w1", "hermes", status, "", "/demo",
                sessionId = sessionId, scrollOffset = 0, terminalId = "terminal-a")))
        }

        override suspend fun bulk(command: String): ExecResult {
            if (!allowSend) error("Unexpected pane command")
            if (!command.contains("list")) return ExecResult(0, "", "")
            return ExecResult(0, paneList(vm.pane("p1")?.sessionId ?: "session-a"), "")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (!allowSend) error("A vanished session must never send a pane command")
            if (command.contains("prompt")) {
                assertSame(connection, expectedConnection)
                sent += command
                return ExecResult(0, "", "")
            }
            // A menu write reads the screen through readStyled, which does not pass the connection.
            if (command.contains("read")) return ExecResult(0, hermesEmptyScreen(), "")
            return ExecResult(0, "", "")
        }

        /** An idle Hermes composer with an empty input row. */
        private fun hermesEmptyScreen(): String {
            val rule = "─".repeat(60)
            return listOf("  ┊ review done", rule, "❯ ", rule, " ☤ model · 1K/2K").joinToString("\n")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            assertTrue(command.contains("__sessions__"))
            assertSame(connection, expectedConnection)
            driftTo?.let { id ->
                setPanes(id)
                driftTo = null
            }
            listReads++
            val entries = org.json.JSONArray()
            rows.forEach { entries.put(org.json.JSONObject().put("ref", it).put("db", "/demo/state.db")) }
            return ExecResult(0, org.json.JSONObject().put("ok", true).put("sessions", entries).toString(), "")
        }

        private fun paneList(sessionId: String) =
            """{"result":{"panes":[{"pane_id":"p1","tab_id":"tab","workspace_id":"w1","agent":"hermes","agent_status":"idle","cwd":"/demo","foreground_cwd":"/demo","terminal_id":"terminal-a","terminal_title_stripped":"Hermes","agent_session":{"agent":"hermes","kind":"id","value":"$sessionId"},"scroll":{"offset_from_bottom":0}}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[]}}"""

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }
}
