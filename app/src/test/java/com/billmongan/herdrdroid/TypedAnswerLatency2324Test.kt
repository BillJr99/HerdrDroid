package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest.Fixture
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * 2.3.24 (the user: "Type something else on question cards has some latency when sending"): how long a typed answer
 * takes over a made-up server that charges each remote command a fixed round trip. The server delay is counted, not
 * slept; the app's own waits go through [AppViewModel.answerWait] and are recorded here. A redraw delay holds the old
 * screen for that much counted server time, so the answer has to keep looking before it refuses.
 */
@RunWith(AndroidJUnit4::class)
class TypedAnswerLatency2324Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

    private class Row(val name: String, val commands: Int, val fixedMs: Long, val realMs: Long,
        val tapVisibleMs: Long, val tapKeysMs: Long, val tapGoneMs: Long) {
        fun total(rtt: Long) = fixedMs + commands * rtt + realMs
        override fun toString() =
            "$name | commands $commands | fixed ${fixedMs}ms | real ${realMs}ms | tap-visible ${tapVisibleMs}ms | " +
                "tap-keys ${tapKeysMs}ms | tap-gone ${tapGoneMs}ms | total@60 ${total(60)}ms | total@250 ${total(250)}ms"
    }

    private class Plan(val card: Prompt, val choice: Choice, val text: String)

    private fun plan(f: Fixture, name: String): Plan = when (name) {
        "claude-single" -> {
            f.readSelectedPane()
            val card = f.displayed()
            val choice = card.choices.single { it.label == "Type something." }
            f.afterKeys = { keys ->
                when (keys) {
                    "down down down" -> res("/screens/claude/captured-2214-robust/single-focused.ansi")
                    "enter" -> res("/screens/claude/captured-2214-robust/single-receipt.ansi")
                    else -> null
                }
            }
            f.afterText = res("/screens/claude/captured-2214-robust/single-typed.ansi")
            Plan(card, choice, "purple")
        }
        "claude-tabbed" -> {
            f.readSelectedPane()
            val card = f.displayed()
            val choice = card.choices.single { it.label == "Type something." }
            val focused = res("/screens/claude/captured-2214-robust/custom-draft.ansi")
            f.afterKeys = { keys ->
                when (keys) {
                    "down down" -> focused.replace("Compact ledger", "Type something.")
                    "enter" -> res("/screens/claude/captured-2214-robust/second.ansi")
                    "left" -> res("/screens/claude/captured-2214-robust/revisit.ansi")
                    else -> null
                }
            }
            f.afterText = focused
            Plan(card, choice, "Compact ledger")
        }
        "claude-checkbox" -> {
            f.readSelectedPane()
            val card = f.displayed()
            val choice = card.choices.single { it.label.contains("Type something") }
            val text = "Docs coverage"
            val initial = frame(name)
            val moved = initial
                .replace("\u001b[0m\u001b[38;2;177;185;249m❯ \u001b[0m\u001b[38;2;153;153;153m1. ",
                    "  \u001b[0m\u001b[38;2;153;153;153m1. ")
                .replace("  \u001b[0m\u001b[38;2;153;153;153m5. \u001b[0m[ ] \u001b[0m\u001b[38;2;153;153;153mType something",
                    "\u001b[0m\u001b[38;2;177;185;249m❯ \u001b[0m\u001b[38;2;153;153;153m5. \u001b[0m[ ] \u001b[0m\u001b[38;2;177;185;249mType something")
            val typed = moved.replace("Type something", text)
            f.afterKeys = { keys -> moved.takeIf { keys.startsWith("down down down down") } }
            f.afterText = typed
            Plan(card, choice, text)
        }
        "codex-other" -> {
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            val card = checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Codex"))
            val choice = card.choices.single { it.label == "None of the above" }
            f.afterKeys = { keys -> res("/captures/hd2214-keys/codex/09-tab-notes.ansi").takeIf { keys == "tab" } }
            f.afterText = res("/captures/hd2214-keys/codex/10-typed-note.ansi")
            Plan(card, choice, "a tiger")
        }
        "opencode-custom" -> {
            f.readSelectedPane()
            val card = f.displayed()
            val digit = checkNotNull(card.openCodeCustom)
            val choice = Choice("Type your own answer", digit, false)
            val open = openCodeQuestion(1).replace("↑↓ select  enter submit  esc dismiss", "enter submit  esc close")
            f.afterKeys = { keys -> open.takeIf { keys == digit } }
            Plan(card, choice, "MariaDB")
        }
        "omp-other" -> {
            f.readSelectedPane()
            val card = f.displayed()
            val choice = card.choices.single { it.label == "Other: type your own" }
            val moved = res("/screens/omp/live-2026-11-24-ask/ask-open-first.ansi")
                .replace("❯ ◉ Leave", "  ◉ Leave").replace("  ○ Other", "❯ ○ Other")
            f.afterKeys = { keys -> moved.takeIf { keys.startsWith("down") } }
            f.afterText = moved.replace("❯ ○ Other:  type your own", "❯ ◉ Other: look at the logs first")
            Plan(card, choice, "look at the logs first")
        }
        else -> error(name)
    }

    private fun frame(name: String): String = when (name) {
        "claude-single" -> res("/screens/claude/captured-2214-robust/single-question.ansi")
        "claude-tabbed" -> res("/screens/claude/captured-2214-robust/first.ansi")
        "claude-checkbox" -> res("/screens/claude/sim/multiselect-q1.ansi")
        "codex-other" -> res("/captures/hd2214-keys/codex/08-on-none.ansi")
        "opencode-custom" -> openCodeQuestion(1)
        "omp-other" -> res("/screens/omp/live-2026-11-24-ask/ask-open-first.ansi")
        else -> error(name)
    }

    private fun agentOf(name: String) = name.substringBefore('-')

    private fun openCodeQuestion(focus: Int): String {
        fun opt(i: Int, label: String) = if (i == focus) "\u001B[44m$i. $label\u001B[0m" else "$i. $label"
        return """
            ┃
            ┃  Which database should the fixture use?
            ┃
            ┃  ${opt(1, "SQLite")}
            ┃     Local database
            ┃  ${opt(2, "Postgres")}
            ┃     Server database
            ┃  ${opt(3, "Type your own answer")}
            ┃
            ┃  ↑↓ select  enter submit  esc dismiss
            ┃
        """.trimIndent()
    }

    /** The made-up server's clock: every command charges [rtt], and the app's own waits count too. */
    private class Server(private val f: Fixture, private val rtt: Long, private val redrawMs: Long) {
        var commands = 0
        val waits = mutableListOf<Long>()
        private var virtualMs = 0L
        private var pending: String? = null
        private var showAt = 0L

        fun wire(baseKeys: ((String) -> String?)?, baseText: String?, baseTextFn: ((String) -> String?)?) {
            f.vm.answerWait = { ms -> waits.add(ms); virtualMs += ms; applyFrame() }
            // Advance the test clock, not a no-op, so a held answer's wait loop reaches its cap instead of spinning.
            f.vm.submitReceiptPause = { ms -> ShadowSystemClock.advanceBy(Duration.ofMillis(ms)) }
            f.vm.heldAnswerPause = { ms -> ShadowSystemClock.advanceBy(Duration.ofMillis(ms)) }
            f.roundTrip = {
                virtualMs += rtt
                commands += 1
                applyFrame()
            }
            f.afterKeys = { keys -> schedule(baseKeys?.invoke(keys)) }
            f.afterTextFn = { text -> schedule(baseTextFn?.invoke(text) ?: baseText) }
            f.afterText = null
        }

        private fun applyFrame() {
            val next = pending
            if (next != null && virtualMs >= showAt) {
                f.frame = next
                pending = null
            }
        }

        private fun schedule(next: String?): String? {
            if (next != null) {
                pending = next
                showAt = if (redrawMs == Long.MAX_VALUE) Long.MAX_VALUE else virtualMs + redrawMs
            }
            return null
        }
    }

    private class Outcome(val row: Row, val sent: List<String>, val notice: String?, val heldNote: String?, val heldText: String?)

    /**
     * One run: server round trip [rtt] per command, and a frame a key or text asks for shows only [redrawMs] of
     * counted server time later (Long.MAX_VALUE: it never shows).
     */
    private fun run(name: String, rtt: Long, redrawMs: Long): Outcome {
        val f = Fixture(agentOf(name), frame(name))
        try {
            val server = Server(f, rtt, redrawMs)
            val p = plan(f, name)
            val baseKeys = f.afterKeys
            val baseText = f.afterText
            val baseTextFn = f.afterTextFn
            server.wire(baseKeys, baseText, baseTextFn)
            val target = checkNotNull(f.vm.cardTarget("p1"))
            val draft = AppViewModel.ChatAnswerDraft(target, p.card, p.choice, p.text)
            val t0 = System.nanoTime() / 1_000_000
            val started = f.vm.giveTypedAnswer("fixture", checkNotNull(f.vm.pane("p1")), p.card, draft)
            val visibleAt = System.nanoTime() / 1_000_000
            assertTrue("$name: the typed answer started", started)
            f.drainAnswer()
            val goneAt = System.nanoTime() / 1_000_000
            val row = Row(name, server.commands, server.waits.sum(), goneAt - t0, visibleAt - t0, visibleAt - t0, goneAt - t0)
            val held = f.vm.heldAnswer("fixture", "p1")
            return Outcome(row, f.sent.toList(), f.vm.notice, held?.note, held?.choice?.label)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** omp's Cancel: the first Esc may only hand the keys to the composer; a late redraw must be waited out. */
    @Test fun ompCancelWaitsForTheLateRedraw() {
        for (delay in listOf(0L, 120L, 300L, 900L)) {
            val f = Fixture("omp", res("/screens/omp/live-2026-11-24-ask/ask-open-first.ansi"))
            val server = Server(f, 60, delay)
            try {
                f.status(Status.IDLE)
                f.readSelectedPane()
                val card = f.displayed()
                val choice = card.choices.single { it.label == com.billmongan.herdrdroid.herdr.OmpAsk.CANCEL_LABEL }
                val unfocused = res("/screens/omp/live-2026-11-24-ask/ask-open-first.ansi").replace("❯ ◉ Leave", "  ◉ Leave")
                server.wire({ keys -> unfocused.takeIf { keys == "esc" } }, null, null)
                f.vm.answerChoice("p1", card, choice, target = checkNotNull(f.vm.cardTarget("p1")))
                f.drainWithTime { !f.vm.answerInFlight("p1") }
                println("TYPED-LATENCY omp-cancel redraw=${delay}ms commands ${server.commands} fixed ${server.waits.sum()}ms sent ${f.sent}")
                assertEquals("omp cancel at $delay ms: two Escapes", listOf("esc", "esc"), f.sent)
                assertTrue("omp cancel at $delay ms: no refusal, was ${f.vm.notice}", f.vm.notice.isNullOrBlank())
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        // A redraw that never comes: one Esc, nothing more, and the card says to tap again.
        val f = Fixture("omp", res("/screens/omp/live-2026-11-24-ask/ask-open-first.ansi"))
        try {
            val server = Server(f, 60, Long.MAX_VALUE)
            f.status(Status.IDLE)
            f.readSelectedPane()
            val card = f.displayed()
            val choice = card.choices.single { it.label == com.billmongan.herdrdroid.herdr.OmpAsk.CANCEL_LABEL }
            val unfocused = res("/screens/omp/live-2026-11-24-ask/ask-open-first.ansi").replace("❯ ◉ Leave", "  ◉ Leave")
            server.wire({ keys -> unfocused.takeIf { keys == "esc" } }, null, null)
            f.vm.answerChoice("p1", card, choice, target = checkNotNull(f.vm.cardTarget("p1")))
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            println("TYPED-LATENCY omp-cancel never commands ${server.commands} fixed ${server.waits.sum()}ms sent ${f.sent}")
            assertEquals(listOf("esc"), f.sent)
            assertEquals("Ask still open; tap Cancel again when omp is idle", f.vm.notice)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun Fixture.drainAnswer() {
        drainWithTime { !vm.answerInFlight("p1") && vm.heldAnswer("fixture", "p1")?.phase != AnswerPhase.SENDING }
    }

    private val routes = listOf("claude-single", "claude-tabbed", "codex-other", "opencode-custom", "omp-other")

    @Test fun measureTypedAnswersAtTwoRoundTrips() {
        val expectedCommands = mapOf(
            "claude-single" to 16, "claude-tabbed" to 16,
            "codex-other" to 18, "opencode-custom" to 12, "omp-other" to 11,
        )
        for (rtt in listOf(60L, 250L)) {
            for (name in routes) {
                val o = run(name, rtt, 0)
                println("TYPED-LATENCY ${o.row}")
                assertEquals("$name: no fixed wait with an instant redraw", 0L, o.row.fixedMs)
                assertEquals("$name: commands with an instant redraw", expectedCommands.getValue(name), o.row.commands)
                assertEquals("$name: one text", 1, o.sent.count { it.startsWith("text:") })
                assertEquals("$name: one Enter", 1, o.sent.count { it == "enter" })
            }
        }
    }

    @Test fun aSlowRedrawStillSendsOnceAtZeroFixedWait() {
        // The first look is immediate; a host that redraws late is waited out by the short backoffs.
        for (delay in listOf(0L, 120L, 300L, 900L)) {
            for (name in routes) {
                val o = run(name, 60, delay)
                println("TYPED-LATENCY redraw=${delay}ms ${o.row}")
                assertEquals("$name at $delay ms: one text", 1, o.sent.count { it.startsWith("text:") })
                assertEquals("$name at $delay ms: one Enter", 1, o.sent.count { it == "enter" })
                assertFalse("$name at $delay ms: refused: ${o.notice}", o.notice?.contains("Not sent") == true)
            }
        }
    }

    @Test fun aRedrawThatNeverComesIsRefusedWithNothingTyped() {
        for (name in routes) {
            val o = run(name, 60, Long.MAX_VALUE)
            println("TYPED-LATENCY never ${o.row}")
            assertTrue("$name: nothing was typed", o.sent.none { it.startsWith("text:") })
            assertTrue("$name: no Enter", o.sent.none { it == "enter" })
            assertTrue("$name: the refusal is shown", !o.notice.isNullOrBlank() || !o.heldNote.isNullOrBlank())
        }
    }
}
