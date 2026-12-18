package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneNews
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.ChatFallback
import com.billmongan.herdrdroid.ui.OLD_ROWS
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.20: what a pane draws from memory before its first live read, and what a key pressed meanwhile does. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class HeldRows2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "held", name = "T", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private lateinit var vm: AppViewModel
    private val pane = Computer()

    @After fun close() { rule.runOnUiThread { vm.clearForTest() } }

    /** One idle pane whose screen can be read only once [open] is completed. */
    private class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        val open = CompletableDeferred<Unit>()
        @Volatile var screen = "row one\nrow two"
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val json = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"codex","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, "{\"result\":{\"panes\":[$json]}}\n@@herdrdroid-tabs@@ 0\n{\"result\":{\"tabs\":[]}}", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            "@@herdrdroid-tabs@@" in command -> bulk(command)
            command.endsWith("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":$json}}""", "")
            "'pane' 'read'" in command -> { open.await(); ExecResult(0, screen, "") }
            "'send-keys'" in command || "'send-text'" in command || "'run'" in command -> { writes += command; ExecResult(0, "", "") }
            else -> ExecResult(1, "", "fixture")
        }
        // The chat log never answers here.
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = kotlinx.coroutines.awaitCancellation()
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun show(terminal: Boolean, rows: List<String> = listOf("row one", "row two")) {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(1)) // the kept rows are that old
        rule.runOnUiThread {
            vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
            field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, pane))
            state("current", server)
            state("link", Link.CONNECTED)
            vm.holdReconnectForTest()
            state("panes", listOf(Pane("p1", "tab", "w1", "codex", Status.IDLE, "", "/fixture", terminalId = "t1", scrollOffset = 0)))
            vm.paneReader.screens.take("held", PaneNews.Screen("p1", "t1", "", "idle", "d", 0, 0, rows, rows.size, null, false, agent = "codex"), 1)
            vm.openPane("p1")
        }
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        if (terminal) {
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Terminal view").performClick()
        }
    }

    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            if (rule.runOnIdle { done() }) return
            rule.mainClock.advanceTimeBy(50); Thread.sleep(10)
        }
        fail("$what: writes=${pane.writes} notice=${vm.sendNoticeFor("p1")} problem=${vm.terminalReadProblem}")
    }

    @Test fun theTerminalDrawsTheKeptRowsMarkedOldUntilTheFirstLiveFrame() {
        show(terminal = true)
        assertEquals(1, count("row two"))
        assertEquals(1, count(OLD_ROWS))
        rule.runOnUiThread {
            vm.rawWorkPanes = vm.panes
            vm.openingPanePreview = AppViewModel.PanePreview("held", field("herdr").get(vm) as Herdr, pane.connection!!, vm.pane("p1")!!, Long.MAX_VALUE, "row two")
            pane.screen = "live now"
            pane.open.complete(Unit)
        }
        until("the live frame") { vm.terminalFrame("p1") != null }
        assertEquals(1, count("live now"))
        assertEquals(0, count("row two"))
        assertEquals(0, count(OLD_ROWS))
        until("the opening preview ends with it") { vm.openingPanePreview == null }
    }

    @Test fun aKeyWaitsForTheLiveScreenAndGoesWhenItIsTheSame() {
        show(terminal = true)
        rule.runOnUiThread { vm.sendKeyOnceLive("p1", "row one\nrow two", "down") }
        repeat(10) { rule.mainClock.advanceTimeBy(50); Thread.sleep(5) }
        assertTrue("nothing goes on a guess: ${pane.writes}", pane.writes.isEmpty())
        rule.runOnUiThread { pane.open.complete(Unit) }
        until("the key goes") { pane.writes.any { "'send-keys'" in it } }
        assertNull(vm.sendNoticeFor("p1"))
    }

    @Test fun aKeyIsHeldBackAndSaidSoWhenTheScreenIsAnother() {
        show(terminal = true)
        rule.runOnUiThread {
            vm.sendKeyOnceLive("p1", "row one\nrow two", "enter")
            pane.screen = "Delete everything?\n1. Yes"
            pane.open.complete(Unit)
        }
        until("the note") { vm.sendNoticeFor("p1") == HELD_KEY_REFUSAL }
        assertTrue("${pane.writes}", pane.writes.isEmpty())
        assertFalse("it must not bring up the raw keys", ChatFallback.isRefusal(HELD_KEY_REFUSAL))
    }

    @Test fun aPlaceScrolledToWhileTheChatLoadsIsTheChatsPlace() {
        show(terminal = false, rows = (1..150).map { "row $it" })
        rule.onRoot().performTouchInput { swipeDown(startY = centerY, endY = centerY + 300f) }
        rule.waitForIdle()
        rule.runOnUiThread {
            state("transcriptItems", (1..80).map { com.billmongan.herdrdroid.transcript.UserItem("u$it", "message $it") })
            vm.transcriptPane = "p1"
            state("transcriptState", TranscriptMode.ON)
        }
        repeat(20) { rule.mainClock.advanceTimeBy(50) }
        rule.waitForIdle()
        val place = vm.viewPlaces.of("held", "p1", vm.pane("p1"))
        rule.runOnIdle {
            assertTrue("scrolled up", place.chat.canScrollForward)
            assertTrue("but not to the start", place.chat.firstVisibleItemIndex > 0)
            assertFalse(place.chatFollow.stick.value)
        }
    }

    @Test fun theChatShowsWhatTheAppHoldsWhileItsLogIsRead() {
        show(terminal = false)
        assertEquals(1, count("Loading the chat"))
        assertEquals(1, count("row two"))
    }
}
