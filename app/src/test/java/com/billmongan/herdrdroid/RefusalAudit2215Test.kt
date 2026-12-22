package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.DRAFT_NOT_OFFERED
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.RefusalPolicy
import com.billmongan.herdrdroid.herdr.SendAnyway
import com.billmongan.herdrdroid.herdr.SendAnywayAsk
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.harnessChanged
import com.billmongan.herdrdroid.herdr.occupantReading
import com.billmongan.herdrdroid.herdr.otherHarness
import com.billmongan.herdrdroid.herdr.sameHarness
import com.billmongan.herdrdroid.ui.SEND_ANYWAY_REPLACED
import com.billmongan.herdrdroid.ui.SEND_ANYWAY_STALE
import com.billmongan.herdrdroid.ui.sendAnywayTapNote
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 refusal audit (the user, 2026-12-04: "Really make 2.2.15 robust against these silly refusals I hate them").
 * Each converted site: the false-refusal scenario now proceeds, and the real guard still holds with Send anyway.
 * The registry of every refusal message is docs/refusals.md (tools/refusal-registry in CI).
 */
@RunWith(AndroidJUnit4::class)
class RefusalAudit2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    // Robolectric's paused main looper does not move virtual time while a test drains it, so the one re-read's
    // pause is 0 here (delay(0) returns at once); RefusalPolicyTest-style checks below count the pause instead.
    @org.junit.Before fun noPause() { RefusalPolicy.REREAD_MS = 0 }

    @After fun reset() { SendAnyway.dismiss(); RefusalPolicy.REREAD_MS = 400 }

    private fun pane(agent: String?, session: String? = "s1", terminal: String? = "t1", cwd: String = "/fixture", tab: String = "tab") =
        Pane("p1", tab, "w1", agent, Status.WORKING, "", cwd, sessionId = session, terminalId = terminal)

    // ---- the policy helpers ---------------------------------------------------------------------------------

    @Test fun sameHarnessIgnoresSessionFolderTabAndTerminalChurn() {
        val was = pane("claude")
        assertTrue(sameHarness(was, pane("claude", session = "s2")))
        assertTrue(sameHarness(was, pane("claude", cwd = "/fixture/sub")))
        assertTrue(sameHarness(was, pane("claude", tab = "tab2")))
        assertTrue(sameHarness(was, pane("claude", terminal = "t9")))
        assertTrue("OpenCode variants are one harness", sameHarness(pane("opencode"), pane("opencode-work")))
        assertFalse(sameHarness(was, pane("codex")))
        assertFalse(sameHarness(was, null))
        assertFalse(pane("hermes").otherHarness(pane("hermes", session = "new")))
        assertTrue(pane("hermes").otherHarness(pane("claude")))
        assertFalse("nothing to compare: not another harness", (null as Pane?).otherHarness(pane("claude")))
    }

    @Test fun anotherAgentMustShowOnTwoReadsBeforeTheGuardHolds() = runBlocking {
        val reads = ArrayDeque(listOf(pane("codex"), pane("claude", session = "s2")))
        var pauses = 0
        assertNull("the second read shows the same agent: go", harnessChanged(pane("claude"), { pauses++ }) { reads.removeFirst() })
        assertEquals(1, pauses)
        val both = harnessChanged(pane("claude"), {}) { pane("codex") }
        assertEquals(2, both?.size)
        assertTrue(both!!.map(::occupantReading).toString(), both.map(::occupantReading).all { it.endsWith("(codex)") })
        val unread = harnessChanged(pane("claude"), {}) { error("read failed") }
        assertEquals(listOf("the pane could not be read", "the pane could not be read"), unread!!.map(::occupantReading))
        assertNull("a same-agent first read never waits", harnessChanged(pane("claude"), { error("no pause") }) { pane("claude", session = "x") })
    }

    @Test fun rereadOnceRetriesOnlyAnUncertainResultAndOnlyOnce() = runBlocking {
        var calls = 0
        assertEquals("ok", RefusalPolicy.rereadOnce<String>({ it == "refused" }, {}) { calls++; if (calls == 1) "refused" else "ok" })
        assertEquals(2, calls)
        calls = 0
        assertEquals("refused", RefusalPolicy.rereadOnce<String>({ it == "refused" }, {}) { calls++; "refused" })
        assertEquals("one re-read, not a loop", 2, calls)
        calls = 0
        assertEquals("sent", RefusalPolicy.rereadOnce<String>({ it == "refused" }, { error("no pause") }) { calls++; "sent" })
        assertEquals(1, calls)
    }

    @Test fun sendAnywayRunsTheActionOnlyOnConfirmAndShowTerminalOpensTheTerminal() {
        var ran = 0
        val first = SendAnywayAsk("p1", "t", listOf("a", "b"), onConfirm = { ran++ })
        SendAnyway.offer(first)
        assertEquals(SendAnyway.Tap.DONE, SendAnyway.showTerminal(first))
        assertEquals(0, ran)
        assertEquals("p1", SendAnyway.terminalFor)
        assertNull(SendAnyway.ask)
        SendAnyway.terminalFor = null
        val second = SendAnywayAsk("p1", "t", listOf("a", "b"), onConfirm = { ran++ })
        SendAnyway.offer(second)
        assertEquals(SendAnyway.Tap.DONE, SendAnyway.confirm(second))
        assertEquals(1, ran)
        assertNotEquals(SendAnyway.Tap.DONE, SendAnyway.confirm(second))
        assertEquals("a second confirm does nothing", 1, ran)
    }

    /** Review of 2.2.15: a choice made for one server never acts after a switch or the lock, and is not shown. */
    @Test fun aStaleSendAnywayNeverActs() {
        var ran = 0
        var valid = true
        val a = SendAnywayAsk("p1", "t", listOf("a"), onConfirm = { ran++ }, valid = { valid })
        SendAnyway.offer(a)
        valid = false
        assertEquals("a stale choice reports itself (the dialog toasts), never a dead button", SendAnyway.Tap.STALE, SendAnyway.confirm(a))
        assertEquals(SEND_ANYWAY_STALE, sendAnywayTapNote(SendAnyway.Tap.STALE))
        assertEquals(0, ran)
        val b = SendAnywayAsk("p1", "t", listOf("a"), onConfirm = { ran++ }, valid = { false })
        SendAnyway.offer(b)
        assertEquals(SendAnyway.Tap.STALE, SendAnyway.showTerminal(b))
        assertNull("no terminal opened for another server's pane", SendAnyway.terminalFor)
    }

    /**
     * Final review of 2.2.15 (codex finding 1): the dialog drew pane A's request; before it redrew, another offer
     * replaced it with pane B's. A tap on A's buttons never runs or opens B, says so, and leaves B's dialog up.
     */
    @Test fun aTapOnAReplacedRequestNeverActsOnTheNewOne() {
        var ranA = 0
        var ranB = 0
        val a = SendAnywayAsk("pA", "Send to A?", listOf("a"), onConfirm = { ranA++ })
        val b = SendAnywayAsk("pB", "Send to B?", listOf("b"), onConfirm = { ranB++ })
        SendAnyway.offer(a)
        SendAnyway.offer(b)
        assertEquals(SendAnyway.Tap.REPLACED, SendAnyway.confirm(a))
        assertEquals(SEND_ANYWAY_REPLACED, sendAnywayTapNote(SendAnyway.Tap.REPLACED))
        assertEquals(0, ranA)
        assertEquals("B's action never runs from A's button", 0, ranB)
        assertSame("B's dialog stays up", b, SendAnyway.ask)
        assertEquals(SendAnyway.Tap.REPLACED, SendAnyway.showTerminal(a))
        assertNull("A's Show terminal opens nothing, least of all B's pane", SendAnyway.terminalFor)
        assertSame(b, SendAnyway.ask)
        SendAnyway.dismiss(a)
        assertSame("A's Cancel does not close B", b, SendAnyway.ask)
        // Two requests that read alike are still two requests: identity, not equality.
        val lookalike = b.copy()
        assertEquals(b, lookalike)
        assertEquals(SendAnyway.Tap.REPLACED, SendAnyway.confirm(lookalike))
        assertEquals(0, ranB)
        // B's own button acts on B.
        assertEquals(SendAnyway.Tap.DONE, SendAnyway.confirm(b))
        assertEquals(1, ranB)
        assertNull(SendAnyway.ask)
    }

    @Test fun aQueuedMessageForAnotherAgentOffersSendAnywayWithBothReadings() {
        var sent = 0
        com.billmongan.herdrdroid.herdr.offerQueuedAnyway(pane("hermes"), pane("claude"), { true }) { sent++ }
        val ask = checkNotNull(SendAnyway.ask)
        assertEquals(listOf("Queued for: hermes (hermes)", "In the pane now: claude (claude)").size, ask.readings.size)
        assertTrue(ask.readings.toString(), "hermes" in ask.readings[0] && "claude" in ask.readings[1])
        assertEquals(0, sent)
        SendAnyway.confirm(ask)
        assertEquals(1, sent)
    }

    // ---- the view model sites ---------------------------------------------------------------------------------

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** R003: Stop refused "that pane holds something else now" when Claude's session id moved (a /clear). */
    @Test fun stopGoesWhenOnlyTheSessionMoved() = fixture("claude", "working on it") {
        status(Status.WORKING, sessionId = "s1")
        val shown = checkNotNull(vm.pane("p1"))
        status(Status.WORKING, sessionId = "s2")
        vm.stopPane(shown)
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("esc"), sent)
        assertNull(SendAnyway.ask)
    }

    /** A-guard (2) still holds for Stop: another agent on both reads, nothing typed; Stop anyway sends it. */
    @Test fun stopToAnotherAgentAsksAndStopAnywaySends() = fixture("claude", "working on it") {
        status(Status.WORKING)
        val shown = checkNotNull(vm.pane("p1"))
        liveAgent = "grok"
        vm.stopPane(shown)
        drainUntil { SendAnyway.ask != null }
        assertTrue(sent.isEmpty())
        val ask = checkNotNull(SendAnyway.ask)
        assertEquals("Stop anyway", ask.confirmLabel)
        assertEquals(2, ask.readings.size)
        assertTrue(ask.readings.toString(), ask.readings.all { "grok" in it })
        SendAnyway.confirm(ask)
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("esc"), sent)
    }

    /** R123 (silent drop): a Clear draft tap on a draft the card no longer offers says why (Send checks for itself, 2.2.32). */
    @Test fun aDraftTapThatCannotActSaysSo() = fixture("claude", "working on it") {
        status(Status.IDLE)
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.clearPaneDraftImpl(AppViewModel.PaneDraftShown(target, "half typed", actionable = false, clearable = false))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(DRAFT_NOT_OFFERED, vm.notice)
        assertTrue(sent.isEmpty())
    }

    /** R182 (silent drop): a queued row whose pane is gone says so instead of doing nothing. */
    @Test fun aQueuedSendToAPaneThatIsGoneSaysSo() = fixture("claude", "working on it") {
        status(Status.WORKING)
        assertTrue(vm.enqueue("p1", "later"))
        val row = vm.queued.single()
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }.get(vm)
            as androidx.compose.runtime.MutableState<Any?>).value = emptyList<Pane>()
        vm.sendQueuedImmediately(row)
        assertNotNull(vm.notice)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("isn't open"))
    }
}
