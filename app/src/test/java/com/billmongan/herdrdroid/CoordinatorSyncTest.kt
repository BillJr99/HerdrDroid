package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class CoordinatorSyncTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val sync = vm.coordinatorSync
    private val id = "fixture"
    private val seeds = mutableListOf<JSONObject>()
    private val patches = mutableListOf<JSONObject>()
    private var doc = JSONObject("""{"version":1,"coordinator":"agent-a","paused":true}""")
    private val writes = mutableListOf<String>()

    @After fun close() { vm.clearForTest() }

    private fun refresh() {
        sync.refresh(id)
        repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
    }

    private fun connect() {
        vm.current = Server(id = id, name = id, host = "127.0.0.1", port = 1, user = id, herdrPath = "/fixture/herdr")
        vm.panes = listOf(Pane("p2", "t2", "w", "agent", Status.IDLE, "", "/fixture", tabLabel = "agent-b", terminalId = "2"))
        val ssh = HerdrSsh("127.0.0.1", 1, id, Credentials(null, null), null, { null })
        vm.herdr = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, object : Herdr.Commands {
            override val connection = Any()
            override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
                val patch = JSONObject(String(input))
                patch.optJSONObject("initial")?.let { seeds += it; patch.remove("initial") }
                if (patch.length() != 0) {
                    patches += patch
                    doc.put("settings", patch)
                }
                return ExecResult(0, doc.toString(), "")
            }
            override suspend fun bulk(command: String) = immediate(command, 1, connection)
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
                val p = """{"pane_id":"p2","tab_id":"t2","workspace_id":"w","agent":"agent","agent_status":"idle","cwd":"/fixture","terminal_id":"2","scroll":{"offset_from_bottom":0}}"""
                val out = when {
                    "'agent' 'prompt'" in command || "'pane' 'run'" in command -> { writes += command; "" }
                    "'pane' 'list'" in command -> """{"result":{"panes":[$p]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"t2","label":"agent-b"}]}}"""
                    "'pane' 'get'" in command -> """{"result":{"pane":$p}}"""
                    "'pane' 'read'" in command -> "Earlier output\n\n> "
                    else -> ""
                }
                return ExecResult(0, out, "")
            }
        })
    }

    @Test fun eachServerMarksItsOwnCoordinatorWithoutSendingOrMigrating() {
        connect()
        val peer = "peer"
        val rows = """{"result":{"panes":[
            {"pane_id":"p1","tab_id":"t1","label":"Lab CLAUDE2","agent":"claude"},
            {"pane_id":"p2","tab_id":"t2","label":"Lab CLAUDE","agent":"claude"}]}}"""
        val tabs = """{"result":{"tabs":[{"tab_id":"t1","label":"CLAUDE2"},{"tab_id":"t2","label":"CLAUDE"}]}}"""
        val panes = checkNotNull(vm.herdr).parseTuiPaneList("$rows\n@@herdrdroid-tabs@@ 0\n$tabs").panes
        val (second, primary) = panes
        assertEquals("Lab CLAUDE", primary.tabLabel)
        assertEquals("CLAUDE", primary.serverTabLabel)
        assertNull(sync.markedPane(peer, panes))
        CogloadPrefs.setCoordinator(app, peer, "claude")
        assertEquals(primary.id, sync.markedPane(peer, panes))
        assertNull(sync.markedPane(peer, panes + primary.copy(id = "p3")))
        fun readPeer() = kotlinx.coroutines.runBlocking { sync.readPeer(peer, checkNotNull(vm.herdr), panes) }
        doc = JSONObject("""{"version":1,"coordinator":"CLAUDE2","pane_id":"p1"}""")
        readPeer()
        assertEquals(second.id, sync.markedPane(peer, panes))
        assertEquals("CLAUDE", seeds.single().getString("selected"))
        assertEquals(primary.id, seeds.single().getString("pane_id"))
        assertEquals(second, sync.files[peer]?.target(panes))
        assertNull(sync.files[id])
        doc.put("paused", true)
        readPeer()
        assertNull(sync.markedPane(peer, panes))
        doc = JSONObject()
        readPeer()
        assertEquals(primary.id, sync.markedPane(peer, panes))
        assertTrue(patches.isEmpty() && writes.isEmpty())
    }

    @Test fun changesWaitForReconnect() {
        sync.edit(id, "handoff_percent", 87)
        assertTrue(sync.notes[id]!!.contains("Waiting"))
        connect()
        refresh()
        refresh()
        assertEquals(87, patches.single().getInt("handoff_percent"))
        assertEquals(87, sync.files[id]?.percent)
    }

    @Test fun legacyMovesOnlyOnce() {
        CogloadPrefs.setCoordinator(app, id, "agent-b")
        connect()
        refresh()
        doc.put("settings", JSONObject().put("selected", "agent-a"))
        refresh()
        assertEquals("agent-b", patches.single().getString("selected"))
        assertEquals("agent-a", sync.files[id]?.selected)
    }

    @Test fun pausedMessageFollowsHandoffOnlyUntilTyped() {
        connect()
        sync.enqueue(id, "hello")
        refresh()
        assertEquals("hello", sync.queue[id])
        assertTrue(writes.isEmpty())
        doc.put("paused", false).put("coordinator", "agent-b")
        refresh()
        assertTrue(sync.notes[id], writes.singleOrNull()?.contains("p2") == true)
        assertNull(sync.queue[id])
        doc.put("coordinator", "agent-a")
        refresh()
        assertEquals(1, writes.size)
    }
}
