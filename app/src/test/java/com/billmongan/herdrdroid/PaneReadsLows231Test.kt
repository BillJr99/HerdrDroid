package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UsageOverlay
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * hd231-lows-from-230, PaneReads area: the usage/panel record must bind the connection it was
 * read on, cancellation must propagate out of the close tails, the usage watch must not close a
 * record it did not start for, and a failed /btw read must not close the panel.
 */
@RunWith(AndroidJUnit4::class)
class PaneReadsLows231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-g", name = "FixtureG", host = "127.0.0.1", port = 1, user = "fixg", herdrPath = "/fixture/herdr")
    private val dialog = checkNotNull(javaClass.getResource("/screens/grok/reconstructed-1.0.92/usage-dialog.txt")).readText()
    private val idle = checkNotNull(javaClass.getResource("/screens/grok/live-2026-11-21/idle-compacted.txt")).readText()

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** hd230 :52: a usage record read on one connection is not current after a reconnect. */
    @Test fun staleConnectionBindingIsNotCurrent() {
        val fake = LowsFake(dialog)
        open(fake)
        val live = fake.connection
        state("openUsage", AppViewModel.OpenUsage("fixture-g", "w1:p1", vm.paneVisit, fake.client, "grok", UsageOverlay("occ", dialog), live))
        state("paneReadProblem", null)
        assertNotNull("the injected record must be live before the reconnect", vm.usageOverlayFor("w1:p1"))
        fake.connection = Any()
        assertNull("a record bound to the old connection is not current", vm.usageOverlayFor("w1:p1"))
    }

    /** hd230 :52, second site: a panel close stops when the connection changes mid-flow. */
    @Test fun panelCloseStopsWhenTheConnectionChanges() {
        val fake = LowsFake(dialog)
        open(fake)
        fake.gateSnapshots = true
        val job = vm.closeInfoPanel("fixture-g", "w1:p1", "test", automatic = false)
        assertNotNull(job)
        awaitSnapshot(fake)
        fake.connection = Any()
        fake.releaseSnapshots()
        pump(6)
        assertEquals("no Esc may go out on the new connection", 0, fake.escapes)
    }

    /** Positive control: the same close sends Esc while the connection is stable. */
    @Test fun panelCloseSendsEscapeWhileTheConnectionIsStable() {
        val fake = LowsFake(dialog)
        open(fake)
        val job = vm.closeInfoPanel("fixture-g", "w1:p1", "test", automatic = false)
        assertNotNull(job)
        pump(8)
        assertTrue("escapes: ${fake.escapes}", fake.escapes >= 1)
    }

    /** hd230 :173: a cancelled read at the end of a usage close cancels the close. */
    @Test fun cancelledCloseReadPropagatesCancellation() {
        val fake = LowsFake(dialog, throwOnRecent = true)
        open(fake)
        vm.saveOpenedUsageImpl(listOf(AppViewModel.OpenedUsage("fixture-g", "w1:p1", "grok", 1000L, 0, null)))
        val job = vm.closeAppUsage("w1:p1", "test")
        assertNotNull(job)
        pump(8)
        assertTrue("a cancelled read must cancel the close, not be swallowed", job!!.isCancelled)
    }

    /** hd230 :173, second site: the same for the panel-close tail. */
    @Test fun cancelledPanelReadPropagatesCancellation() {
        val fake = LowsFake(dialog, throwOnRecent = true)
        open(fake)
        val job = vm.closeInfoPanel("fixture-g", "w1:p1", "test", automatic = false)
        assertNotNull(job)
        pump(8)
        assertTrue("a cancelled read must cancel the close, not be swallowed", job!!.isCancelled)
    }

    /** hd230 :255: the usage watch exits when its record is replaced, leaving the new one alone. */
    @Test fun usageWatchExitsWhenItsRecordIsReplaced() {
        val fake = LowsFake(dialog)
        open(fake)
        val rec = AppViewModel.OpenedUsage("fixture-g", "w1:p1", "grok", 1000L, 0, null)
        vm.saveOpenedUsageImpl(listOf(rec))
        vm.usageViewShownImpl("w1:p1", true)
        vm.followOpened(rec)
        pump(3)
        val rec2 = rec.copy(at = 2000L)
        vm.saveOpenedUsageImpl(listOf(rec2))
        vm.usageViewPane = null
        pump(5)
        assertEquals("the old watch must not close the new record", listOf(rec2), vm.openedUsage)
    }

    /** hd230 :306: a failed /btw read keeps the panel instead of closing it unread. */
    @Test fun failedBtwReadKeepsThePanel() {
        val fake = LowsFake(idle, agent = "claude")
        open(fake)
        val rec = AppViewModel.OpenedUsage("fixture-g", "w1:p1", "claude", 1000L, 0, "side question")
        vm.saveOpenedUsageImpl(listOf(rec))
        vm.followOpened(rec)
        pump(9)
        assertEquals("an unread side answer must stay open", listOf(rec), vm.openedUsage)
    }

    // ---- harness -------------------------------------------------------------------------------

    private fun open(fake: LowsFake) {
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(fake.pane))
        vm.screen = Screen.Agent(fake.pane.id)
    }

    private fun pump(seconds: Int) {
        repeat(seconds * 4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250)); Thread.sleep(15) }
    }

    private fun awaitSnapshot(fake: LowsFake) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!fake.snapshotSeen && System.nanoTime() < deadline) {
            looper.idleFor(Duration.ofMillis(25))
            Thread.sleep(2)
        }
        assertTrue("the close must reach its first guarded read", fake.snapshotSeen)
    }

    private fun field(name: String) = vm.javaClass.getDeclaredField(name).also { it.isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    private class LowsFake(
        @Volatile var screen: String,
        val agent: String = "grok",
        val throwOnRecent: Boolean = false,
    ) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        val pane = Pane("w1:p1", "w1:t1", "w1", agent, Status.IDLE, "", "/fixture", scrollOffset = 0, terminalId = "t1")
        private val paneJson = "{\"pane_id\":\"w1:p1\",\"workspace_id\":\"w1\",\"tab_id\":\"w1:t1\",\"agent\":\"$agent\"," +
            "\"agent_status\":\"idle\",\"cwd\":\"/fixture\",\"terminal_id\":\"t1\",\"scroll\":{\"offset_from_bottom\":0}}"
        @Volatile var escapes = 0
        @Volatile var snapshotSeen = false
        @Volatile var gateSnapshots = false
        private val gate = Mutex(locked = true)
        fun releaseSnapshots() = gate.unlock()

        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)

        private suspend fun answer(command: String): ExecResult {
            if ("boot_id" in command) return ok("")
            if ("'pane' 'list'" in command) return ok("{\"result\":{\"panes\":[$paneJson]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[{\"tab_id\":\"w1:t1\",\"label\":\"grok\"}]}}")
            if ("'pane' 'get' 'w1:p1'" in command) return ok("{\"result\":{\"pane\":$paneJson}}")
            if ("'--source' 'recent'" in command) {
                if (throwOnRecent) throw kotlinx.coroutines.CancellationException("lows-test cancelled read")
                val n = Regex("'--lines' '(\\d+)'").find(command)?.groupValues?.get(1)?.toInt() ?: 200
                return ok(screen.lines().takeLast(n).joinToString("\n"))
            }
            if ("'w1:p1'" in command && "'pane'" !in command && "recent" !in command && "send" !in command)
                return snapshot(command)
            return ExecResult(1, "", "not in the fake: $command")
        }

        private suspend fun snapshot(command: String): ExecResult {
            snapshotSeen = true
            if (gateSnapshots) {
                gate.lock()
                gate.unlock()
            }
            return if (Regex("[0-9a-f]{64}").containsMatchIn(command)) {
                escapes++
                ok("sent")
            } else ok(JSONObject().put("occupant", "occ").put("visible", screen).toString())
        }

        private fun ok(out: String) = ExecResult(0, out, "")
    }
}
