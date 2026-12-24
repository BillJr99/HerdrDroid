package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.AskTwoPick
import com.billmongan.herdrdroid.herdr.AskTwoSideState
import com.billmongan.herdrdroid.herdr.askTwoMarker
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** hd232-ask-two step 2 through the view model with a fake server: gating, states, and send refusals. The wire itself reuses sendBound, covered by its own suites. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [30])
class AskTwoVm232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "asktwo232", name = "Main", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val made = mutableListOf<AppViewModel>()

    @Before fun plainSeal() { DraftSeal.seal = { it }; DraftSeal.open = { it } }
    @After fun close() { made.forEach { it.clearForTest() } }

    /** What the panes' logs hold. */
    private var log: List<Pair<String, String>> = emptyListOf()

    private inner class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("\"pane\"" !in command) return ExecResult(0, "", "")
            val items = JSONArray(log.mapIndexed { i, (kind, text) -> JSONObject().put("k", "i$i").put("t", kind).put("text", text) })
            return ExecResult(0, JSONObject().put("ok", true).put("cur", JSONObject()).put("items", items).toString(), "")
        }
    }

    private fun pane(id: String, agent: String, status: Status = Status.IDLE) =
        Pane(id, "tab-$id", "w1", agent, status, "", "/work", terminalId = "t-$id", scrollOffset = 0)

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(v) as MutableState<Any?>).value = value
    }

    private fun vm(vararg panes: Pane, private: List<String>? = emptyList()): AppViewModel {
        val v = AppViewModel(app)
        made += v
        v.holdReconnectForTest()
        AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
            .set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, Computer()))
        state(v, "current", server)
        state(v, "link", Link.CONNECTED)
        state(v, "panes", panes.toList())
        state(v, "tmpProbeServerId", server.id)
        state(v, "tmpProbeResult", TmpProbeResult.Supported(TmpProbe(true, emptyList(), null, emptyList(), privateAgents = private)))
        return v
    }

    private fun pick(server: String, pane: Pane) = AskTwoPick(server, "Main", pane, null)

    @Test fun blankQuestionOrTheSamePaneTwiceAsksNothing() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val a = pick("asktwo232", pane("p1", "claude"))
        val b = pick("asktwo232", pane("p2", "codex"))
        assertNull(v.askTwoSend("", a, b))
        assertNull(v.askTwoSend("hi", a, a))
        assertTrue(v.askTwoLive.isEmpty())
    }

    @Test fun aSessionStartsWithBothSidesWaiting() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val s = v.askTwoSend("Which is better?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        val session = assertNotNull(s)
        assertEquals(listOf(AskTwoSideState.WAITING, AskTwoSideState.WAITING), session.sides.map { it.state })
        assertEquals(session, v.askTwoLive[session.id])
    }

    @Test fun aSideOnAGoneServerCouldNotBeSent() {
        val v = vm(pane("p1", "claude"))
        val s = v.askTwoSend("Which is better?", pick("asktwo232", pane("p1", "claude")), pick("nope", pane("p2", "codex")))
        val session = assertNotNull(s)
        runBlocking { v.askTwoSendSide(session, session.sides[1], "Which is better?\n\n" + askTwoMarker(session.id)) }
        val done = v.askTwoLive[session.id] ?: session
        assertEquals(AskTwoSideState.FAILED, done.sides[1].state)
        assertEquals("not connected", done.sides[1].note)
    }

    @Test fun anAnswerReadAfterTheMarkerShowsAsAnswered() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        val session = assertNotNull(s)
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Codex wins.")
        runBlocking { v.askTwoPoll(session, now = 20_000) }
        val done = v.askTwoLive[session.id] ?: session
        assertEquals("Codex wins.", done.sides[0].answer)
        assertEquals(AskTwoSideState.ANSWERED, done.sides[0].state)
    }

    @Test fun compareSendsBothAnswersToAPickedThird() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "grok"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        val session = assertNotNull(s)
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Use X.")
        runBlocking { v.askTwoPoll(session, now = 20_000) }
        val c = v.askTwoCompare(session, pick("asktwo232", pane("p3", "grok")))
        assertNotNull(c)
        log = listOf("user" to "Both answers.\n\n${askTwoCompareMarker(session.id)}", "text" to "X wins.")
        runBlocking { v.askTwoPoll(session, now = 40_000) }
        val done = v.askTwoLive[session.id] ?: session
        assertEquals("X wins.", done.compare?.answer)
        assertEquals(AskTwoSideState.ANSWERED, done.compare?.state)
    }

    @Test fun keptFiveSealedCloseAndReopen() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        val session = assertNotNull(s)
        assertEquals(listOf(session.id), v.askTwoKept().map { it.id })
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Use X.")
        runBlocking { v.askTwoPoll(session, now = 20_000) }
        // A fresh view model, as after the app restarted, reads the kept pair with its answers.
        val v2 = vm(pane("p1", "claude"), pane("p2", "codex"))
        assertEquals(listOf("Use X."), v2.askTwoKept().flatMap { it.sides.mapNotNull { side -> side.answer } }.distinct())
        assertEquals(session.id, v2.askTwoOpen(session.id)?.id)
        assertEquals(session.id, v2.askTwoLive[session.id]?.id)
        v2.askTwoClose(session.id)
        assertTrue(v2.askTwoKept().isEmpty())
        assertNull(v2.askTwoLive[session.id])
    }

    @Test fun aSideOnADroppedServerKeepsItsStateWithANotConnectedLine() {
        val v = vm(pane("p1", "claude"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("nope", pane("p2", "codex")))
        val session = assertNotNull(s)
        v.askTwoRefresh(session)
        val kept = v.askTwoLive[session.id] ?: session
        assertEquals("state is kept, not failed", AskTwoSideState.WAITING, kept.sides[1].state)
        assertEquals("Not connected", kept.sides[1].note)
    }

    @Test fun aFailedCompareCanBePickedAgain() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "grok"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        val session = assertNotNull(s)
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Use X.")
        runBlocking { v.askTwoPoll(session, now = 20_000) }
        val first = v.askTwoCompare(session, pick("asktwo232", pane("p3", "grok")))
        assertNotNull(first)
        runBlocking { v.askTwoChange(session.id) { it.copy(compare = it.compare?.copy(state = AskTwoSideState.FAILED, note = "Not sent.")) } }
        val again = v.askTwoCompare(session, pick("asktwo232", pane("p3", "grok")))
        assertNotNull("a failed compare can be picked again", again)
        assertEquals(AskTwoSideState.WAITING, again.state)
    }

    @Test fun historyIsKeptAsState() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoStoreIo = Dispatchers.Unconfined
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertEquals(listOf(assertNotNull(s).id), v.askTwoHistory.value.map { it.id })
    }

    @Test fun refreshFollowsWhatEachPaneDoesNow() {
        val v = vm(pane("p1", "claude", Status.WORKING), pane("p2", "codex", Status.NEEDS_YOU))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        val session = assertNotNull(s)
        v.askTwoRefresh(session)
        val first = v.askTwoLive[session.id] ?: session
        assertEquals(AskTwoSideState.ANSWERING, first.sides[0].state)
        assertEquals(AskTwoSideState.STOPPED, first.sides[1].state)
        state(v, "panes", listOf(pane("p1", "claude", Status.WORKING)))
        v.askTwoRefresh(session)
        val gone = v.askTwoLive[session.id] ?: session
        assertEquals(AskTwoSideState.FAILED, gone.sides[1].state)
        assertEquals("that pane is gone", gone.sides[1].note)
    }
}
