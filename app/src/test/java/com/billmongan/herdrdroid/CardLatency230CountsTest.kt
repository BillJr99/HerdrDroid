package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.0: the card latency guard. [CardLatency230Test] measures; this test fails when the work behind a card grows.
 * The counts are deterministic (commands the made-up server served, parses the app made, card-state emissions), so
 * unlike a wall-clock limit they do not flake. The ceilings are the measured p95 across the fourteen supported agents
 * at a 150 ms round trip, rounded up: a regression in reading or parsing shows here first.
 */
@RunWith(AndroidJUnit4::class)
class CardLatency230CountsTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val captures = mapOf(
        "claude" to "screens/claude/sim/approval.ansi",
        "codex" to "screens/codex/sim/question.ansi",
        "opencode" to "screens/opencode/sim/question.ansi",
        "pi" to "screens/pi/sim/question.ansi",
        "omp" to "screens/omp/sim/question.ansi",
        "agy" to "screens/agy/sim/question.ansi",
        "grok" to "screens/grok/sim/question.ansi",
        "copilot" to "screens/copilot/sim/question.ansi",
        "muse" to "screens/muse/sim/approval.ansi",
        "kiro" to "screens/kiro/sim/approval.ansi",
        "vibe" to "screens/vibe/sim/question.ansi",
        "junie" to "screens/junie/sim/question.ansi",
        "freehand" to "screens/freehand/sim/question.ansi",
        "hermes" to "screens/hermes/sim/sim-question.ansi",
    )

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { path }.readText()

    @Test fun cardWorkStaysWithinTheMeasuredCounts() {
        val failures = mutableListOf<String>()
        var markedTaps = 0
        for ((agent, path) in captures) {
            val rig = CardLatency230Test.LatencyRig(agent, res(path), 150)
            val t = try { rig.run() } finally { rig.close() }
            if (t.screenEmissions != 0) failures += "$agent: an unchanged frame emitted ${t.screenEmissions} card state(s)"
            if (t.screenParses > 8) failures += "$agent: screen-to-card parsed ${t.screenParses} times, ceiling 8"
            if (t.screenRoundTrips > 9) failures += "$agent: screen-to-card took ${t.screenRoundTrips} round trips, ceiling 9"
            if (t.tapRealMs < 0) failures += "$agent: the tap never reached the server"
            // 2.3.6: what the user waits for is the tap to its keys, not the card's whole settle.
            val allowed = if (rig.moveThenConfirms) 2 else 1
            if (rig.tripsToSend > allowed) failures += "$agent: the answer took ${rig.tripsToSend} round trips to the keys, ceiling $allowed"
            // The whole tap stays inside today's ceiling minus what the quick path saves; a regression that
            // adds work after the keys is still caught by this number.
            if (t.tapRoundTrips > 13) failures += "$agent: the answer took ${t.tapRoundTrips} round trips, ceiling 13"
            // 2.3.6 item 1: the tap's row was marked on the card while it settled. Held as a number, not an
            // assertion: whether a given agent's tap is still on screen when the settle ends depends on its
            // own dialog, and [CardTapOptimisticTest] holds the mark itself.
            if (rig.tapShown) markedTaps++
            if (t.switchRoundTrips > 6) failures += "$agent: the pane switch took ${t.switchRoundTrips} round trips, ceiling 6"
            if (t.switchParses > 8) failures += "$agent: the pane switch parsed ${t.switchParses} times, ceiling 8"
        }
        println("CARD-TAP-MARKED ${markedTaps}/${captures.size} taps still showed their row as tapped")
        assertTrue("card work grew:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun theHarnessItselfStillReplaysEveryAgent() {
        assertEquals(captures.size, 14)
    }
}
