package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd-server-pane-count-0102: every place that prints a number of panes counts all listed panes except probes.
 * A pane whose agent is null (omp inside a sandbox reports no agent) is still a pane, live, on another server,
 * and in the kept file, so the count does not change when the link drops.
 */
@RunWith(AndroidJUnit4::class)
class PaneCount0102Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun server(id: String) = Server(id = id, name = id, host = "localhost", port = 22,
        user = "fixture", herdrPath = "herdr", backend = "tui")

    /** Three named agents, one pane with no agent (the omp sandbox), and a probe. */
    private fun panes() = listOf(
        Pane("p1", "t1", "w1", "claude", Status.IDLE, "", "/work"),
        Pane("p2", "t2", "w1", "codex", Status.IDLE, "", "/work"),
        Pane("p3", "t3", "w1", "pi", Status.IDLE, "", "/work"),
        Pane("p4", "t4", "w1", null, Status.UNKNOWN, "... OMP", "/work", tabLabel = "Desk"),
        Pane("probe-1", "tp", "w1", null, Status.WORKING, "probe", "/work", tabLabel = "probe-1"),
    )

    @Test fun fourListedPanesCountOnTheCurrentServer() {
        val vm = AppViewModel(app)
        val s = server("count-a")
        vm.saveServer(s)
        vm.panes = panes()
        vm.current = s
        assertEquals(4, vm.serverStates().first { it.server.id == s.id }.sessions)
    }

    @Test fun fourListedPanesCountFromTheKeptFile() {
        val decoded = KeptScreens.decode(KeptScreens.encode(panes(), emptyList(), wall = 1_000L, elapsed = 2_000L),
            wall = 1_000L, elapsed = 2_000L)
        assertEquals(4, decoded!!.panes.size)
        assertEquals(listOf("p1", "p2", "p3", "p4"), decoded.panes.map { it.id })
    }

    @Test fun fourListedPanesCountForAnotherServerAndASwitchedAwayOne() {
        val vm = AppViewModel(app)
        val here = server("count-b")
        val there = server("count-c")
        vm.saveServer(here)
        vm.saveServer(there)
        vm.current = here
        vm.panes = panes()
        // A watched or switched-away server keeps its list in serverPanes, probes excepted.
        val field = AppViewModel::class.java.getDeclaredField("serverPanes").apply { isAccessible = true }
        field.set(vm, mapOf(there.id to panes()))
        val states = vm.serverStates().associateBy { it.server.id }
        assertEquals(4, states[here.id]!!.sessions)
        assertEquals(4, states[there.id]!!.sessions)
    }
}
