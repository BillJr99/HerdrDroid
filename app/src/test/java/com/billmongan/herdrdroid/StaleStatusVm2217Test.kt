package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.17: the stale mark reaches the drawer's pane, and herdr's own status is left unchanged. */
@RunWith(AndroidJUnit4::class)
class StaleStatusVm2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-d", name = "FixtureD", host = "127.0.0.1", port = 1, user = "fixd", herdrPath = "/fixture/herdr")

    @After fun close() {
        vm.clearForTest()
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test fun theStaleMarkReachesThePaneAndKeepsHerdrStatusWorking() {
        install(Fake())
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val row = vm.sessions().single { it.pane.id == "c1" }
        assertEquals(Status.WORKING, row.status)
        assertFalse(row.pane.stale)

        state("stalePanes", setOf("fixture-d|c1"))
        val stale = vm.sessions().single { it.pane.id == "c1" }
        assertTrue(stale.pane.stale)
        assertEquals(Status.WORKING, stale.status)
    }

    /** H1: drive the real refreshPreviews poll path with an injected clock at 0, N-1, and N minutes. */
    @Test fun refreshPreviewsMarksPaneStaleAtExactThresholdAndNotBefore() {
        var now = 0L
        vm.staleClock = { now }
        val fake = Fake()
        install(fake)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        // First poll at t=0 establishes baseline (not stale).
        vm.viewModelScope.launch { vm.refreshPreviews() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("t=0 must not be stale", vm.sessions().single { it.pane.id == "c1" }.pane.stale)

        // One millisecond before STALE_AFTER_MS: still not stale.
        now = com.billmongan.herdrdroid.herdr.StaleStatus.STALE_AFTER_MS - 1
        vm.viewModelScope.launch { vm.refreshPreviews() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse("t=N-1 must not be stale", vm.sessions().single { it.pane.id == "c1" }.pane.stale)

        // At exact STALE_AFTER_MS: marked stale while herdr's WORKING status stays unchanged.
        now = com.billmongan.herdrdroid.herdr.StaleStatus.STALE_AFTER_MS
        vm.viewModelScope.launch { vm.refreshPreviews() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val staleRow = vm.sessions().single { it.pane.id == "c1" }
        assertTrue("t=N must be marked stale", staleRow.pane.stale)
        assertEquals(Status.WORKING, staleRow.status)

        // Pinning a stale session keeps both its pin state and its stale flag in sessions().
        vm.togglePin(server, staleRow.pane)
        val pinnedStale = vm.sessions().single { it.pane.id == "c1" }
        assertTrue("pinned stale session must remain pinned", pinnedStale.pinned)
        assertTrue("pinned stale session must remain stale", pinnedStale.pane.stale)

        // hd-flaky-stalestatus-1215: each poll's Claude log-model read goes to the fake computer. It used
        // to dial the fixture host on an IO thread; when that refusal came back before the t=N poll, the
        // link went to RECONNECTING, the poll read nothing and the pane was not marked stale.
        assertTrue("log-model reads must reach the fake: ${fake.inputs}", fake.inputs.any { "/fixture" in it })
        assertEquals(Link.CONNECTED, vm.link)
    }

    private fun install(fake: Fake) {
        field("herdr").set(vm, fake.client)
        state("current", server)
        field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
        field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
        vm.viewModelScope.launch { runCatching { vm.refreshPanes() } }
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private class Fake : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()

        override suspend fun bulk(command: String): ExecResult = when {
            "'pane' 'list'" in command -> ExecResult(0, """{"result":{"panes":[{"pane_id":"c1","workspace_id":"w1","tab_id":"t1","agent":"claude","agent_status":"working","cwd":"/fixture","terminal_id":"term1","scroll":{"offset_from_bottom":0}}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"t1","label":"claude"}]}}""", "")
            "@@herdrdroid@@" in command -> ExecResult(0, "@@herdrdroid@@c1\n❯ \n", "")
            else -> ExecResult(1, "", "not in the fake")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
            ExecResult(1, "", "not in the fake")

        /** Commands sent with stdin (the Claude log-model read); none may reach the network. */
        val inputs = java.util.Collections.synchronizedList(mutableListOf<String>())
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            inputs += command
            return ExecResult(0, "{}", "")
        }
    }
}
