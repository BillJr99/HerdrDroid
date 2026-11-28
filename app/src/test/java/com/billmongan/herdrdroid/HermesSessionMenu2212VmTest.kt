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
        assertEquals(listOf("session-b"), vm.pastSessions("p1").getOrThrow().map { it.ref })
        val denied = vm.resumeHermesSession("p1", previous)
        assertTrue(denied.exceptionOrNull()?.message.orEmpty().contains("no longer available"))
        assertEquals(3, listReads)
        assertFalse(vm.herdrOutOfDate("p1"))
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

        init {
            val server = Server("example", "Example", "example.invalid", 22, "reader", "herdr")
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "hermes", Status.IDLE, "", "/demo",
                sessionId = "session-a", scrollOffset = 0, terminalId = "terminal-a")))
            vm.screen = Screen.Agent("p1")
        }

        override suspend fun bulk(command: String): ExecResult = error("Unexpected pane command")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
            error("A vanished session must never send a pane command")

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            assertTrue(command.contains("__sessions__"))
            assertSame(connection, expectedConnection)
            listReads++
            val entries = org.json.JSONArray()
            rows.forEach { entries.put(org.json.JSONObject().put("ref", it).put("db", "/demo/state.db")) }
            return ExecResult(0, org.json.JSONObject().put("ok", true).put("sessions", entries).toString(), "")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }
}
