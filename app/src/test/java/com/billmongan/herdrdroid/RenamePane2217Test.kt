package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.renameSession
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.17, GitHub issue 44: renaming one session renamed every session. The app renamed the tab, and
 * every pane in that tab shows the tab's label. A pane in a shared tab is renamed on its own; a pane
 * with a label of its own shows it.
 */
@RunWith(AndroidJUnit4::class)
class RenamePane2217Test {
    private class Fake : Herdr.Commands {
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        override val connection: Any? = Any()
        override suspend fun bulk(command: String): ExecResult = answer(command)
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
}
