package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.AskTwoPick
import com.billmongan.herdrdroid.herdr.AskTwoSession
import com.billmongan.herdrdroid.herdr.AskTwoSide
import com.billmongan.herdrdroid.herdr.AskTwoSideState
import com.billmongan.herdrdroid.herdr.askTwoCompareMarker
import com.billmongan.herdrdroid.herdr.askTwoMarker
import com.billmongan.herdrdroid.herdr.withSide
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(sdk = [34])
class AskTwoVm232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "asktwo232", name = "Main", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val made = mutableListOf<AppViewModel>()

    @Before fun plainSeal() { DraftSeal.seal = { it }; DraftSeal.open = { it } }
    @After fun close() { made.forEach { it.clearForTest() } }

    /** What the panes' logs hold. */
    private var log: List<Pair<String, String>> = emptyList()

    /** Every wire command the fake computer was asked to run. */
    private val wire = mutableListOf<String>()

    private inner class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "").also { wire += command }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            wire += command + "\n" + input.decodeToString()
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
        // What each server keeps private, as the page reads it.
        listOf("nope", "other").forEach { v.askTwoPrivacy[it] = TmpProbeResult.Supported(TmpProbe(true, emptyList(), null, emptyList(), privateAgents = emptyList())) }
        return v
    }

    /** An answer counts once two reads in a row gave it. */
    private fun AppViewModel.readTwice(s: AskTwoSession, now: Long) = runBlocking { askTwoPoll(s, now); askTwoPoll(s, now + 10_000) }

    private fun AppViewModel.rowsOf(id: String) = queued.filter { id in it.text }

    private fun ask(v: AppViewModel) = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))!!

    /** The row of [paneId], changed as the queue would. */
    private fun change(v: AppViewModel, paneId: String, how: (AppViewModel.QueuedPrompt) -> AppViewModel.QueuedPrompt) =
        state(v, "queued", v.queued.map { if (it.paneId == paneId) how(it) else it })

    private fun pick(server: String, pane: Pane) = AskTwoPick(server, "Main", pane, null)

    @Test fun blankQuestionOrTheSamePaneTwiceAsksNothing() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val a = pick("asktwo232", pane("p1", "claude"))
        val b = pick("asktwo232", pane("p2", "codex"))
        assertNull(v.askTwoSend("", a, b))
        assertNull(v.askTwoSend("hi", a, a))
        assertTrue(v.askTwoLive.isEmpty())
    }

    @Test fun twoSessionsOfOneAgentUseTheirTabNames() {
        val a = pane("p1", "claude").copy(tabLabel = "garden")
        val b = pane("p2", "claude").copy(tabLabel = "website")
        val session = checkNotNull(vm(a, b).askTwoSend("Which is better?", pick("asktwo232", a), pick("asktwo232", b)))
        assertEquals(listOf("garden", "website"), session.sides.map { it.agentName })
    }

    @Test fun aSessionStartsWithBothSidesWaiting() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val s = v.askTwoSend("Which is better?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        assertEquals(listOf(AskTwoSideState.WAITING, AskTwoSideState.WAITING), session.sides.map { it.state })
        assertEquals(session, v.askTwoLive[session.id])
    }

    @Test fun aSideOnAGoneServerWaitsInTheQueue() {
        val v = vm(pane("p1", "claude"))
        val s = v.askTwoSend("Which is better?", pick("asktwo232", pane("p1", "claude")), pick("nope", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        v.askTwoRefresh(session)
        val cur = v.askTwoLive[session.id] ?: session
        assertEquals(AskTwoSideState.WAITING, cur.sides[1].state)
        assertTrue(cur.sides[1].note.orEmpty(), cur.sides[1].note.orEmpty().startsWith("It goes when you open"))
    }

    @Test fun anAnswerReadAfterTheMarkerShowsAsAnswered() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Codex wins.")
        v.readTwice(session, 20_000)
        val done = v.askTwoLive[session.id] ?: session
        assertEquals("Codex wins.", done.sides[0].answer)
        assertEquals(AskTwoSideState.ANSWERED, done.sides[0].state)
    }

    @Test fun compareSendsBothAnswersToAPickedThird() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "grok"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Use X.")
        v.readTwice(session, 20_000)
        val c = v.askTwoCompare(session, pick("asktwo232", pane("p3", "grok")))
        assertNotNull(c)
        log = listOf("user" to "Both answers.\n\n${askTwoCompareMarker(session.id)}", "text" to "X wins.")
        v.readTwice(session, 40_000)
        val done = v.askTwoLive[session.id] ?: session
        assertEquals("X wins.", done.compare?.answer)
        assertEquals(AskTwoSideState.ANSWERED, done.compare?.state)
    }

    @Test fun keptFiveSealedCloseAndReopen() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoStoreIo = Dispatchers.Unconfined
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        assertEquals(listOf(session.id), runBlocking { v.askTwoKept() }.map { it.id })
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Use X.")
        v.readTwice(session, 20_000)
        // A fresh view model, as after the app restarted, reads the kept pair with its answers.
        val v2 = vm(pane("p1", "claude"), pane("p2", "codex"))
        v2.askTwoStoreIo = Dispatchers.Unconfined
        assertEquals(listOf("Use X."), runBlocking { v2.askTwoKept() }.flatMap { it.sides.mapNotNull { side -> side.answer } }.distinct())
        assertEquals(session.id, runBlocking { v2.askTwoOpen(session.id) }?.id)
        assertEquals(session.id, v2.askTwoLive[session.id]?.id)
        v2.askTwoClose(session.id)
        assertTrue(runBlocking { v2.askTwoKept() }.isEmpty())
        assertNull(v2.askTwoLive[session.id])
    }

    @Test fun aFailedCompareCanBePickedAgain() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "grok"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Use X.")
        v.readTwice(session, 20_000)
        val first = v.askTwoCompare(session, pick("asktwo232", pane("p3", "grok")))
        assertNotNull(first)
        runBlocking { v.askTwoUpdate(session.id) { it.copy(compare = it.compare?.copy(state = AskTwoSideState.FAILED, note = "Not sent.")) } }
        val again = v.askTwoCompare(session, pick("asktwo232", pane("p3", "grok")))
        assertNotNull("a failed compare can be picked again", again)
        assertEquals(AskTwoSideState.WAITING, again!!.state)
    }

    @Test fun historyIsKeptAsState() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoStoreIo = Dispatchers.Unconfined
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        assertEquals(listOf(s!!.id), v.askTwoHistory.value.map { it.id })
    }

    @Test fun aSentSideWhosePaneClosedSaysSoWithNoAskAgain() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        change(v, "p2") { it.copy(leaving = true, sending = true) }
        v.leaveQueue(v.queued.single { it.paneId == "p2" }.id)
        state(v, "panes", listOf(pane("p1", "claude")))
        v.askTwoRefresh(session)
        val cur = v.askTwoLive[session.id] ?: session
        assertEquals("The pane closed before it answered.", cur.sides[1].note)
        v.askTwoAskAgain(session.id, 1)
        assertEquals(AskTwoSideState.SENT, (v.askTwoLive[session.id] ?: session).sides[1].state)
    }

    @Test fun askedQuestionsWaitInTheQueueAndTypeNothing() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        val marker = askTwoMarker(session.id)
        assertEquals(2, v.queued.count { marker in it.text })
        assertTrue("nothing typed itself", wire.none { marker in it })
        val cur = v.askTwoLive[session.id] ?: session
        assertEquals(listOf(AskTwoSideState.WAITING, AskTwoSideState.WAITING), cur.sides.map { it.state })
    }

    @Test fun aQuestionOnScreenHoldsTheRow() {
        val v = vm(pane("p1", "claude", Status.NEEDS_YOU), pane("p2", "codex"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        v.queuePass()
        val marker = askTwoMarker(session.id)
        assertTrue("held for the question", v.queued.any { marker in it.text && it.paneId == "p1" })
        assertTrue("nothing typed", wire.none { marker in it })
    }

    @Test fun aPaneOnTheSecondServerQueuesToo() {
        val v = vm(pane("p1", "claude"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("other", pane("p9", "codex")))
        assertNotNull(s)
        val session = s!!
        val marker = askTwoMarker(session.id)
        assertTrue(v.queued.any { marker in it.text && it.serverId == "other" })
        assertTrue("nothing typed itself", wire.none { marker in it })
    }

    @Test fun aHeldSideOffersItsChat() {
        val v = vm(pane("p1", "claude", Status.NEEDS_YOU), pane("p2", "codex"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        val cur = v.askTwoLive[session.id] ?: session
        assertTrue(v.askTwoHeldFor(cur.sides[0]))
        assertFalse(v.askTwoHeldFor(cur.sides[1]))
    }

    @Test fun aDraftInTheBoxHoldsTheRow() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        state(v, "paneDrafts", setOf("p1"))
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val session = s!!
        val cur = v.askTwoLive[session.id] ?: session
        assertTrue(v.askTwoHeldFor(cur.sides[0]))
    }

    @Test fun keptPairsSurviveALoadInFlight() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val old = AskTwoSession("old", "Old?", 1L, listOf(
            AskTwoSide("asktwo232", "Main", "p1", "claude", AskTwoSideState.ANSWERED, true, null, "Old answer"),
            AskTwoSide("asktwo232", "Main", "p2", "codex", AskTwoSideState.ANSWERED, true, null, "Old too.")))
        v.askTwoStore.put(listOf(old))
        v.askTwoHistoryLoaded = true
        v.askTwoHistory.value = emptyList()
        val s = v.askTwoSend("Which?", pick("asktwo232", pane("p1", "claude")), pick("asktwo232", pane("p2", "codex")))
        assertNotNull(s)
        val kept = runBlocking { v.askTwoKept() }
        assertTrue("a keep during the load must not wipe the stored pair", kept.any { it.id == "old" })
        assertTrue(kept.any { it.id == s!!.id })
    }

    @Test fun oneReadIsNotYetTheAnswer() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val session = ask(v)
        log = listOf("user" to "Which?\n\n${askTwoMarker(session.id)}", "text" to "Let me look.")
        runBlocking { v.askTwoPoll(session, now = 20_000) }
        log = log + ("text" to "Use X.")
        runBlocking { v.askTwoPoll(session, now = 30_000) }
        assertNull(v.askTwoLive[session.id]!!.sides[0].answer)
        runBlocking { v.askTwoPoll(session, now = 40_000) }
        assertEquals("Let me look.\nUse X.", v.askTwoLive[session.id]!!.sides[0].answer)
    }

    @Test fun aDeliveredRowShowsSentAndCannotBeAskedAgain() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val session = ask(v)
        // Sent and gone between two looks of the page.
        change(v, "p1") { it.copy(leaving = true, sending = true) }
        v.leaveQueue(v.queued.single { it.paneId == "p1" }.id)
        v.askTwoRefresh(session)
        val side = v.askTwoLive[session.id]!!.sides[0]
        assertTrue(side.sent)
        assertEquals(AskTwoSideState.SENT, side.state)
        v.askTwoAskAgain(session.id, 0)
        assertEquals("only the other side waits", listOf("p2"), v.rowsOf(session.id).map { it.paneId })
    }

    @Test fun aRowTakenOffIsNotSentAndCanBeAskedAgainOnce() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val session = ask(v)
        v.leaveQueue(v.queued.single { it.paneId == "p1" }.id)
        v.askTwoRefresh(session)
        assertEquals(AskTwoSideState.FAILED, v.askTwoLive[session.id]!!.sides[0].state)
        v.askTwoAskAgain(session.id, 0)
        v.askTwoAskAgain(session.id, 0)
        assertEquals(1, v.rowsOf(session.id).count { it.paneId == "p1" })
    }

    @Test fun aRowThatMayHaveGoneStaysUncertainWhenTakenOff() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val session = ask(v)
        change(v, "p1") { it.copy(mayHaveSent = true) }
        v.leaveQueue(v.queued.single { it.paneId == "p1" }.id)
        v.askTwoRefresh(session)
        assertEquals(AskTwoSideState.UNCERTAIN, v.askTwoLive[session.id]!!.sides[0].state)
        v.askTwoAskAgain(session.id, 0)
        assertEquals(0, v.rowsOf(session.id).count { it.paneId == "p1" })
    }

    @Test fun deletingAPairTakesItsWaitingQuestionsOff() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val session = ask(v)
        v.askTwoClose(session.id)
        assertTrue(v.rowsOf(session.id).isEmpty())
    }

    @Test fun anAgentThatBecamePrivateGetsNothing() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        val probe = { names: List<String>? -> TmpProbeResult.Supported(TmpProbe(true, emptyList(), null, emptyList(), privateAgents = names)) }
        val a = pick("asktwo232", pane("p1", "claude"))
        val b = pick("asktwo232", pane("p2", "codex"))
        for (said in listOf(probe(listOf("codex")), probe(null), TmpProbeResult.Unknown)) {
            v.askTwoPrivacy["asktwo232"] = said
            assertNull(v.askTwoSend("Which?", a, b))
        }
        assertTrue(v.queued.isEmpty())
        assertTrue("the page says why", v.askTwoUnsure())
        v.askTwoPrivacy["asktwo232"] = TmpProbeResult.Unsupported
        assertEquals("a server with no setup file keeps nothing private", 2, v.askTwoPanes().size)
    }

    @Test fun aDeletedServerTakesItsPairsAlong() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoStoreIo = Dispatchers.Unconfined
        ask(v)
        v.askTwoForget("asktwo232")
        assertTrue(v.askTwoLive.isEmpty())
        assertTrue(v.queued.isEmpty())
        assertTrue(runBlocking { v.askTwoKept() }.isEmpty())
    }
}
