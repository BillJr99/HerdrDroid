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
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
        rows = listOf("session-a", "session-b", "session-c")
        val resumed = vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0))
        assertEquals("session-b", resumed.getOrThrow())
        assertTrue(sent.any { it.contains("resume") && it.contains("session-b") })
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        assertEquals("session-b", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        // Herdr naming any other session ends the guess and holds sends until that session rebinds;
        // the old report coming back does not revive the expired guess.
        setPanes("session-c")
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-c", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertTrue(vm.hermesUnconfirmed("p1"))
        vm.noteHermesResumeReported("p1")
        setPanes("session-a")
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-a", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertTrue(vm.hermesUnconfirmed("p1"))
        assertNull(vm.error)
    }

    @Test fun aNewSessionRefusedWhileAResumeIsUnconfirmedKeepsTheResumeWait() = fixture {
        allowSend = true
        rows = listOf("session-a", "session-b")
        vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0)).getOrThrow()
        val before = sent.size
        vm.newSession("p1")
        shadowOf(Looper.getMainLooper()).idle()
        kotlinx.coroutines.delay(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before, sent.size)
        assertEquals("session-b", vm.hermesPendingSession("p1"))
    }

    @Test fun aNewSessionSentWhileTheResumeWaitIsOpenEndsTheResumeWait() = fixture {
        allowSend = true
        rows = listOf("session-a", "session-b")
        // Resuming the session herdr already reports leaves the wait open with nothing to hold the send back.
        vm.resumeHermesSession("p1", PastSession("session-a", "/demo/state.db", 2, "Next", 0)).getOrThrow()
        assertEquals("session-a", vm.hermesPendingSession("p1"))
        val before = sent.size
        vm.newSession("p1")
        val deadline = System.currentTimeMillis() + 5_000
        while (vm.hermesPendingSession("p1") != null && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            kotlinx.coroutines.delay(20)
        }
        assertTrue(sent.size > before)
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-a", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
    }

    @Test fun aRefusedResumeDoesNotFollowTheRequestedSession() = fixture {
        allowSend = true
        refusePrompt = true
        rows = listOf("session-a", "session-b")
        val denied = vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0))
        assertTrue(denied.isFailure)
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-a", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertFalse(vm.hermesUnconfirmed("p1"))
    }

    @Test fun anExpiredResumeKeepsKeysOffUntilTheChatIsRebound() = fixture {
        allowSend = true
        rows = listOf("session-a", "session-b", "session-c")
        vm.hermesResumeClock = { 10_000L }
        val resumed = vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0))
        assertEquals("session-b", resumed.getOrThrow())
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        assertTrue(vm.hermesUnconfirmed("p1"))
        vm.hermesResumeClock = { 10_000L + vm.hermesResumeWaitMs - 1 }
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        vm.sendKeys("p1", "enter")
        vm.stopPane(vm.pane("p1")!!)
        vm.sendFromComposer(vm.pane("p1")!!, "hello from the phone")
        assertFalse(vm.enqueue("p1", "queued while unconfirmed"))
        val again = vm.resumeHermesSession("p1", PastSession("session-c", "/demo/state.db", 3, "Later", 0))
        assertTrue(again.exceptionOrNull()?.message.orEmpty().contains("has not confirmed"))
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        assertEquals("hello from the phone", vm.composerDraft("p1").lineSequence().first())
        assertTrue(vm.composerDraft("p1").contains("queued while unconfirmed"))
        assertTrue(vm.queued.isEmpty())
        assertTrue(vm.notice.orEmpty().contains("has not confirmed"))
        assertTrue(commands.none { it.contains("hello from the phone") || it.contains("session-c") })
        vm.hermesResumeClock = { 10_000L + vm.hermesResumeWaitMs }
        // The clock alone does not point the chat at herdr's session while this one is still showing.
        assertEquals("session-b", vm.hermesPendingSession("p1"))
        assertEquals("session-b", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        vm.sendKeys("p1", "enter")
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-a", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertTrue(vm.hermesUnconfirmed("p1"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.none { it.contains("hello from the phone") || it.contains("queued while unconfirmed") })
        assertTrue(vm.composerDraft("p1").contains("hello from the phone"))
        // The user 2026-12-06: keys still reach the pane while unconfirmed; only typed text is held.
        assertTrue(commands.any { it.contains("send-keys") })
    }

    @Test fun aRecycledPaneDoesNotInheritTheResume() = fixture {
        allowSend = true
        rows = listOf("session-a", "session-b")
        vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0)).getOrThrow()
        setPanes("session-a", terminalId = "terminal-b")
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-a", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertTrue(vm.hermesUnconfirmed("p1"))
        setPanes("session-a", terminalId = "terminal-a")
        assertNull(vm.hermesPendingSession("p1"))
        assertTrue(vm.hermesUnconfirmed("p1"))
        setPanes("session-a", paneId = "p2")
        assertNull(vm.hermesPendingSession("p2"))
        assertFalse(vm.hermesUnconfirmed("p2"))
        assertNull(vm.hermesPendingSession("p1"))
    }

    @Test fun aDifferentConnectionDoesNotInheritTheResume() = fixture {
        allowSend = true
        rows = listOf("session-a", "session-b")
        vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0)).getOrThrow()
        connection = Any()
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-a", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertTrue(vm.hermesUnconfirmed("p1"))
        vm.noteHermesResumeReported("p1")
        assertNull(vm.hermesPendingSession("p1"))
        assertTrue(vm.hermesUnconfirmed("p1"))
    }

    @Test fun aConfirmedResumeFollowsHerdrAndKeysMatchTheChat() = fixture {
        allowSend = true
        rows = listOf("session-a", "session-b")
        vm.resumeHermesSession("p1", PastSession("session-b", "/demo/state.db", 2, "Next", 0)).getOrThrow()
        setPanes("session-b")
        vm.noteHermesResumeReported("p1")
        assertNull(vm.hermesPendingSession("p1"))
        assertEquals("session-b", vm.paneForLogRead(vm.pane("p1")!!).sessionId)
        assertFalse(vm.hermesUnconfirmed("p1"))
        vm.sendKeys("p1", "enter")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(commands.any { it.contains("send-keys") && it.contains("enter") })
    }

    @Test fun anUnchangedHerdrReportAloneIsNotAHermesSessionWarning() = fixture {
        state("sessionAsked", mapOf("example|p1" to ("session-a" to System.currentTimeMillis())))
        assertFalse(vm.herdrOutOfDate("p1"))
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
        var rows = listOf("session-a")
        var listReads = 0
        var driftTo: String? = null
        var allowSend = false
        var refusePrompt = false
        val sent = mutableListOf<String>()
        val commands = mutableListOf<String>()

        init {
            val server = Server("example", "Example", "example.invalid", 22, "reader", "herdr")
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            setPanes("session-a")
            vm.screen = Screen.Agent("p1")
        }

        fun setPanes(sessionId: String?, status: Status = Status.IDLE, terminalId: String = "terminal-a", paneId: String = "p1") {
            state("panes", listOf(Pane(paneId, "tab", "w1", "hermes", status, "", "/demo",
                sessionId = sessionId, scrollOffset = 0, terminalId = terminalId)))
        }

        override suspend fun bulk(command: String): ExecResult {
            if (!allowSend) error("Unexpected pane command")
            if (!command.contains("list")) return ExecResult(0, "", "")
            return ExecResult(0, paneList(vm.pane("p1")?.sessionId ?: "session-a"), "")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (!allowSend) error("A vanished session must never send a pane command")
            commands += command
            if (refusePrompt && command.contains("prompt")) return ExecResult(1, "", "refused")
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
