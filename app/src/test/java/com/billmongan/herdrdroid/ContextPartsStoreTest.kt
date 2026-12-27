package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.ReceiveChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import android.os.Looper

/** hd238 B review fixes: the right server, a fresh read on every tap, and a failed read that says so. */
@RunWith(AndroidJUnit4::class)
class ContextPartsStoreTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private class Side(val id: String, val reply: () -> String?, val seen: MutableList<String>) : com.billmongan.herdrdroid.herdr.Herdr.Commands {
        override var connection: Any? = Any()
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            seen += String(input)
            val r = reply()
            return if (r == null) ExecResult(1, "", "no answer") else ExecResult(0, r, "")
        }
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun terminal(command: String, expectedConnection: Any, typed: ReceiveChannel<String>, onText: (String) -> Unit) = 0
    }

    private fun server(id: String) = Server(id = id, name = id, host = "127.0.0.1", port = 1, user = "u$id", herdrPath = "/fixture/herdr")
    private fun client(s: com.billmongan.herdrdroid.herdr.Herdr.Commands, srv: Server) = com.billmongan.herdrdroid.herdr.Herdr(
        HerdrSsh(srv.host, srv.port, srv.user, Credentials(null, null), null, { null }), srv.herdrPath, Backend.TUI, null, s,
    )

    private fun vm(): AppViewModel = AppViewModel(ApplicationProvider.getApplicationContext<Application>())

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (field(v, "$name\$delegate").get(v) as androidx.compose.runtime.MutableState<Any?>).value = value
    }

    private fun waitDone(v: AppViewModel) {
        val end = System.nanoTime() + 5_000_000_000L
        while (v.contextParts.loading.isNotEmpty() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test fun aTapOnAnotherServerReadsThatServer() {
        val a = Side("a", { """{"ok":true,"agent":"claude","total":1,"parts":[]}""" }, mutableListOf())
        val b = Side("b", { """{"ok":true,"agent":"claude","total":2,"parts":[]}""" }, mutableListOf())
        val sa = server("a"); val sb = server("b")
        val ca = client(a, sa); val cb = client(b, sb)
        val v = vm()
        try {
            field(v, "herdr").set(v, ca)
            state(v, "current", sa)
            state(v, "servers", listOf(sa, sb))
            val fleet = Fleet(v.viewModelScope, { Credentials(null, null) }, { null }, { })
            field(v, "fleet").set(v, fleet)
            fleet.seedForTest(sb, cb.ssh, cb, FleetState(sb, listOf(Pane("p9", "t9", "w", "claude", Status.IDLE, "", "/work")), null, System.currentTimeMillis()))
            v.openContextParts(sb.id, "claude", "/work", "sess")
            waitDone(v)
            assertTrue("the other server's log was read", b.seen.isNotEmpty())
            assertTrue("the open server was not read", a.seen.isEmpty())
            assertEquals(2L, v.contextPartsAt(sb.id, "claude", "/work")?.total)
        } finally {
        }
    }

    @Test fun everyTapReadsAgainAndAFailedReadSaysSo() {
        var replies = 0
        val a = Side("a", {
            replies++
            if (replies == 1) """{"ok":true,"agent":"claude","total":1,"parts":[]}""" else null
        }, mutableListOf())
        val sa = server("a")
        val v = vm()
        try {
            field(v, "herdr").set(v, client(a, sa))
            state(v, "current", sa)
            state(v, "servers", listOf(sa))
            v.openContextParts(sa.id, "claude", "/work", "sess")
            waitDone(v)
            assertEquals(1L, v.contextPartsAt(sa.id, "claude", "/work")?.total)
            v.openContextParts(sa.id, "claude", "/work", "sess")
            waitDone(v)
            assertEquals("every tap reads again", 2, a.seen.size)
            assertTrue("a failed read is marked", v.contextPartsFailed(sa.id, "claude", "/work"))
            assertTrue(v.contextParts.loading.isEmpty())
        } finally {
        }
    }

    @Test fun aTapWithNoConnectionFailsInsteadOfHanging() {
        val sa = server("a")
        val v = vm()
        try {
            state(v, "current", sa)
            state(v, "servers", listOf(sa))
            // No herdr and no fleet: clientFor is null.
            v.openContextParts(sa.id, "claude", "/work", "sess")
            assertTrue("a missing connection is a failed read", v.contextPartsFailed(sa.id, "claude", "/work"))
            assertTrue(v.contextParts.loading.isEmpty())
        } finally {
        }
    }

    @Test fun aSecondKeyReadsWhileTheFirstIsStillLoading() {
        fun gated(gate: kotlinx.coroutines.channels.Channel<Unit>, seen: MutableList<String>, total: Long) =
            object : com.billmongan.herdrdroid.herdr.Herdr.Commands {
                override var connection: Any? = Any()
                override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
                    seen += String(input)
                    gate.receive()
                    return ExecResult(0, """{"ok":true,"agent":"claude","total":$total,"parts":[]}""", "")
                }
                override suspend fun bulk(command: String) = ExecResult(0, "", "")
                override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
                override suspend fun terminal(command: String, expectedConnection: Any, typed: ReceiveChannel<String>, onText: (String) -> Unit) = 0
            }
        val gateA = kotlinx.coroutines.channels.Channel<Unit>(1)
        val gateB = kotlinx.coroutines.channels.Channel<Unit>(1)
        val seenA = mutableListOf<String>(); val seenB = mutableListOf<String>()
        val sa = server("a"); val sb = server("b")
        val ca = client(gated(gateA, seenA, 1L), sa); val cb = client(gated(gateB, seenB, 2L), sb)
        val v = vm()
        try {
            field(v, "herdr").set(v, ca)
            state(v, "current", sa)
            state(v, "servers", listOf(sa, sb))
            val fleet = Fleet(v.viewModelScope, { Credentials(null, null) }, { null }, { })
            field(v, "fleet").set(v, fleet)
            fleet.seedForTest(sb, cb.ssh, cb, FleetState(sb, listOf(Pane("p9", "t9", "w", "claude", Status.IDLE, "", "/work")), null, System.currentTimeMillis()))
            v.openContextParts(sa.id, "claude", "/work", "sess")
            v.openContextParts(sb.id, "claude", "/work", "sess")
            val end = System.nanoTime() + 5_000_000_000L
            while ((seenA.isEmpty() || seenB.isEmpty()) && System.nanoTime() < end) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("both keys read", seenA.isNotEmpty() && seenB.isNotEmpty())
            assertTrue("the first key is loading", (sa.id + "|claude|/work") in v.contextParts.loading)
            assertTrue("the second key is loading too", (sb.id + "|claude|/work") in v.contextParts.loading)
            gateA.trySend(Unit)
            gateB.trySend(Unit)
            waitDone(v)
            assertEquals(1L, v.contextPartsAt(sa.id, "claude", "/work")?.total)
            assertEquals(2L, v.contextPartsAt(sb.id, "claude", "/work")?.total)
        } finally {
        }
    }
}
