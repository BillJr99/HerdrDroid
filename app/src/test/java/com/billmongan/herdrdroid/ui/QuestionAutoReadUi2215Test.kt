package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.QuestionAutoRead
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.15 (Bill, 2026-12-04: "No need to prompt me to see the entire question or to refresh a question just do it"):
 * the Chat card of a pane whose screen the app couldn't read yet (or whose question is still "Reading it...") reads
 * the pane again by itself (no keys sent), and resolves to the verified, answerable card when a later read succeeds.
 * Refresh question is never the state Bill is left in when an automatic read gets the question.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class QuestionAutoReadUi2215Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "autoread", name = "A", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val question = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd()

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    /** A Claude pane herdr marks blocked; its screen reads fail [failing] times, then show the question. Keys are recorded. */
    private class Pane2(var failing: Int) : Herdr.Commands {
        override val connection: Any? = Any()
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val reads = java.util.concurrent.atomic.AtomicInteger()
        var screen = ""
        private val pane = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.endsWith("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":$pane}}""", "")
            command.contains("'pane' 'read'") -> {
                reads.incrementAndGet()
                if (failing > 0) { failing--; ExecResult(1, "", "fixture: the read timed out") } else ExecResult(0, screen, "")
            }
            command.contains("'agent' 'prompt'") || command.contains("'pane' 'send-text'") ||
                command.contains("'pane' 'send-keys'") || command.contains("'pane' 'run'") -> {
                writes += command
                ExecResult(0, "", "")
            }
            else -> ExecResult(0, "", "")
        }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun open(fake: Pane2): AppViewModel {
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, fake))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", terminalId = "t1")))
                v.openPane("p1")
            }
        }
        vm = v
        // No polling of its own (readScreen does nothing): only the card's automatic reads read the pane.
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        return v
    }

    private fun refreshShown() = rule.onAllNodesWithTag("card-refresh-question").fetchSemanticsNodes().isNotEmpty()
    private fun answerable() = rule.onAllNodesWithText("Green").fetchSemanticsNodes().isNotEmpty()

    @Test fun theCouldntReadCardReadsAgainByItselfAndBecomesTheQuestionWithoutRefresh() {
        val fake = Pane2(failing = 1).apply { screen = question }
        open(fake)
        var refreshSeen = false
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline && !answerable()) {
            rule.mainClock.advanceTimeBy(100); Thread.sleep(5)
            refreshSeen = refreshSeen || refreshShown()
        }
        rule.waitForIdle()
        assertTrue("a later automatic read showed the answerable question (reads=${fake.reads.get()})", answerable())
        assertFalse("Refresh question was never the state shown", refreshSeen || refreshShown())
        assertTrue("no review note on the verified card",
            rule.onAllNodesWithTag("card-review-note").fetchSemanticsNodes().isEmpty())
        assertTrue("the app read the pane again by itself: ${fake.reads.get()}", fake.reads.get() >= 2)
        assertTrue("no keys were sent: ${fake.writes}", fake.writes.isEmpty())
    }

    @Test fun aPaneThatNeverReadsEndsInAClearFinalStateWithRefreshAsTheFallback() {
        val fake = Pane2(failing = Int.MAX_VALUE)
        open(fake)
        // Before the first automatic reads have run, nothing asks Bill to refresh.
        rule.mainClock.advanceTimeBy(500); rule.waitForIdle()
        assertFalse("no Refresh before the automatic reads", refreshShown())
        val total = QuestionAutoRead.PAUSES_MS.sum() + 5_000
        var t = 0L
        while (t < total) { rule.mainClock.advanceTimeBy(500); t += 500; Thread.sleep(2) }
        rule.waitForIdle()
        assertTrue("the app read the pane by itself every time: ${fake.reads.get()}", fake.reads.get() >= QuestionAutoRead.PAUSES_MS.size)
        assertTrue("the final state says the app stopped reading by itself",
            rule.onAllNodesWithText("stopped reading by itself", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue("Refresh question is offered as the fallback", refreshShown())
        assertTrue("no keys were sent: ${fake.writes}", fake.writes.isEmpty())
    }
}
