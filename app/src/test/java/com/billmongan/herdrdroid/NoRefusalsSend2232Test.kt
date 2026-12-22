package com.billmongan.herdrdroid

import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardChanged
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** 2.2.32: a tap on Send is consent until you cancel it, so what passes by itself is waited out and never refused. */
@RunWith(AndroidJUnit4::class)
class NoRefusalsSend2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun text(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText().replace("\r", "")
    private val working = text("/screens/claude/derived-2.1.330-shells/working-3-shells.ansi")
    private val idle = working.replace("esc to interrupt", "")
    private val question = text("/captures/claude-2214-composer/question.txt").trimEnd()

    private fun fixture(agent: String = "claude", frame: String = idle, status: Status = Status.IDLE, test: SendNowVm227Test.Fixture.() -> Unit) {
        val f = SendNowVm227Test.Fixture(agent, frame)
        val wait = typingWaitMs
        val window = heldWindowMs
        try { f.status(status); f.test() } finally {
            typingWaitMs = wait
            heldWindowMs = window
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SendNowVm227Test.Fixture.seconds(n: Int, done: () -> Boolean = { false }) {
        repeat(n) {
            if (done()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            Thread.sleep(10)
        }
    }

    private fun SendNowVm227Test.Fixture.unconfirmed(text: String): AppViewModel.PendingSend {
        val row = AppViewModel.PendingSend(1, "p1", text, System.currentTimeMillis(), 0,
            undelivered = true, serverId = "fixture", recipient = vm.pane("p1"))
        state("pendingSends", listOf(row))
        return row
    }

    @Test fun onlyAProvenFailureBeforeTypingIsTriedAgain() {
        assertNotNull(notTypedHold(HerdrError("busy", NO_CHANNEL)))
        assertNotNull(notTypedHold(CardChanged()))
        assertNotNull(notTypedHold(CardCheckFailed()))
        assertNull(notTypedHold(HerdrError("write lost", 1)))
        assertNull(notTypedHold(com.billmongan.herdrdroid.herdr.DeliveryUncertain("the link dropped")))
        assertNull(notTypedHold(IllegalStateException("anything else")))
    }

    @Test fun triesGetFurtherApartUpToTwoMinutes() {
        assertEquals(listOf(15_000L, 30_000L, 120_000L, 120_000L), listOf(1, 2, 8, 50).map(::queueRetryMs))
    }

    @Test fun aHeldMessageOutlastsEveryWindowAndGoesOnce() = fixture(frame = question, status = Status.NEEDS_YOU) {
        heldWindowMs = 20
        vm.sendMessage(checkNotNull(vm.pane("p1")), "after the answer")
        seconds(120)
        assertTrue("never into an open question: $writes", writes.isEmpty())
        val row = vm.pendingSends.single()
        assertTrue("it still waits", row.waiting && !row.undelivered)
        frame = idle
        status(Status.IDLE)
        seconds(60) { writes.isNotEmpty() }
        seconds(20)
        assertEquals(listOf("prompt:after the answer"), writes)
    }

    @Test fun aHeldMessageWaitsForTheUnlock() = fixture(frame = question, status = Status.NEEDS_YOU) {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "after the unlock")
        seconds(5)
        state("locked", true)
        frame = idle
        status(Status.IDLE)
        seconds(300)
        assertTrue("nothing goes while locked: $writes", writes.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
        state("locked", false)
        seconds(60) { writes.isNotEmpty() }
        seconds(20)
        assertEquals(listOf("prompt:after the unlock"), writes)
    }

    @Test fun aLockDuringTheLastReadStopsTheMessage() = fixture(frame = question, status = Status.NEEDS_YOU) {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "not behind the lock")
        seconds(5)
        frame = idle
        duringRead = { state("locked", true) }
        status(Status.IDLE)
        seconds(60)
        assertNull("the read came", duringRead)
        assertTrue("$writes", writes.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
    }

    @Test fun aHeldMessageWaitsWhileOnlyTheKeptLinkIsOpen() = fixture(frame = question, status = Status.NEEDS_YOU) {
        val before = vm.keepConnected
        vm.changeKeepConnected(true)
        try {
            vm.sendMessage(checkNotNull(vm.pane("p1")), "when I am back")
            seconds(5)
            state("foreground", false)
            assertTrue(vm.keptQuiet)
            frame = idle
            status(Status.IDLE)
            seconds(300)
            assertTrue("nothing goes while away: $writes", writes.isEmpty())
            state("foreground", true)
            state("locked", false)      // the app lock may have come on meanwhile: you unlock
            seconds(10)                 // coming back asks the kept link for an answer, which this link never gives
            state("link", Link.CONNECTED)
            vm.viewModelScope.launch { vm.flushQueue() }
            seconds(60) { writes.isNotEmpty() }
            seconds(20)
            assertEquals("locked=${vm.locked} quiet=${vm.keptQuiet} link=${vm.link} pane=${vm.pane("p1")?.status} ${vm.pendingSends}", listOf("prompt:when I am back"), writes)
        } finally { vm.changeKeepConnected(before) }
    }

    @Test fun aHeldMessageNeverReachesANewSessionOfTheSameAgent() = fixture(frame = question, status = Status.NEEDS_YOU) {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "for the old session")
        seconds(5)
        terminal = "restarted"
        frame = idle
        status(Status.IDLE)
        seconds(60)
        assertTrue("$writes", writes.isEmpty())
        assertTrue("back in the message box", vm.pendingSends.isEmpty())
    }

    private fun SendNowVm227Test.Fixture.tappedOffline(text: String) {
        state("link", Link.OFFLINE)
        vm.sendMessage(checkNotNull(vm.pane("p1")), text)
        drain()
        assertTrue(vm.pendingSends.single().awaitingLink)
        assertTrue(writes.isEmpty())
    }

    private fun flush(vm: AppViewModel) = vm.viewModelScope.launch { vm.flushQueue() }

    @Test fun aMessageTappedOfflineWaitsForTheUnlockToo() = fixture {
        tappedOffline("typed on the train")
        state("locked", true)
        state("link", Link.CONNECTED)
        flush(vm)
        seconds(60)
        assertTrue("nothing goes behind the lock: $writes", writes.isEmpty())
        assertEquals(1, vm.queuedCount)
        state("locked", false)
        flush(vm)
        seconds(60) { writes.isNotEmpty() }
        seconds(20)
        assertEquals(listOf("prompt:typed on the train"), writes)
    }

    @Test fun aMessageTappedOfflineNeverReachesANewSession() = fixture {
        tappedOffline("for the old session")
        // The app still has the old list when the link comes back; the computer already runs another session.
        vm.linkTo(Link.CONNECTED, "test")
        flush(vm)
        seconds(5)
        assertTrue("not on the old list: $writes", writes.isEmpty())
        terminal = "restarted"
        status(Status.IDLE)
        seconds(60)
        assertTrue("$writes", writes.isEmpty())
        assertTrue("back in the message box", vm.pendingSends.isEmpty())
    }

    @Test fun yourOwnClearDoesNotSendTheNextMessageBack() = fixture {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "/clear")
        drainUntil { writes.isNotEmpty() }
        frame = question
        status(Status.NEEDS_YOU)
        vm.sendMessage(checkNotNull(vm.pane("p1")), "and now this")
        seconds(5)
        terminal = "after the clear"
        frame = idle
        status(Status.IDLE)
        seconds(60) { writes.size > 1 }
        assertEquals(listOf("prompt:/clear", "prompt:and now this"), writes)
    }

    @Test fun aPaneMissingForAMomentKeepsTheMessage() = fixture(frame = question, status = Status.NEEDS_YOU) {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "short gap")
        drain()
        state("panes", emptyList<Any>())
        seconds(20)
        assertTrue(vm.pendingSends.single().waiting)
        frame = idle
        status(Status.IDLE)
        seconds(60) { writes.isNotEmpty() }
        assertEquals(listOf("prompt:short gap"), writes)
    }

    @Test fun aQueuedMessageThatDidNotGoIsTriedAgainAndSaysWhyOnlyLater() = fixture {
        failSends = true
        vm.sendQueuedNow(queue("try me again"))
        drainUntil { vm.queued.single().tries == 1 }
        assertFalse(vm.queued.single().needsTap)
        assertNull("quiet at first", vm.queued.single().note)
        seconds(400) { vm.queued.single().note != null }
        assertTrue(vm.queued.single().note.orEmpty(), vm.queued.single().note.orEmpty().startsWith("Waiting to send: "))
        failSends = false
        seconds(200) { vm.queued.isEmpty() }
        seconds(20)
        assertEquals(listOf("prompt:try me again"), writes)
    }

    @Test fun aWriteThatMayHaveArrivedIsNeverRepeated() = fixture {
        promptExit = -2
        vm.sendMessage(checkNotNull(vm.pane("p1")), "maybe there")
        drain()
        promptExit = 0
        seconds(200)
        assertEquals(1, writes.size)
    }

    @Test fun sendAgainWaitsForAnOpenQuestionThenGoesOnce() = fixture(frame = question, status = Status.NEEDS_YOU) {
        val row = unconfirmed("again please")
        vm.askPendingResend(row.id)
        vm.confirmResend()
        seconds(10)
        assertTrue("never into the question: $writes", writes.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
        frame = idle
        status(Status.IDLE)
        seconds(60) { writes.isNotEmpty() }
        seconds(10)
        assertEquals(listOf("prompt:again please"), writes)
    }

    @Test fun sendAgainThatWaitsNeverReachesAnotherAgent() = fixture(frame = question, status = Status.NEEDS_YOU) {
        val row = unconfirmed("only for the first one")
        vm.askPendingResend(row.id)
        vm.confirmResend()
        seconds(5)
        terminal = "replacement"
        frame = idle
        status(Status.IDLE)
        seconds(60)
        assertTrue("$writes", writes.isEmpty())
    }

    @Test fun sendAgainWithoutALinkGoesAfterTheReconnect() = fixture {
        val row = unconfirmed("after the link")
        state("link", Link.OFFLINE)
        vm.forceSendPending(row.id)
        assertEquals("it asks first, as it may have arrived", row.id, vm.pendingResend?.id)
        vm.confirmResend()
        seconds(5)
        assertTrue(writes.isEmpty())
        connection = Any()
        state("link", Link.CONNECTED)
        seconds(60) { writes.isNotEmpty() }
        assertEquals(listOf("prompt:after the link"), writes)
    }

    @Test fun aConfirmedCodexSteerSurvivesAReconnect() {
        val busy = checkNotNull(javaClass.getResource("/screens/codex/live-2026-11-26-busy/empty.ansi")).readText()
        fixture("codex", busy, Status.WORKING) {
            vm.sendQueuedNow(queue("steer me"))
            assertNotNull(vm.sendNowConfirm)
            connection = Any()
            vm.confirmSendNow()
            drainUntil { vm.queued.isEmpty() }
            assertEquals(listOf("submit:steer me"), writes)
        }
    }
}
