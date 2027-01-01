package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest.Fixture
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.24 (the user: "Type something else on question cards has some latency when sending"): how long a typed answer
 * takes over a made-up server that charges each remote command a fixed round trip. The server delay is counted, not
 * slept; the app's own waits go through [AppViewModel.answerWait] and are recorded here, so neither inflates the
 * other. One line per scenario: the remote commands, the fixed waits and the modelled time from the Send tap to the
 * held card, to the last keys and to the card going.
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

    /** A scenario's captured dialog and the frames its own keys and text leave behind. */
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
            // Move Claude's own highlight from row 1 to the typed row, then put the words in that row.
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
            val choice = Choice("Type your own answer", checkNotNull(card.openCodeCustom), false)
            f.afterSend = openCodeQuestion(1).replace("↑↓ select  enter submit  esc dismiss", "enter submit  esc close")
            Plan(card, choice, "MariaDB")
        }
        "omp-other" -> {
            f.readSelectedPane()
            val card = f.displayed()
            val choice = card.choices.single { it.label == "Other: type your own" }
            val moved = res("/screens/omp/live-2026-11-24-ask/ask-open-first.ansi")
                .replace("❯ ◉ Leave", "  ◉ Leave").replace("  ○ Other", "❯ ○ Other")
            f.afterSend = moved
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

    private fun measure(name: String, rtt: Long) {
        val f = Fixture(agentOf(name), frame(name))
        try {
            val rec = mutableListOf<Long>()
            f.vm.answerWait = { rec.add(it) }
            f.vm.submitReceiptPause = { }
            f.vm.heldAnswerPause = { }
            var commands = 0
            f.roundTrip = { commands += 1 }
            val p = plan(f, name)
            val baseKeys = f.afterKeys
            var keysAt = -1L
            f.afterKeys = { keys -> keysAt = System.nanoTime() / 1_000_000; baseKeys?.invoke(keys) }
            val target = checkNotNull(f.vm.cardTarget("p1"))
            val draft = AppViewModel.ChatAnswerDraft(target, p.card, p.choice, p.text)
            val t0 = System.nanoTime() / 1_000_000
            val started = f.vm.giveTypedAnswer("fixture", checkNotNull(f.vm.pane("p1")), p.card, draft)
            val visibleAt = System.nanoTime() / 1_000_000
            assertTrue("$name: the typed answer started", started)
            val goneAt = f.drainAnswer()
            assertTrue("$name: the typed text went out", f.sent.any { it.startsWith("text:") })
            assertTrue("$name: its Enter went out", f.sent.contains("enter"))
            val row = Row(name, commands, rec.sum(), goneAt - t0, visibleAt - t0, keysAt - t0, goneAt - t0)
            println("TYPED-LATENCY $row")
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun Fixture.drainAnswer(): Long {
        drainWithTime {
            !vm.answerInFlight("p1") && vm.heldAnswer("fixture", "p1")?.phase != AnswerPhase.SENDING
        }
        return System.nanoTime() / 1_000_000
    }

    @Test fun measureTypedAnswersAtTwoRoundTrips() {
        for (rtt in listOf(60L, 250L)) {
            for (name in listOf("claude-single", "claude-tabbed", "claude-checkbox", "codex-other", "opencode-custom", "omp-other")) {
                measure(name, rtt)
            }
        }
    }
}
