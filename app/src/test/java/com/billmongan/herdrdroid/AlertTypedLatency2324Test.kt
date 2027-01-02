package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest.Fixture
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.AppBus
import com.billmongan.herdrdroid.notify.NotifyAction
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.notify.alertOptionsSig
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock

/**
 * 2.3.24: the notification reply route's moved-row and OpenCode typed-row waits. A late redraw is waited
 * out (sent once); a redraw that never comes is refused with nothing typed.
 */
@RunWith(AndroidJUnit4::class)
class AlertTypedLatency2324Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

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

    private class Result(val sent: List<String>, val writes: Int)

    /** Runs one alert reply with the screen's next frame shown [redrawMs] of counted server time later. */
    private fun alertReply(agent: String, name: String, redrawMs: Long): Result {
        val moved = name == "moved"
        fun ask(highlight: Int) = " Keep the file?\n\n" +
            listOf("Yes", "Type something.", "Chat about this").mapIndexed { i, r ->
                (if (i + 1 == highlight) " ❯ " else "   ") + "${i + 1}. $r"
            }.joinToString("\n") + "\n\n Enter to select · ↑/↓ to navigate · Esc to cancel"
        val initial = if (moved) ask(1) else openCodeQuestion(1)
        val next = if (moved) ask(2)
        else openCodeQuestion(1).replace("↑↓ select  enter submit  esc dismiss", "enter submit  esc close")
        val text = if (moved) "keep both copies" else "MariaDB"
        val f = Fixture(agent, initial)
        try {
            f.foreground(true)
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            val p = f.displayed()
            var virtualMs = 0L
            var pending: String? = null
            var showAt = 0L
            fun applyFrame() {
                val n = pending
                if (n != null && virtualMs >= showAt) {
                    f.frame = n
                    pending = null
                }
            }
            fun schedule(frame: String?): String? {
                if (frame != null) {
                    pending = frame
                    showAt = if (redrawMs == Long.MAX_VALUE) Long.MAX_VALUE else virtualMs + redrawMs
                }
                return null
            }
            f.vm.submitReceiptPause = { ms ->
                virtualMs += ms
                applyFrame()
                ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
            }
            f.roundTrip = {
                virtualMs += 60
                applyFrame()
            }
            val baseKeys = if (moved) {
                { keys: String -> next.takeIf { keys == "down" } }
            } else {
                { keys: String -> next.takeIf { keys == checkNotNull(p.openCodeCustom) } }
            }
            f.afterKeys = { keys -> schedule(baseKeys(keys)) }
            val origin = Server("s1", "Fixture", "127.0.0.1", 22, "fake", "/fixture/herdr")
            val herdr = AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }.get(f.vm) as Herdr
            val pane = checkNotNull(f.vm.pane("p1"))
            field(f.vm, "servers", listOf(origin))
            field(f.vm, "current", origin)
            field(f.vm, "link", Link.CONNECTED)
            val row = if (moved) com.billmongan.herdrdroid.herdr.typedChatPair(p.choices)?.first else null
            val action = NotifyAction(origin.id, pane.id, text, true, p.question, agent = agent,
                isReply = true, options = alertOptionsSig(p.choices), identity = alertIdentity(p),
                typedRow = row?.keys.orEmpty(), label = row?.label.orEmpty())
            val emitted = AppBus.emit(f.vm.bindFixtureAlert(action, herdr))
            assertTrue("$name at $redrawMs: emitted", emitted)
            // Let the handler finish; a success writes the text once, a refusal writes no text at all.
            val end = System.nanoTime() + 5_000_000_000L
            var quiet = 0
            var last = -1
            while (System.nanoTime() < end && quiet < 30) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                Thread.sleep(1)
                if (f.sent.size == last) quiet++ else { last = f.sent.size; quiet = 0 }
            }
            println("ALERT-LATENCY $agent $name redraw=${redrawMs}ms commands ${f.sent}")
            return Result(f.sent.toList(), f.sent.size)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun field(vm: AppViewModel, name: String, value: Any?) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm)
            as androidx.compose.runtime.MutableState<Any?>).value = value
    }

    private fun textWrites(r: Result) = r.sent.count { it.startsWith("text:") }

    @Test fun movedRowAlertWaitsForTheLateRedraw() {
        for (delay in listOf(0L, 120L, 300L)) {
            val r = alertReply("claude", "moved", delay)
            assertEquals("moved at $delay ms: one text write", 1, textWrites(r))
            assertEquals("moved at $delay ms: one Enter", 1, r.sent.count { it == "enter" })
        }
        for (delay in listOf(900L, Long.MAX_VALUE)) {
            val r = alertReply("claude", "moved", delay)
            assertEquals("moved at $delay ms: nothing typed", 0, textWrites(r))
            assertEquals("moved at $delay ms: no Enter", 0, r.sent.count { it == "enter" })
        }
    }

    @Test fun openCodeTypedRowAlertWaitsForTheLateRedraw() {
        for (delay in listOf(0L, 120L, 300L)) {
            val r = alertReply("opencode", "opencode", delay)
            assertEquals("OpenCode at $delay ms: one text write", 1, textWrites(r))
            assertEquals("OpenCode at $delay ms: one Enter", 1, r.sent.count { it == "enter" })
        }
        for (delay in listOf(900L, Long.MAX_VALUE)) {
            val r = alertReply("opencode", "opencode", delay)
            assertEquals("OpenCode at $delay ms: nothing typed", 0, textWrites(r))
            assertEquals("OpenCode at $delay ms: no Enter", 0, r.sent.count { it == "enter" })
        }
    }
}
