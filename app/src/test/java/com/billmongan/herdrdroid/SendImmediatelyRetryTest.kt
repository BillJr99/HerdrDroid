package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * Regression: one tap on Send immediately ([AppViewModel.sendQueuedNow], the queued row's button and
 * long-press entry) on an ordinary queued message must be enough for the app to retry it by itself,
 * both when the block is a temporary busy (an agent that takes no input while it works, so the tap
 * leaves the row queued with [com.billmongan.herdrdroid.herdr.sendNowWaitText]) and when the block is
 * the link being down ([AppViewModel.waitsForLink]). In both cases the row keeps no tap requirement,
 * the queue's own pass delivers it once when the pane is ready, and the tap never types to a stale
 * occupant nor bypasses a question or a draft.
 *
 * Uses the existing [SendNowVm227Test.Fixture] (a real AppViewModel over a fake computer).
 */
@RunWith(AndroidJUnit4::class)
class SendImmediatelyRetryTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun fixture(agent: String, frame: String, test: SendNowVm227Test.Fixture.() -> Unit) {
        val f = SendNowVm227Test.Fixture(agent, frame)
        try { f.test() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val claudeIdle =
        checkNotNull(SendNowVm227Test::class.java.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt"))
            .readText().trimEnd()
    private val claudeQuestion =
        checkNotNull(SendNowVm227Test::class.java.getResource("/captures/claude-2214-composer/question.txt"))
            .readText().trimEnd()

    /** An empty pi composer (the capture the pi draft tests use), so an idle pi takes the message. */
    private val piEmpty =
        checkNotNull(SendNowVm227Test::class.java.getResource("/screens/pi/live-2026-11-30-empty/empty.ansi"))
            .readText()

    /** The idle screen with a draft typed in Claude's box (as [SendNowVm227Test.drafted]). */
    private fun drafted(screen: String) = com.billmongan.herdrdroid.herdr.stripAnsi(screen).lines()
        .joinToString("\n") { if (it.trimStart().startsWith("❯")) "❯ half a thought" else it }

    // ---- The link block: one tap, then it goes by itself once connected -----------------------

    /**
     * A tap that meets the link down is not a refusal: the row is left quiet and not waiting for a
     * tap, so the queue's own pass sends it once when the link is back, and only once.
     */
    @Test fun oneTapWithNoLinkLeavesTheRowQuietAndItGoesOnceConnected() = fixture("claude", claudeIdle) {
        status(Status.IDLE)
        shown()
        val q = queue("after the link")
        state("link", Link.OFFLINE)
        vm.sendQueuedNow(q)
        drain()
        assertTrue("nothing typed without the link: $writes", writes.isEmpty())
        assertNull("the row is not told it failed", vm.queued.single().note)
        assertFalse("the tap leaves it able to go by itself", vm.queued.single().needsTap)

        state("link", Link.CONNECTED)
        drainUntil { vm.queued.isEmpty() }
        assertEquals("delivered once, by the queue's own pass", listOf("prompt:after the link"), writes)
        // No duplicate: further passes and reads type nothing more.
        drain(400)
        assertEquals("no second send", 1, writes.size)
    }

    /** The same tap also clears a stale refusal, so the row does not sit waiting for another tap. */
    @Test fun oneTapWithNoLinkClearsAnOlderRefusalAndItGoesOnceConnected() = fixture("claude", claudeIdle) {
        status(Status.IDLE)
        shown()
        val q = queue("still queued")
        state("queued", vm.queued.map { it.copy(needsTap = true, note = "Not sent: refused. Still queued.") })
        state("link", Link.OFFLINE)
        vm.sendQueuedNow(q)
        drain()
        assertTrue("nothing typed without the link: $writes", writes.isEmpty())
        assertNull(vm.queued.single().note)
        assertFalse("the older refusal no longer holds it", vm.queued.single().needsTap)

        state("link", Link.CONNECTED)
        drainUntil { vm.queued.isEmpty() }
        assertEquals(listOf("prompt:still queued"), writes)
        drain(400)
        assertEquals(1, writes.size)
    }

    // ---- The temporary busy: one tap, then it goes by itself once the agent is ready ----------

    /**
     * An agent that takes no input while it works (pi): the tap types nothing and leaves the row
     * queued with the wait note, not waiting for a tap, so the queue's own pass delivers it once when
     * the pane is idle, and only once.
     */
    @Test fun oneTapWhileTheAgentWorksLeavesTheRowQueuedAndItGoesOnceReady() = fixture("pi", piEmpty) {
        status(Status.WORKING)
        shown()
        val q = queue("when you can")
        vm.sendQueuedNow(q)
        drain(300)
        assertTrue("nothing typed while it works: $writes", writes.isEmpty())
        assertEquals(listOf("when you can"), vm.queued.map { it.text })
        assertFalse("not left waiting for a tap", vm.queued.single().stuck)
        assertTrue("the row says it waits", vm.queued.single().note.orEmpty().contains("when it is ready"))

        status(Status.IDLE)
        drainUntil { vm.queued.isEmpty() }
        assertEquals("delivered once, by the queue's own pass", listOf("prompt:when you can"), writes)
        drain(400)
        assertEquals("no duplicate", 1, writes.size)
    }

    // ---- No forced bypass: the tap still obeys the question and the draft ---------------------

    /**
     * A tap never types into an open question. The row stays queued and, once the question is
     * answered, the queue's own pass delivers it once.
     */
    @Test fun oneTapNeverTypesIntoAQuestionAndItGoesOnceAnswered() = fixture("claude", claudeQuestion) {
        status(Status.NEEDS_YOU)
        shown()
        queue("not into the dialog")
        vm.sendQueuedNow(vm.queued.single())
        drain(300)
        assertTrue("never typed into the dialog: $writes", writes.isEmpty())
        assertEquals(1, vm.queued.size)

        frame = claudeIdle
        status(Status.IDLE)
        shown()
        drainUntil { vm.queued.isEmpty() }
        assertEquals("delivered once, after the question", listOf("prompt:not into the dialog"), writes)
        drain(400)
        assertEquals(1, writes.size)
    }

    /**
     * A tap never types over a draft typed at the computer: the row stays queued.
     * Once the box is empty, the queue delivers it without another tap.
     */
    @Test fun oneTapNeverTypesOverADraftAndSendsOnceTheBoxIsEmpty() = fixture("claude", claudeIdle) {
        status(Status.IDLE)
        frame = drafted(claudeIdle)
        shown()
        queue("not over a draft")
        vm.sendQueuedNow(vm.queued.single())
        drain(300)
        assertTrue("nothing typed over the draft: $writes", writes.isEmpty())
        assertEquals(1, vm.queued.size)
        assertFalse("the row must retry automatically", vm.queued.single().needsTap)

        frame = claudeIdle
        shown()
        drainUntil { vm.queued.isEmpty() }
        assertEquals("delivered once, after the draft cleared", listOf("prompt:not over a draft"), writes)
        drain(400)
        assertEquals(1, writes.size)
    }

    // ---- No stale occupant: the tap sends to the occupant the row was written for -------------

    /**
     * A row queued behind a question is bound to the occupant it was written for. A tap after another
     * session takes the pane types nothing to the replacement: the text comes back to the message box.
     */
    @Test fun oneTapNeverSendsToAReplacementOccupant() = fixture("claude", claudeQuestion) {
        status(Status.NEEDS_YOU)
        shown()
        vm.enqueue("p1", "only for the first session", behindQuestion = true,
            displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        assertNotNull("the row is bound to the first occupant", vm.queued.single().occupant)

        terminal = "replacement"
        status(Status.IDLE)
        vm.sendQueuedNow(vm.queued.single())
        drain(400)
        assertTrue("nothing typed to the replacement: $writes", writes.isEmpty())
        assertTrue("the row left the queue", vm.queued.isEmpty())
        assertEquals("only for the first session", vm.composerDraft("p1"))
    }
}
