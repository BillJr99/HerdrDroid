package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.renameSession
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.17, GitHub issue 44: renaming one session renamed every session. The app renamed the tab, and
 * every pane in that tab shows the tab's label. A pane in a shared tab is renamed on its own; a pane
 * with a label of its own shows it.
 */
@RunWith(AndroidJUnit4::class)
class RenamePane2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private class Fake : Herdr.Commands {
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        val ssh = HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "herdr", Backend.TUI, null, this)
        override val connection: Any? = Any()
        var onBulk: ((String) -> ExecResult)? = null
        override suspend fun bulk(command: String): ExecResult = onBulk?.invoke(command) ?: answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)
        private fun answer(command: String): ExecResult { commands += command; return ExecResult(0, "", "") }
    }

    private val pane = Pane(id = "w1:p2", tabId = "w1:t1", workspaceId = "w1", agent = null, status = Status.IDLE, title = "", cwd = "/x")

    @Test fun sharedTabRenamesOnlyThePane() = runBlocking {
        val f = Fake()
        f.client.renameSession(pane, "Mine", panesInTab = 2)
        assertEquals(1, f.commands.size)
        assertTrue(f.commands[0], "'pane' 'rename' 'w1:p2' 'Mine'" in f.commands[0])
    }

    @Test fun aloneInItsTabRenamesTheTab() = runBlocking {
        val f = Fake()
        f.client.renameSession(pane, "Mine", panesInTab = 1)
        assertTrue(f.commands[0], "'tab' 'rename' 'w1:t1' 'Mine'" in f.commands[0])
    }

    @Test fun explicitNullLabelFallsBackToTheTabLabel() {
        val both = """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1","label":null}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"w1:t1","label":"Tab"}]}} """
        val panes = Fake().client.parseTuiPaneList(both).panes
        assertEquals(listOf("Tab"), panes.map { it.tabLabel })
    }

    @Test fun aPanesOwnLabelBeatsItsTabLabel() {
        val both = """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1"},{"pane_id":"w1:p2","tab_id":"w1:t1","workspace_id":"w1","label":"Mine"}]}}
@@herdrdroid-tabs@@ 0
{"result":{"tabs":[{"tab_id":"w1:t1","label":"Tab"}]}}"""
        val panes = Fake().client.parseTuiPaneList(both).panes
        assertEquals(listOf("Tab", "Mine"), panes.map { it.tabLabel })
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun watchedServerSharedTabRenamesOnlyTheSelectedPane() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        try {
            val watched = Server(id = "watched", name = "Watched", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr")
            val sibling = pane.copy(id = "w1:p1")
            val fake = Fake()
            val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
            val clients = Fleet::class.java.getDeclaredField("clients").apply { isAccessible = true }.get(fleet) as MutableMap<String, Pair<HerdrSsh, Herdr>>
            clients[watched.id] = fake.ssh to fake.client
            val fleetStatesState = Fleet::class.java.getDeclaredField("states\$delegate").apply { isAccessible = true }.get(fleet) as MutableState<Map<String, FleetState>>
            fleetStatesState.value = mapOf(watched.id to FleetState(watched, listOf(sibling, pane), null, 0L, complete = true))
            AppViewModel::class.java.getDeclaredField("fleet").apply { isAccessible = true }.set(vm, fleet)
            // Stale serverPanes holds only one pane for the tab; live fleetStates holds both panes.
            val serverPanesState = AppViewModel::class.java.getDeclaredField("serverPanes\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Map<String, List<Pane>>>
            serverPanesState.value = mapOf(watched.id to listOf(pane))

            vm.renameSession(watched.id, pane, "Mine")
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && fake.commands.isEmpty()) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals("expected one rename command, got ${fake.commands}", 1, fake.commands.size)
            assertTrue("expected pane rename, got ${fake.commands[0]}", "'pane' 'rename' 'w1:p2' 'Mine'" in fake.commands[0])
            assertFalse("must not rename shared tab: ${fake.commands[0]}", "'tab' 'rename'" in fake.commands[0])
        } finally {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun incompleteWatchedSnapshotUsesPaneRenameAndSkipsPinMigration() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(app)
        prefs.pinnedSessions = "watched|OldTab"
        val vm = AppViewModel(app)
        try {
            val watched = Server(id = "watched", name = "Watched", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr")
            val loneVisible = pane.copy(tabLabel = "OldTab")
            val fake = Fake()
            val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
            val clients = Fleet::class.java.getDeclaredField("clients").apply { isAccessible = true }.get(fleet) as MutableMap<String, Pair<HerdrSsh, Herdr>>
            clients[watched.id] = fake.ssh to fake.client
            val fleetStatesState = Fleet::class.java.getDeclaredField("states\$delegate").apply { isAccessible = true }.get(fleet) as MutableState<Map<String, FleetState>>
            // Incomplete snapshot (complete = false) shows only 1 of 2 panes in the tab.
            fleetStatesState.value = mapOf(watched.id to FleetState(watched, listOf(loneVisible), null, 0L, complete = false))
            AppViewModel::class.java.getDeclaredField("fleet").apply { isAccessible = true }.set(vm, fleet)
            val serversState = AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Server>>
            serversState.value = listOf(watched)

            // Drawer enumeration before rename must not migrate/consume legacy shared-label pin from an incomplete snapshot.
            vm.sessions()
            assertEquals("sessions() must not migrate legacy pin on incomplete watched snapshot", "watched|OldTab", prefs.pinnedSessions)

            vm.renameSession(watched.id, loneVisible, "Mine")
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && fake.commands.isEmpty()) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals("expected one rename command, got ${fake.commands}", 1, fake.commands.size)
            assertTrue("incomplete snapshot must use pane rename, got ${fake.commands[0]}", "'pane' 'rename' 'w1:p2' 'Mine'" in fake.commands[0])
            assertFalse("incomplete snapshot must not rename shared tab: ${fake.commands[0]}", "'tab' 'rename'" in fake.commands[0])
            assertEquals("incomplete snapshot must not consume legacy shared-label pin", "watched|OldTab", prefs.pinnedSessions)
        } finally {
            prefs.pinnedSessions = ""
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun incompleteForegroundSnapshotUsesPaneRenameAndSkipsPinMigration() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(app)
        prefs.pinnedSessions = "fg|OldTab"
        val vm = AppViewModel(app)
        try {
            val fg = Server(id = "fg", name = "FG", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr")
            val loneVisible = pane.copy(tabLabel = "OldTab")
            val fake = Fake()
            AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }.set(vm, fake.client)
            val currentState = AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Server?>
            currentState.value = fg
            val serversState = AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Server>>
            serversState.value = listOf(fg)
            // Foreground panes without a complete snapshot (panesComplete = false by default) must not authorize tab rename or pin migration.
            val panesState = AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Pane>>
            panesState.value = listOf(loneVisible)

            vm.sessions()
            assertEquals("sessions() must not migrate legacy pin on incomplete foreground snapshot", "fg|OldTab", prefs.pinnedSessions)

            vm.renameSession(fg.id, loneVisible, "Mine")
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && fake.commands.none { "'rename'" in it }) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            val renameCmd = fake.commands.firstOrNull { "'rename'" in it }
            assertTrue("incomplete foreground snapshot must use pane rename, got ${fake.commands}", renameCmd != null && "'pane' 'rename' 'w1:p2' 'Mine'" in renameCmd)
            assertFalse("incomplete foreground snapshot must not rename shared tab: $renameCmd", "'tab' 'rename'" in renameCmd!!)
            assertEquals("incomplete foreground snapshot must not consume legacy shared-label pin", "fg|OldTab", prefs.pinnedSessions)
        } finally {
            prefs.pinnedSessions = ""
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun staleQuotaRoundDoesNotOverwriteNewServerPanesOrCompleteness() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(app)
        prefs.pinnedSessions = "s2|OldTab"
        val vm = AppViewModel(app)
        try {
            val s1 = Server(id = "s1", name = "S1", host = "127.0.0.1", port = 3, user = "fake", herdrPath = "herdr")
            val s2 = Server(id = "s2", name = "S2", host = "127.0.0.1", port = 4, user = "fake", herdrPath = "herdr")
            val fake1 = Fake()
            val fake2 = Fake()
            val herdrField = AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
            val currentState = AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Server?>
            val serversState = AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Server>>
            val linkState = AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>
            val panesState = AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Pane>>
            val panesCompleteField = AppViewModel::class.java.getDeclaredField("panesComplete").apply { isAccessible = true }
            val showQuotasState = AppViewModel::class.java.getDeclaredField("showQuotas\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Boolean>

            serversState.value = listOf(s1, s2)
            currentState.value = s1
            herdrField.set(vm, fake1.client)
            linkState.value = Link.CONNECTED
            showQuotasState.value = true

            var switched = false
            fake1.onBulk = { cmd ->
                fake1.commands += cmd
                // Server switches to s2 while s1's quotaRound paneSnapshot() is in flight.
                if (!switched) {
                    switched = true
                    currentState.value = s2
                    herdrField.set(vm, fake2.client)
                    panesState.value = emptyList()
                    panesCompleteField.setBoolean(vm, false)
                }
                ExecResult(
                    0,
                    """{"result":{"panes":[{"pane_id":"w1:p2","tab_id":"w1:t1","workspace_id":"w1","agent":null,"agent_status":"idle","title":"","cwd":"/x"}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"OldTab"}]}}""",
                    "",
                )
            }

            vm.refreshQuotasSoon(force = true)
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && !switched) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("quotaRound must have issued paneSnapshot on s1", switched)
            assertTrue("stale quotaRound must not overwrite s2 panes: ${vm.panes}", vm.panes.isEmpty())
            assertFalse("stale quotaRound must not mark s2 panesComplete=true", panesCompleteField.getBoolean(vm))
            vm.sessions()
            assertEquals("stale quotaRound must not cause s2 legacy pin migration", "s2|OldTab", prefs.pinnedSessions)
        } finally {
            prefs.pinnedSessions = ""
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Delta review M1: an incomplete normal refresh (one parsed pane plus an unparseable pane entry
     * so paneSnapshot().complete == false), followed by a complete quota refresh (both split panes),
     * followed by the work-count overlay (applyWorkStatus) must keep both panes and their
     * completeness flag coupled, migrating the legacy shared-label pin to both panes rather than
     * reverting panes to the stale one-pane rawWorkPanes list.
     */
    @Suppress("UNCHECKED_CAST")
    @Test fun workOverlayAfterQuotaRoundKeepsCompleteSplitInventoryAndMigratesLegacyPinToBothPanes() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = AppPrefs(app)
        prefs.pinnedSessions = "s1|SplitTab"
        val vm = AppViewModel(app)
        var phase = 0
        try {
            val s1 = Server(id = "s1", name = "Srv1", host = "127.0.0.1", port = 22, user = "u", herdrPath = "herdr")
            val fake = Fake()
            fake.onBulk = { cmd ->
                fake.commands += cmd
                when {
                    cmd.contains("'pane' 'list'") && phase == 0 -> ExecResult(
                        // Incomplete normal refresh: 2 raw pane entries, only 1 parseable -> complete == false.
                        0,
                        """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1","agent":"claude","agent_status":"idle","title":"","cwd":"/x"},{"bad":true}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"SplitTab"}]}}""",
                        "",
                    )
                    cmd.contains("'pane' 'list'") -> ExecResult(
                        // Complete quota refresh: both split panes in w1:t1.
                        0,
                        """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1","agent":"claude","agent_status":"idle","title":"","cwd":"/x"},{"pane_id":"w1:p2","tab_id":"w1:t1","workspace_id":"w1","agent":null,"agent_status":"idle","title":"","cwd":"/x"}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"SplitTab"}]}}""",
                        "",
                    )
                    else -> ExecResult(0, """{"ok":true}""", "")
                }
            }

            val herdrField = AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
            val currentState = AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Server?>
            val serversState = AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Server>>
            val linkState = AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>
            val showQuotasState = AppViewModel::class.java.getDeclaredField("showQuotas\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Boolean>
            val panesCompleteField = AppViewModel::class.java.getDeclaredField("panesComplete").apply { isAccessible = true }

            serversState.value = listOf(s1)
            currentState.value = s1
            herdrField.set(vm, fake.client)
            linkState.value = Link.CONNECTED
            showQuotasState.value = true

            // 1. Incomplete normal refresh: sees only w1:p1 with panesComplete = false.
            vm.refreshPanes()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("w1:p1"), vm.panes.map { it.id })
            assertFalse("phase-0 snapshot with malformed pane must be incomplete", panesCompleteField.getBoolean(vm))

            // 2. Complete quota refresh: sees both w1:p1 and w1:p2 with panesComplete = true.
            phase = 1
            vm.refreshQuotasSoon(force = true)
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && vm.panes.size < 2) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(listOf("w1:p1", "w1:p2"), vm.panes.map { it.id })

            // 3. Work-count overlay runs applyWorkStatus(): must NOT revert panes to [w1:p1].
            AppViewModel::class.java.getDeclaredMethod("applyWorkStatus").apply { isAccessible = true }.invoke(vm)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("work overlay must preserve complete split inventory from quotaRound", listOf("w1:p1", "w1:p2"), vm.panes.map { it.id })
            vm.sessions()
            assertEquals(
                "complete split inventory must migrate legacy pin to both panes, never drop w1:p2",
                setOf("s1|#w1:p1", "s1|#w1:p2"),
                prefs.pinnedSessions.lines().filter { it.isNotBlank() }.toSet(),
            )

            fake.commands.clear()
            vm.renameSession(s1.id, vm.panes.first { it.id == "w1:p1" }, "PaneOne")
            shadowOf(Looper.getMainLooper()).idle()
            val renameDeadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < renameDeadline && fake.commands.none { it.contains("rename") }) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("split tab must use per-pane rename, not tab rename: ${fake.commands}", fake.commands.any { it.contains("'pane'") && it.contains("rename") })
            assertFalse("split tab must not use whole-tab rename: ${fake.commands}", fake.commands.any { it.contains("'tab'") && it.contains("rename") })
        } finally {
            prefs.pinnedSessions = ""
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Cheap review M1: a quotaRound snapshot where herdr momentarily reports agent=null must keep
     * the recently seen agent in both panes and rawWorkPanes across applyWorkStatus().
     */
    @Suppress("UNCHECKED_CAST")
    @Test fun quotaRoundKeepsRecentAgentWhenHerdrMomentarilyDropsIt() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        var phase = 0
        var quotaReadDone = false
        try {
            val s1 = Server(id = "s1", name = "Srv1", host = "127.0.0.1", port = 22, user = "u", herdrPath = "herdr")
            val fake = Fake()
            fake.onBulk = { cmd ->
                fake.commands += cmd
                when {
                    cmd.contains("'pane' 'list'") && phase == 0 -> ExecResult(
                        0,
                        """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1","agent":"claude","agent_status":"idle","title":"","cwd":"/x"}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"Work"}]}}""",
                        "",
                    )
                    cmd.contains("'pane' 'list'") -> {
                        quotaReadDone = true
                        ExecResult(
                            0,
                            """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1","agent":null,"agent_status":"idle","title":"","cwd":"/x"}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"Work"}]}}""",
                            "",
                        )
                    }
                    else -> ExecResult(0, """{"ok":true}""", "")
                }
            }

            val herdrField = AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
            val currentState = AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Server?>
            val serversState = AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Server>>
            val linkState = AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>
            val showQuotasState = AppViewModel::class.java.getDeclaredField("showQuotas\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Boolean>

            serversState.value = listOf(s1)
            currentState.value = s1
            herdrField.set(vm, fake.client)
            linkState.value = Link.CONNECTED
            showQuotasState.value = true

            vm.refreshPanes()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("claude", vm.panes.single().agent)

            phase = 1
            vm.refreshQuotasSoon(force = true)
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && !quotaReadDone) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("quotaRound must have queried paneSnapshot", quotaReadDone)
            assertEquals("quotaRound must keep recently seen agent", "claude", vm.panes.single().agent)
            AppViewModel::class.java.getDeclaredMethod("applyWorkStatus").apply { isAccessible = true }.invoke(vm)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("applyWorkStatus after quotaRound must keep recently seen agent", "claude", vm.panes.single().agent)
        } finally {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Codex M1: when quotaRound is the first to observe a reused pane ID (new terminal_id), it
     * must invalidate work, endedProcs, workScreens and movedToBackground via the same path as
     * refreshPanes so stale per-occupant maps do not survive into the next normal refresh.
     */
    @Suppress("UNCHECKED_CAST")
    @Test fun quotaRoundClearsStaleWorkMapsOnPaneIdReuseBeforeNextNormalRefresh() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        var phase = 0
        var quotaSawReuse = false
        try {
            val s1 = Server(id = "s1", name = "Srv1", host = "127.0.0.1", port = 22, user = "u", herdrPath = "herdr")
            val fake = Fake()
            fake.onBulk = { cmd ->
                fake.commands += cmd
                when {
                    cmd.contains("'pane' 'list'") && phase == 0 -> ExecResult(
                        0,
                        """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1","agent":"claude","agent_status":"idle","title":"","cwd":"/x","terminal_id":"t1"}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"Work"}]}}""",
                        "",
                    )
                    cmd.contains("'pane' 'list'") -> {
                        if (phase == 1) quotaSawReuse = true
                        ExecResult(
                            0,
                            """{"result":{"panes":[{"pane_id":"w1:p1","tab_id":"w1:t1","workspace_id":"w1","agent":"claude","agent_status":"idle","title":"","cwd":"/x","terminal_id":"t2"}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"Work"}]}}""",
                            "",
                        )
                    }
                    else -> ExecResult(0, """{"ok":true}""", "")
                }
            }

            val herdrField = AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
            val currentState = AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Server?>
            val serversState = AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as MutableState<List<Server>>
            val linkState = AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>
            val showQuotasState = AppViewModel::class.java.getDeclaredField("showQuotas\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Boolean>
            val workState = AppViewModel::class.java.getDeclaredField("work\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Map<String, com.billmongan.herdrdroid.herdr.WorkInfo>>
            val endedProcsState = AppViewModel::class.java.getDeclaredField("endedProcs\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Map<String, Any>>
            val workScreensState = AppViewModel::class.java.getDeclaredField("workScreens\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Map<String, String>>
            val movedToBgState = AppViewModel::class.java.getDeclaredField("movedToBackground\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Map<String, Pair<Set<Int>, Long>>>

            serversState.value = listOf(s1)
            currentState.value = s1
            herdrField.set(vm, fake.client)
            linkState.value = Link.CONNECTED
            showQuotasState.value = true

            // 1. Normal refresh establishes w1:p1 with terminal_id = t1 and per-occupant work maps.
            vm.refreshPanes()
            shadowOf(Looper.getMainLooper()).idle()
            // On a cold, loaded runner the first refresh can still be in flight here; wait for it
            // so phase 1 starts only after t1 is established.
            val firstDeadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < firstDeadline && vm.panes.isEmpty()) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals("first refresh must establish w1:p1", "w1:p1", vm.panes.single().id)
            workState.value = mapOf("w1:p1" to com.billmongan.herdrdroid.herdr.WorkInfo(emptyList(), emptyList(), emptyList()))
            endedProcsState.value = mapOf("w1:p1" to emptyList<Any>())
            workScreensState.value = mapOf("w1:p1" to "stale-screen")
            movedToBgState.value = mapOf("w1:p1" to (setOf(1) to 123L))

            // 2. quotaRound sees w1:p1 reused by terminal_id = t2.
            phase = 1
            vm.refreshQuotasSoon(force = true)
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline && !quotaSawReuse) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()

            // 3. Subsequent normal refresh sees the same reused occupant t2.
            phase = 2
            vm.refreshPanes()
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("quotaRound must have observed pane reuse", quotaSawReuse)
            assertFalse("stale work map must be cleared on pane reuse", "w1:p1" in vm.work)
            assertFalse("stale endedProcs must be cleared on pane reuse", "w1:p1" in endedProcsState.value)
            assertFalse("stale workScreens must be cleared on pane reuse", "w1:p1" in workScreensState.value)
            assertFalse("stale movedToBackground must be cleared on pane reuse", "w1:p1" in movedToBgState.value)
        } finally {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
