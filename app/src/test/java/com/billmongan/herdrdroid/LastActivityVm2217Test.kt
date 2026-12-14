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
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.17 fix round (cheap review L1, L2): a partial pane poll of the open server must not
 * forget last-activity stamps, and the active/idle word must follow the status the drawer
 * shows for the pane, not herdr's raw status. Driven through real `refreshPanes` reads over
 * a fake computer, as in PaneDiscovery225Test.
 */
@RunWith(AndroidJUnit4::class)
class LastActivityVm2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val vm by lazy { AppViewModel(ApplicationProvider.getApplicationContext<Application>()) }
    private var vmMade = false
    private val server = Server(id = "fixture-a", name = "FixtureA", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")

    @After fun close() {
        if (vmMade) {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun paneJson(id: String, statusWord: String) =
        """{"pane_id":"$id","workspace_id":"w1","tab_id":"tab-$id","agent":"claude","agent_status":"$statusWord","cwd":"/fixture","terminal_id":"t-$id"}"""

    private fun page(vararg entries: String) =
        "{\"result\":{\"panes\":[${entries.joinToString(",")}]}}\n@@herdrdroid-tabs@@ 0\n{\"result\":{\"tabs\":[]}}"

    private class Fake(var reply: String) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        override val connection: Any? = Any()
        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)
        private fun answer(command: String) =
            if ("'pane' 'list'" in command) ExecResult(0, reply, "") else ExecResult(0, "", "")
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    /** Baseline poll, then a poll where p1 changed, so p1 has a stamp. Returns the fake. */
    private fun Fake.stampedP1(): Fake {
        vmMade = true
        field("herdr").set(vm, client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        runBlocking { vm.refreshPanes() }
        reply = page(paneJson("p1", "working"), paneJson("p2", "idle"))
        runBlocking { vm.refreshPanes() }
        return this
    }

    @Test fun aPartialPollKeepsStampsForPanesItDidNotRead() = runBlocking {
        val fake = Fake(page(paneJson("p1", "idle"), paneJson("p2", "idle"))).stampedP1()
        val pane = vm.panes.single { it.id == "p1" }
        val before = vm.lastActivityText(server.id, pane, nowMs = 1_700_000_000_000L)
        assertNotNull("p1 should have a stamp after its change", before)
        // A partial read: one good pane (shell-only so refreshWorkCounts needs no SSH exec) and
        // one entry the parser drops, so the poll is incomplete and p1 is not listed at all.
        val shellP3 = """{"pane_id":"p3","workspace_id":"w1","tab_id":"tab-p3","agent_status":"idle","cwd":"/fixture","terminal_id":"t-p3"}"""
        fake.reply = page(shellP3, """{"bogus":1}""")
        vm.refreshPanes()
        assertEquals(before, vm.lastActivityText(server.id, pane, nowMs = 1_700_000_000_000L))
        // A subsequent work-count refresh on that partial subset must not prune p1's stamp.
        vm.refreshWorkCounts()
        assertEquals(before, vm.lastActivityText(server.id, pane, nowMs = 1_700_000_000_000L))
        // Saving a changed quota command while rawWorkPanes is partial must not prune p1's stamp.
        vm.saveServer(server.copy(paneQuotaCommand = "quota-cmd"))
        assertEquals(before, vm.lastActivityText(server.id, pane, nowMs = 1_700_000_000_000L))
    }

    @Test fun theAgeWordFollowsTheShownStatusNotHerdrRawStatus() = runBlocking {
        Fake(page(paneJson("p1", "idle"), paneJson("p2", "idle"))).stampedP1()
        val done = Pane("p1", "tab-p1", "w1", "claude", Status.DONE, "", "/fixture", terminalId = "t-p1")
        // The drawer shows this pane as working (shownStatus), so the age reads "active …".
        val shown = vm.lastActivityText(server.id, done, nowMs = 1_700_000_000_000L, shownStatus = Status.WORKING)
        assertNotNull(shown)
        assertEquals(true, shown!!.startsWith("active "))
    }
}
