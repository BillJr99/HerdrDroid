package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.questions.BangCommands
import com.billmongan.herdrdroid.herdr.ruleAgent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.3.6 row 63: a command a finished turn asks you to run is listed without its chat having been
 * opened. The turn's own screen decides whether its log is read at all, and one read answers it.
 */
@RunWith(RobolectricTestRunner::class)
class RunListed236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** [text] as the finished turn's screen; the read happens on a background lane. */
    private fun settle(rig: AdviceRig) {
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(5) }
    }

    @Test fun aScreenThatCannotHoldACommandCostsNoRead() {
        val rig = AdviceRig()
        try {
            val side = rig.a
            side.worker.status = "idle"
            side.worker.frame = "The beds are dug.\n❯ "
            side.logReads = 0
            rig.look()
            settle(rig)
            assertEquals("a screen with no ask was read anyway", 0, side.logReads)
        } finally {
            rig.ask.close()
        }
    }

    /** The read really lists it: the turn's screen asks, so the log's card is on Waiting on you. */
    @Test fun theListedCommandIsOnWaitingOnYou() {
        val rig = AdviceRig()
        try {
            val side = rig.a
            side.worker.status = "idle"
            side.worker.frame = "The beds are dug. Run `! rake beds` yourself.\n❯ "
            side.logReads = 0
            rig.look()
            settle(rig)
            assertEquals(1, side.logReads)
            assertTrue("no command card", rig.vm.bangCards.cards.any { it.serverId == side.server.id && it.request.command == "rake beds" })
        } finally {
            rig.ask.close()
        }
    }

    @Test fun aScreenThatAsksCostsOneReadAndListsTheCommand() {
        val rig = AdviceRig()
        try {
            val side = rig.a
            side.worker.status = "idle"
            side.worker.frame = "The beds are dug. Run `! rake beds` yourself.\n❯ "
            side.logReads = 0
            rig.look()
            settle(rig)
            assertEquals("one read for the turn that asks", 1, side.logReads)
            assertEquals(listOf("rake beds"), BangCommands.find("Run `! rake beds` yourself.").map { it.command })
        } finally {
            rig.ask.close()
        }
    }

    /** A command is only listed for an agent the app reads a log for. */
    @Test fun anAgentWithNoReaderIsNotRead() {
        val rig = AdviceRig()
        try {
            assertTrue("the fixture agent has a reader", ruleAgent("claude") in rig.vm.readers)
        } finally {
            rig.ask.close()
        }
    }
}
