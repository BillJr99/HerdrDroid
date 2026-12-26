package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.herdr.BangCommands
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

    /** [screen] as the finished turn's screen; the log the lookup reads, as the reader prints it. */
    private fun turn(rig: AdviceRig, screen: String, log: String? = null) {
        rig.a.worker.status = "idle"
        rig.a.worker.frame = screen
        rig.a.log = { log }
        rig.a.logReads = 0
        rig.look()
        repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(5) }
    }

    private val asked = "The beds are dug. Run `! rake beds` yourself.\n❯ "

    /** The list a pane is in, as the app reads it: [status] and the same agent each time. */
    private fun panes(rig: AdviceRig, status: String) = rig.a.panes().map { it.copy(status = if (status == "idle") com.billmongan.herdrdroid.herdr.Status.IDLE else com.billmongan.herdrdroid.herdr.Status.WORKING) }

    @Test fun aScreenThatCannotHoldACommandCostsNoRead() {
        adviceRig {
            turn(this, "The beds are dug.\n❯ ")
            assertEquals("a screen with no ask was read anyway", 0, a.logReads)
        }
    }

    @Test fun aScreenThatAsksCostsOneReadAndListsTheCommand() {
        adviceRig {
            turn(this, asked, log("user" to "dig the beds", "text" to asked))
            assertEquals("one read for the turn that asks", 1, a.logReads)
            assertEquals(listOf("rake beds"), BangCommands.find("Run `! rake beds` yourself.").map { it.command })
        }
    }

    /** The read really lists it: the turn's screen asks, so the log's card is on Waiting on you. */
    @Test fun theListedCommandIsOnWaitingOnYou() {
        adviceRig {
            turn(this, asked, log("user" to "dig the beds", "text" to asked))
            assertTrue("no command card", vm.bangCards.cards.any { it.serverId == a.server.id && it.request.command == "rake beds" })
        }
    }

    private fun log(vararg said: Pair<String, String>) = org.json.JSONObject().put("ok", true).put("reset", true)
        .put("cur", org.json.JSONObject().put("off", 1))
        .put("items", org.json.JSONArray(said.mapIndexed { i, (kind, text) ->
            org.json.JSONObject().put("k", "k$i").put("t", kind).put("text", text)
        })).toString()
}
