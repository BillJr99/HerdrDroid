package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.18 (the owner, 2026-12-16: new tabs did not appear in the app). Two tabs made
 * with `herdr tab create --label hc-setup-labbox --cwd ~` ran a plain bash shell, so herdr
 * reported no agent and agent_status "unknown". The pane list had them, but the drawer listed only
 * panes with an agent, so they never showed. The fixture below is the JSON herdr printed for such a
 * tab (no "agent" key, no pane label, a shell's terminal title). The tab appears on the next poll,
 * with no app restart; a "probe-" tab stays hidden.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class NewShellTab2218UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val claude =
        """{"pane_id":"w2:p1","workspace_id":"w2","tab_id":"w2:t2","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"term-1","scroll":{"offset_from_bottom":0}}"""

    private fun shell(pane: String, tab: String) =
        """{"agent_status":"unknown","cwd":"/home/fixture","focused":false,"foreground_cwd":"/home/fixture","pane_id":"$pane","revision":1,"scroll":{"max_offset_from_bottom":0,"offset_from_bottom":0,"viewport_rows":47},"tab_id":"$tab","terminal_id":"term-$pane","terminal_title":"fixture@host: ~","terminal_title_stripped":"fixture@host: ~","workspace_id":"w2"}"""

    private fun page(panes: List<String>, tabs: List<Pair<String, String>>) =
        "{\"result\":{\"panes\":[${panes.joinToString(",")}]}}\n@@herdrdroid-tabs@@ 0\n" +
            "{\"result\":{\"tabs\":[${tabs.joinToString(",") { "{\"tab_id\":\"${it.first}\",\"label\":\"${it.second}\",\"agent_status\":\"unknown\"}" }}]}}"

    private class Fake(var reply: String) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, this)
        override val connection: Any? = Any()
        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)
        private fun answer(command: String) =
            if ("'pane' 'list'" in command) ExecResult(0, reply, "") else ExecResult(0, "", "")
    }

    @Test fun aNewShellTabShowsInTheListAndDrawerOnTheNextPoll() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val server = Server(id = "fixture-s", name = "FixtureS", host = "127.0.0.1", port = 1, user = "fixs", herdrPath = "herdr")
            val fake = Fake(page(listOf(claude), listOf("w2:t2" to "claude")))
            fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            fun state(name: String, value: Any?) {
                (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
            }
            field("herdr").set(vm, fake.client)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            state("servers", listOf(server))
            state("current", server)
            state("link", Link.CONNECTED)
            runBlocking { vm.refreshPanes() }
            rule.setContent { SessionDrawer(vm) }
            rule.runOnIdle { }
            rule.onNodeWithText("hc-setup-labbox", substring = true).assertDoesNotExist()

            // The tab is created while the app runs; the ordinary poll brings it in.
            fake.reply = page(
                listOf(claude, shell("w2:p2", "w2:tH3"), shell("w2:p3", "w2:tP")),
                listOf("w2:t2" to "claude", "w2:tH3" to "hc-setup-labbox", "w2:tP" to "probe-fixture"),
            )
            runBlocking { vm.refreshPanes() }
            rule.runOnIdle { }

            val listed = vm.panes.firstOrNull { it.id == "w2:p2" }
            assertTrue("the tab list has the new shell tab", listed != null)
            assertNull("a plain shell has no agent", listed!!.agent)
            assertTrue("the drawer lists the new shell tab", vm.sessions(includeShells = true).any { it.pane.id == "w2:p2" })
            assertFalse("a probe tab stays out of the drawer", vm.sessions(includeShells = true).any { it.pane.id == "w2:p3" })
            assertFalse("agent-only callers still get agents only", vm.sessions().any { it.pane.id == "w2:p2" })
            rule.onNodeWithText("hc-setup-labbox", substring = true).assertExists()
            rule.onNodeWithText("probe-fixture", substring = true).assertDoesNotExist()
        } finally {
            vm.clearForTest()
        }
    }
}
