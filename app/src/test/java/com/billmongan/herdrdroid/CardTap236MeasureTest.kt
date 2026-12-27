package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 2.3.6, step 1 (the user: "still a lot of latency sending question / approval responses"): measure the tap
 * path before changing it.
 *
 * [CardLatency230Test] already replays every agent's own captured dialog over a made-up server that charges
 * each command a virtual round trip. This test runs the same rig at 40, 150 and 400 ms and writes one line per
 * agent per delay with:
 *  - the real milliseconds from the tap to the keys being sent;
 *  - the number of remote round trips behind that tap;
 *  - the reads, parses and emissions around it, which are the app's own work.
 *
 * The numbers land in build/card-tap-236.txt and in the log, so the before/after table in result-snappy.md is
 * measured rather than asserted from reading. Nothing here asserts a limit: step 3 lowers the ceilings in
 * CardLatency230CountsTest once the change is in.
 */
@RunWith(AndroidJUnit4::class)
class CardTap236MeasureTest {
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

    @Test fun measureTheTapAtThreeRoundTrips() {
        val out = StringBuilder()
        fun line(s: String) { out.appendLine(s); println(s) }
        line("CARD-TAP 2.3.6  tap-to-keys before the change; virtual server round trip, real time is the app's work")
        line("agent rtt | tap real ms | tap round trips | screen reads | parses | emissions | pane switch rt")
        val errors = mutableListOf<String>()
        // One discarded run: the first agent pays class loading and JIT, which is not a card cost.
        CardLatency230Test.LatencyRig("claude", res(captures.getValue("claude")), 40).use { it.run() }
        for ((agent, path) in captures) {
            val frame = res(path)
            for (rtt in listOf(40L, 150L, 400L)) {
                try {
                    val rig = CardLatency230Test.LatencyRig(agent, frame, rtt)
                    val trial = try { rig.run() } finally { rig.close() }
                    line("CARD-TAP $agent $rtt | ${trial.tapRealMs} ms | to keys ${rig.tripsToSend} rt, " +
                        "total ${trial.tapRoundTrips}${if (rig.moveThenConfirms) ", two trips allowed" else ""}, " +
                        "guard=${rig.cardGuardPresent} | " +
                        "${trial.screenRoundTrips} reads | ${trial.screenParses} parses | ${trial.screenEmissions} emit | " +
                        "${trial.switchRoundTrips} switch rt")
                } catch (t: Throwable) {
                    errors += "$agent@$rtt: ${t.javaClass.simpleName}: ${t.message}"
                    line("CARD-TAP $agent $rtt | ERROR ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        }
        File("build/card-tap-236.txt").apply { parentFile.mkdirs() }.writeText(out.toString())
        assertTrue("measurement failed:\n${errors.joinToString("\n")}", errors.isEmpty())
    }

    /**
     * 2.3.6 wanted item 2: the normal case must be at most two round trips to the keys. Until the one-command
     * send lands this fails, which is the point: it is the regression guard for the change, and step 3 moves
     * its ceiling down once the counts are measured.
     */
    @Test fun theNormalAnswerIsTwoRoundTripsOrFewer() {
        val out = StringBuilder()
        val failures = mutableListOf<String>()
        for ((agent, path) in captures) {
            val rig = CardLatency230Test.LatencyRig(agent, res(path), 150)
            val trial = try { rig.run() } finally { rig.close() }
            out.appendLine("TAP-GUARD $agent | ${trial.tapRealMs} ms | to keys ${rig.tripsToSend} rt of ${trial.tapRoundTrips}")
            // What the user waits for is the tap to its last key. A move-then-confirm menu needs two
            // (arrows under one guard, Enter under the next screen's); every other answer needs one.
            val allowed = if (rig.moveThenConfirms) 2 else 1
            if (rig.tripsToSend > allowed) {
<longcat_arg_value>                failures += "$agent: ${rig.tripsToSend} round trips to the keys, allowed $allowed, " +
                    "card guard=${rig.cardGuardPresent}, commands=${rig.commands}"
            }
            // The whole tap counts too, so a quick path cannot hide a second, slower answer behind the
            // tap-to-keys number.
            if (trial.tapRoundTrips > 2) {
                failures += "$agent: ${trial.tapRoundTrips} round trips in the tap, target 2"
            }
        }
        // Printed as well as asserted so the CI log carries the numbers this test measures.
        println(out.toString().trimEnd())
        assertTrue("answers still take more than two round trips:\n" + failures.joinToString("\n"),
            failures.isEmpty())
    }
}
