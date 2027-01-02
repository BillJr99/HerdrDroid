package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Replays a burst of three picks and Next. All times are virtual milliseconds. */
@RunWith(AndroidJUnit4::class)
class TickLatency2325Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val options = listOf("Red", "Green", "Blue", "Gold")
    private fun dialog() = ClaudeAskSim(listOf(
        SimQ("Colors", "Which colors?", true, options.map { it to "" }),
        SimQ("Sizes", "Which size?", false, listOf("Large" to "", "Small" to "")),
    ))

    /** Model a poll already opening a session at tap time. Only channel opening contends. */
    private class Link(val rtt: Long, val waiting: Boolean, val busy: Long) {
        val period = if (waiting) 3000L else 750L
        var now = 0L
        var poll = 0L
        var polls = 0
        var commands = 0
        var backoff = 0L
        var lane = 0L
        var timedOut = false
        fun pause(ms: Long) { backoff += ms; now += ms }

        fun command() {
            while (poll <= now) {
                val occupied = (poll + rtt / 3 - now).coerceAtLeast(0)
                now += occupied
                lane += occupied
                polls++
                poll += period + rtt
            }
            commands++
            val wait = if (commands == 1) busy else 0L
            now += (wait + rtt).coerceAtMost(10_000)
            timedOut = wait + rtt > 10_000
        }

        fun show(kind: String) {
            println("TICK path=$kind waiting=$waiting rtt=$rtt busy=$busy commands=$commands " +
                "polls=$polls link=${commands*rtt} pause=$backoff lane=$lane elapsed=$now timeout=$timedOut")
        }
    }

    /** The full-screen fixture uses split pane and viewport reads. Count the actual commands through Next. */
    @Test fun visibleMenu() {
        for (waiting in listOf(false, true)) {
            val sim = dialog()
            val f = SuccessiveCardAnswerTest.Fixture("claude", sim.screen())
            try {
                f.foreground(true)
                f.status(Status.NEEDS_YOU)
                repeat(3) { f.readSelectedPane() }
                val prompt = f.shown()
                val pane = checkNotNull(f.vm.pane("p1"))
                val links = listOf(100L, 300L, 600L).map { Link(it, waiting, 0) }
                f.roundTrip = { if (sim.tab == 0) links.forEach { it.command() } }
                f.vm.heldAnswerPause = { ms -> links.forEach { it.pause(ms) } }
                f.vm.submitReceiptPause = { ms -> links.forEach { it.pause(ms) } }
                f.afterKeys = { keys ->
                    keys.split(" ").forEach(sim::press)
                    sim.screen()
                }
                val rows = prompt.choices.take(3) + checkNotNull(prompt.claudeCheckboxAction)
                for (row in rows) {
                    if (waiting) f.vm.giveAnswer(HeldAnswer("fixture", pane, prompt, AnswerAct.Pick(row),
                        row.label, fromQuestions = true))
                    else f.vm.giveCardAnswer("p1", pane, prompt, AnswerAct.Pick(row), row.label)
                }
                f.drainWithTime { sim.tab == 1 || f.vm.tickCards.values.any { !it.active } }
                assertEquals(f.sent.toString(), 1, sim.tab)
                assertEquals(options.take(3), sim.checked.first().toList())
                links.forEach {
                    it.show("visible")
                    assertTrue("Visible commands ${it.commands}", it.commands in 1..58)
                }
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    /** Exercise the actual compact sender. Include the outer guard and the queue's post-toggle read. */
    @Test fun compactMenu() = runBlocking {
        val want = CompactAsk(0, LoggedQuestion("Colors", "Which colors?", true, options))
        for (waiting in listOf(false, true)) for (rtt in listOf(100L, 300L, 600L)) {
            for (busy in if (rtt == 300L) listOf(0L, 500L, 2000L, 5000L, 10_000L) else listOf(0L)) {
                val link = Link(rtt, waiting, busy)
                val sim = dialog()
                val io = ClaudeCompactAsk.Io(
                    send = { input, _ ->
                        link.command()
                        (input as CardInput.Keys).keys.forEach(sim::press)
                    },
                    look = {
                        link.command()
                        val ticks = options.indices.associate { it + 1 to (options[it] in sim.checked[0]) }
                        val view = if (sim.tab == 0) ClaudeCompactAsk.View(want, sim.focus + 1, ticks,
                            null, "Next", CardRegion(0, 1)) else null
                        ClaudeCompactAsk.Look(view, CardGuard("fixture", "frame"), null)
                    }, pause = link::pause,
                )
                val start = TickState((1..4).associate { it.toString() to false })
                val queue = TickQueue<Int>(start, { link.now }) { edit, expected, write ->
                    link.command() // answerCardInput checks this prompt before delegating to the compact sender.
                    if (link.timedOut || !write()) null else {
                        val result = ClaudeCompactAsk.answer(want, edit.action, null, io)
                        check(result.sent)
                        if (edit.toggle) link.command() // TickCard rechecks the tick on screen.
                        expected
                    }
                }
                for (i in 1..3) queue.add(TickEdit(i.toString(), i, toggle = true))
                queue.add(TickEdit("next", want.actionRow, submit = true))
                queue.drain()
                if (link.timedOut) {
                    assertEquals(1, link.commands)
                    assertTrue(sim.log.isEmpty())
                    assertNotNull(queue.failure)
                } else {
                    assertEquals(1, sim.tab)
                    assertEquals(options.take(3), sim.checked[0].toList())
                    assertNull(queue.failure)
                    assertTrue("Compact commands ${link.commands}", link.commands in 1..26)
                    assertTrue("Retry delay ${link.backoff}", link.backoff <= 50)
                }
                link.show("compact")
            }
        }
    }
}
