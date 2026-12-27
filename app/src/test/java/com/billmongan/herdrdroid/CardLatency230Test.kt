package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardPrimaryChoice
import com.billmongan.herdrdroid.herdr.grantsStandingPermission
import com.billmongan.herdrdroid.herdr.movesThenConfirms
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * 2.3.0 (the user, 2026-12-23: "test pane card rendering extensively to make it perfect and seamless and low
 * latency"): the card latency harness. Every supported agent's own captured dialog is replayed through the real
 * [AppViewModel] over [LatencyRig], a made-up server that answers at once and charges each command a virtual
 * round trip of 40, 150 or 400 ms. The server delay is virtual (no time is slept); the only real time measured is
 * the app's own work, which is the parse and the state machine around it.
 *
 * For each agent and each round trip it records:
 *  - screen-to-card: the reads from the first frame arriving to the card being ready, and the real time they took;
 *  - tap-to-keys: the answer's guarded read and write, real time and round trips;
 *  - switch-to-card: opening another pane and reading its card, real time and round trips;
 *  - counts: parses (new [PromptMemo] keys), state emissions (changes of the pane's [com.billmongan.herdrdroid.herdr.CardDecision])
 *    and remote round trips (commands the rig served).
 *
 * The numbers are printed and written to build/card-latency-230.txt. No wall-clock limit is asserted: the counts are
 * the regression guard (CardLatency230CountsTest), not the time.
 */
@RunWith(AndroidJUnit4::class)
class CardLatency230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /** One captured dialog per supported agent, from the screen corpus. Hermes is a simulation, never a live pane. */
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

    private fun p50(ns: List<Long>) = ns.sorted().let { it[it.size / 2] }
    private fun p95(ns: List<Long>) = ns.sorted().let { it[Math.min(it.size - 1, (it.size * 95) / 100)] }

    @Test fun measureEveryAgentAtThreeRoundTrips() {
        val out = StringBuilder()
        fun line(s: String) { out.appendLine(s); println(s) }
        line("CARD-LATENCY 2.3.0  (virtual server round trip; real time is the app's own work)")
        line("agent rtt | screen-to-card reads, real ms, round trips, parses, emissions | tap-to-keys real ms, round trips | switch-to-card reads, real ms, round trips, parses")
        val errors = mutableListOf<String>()
        val byRtt = linkedMapOf<Long, MutableList<Trial>>()
        // One discarded run: the first agent pays the class loading and JIT, which is not a card cost.
        LatencyRig("claude", res(captures.getValue("claude")), 40).use { it.run() }
        for (agent in captures.keys) {
            val frame = res(captures.getValue(agent))
            for (rtt in listOf(40L, 150L, 400L)) {
                try {
                    val r = LatencyRig(agent, frame, rtt)
                    try {
                        val t = r.run()
                        byRtt.getOrPut(rtt) { mutableListOf() } += t
                        line("CARD-LATENCY $agent $rtt | $t | ${t.kinds()}")
                        // 2.3.6: the tap's own row, so a slow agent is visible without the summary below.
                        line("CARD-TAP $agent $rtt | ${t.tapRealMs} ms | to keys ${r.tripsToSend} of " +
                            "${t.tapRoundTrips}${if (r.moveThenConfirms) ", two trips allowed" else ""}, guard=${r.cardGuardPresent}")
                        if (t.tapDiag.isNotBlank()) line("CARD-LATENCY diag $agent $rtt | ${t.tapDiag}")
                    } finally {
                        r.close()
                    }
                } catch (t: Throwable) {
                    errors += "$agent@$rtt: ${t.javaClass.simpleName}: ${t.message}"
                    line("CARD-LATENCY $agent $rtt | ERROR ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        }
        for (e in errors) line("CARD-LATENCY ERROR $e")
        line("CARD-LATENCY summary: p50/p95 across agents (real ms; round trips; parses or emissions)")
        for ((rtt, trials) in byRtt) {
            line("CARD-LATENCY p50 $rtt | screen ${p50(trials.map { it.screenRealMs })}/${p95(trials.map { it.screenRealMs })} ms, " +
                "${p50(trials.map { it.screenRoundTrips.toLong() })}/${p95(trials.map { it.screenRoundTrips.toLong() })} rt, " +
                "${p50(trials.map { it.screenParses.toLong() })}/${p95(trials.map { it.screenParses.toLong() })} parses, " +
                "${p50(trials.map { it.screenEmissions.toLong() })}/${p95(trials.map { it.screenEmissions.toLong() })} emit | " +
                "tap ${p50(trials.map { it.tapRealMs })}/${p95(trials.map { it.tapRealMs })} ms, " +
                "${p50(trials.map { it.tapRoundTrips.toLong() })}/${p95(trials.map { it.tapRoundTrips.toLong() })} rt | " +
                "switch ${p50(trials.map { it.switchRealMs })}/${p95(trials.map { it.switchRealMs })} ms, " +
                "${p50(trials.map { it.switchRoundTrips.toLong() })}/${p95(trials.map { it.switchRoundTrips.toLong() })} rt, " +
                "${p50(trials.map { it.switchParses.toLong() })}/${p95(trials.map { it.switchParses.toLong() })} parses")
        }
        File("build/card-latency-230.txt").apply { parentFile.mkdirs() }.writeText(out.toString())
        assertTrue("harness failed:\n${errors.joinToString("\n")}", errors.isEmpty())
    }

    @Test fun aBrokenScreenReadFallsBackToTheTwoReadsAndStillShowsTheCard() {
        val r = LatencyRig("claude", res(captures.getValue("claude")), 150)
        r.breakScreenRead = true
        try {
            r.screenToCard(reads = 4)
            assertTrue("the fallback must still show the card", r.cardReady("p1"))
        } finally { r.close() }
    }

    /** One agent's three transitions at one round trip. */
    internal data class Trial(val agent: String, val rttMs: Long, val screenRealMs: Long, val screenRoundTrips: Int,
        val screenParses: Int, val screenEmissions: Int, val tapRealMs: Long, val tapRoundTrips: Int,
        val switchRealMs: Long, val switchRoundTrips: Int, val switchParses: Int,
        val screenKinds: Map<String, Int> = emptyMap(), val tapKinds: Map<String, Int> = emptyMap(),
        val switchKinds: Map<String, Int> = emptyMap(), val tapDiag: String = "") {
        override fun toString() =
            "screen ${screenRealMs} ms, ${screenRoundTrips} rt, ${screenParses} parses, ${screenEmissions} emit | " +
                "tap ${tapRealMs} ms, ${tapRoundTrips} rt | switch ${switchRealMs} ms, ${switchRoundTrips} rt, ${switchParses} parses"

        /** The round trips by kind, for the worst-cause table. */
        fun kinds(): String = listOf("screen" to screenKinds, "tap" to tapKinds, "switch" to switchKinds)
            .joinToString(" ") { (n, k) -> "$n=" + k.entries.sortedByDescending { it.value }.joinToString(",") { "${it.key}:${it.value}" } }
    }

    /** One agent's dialog replayed over the made-up server at one virtual round trip. */
    internal class LatencyRig(private val agent: String, private val frame: String, private val rttMs: Long) : Herdr.Commands {
        private val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        private val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)

        /** The two panes: p1 is opened first, p2 is the switch target. */
        private val paneIds = listOf("p1", "p2")
        private val frames = linkedMapOf("p1" to "● idle\n❯ ", "p2" to "● idle\n❯ ")
        private var status = Status.NEEDS_YOU
        private var scrollOffset = 0
        private var session: String? = null
        private val terminal = "t1"

        /** Virtual server time: one round trip per command, never slept. */
        var virtualMs = 0L
            private set
        /** Every command served, in order, and the count by kind. */
        val commands = mutableListOf<String>()
        val roundTrips = LinkedHashMap<String, Int>()

        fun count(kind: String) { roundTrips[kind] = (roundTrips[kind] ?: 0) + 1 }
        fun commandsSince(mark: Int) = commands.size - mark
        fun virtualSince(mark: Long) = virtualMs - mark
        /** The commands since [mark], by kind, for the round-trip breakdown. */
        fun kindsSince(mark: Int): Map<String, Int> = commands.subList(mark, commands.size).groupingBy { it }.eachCount()

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

        init {
            field("herdr").set(vm, client)
            state("current", server)
            state("panes", panes())
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
        }

        private fun panes() = paneIds.map { Pane(it, "tab", "w1", agent, status, "", "/fixture", sessionId = session, scrollOffset = scrollOffset, terminalId = terminal, tabLabel = "worker") }
        private fun paneJson(id: String) = """{"pane_id":"$id","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"${if (status == Status.NEEDS_YOU) "blocked" else "working"}",""" +
            """"cwd":"/fixture","terminal_id":"$terminal"${session?.let { ""","agent_session":{"agent":"$agent","kind":"id","value":"$it"}""" } ?: ""},"scroll":{"offset_from_bottom":$scrollOffset}}"""

        private fun frameOf(id: String) = frames[id] ?: "● idle\n❯ "

        // ---- the three transitions -------------------------------------------------------------------

        /** Replays the dialog until the card is ready, then reads the same frame once more. */
        fun screenToCard(id: String = "p1", reads: Int = 4): Row {
            frames[id] = frame
            val start = System.nanoTime()
            val mark = commands.size
            val vmark = virtualMs
            val parses = countParses {
                var n = 0
                while (n < reads && !cardReady(id)) { read(id); n++ }
                val ready = n
                // An unchanged frame: the card is up, and the next read of the same screen must not emit again.
                decisionChanges["${server.id}|$id"] = 0
                read(id)
                ready
            }
            return Row(reads = parses.second, realNs = System.nanoTime() - start, roundTrips = commandsSince(mark),
                virtualMs = virtualSince(vmark), parses = parses.first, emissions = emissions(id), kinds = kindsSince(mark))
        }

        /** The tap: the card's primary choice, through the guarded answer path. Real time is to the keys. */
        fun tap(id: String = "p1"): Row {
            val card = checkNotNull(vm.questionCardFor(id, vm.cardParse(id, vm.paneText), agent)) { "no card for $id" }
            val target = checkNotNull(vm.cardTarget(id)) { "no card target for $id" }
            // The primary button, else the first row that sends on one tap (never a standing permission).
            val choice = cardPrimaryChoice(card)
                ?: card.choices.firstOrNull { !it.changes && !grantsStandingPermission(it.label) }
                ?: card.choices.first()
            val mark = commands.size
            val vmark = virtualMs
            val start = System.nanoTime()
            lastSendAt = 0L
            sendIndex = -1
            com.billmongan.herdrdroid.diag.DiagLog.clear()
            val parses = countParses {
                vm.answerChoice(id, card, choice, target = target)
                drainUntil { !vm.answerInFlight(id) }
            }.first
            val sentMs = if (lastSendAt == 0L) -1L else (lastSendAt - start) / 1_000_000
            // What the user waited for ends at the keys; what follows is the card's own settle.
            val sentMark = if (lastSendAt == 0L) -1 else sendIndex
            tapKinds = if (sentMark < 0) emptyMap() else kindsBetween(mark, sentMark)
            tripsToSend = if (sentMark < 0) -1 else sentMark - mark
            moveThenConfirms = card.movesThenConfirms &&
                com.billmongan.herdrdroid.herdr.menuKeys(card, choice)?.size?.let { it > 1 } == true
            cardGuardPresent = vm.cardCache.get(target.server, id, target.pane)?.guard != null
            tapShown = vm.tappedChoices.any { it.paneId == id && it.keys == choice.keys && it.label == choice.label }
            val diag = com.billmongan.herdrdroid.diag.DiagLog.text().lines()
                .filter { "answer" in it || "prompt" in it }.takeLast(12).joinToString(" / ")
<longcat_arg_value>            val allKinds = kindsSince(mark)
            return Row(1, sentMs, commandsSince(mark), virtualSince(vmark), parses, 0, tapKinds.ifEmpty { allKinds },
                if (sentMark < 0) emptyList() else commands.subList(mark, sentMark)).also { tapDiag = diag }
        }

        /** The switch: open p2, replay its dialog until its card is ready. */
        fun switch(): Row {
            frames["p2"] = frame
            val mark = commands.size
            val vmark = virtualMs
            val start = System.nanoTime()
            val parses = countParses {
                vm.openPane("p2")
                var n = 0
                while (n < 4 && !cardReady("p2")) { read("p2"); n++ }
                n
            }
            return Row(parses.second, System.nanoTime() - start, commandsSince(mark), virtualSince(vmark), parses.first, emissions("p2"), kindsSince(mark))
        }

        /** The app's own answer-log lines for the last tap, as evidence for the round trips. */
        var tapDiag = ""
            private set

        fun run(): Trial {
            val a = screenToCard()
            val b = tap()
            val c = switch()
            return Trial(agent, rttMs, a.realNs / 1_000_000, a.roundTrips, a.parses, a.emissions,
                b.realNs, b.roundTrips, c.realNs / 1_000_000, c.roundTrips, c.parses,
                a.kinds, b.kinds, c.kinds, tapDiag)
        }

        fun close() {
            vm.questionsFeed.hide()
            vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun use(block: (LatencyRig) -> Unit) { try { block(this) } finally { close() } }

        // ---- observation ----------------------------------------------------------------------------

        internal fun cardReady(id: String) =
            vm.cardDecisions["${server.id}|$id"]?.verdict?.shows == CardShows.CARD

        private fun emissions(id: String): Int {
            val key = "${server.id}|$id"
            return decisionChanges[key] ?: 0
        }

        private val decisionChanges = HashMap<String, Int>()

        private fun <T> countParses(block: () -> T): Pair<Int, T> {
            // The memo is process-wide; clear it so each transition's parses are its own.
            PromptMemo.clear()
            val held = memoHeld() as Map<*, *>
            val before = synchronized(held) { held.keys.toSet() }
            decisionChanges.keys.toList().forEach { decisionChanges[it] = 0 }
            val result = block()
            val after = synchronized(held) { held.keys.toSet() }
            // A parse is a new memo key; the app may read the same text under more than one key.
            val parsed = after.size - before.intersect(after).size
            return parsed to result
        }

        private fun memoHeld(): Any = PromptMemo::class.java.getDeclaredField("held").apply { isAccessible = true }.get(PromptMemo)!!

        private fun read(id: String) {
            val key = "${server.id}|$id"
            val before = vm.cardDecisions[key]
            runBlocking { vm.readPane(id) }
            shadowOf(Looper.getMainLooper()).idle()
            val after = vm.cardDecisions[key]
            if (after !== before) decisionChanges[key] = (decisionChanges[key] ?: 0) + 1
        }

        private fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idle()
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            error("the answer did not finish")
        }

        // ---- the made-up server ---------------------------------------------------------------------

        /** When the last key or text was handed to the made-up server, for the tap's real time. */
        var lastSendAt = 0L
            private set
        /** How many commands the server had served when that last key went: where the wait ended. */
        var sendIndex = -1
            private set
        /** The kind counts of every command served, for a window between two marks. */
        fun kindsBetween(from: Int, to: Int): Map<String, Int> =
            commands.subList(from, to).groupingBy { it }.eachCount()
        /** Commands served from the tap's start to its last send: what the user waited for. */
        var tripsToSend = -1
            private set
        /** The tapped card is a menu that moves then confirms: arrows, then Enter under a second guard. */
        var moveThenConfirms = false
            private set
        /** The check the cached card holds at the tap: without one the quick path cannot send in one trip. */
        var cardGuardPresent = false
            private set
        /** The commands the tap served, by kind: what cost its round trips. */
        var tapKinds: Map<String, Int> = emptyMap()
            private set
        /** The tapped row was marked on the card by the time the tap settled (2.3.6 item 1). */
        var tapShown = false
            private set

        /** 2.3.0: the combined read answers with a broken reply, so the caller falls back to the two reads. */
        var breakScreenRead = false

        private fun ok(out: String) = ExecResult(0, out, "")
        private fun paneIdOf(command: String) = Regex("""'(p\d+)'""").find(command)?.groupValues?.get(1) ?: "p1"

        private fun charge(kind: String): Int {
            virtualMs += rttMs
            commands += kind
            count(kind)
            return 1
        }

        override suspend fun bulk(command: String): ExecResult {
            charge("list")
            return ok("""{"result":{"panes":[${paneIds.joinToString(",") { paneJson(it) }}]}}\n@@herdrdroid-tabs@@ 0\n{"result":{"tabs":[]}}""")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            charge("input")
            return if ("transcript.py" in command) ok(log(frameOf(paneIdOf(command)))) else super.input(command, input, expectedConnection)
        }

        override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int {
            charge("follow")
            if ("transcript.py" in command) { onLine(log(frameOf(paneIdOf(command)))); return 0 }
            return 1
        }

        private fun log(id: String) = JSONObject().put("ok", true).put("now", System.currentTimeMillis())
            .put("cur", JSONObject().put("off", 0))
            .put("items", org.json.JSONArray().put(JSONObject().put("k", "$id-0").put("t", "text").put("text", frameOf(id)).put("at", 1_000L)))
            .toString()

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (" ask-queue " in command) { charge("ask-queue"); return ExecResult(127, "", "") }
            if (command == "'/fixture/herdr' 'plugin' 'list' '--json'") { charge("plugins"); return ok("""{"result":{"plugins":[]}}""") }
            // A guarded write is one command: the check, the passed mark, then the keys. Serve the keys and
            // hand the mark back, so the app sees exactly what the computer would print.
            val cardMark = com.billmongan.herdrdroid.herdr.CARD_PASSED_MARK
            val occupantMark = com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK
            if (cardMark in command) {
                charge("card-check")
                val send = command.substringAfter(" && echo $cardMark && ")
                val result = serve(send)
                return result.copy(out = "$cardMark\n${result.out}")
            }
            if (occupantMark in command) {
                charge("occupant-check")
                val send = command.substringAfter(" && echo $occupantMark && ")
                val result = serve(send)
                return result.copy(out = "$occupantMark\n${result.out}")
            }
            // 2.3.0: the live screen and its pane record in one command, screen first.
            if (com.billmongan.herdrdroid.herdr.CARD_READ_MARK in command) {
                charge("screen+pane")
                val id = paneIdOf(command)
                val mark = Regex(""" && echo (\S+) && """).find(command)?.groupValues?.get(1) ?: return ExecResult(1, "", "")
                if (breakScreenRead) return ExecResult(1, "", "fixture: screen read lost")
                return ok(frameOf(id) + mark + "\n" + """{"result":{"pane":${paneJson(id)}}}""")
            }
            return serve(command)
        }

        /** The last key or text reached the made-up server at this many commands served. */
        private fun noteSend() { lastSendAt = System.nanoTime(); sendIndex = commands.size }

        /** Serves one plain command (the check's own reads and the keys after a passed mark). */
        private suspend fun serve(command: String): ExecResult {
            val id = paneIdOf(command)
            if ("def same_edge" in command) { charge("draft-check"); return ok("") }
            if ("def occupant():" in command && command.endsWith("'/fixture/herdr' '$id' '$agent'")) { charge("occupant"); return ok("") }
            if ("hashlib.sha256(screen)" in command) { charge("card-check"); return ok("") }
            return when {
                command.endsWith("'pane' 'list'") -> { charge("list"); ok("""{"result":{"panes":[${paneIds.joinToString(",") { paneJson(it) }}]}}""") }
                command.contains("'pane' 'list'") && command.contains("@@herdrdroid-tabs@@") -> bulk(command)
                command.endsWith("'pane' 'get' '$id'") -> { charge("get"); ok("""{"result":{"pane":${paneJson(id)}}}""") }
                command.contains("'pane' 'read' '$id' '--source' 'recent-unwrapped'") -> { charge("recent"); ok(frameOf(id)) }
                command.contains("'pane' 'read' '$id' '--source' 'recent'") -> { charge("recent"); ok(frameOf(id)) }
                command.contains("'pane' 'read' '$id' '--source' 'visible'") -> { charge("visible"); ok(frameOf(id)) }
                command.contains("'pane' 'send-keys' '$id' ") -> { charge("send-keys"); noteSend(); ok("") }
                command.contains("'pane' 'run' '$id' ") -> { charge("run"); noteSend(); ok("") }
                command.contains("'pane' 'send-text' '$id' ") -> { charge("send-text"); noteSend(); ok("") }
                command.contains("'agent' 'prompt' '$id' ") -> { charge("prompt"); ok("") }
                else -> throw AssertionError("Unexpected fixture command: $command")
            }
        }



        internal data class Row(val reads: Int, val realNs: Long, val roundTrips: Int, val virtualMs: Long, val parses: Int, val emissions: Int,
            val kinds: Map<String, Int> = emptyMap(), val commands: List<String> = emptyList())
    }
}
