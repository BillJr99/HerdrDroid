package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.ParameterizedRobolectricTestRunner
import androidx.compose.runtime.snapshots.Snapshot

@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(qualifiers = "w420dp-h1000dp")
class DrawerHammerTest(private val run: String) {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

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

    private fun textMatches(re: Regex) = SemanticsMatcher("text matches $re") { n ->
        n.config.getOrNull(SemanticsProperties.Text)?.any { re.containsMatchIn(it.text) } == true
    }

    /** A view model whose p1 was stamped by a baseline poll plus a status-change poll. */
    private fun stampedVm(): AppViewModel {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "fixture-a", name = "FixtureA", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr")
        val fake = Fake(page(paneJson("p1", "idle")))
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) {
            (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
        }
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        runBlocking { vm.refreshPanes() }
        fake.reply = page(paneJson("p1", "working"))
        runBlocking { vm.refreshPanes() }
        return vm
    }


    private fun texts() = rule.onAllNodes(SemanticsMatcher("any") { it.config.contains(SemanticsProperties.Text) })
        .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text].map { t -> t.text } }

    @Test fun reopen() {
        val (variant, mode, num) = run.split("-")
        val n = num.toInt()
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val busy = if (n % 2 == 1) List(12) { Thread { var x = 0L; while (!stop.get()) x++ }.apply { isDaemon = true; start() } } else emptyList()
        DrawerMut.mode = mode
        val vm = stampedVm()
        try {
            var fakeNow = System.currentTimeMillis()
            var opening by mutableStateOf(true)
            var reads = 0
            val stable: () -> Long = { reads++; fakeNow }
            fun set(v: Boolean) = rule.runOnUiThread { opening = v; if (variant == "new") Snapshot.sendApplyNotifications() }
            rule.mainClock.autoAdvance = false
            if (variant == "new") rule.setContent { SessionDrawer(vm, opening = opening, clock = stable) }
            else rule.setContent { SessionDrawer(vm, opening = opening, clock = { reads++; fakeNow }) }
            rule.runOnIdle { }
            val r0 = reads
            set(false); rule.mainClock.advanceTimeByFrame(); rule.runOnIdle { }
            val r1 = reads
            fakeNow += 120_000
            set(true); rule.mainClock.advanceTimeByFrame(); rule.runOnIdle { }
            val t = texts().filter { "ago" in it }
            val ages = t.map { it.trim() }
            println("DRAWER $run reads=$r0/$r1/$reads ages=$ages")
            // The delivered test ("new") passes on the real app and fails once reopening no longer refreshes
            // the ages. The old test passed even then, because each composition made a new clock.
            val expected = if (variant == "new" && mode != "none") "active 0s ago" else "active 2m ago"
            org.junit.Assert.assertEquals(run, listOf(expected), ages)
        } finally { stop.set(true); DrawerMut.mode = "none"; vm.clearForTest() }
    }
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}") fun data() =
            (listOf("new-remember", "new-both", "old-both").flatMap { v -> (1..20).map { "$v-$it" } } +
                (1..400).map { "new-none-$it" }).map { arrayOf<Any>(it) }
    }
}
