package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.17 fix round (cheap review L3): while the drawer stays open, the last-activity ages
 * advance on the 15-second tick even when nothing else changes. The view model is real with
 * a fake computer behind it; p1 is stamped by two `refreshPanes` polls, then the drawer is
 * opened and the compose clock is advanced past one tick.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class LastActivityDrawer2217UiTest {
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

    @Test fun agesAdvanceWhileTheDrawerStaysOpen() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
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

            rule.mainClock.autoAdvance = false
            rule.setContent { SessionDrawer(vm) }
            rule.runOnIdle { }
            rule.onNode(textMatches(Regex("\\d+s ago"))).assertExists()
            rule.mainClock.advanceTimeBy(16_000)
            rule.runOnIdle { }
            rule.onNode(textMatches(Regex("(1[5-9]|[2-9][0-9])s ago"))).assertExists()
        } finally {
            vm.clearForTest()
        }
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

    @Test fun reopeningAfterMinutesClosedShowsTheRealAge() {
        val vm = stampedVm()
        try {
            var fakeNow = System.currentTimeMillis()
            // One clock for every composition, as in the app. A lambda written inside setContent is a new
            // one each time, and a new clock refreshes the ages whether or not reopening does.
            val clock = { fakeNow }
            var opening by mutableStateOf(true)
            // Compose hears of a write made here only when the snapshot is applied. Left to a later
            // looper task, that can come after the one frame the test advances, which then draws nothing.
            fun setOpening(value: Boolean) = rule.runOnUiThread {
                opening = value
                Snapshot.sendApplyNotifications()
            }
            rule.mainClock.autoAdvance = false
            rule.setContent { SessionDrawer(vm, opening = opening, clock = clock) }
            rule.runOnIdle { }
            rule.onNode(textMatches(Regex("\\d+s ago"))).assertExists()
            // The drawer closes and two minutes pass; reopening must show the real age,
            // not the age frozen when the drawer was closed. With autoAdvance=false, each
            // state change needs a frame advance to recompose.
            setOpening(false)
            rule.mainClock.advanceTimeByFrame()
            rule.runOnIdle { }
            fakeNow += 120_000
            setOpening(true)
            rule.mainClock.advanceTimeByFrame()
            rule.runOnIdle { }
            rule.onNodeWithText("active 2m ago").assertExists()
        } finally {
            vm.clearForTest()
        }
    }
}
