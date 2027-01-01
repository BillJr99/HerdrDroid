package com.billmongan.herdrdroid

import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.PaneNews
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Fake time covers command round trips and the app's pauses. No phone or live server. */
@RunWith(AndroidJUnit4::class)
class AnswerTimingTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun advance(ms: Long) { ShadowSystemClock.advanceBy(Duration.ofMillis(ms)) }
    private fun capture(path: String) = checkNotNull(javaClass.getResource(path)).readText()

    private fun measure(kind: String, rtt: Long) {
        val menu = MultiQuestionBacktrack2216Test()
        val permission = capture("/reverify-2219/perm-before.visible.ansi")
        val (start, next) = when (kind) {
            "menu" -> menu.twoQuestionScreen(0, false, false) to menu.twoQuestionScreen(1, true, false)
            "tick" -> capture("/captures/lone236/multi-0.ansi") to capture("/captures/lone236/multi-1-space.ansi")
            "typed" -> capture("/captures/hd2215-submit/hermes/long-other-editor.ansi") to "Done.\n❯ "
            else -> permission to permission.replace("ls -1", "ls -2")
        }
        val agent = if (kind == "typed") "hermes" else "claude"
        val f = SuccessiveCardAnswerTest.Fixture(agent, start)
        val stream = Job()
        try {
            with(f) {
                foreground(true)
                status(if (kind == "typed") Status.DONE else Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val card = shown()
                val act = if (kind == "typed") AnswerAct.Typed(null, "Anna does it") else AnswerAct.Pick(card.choices.first())
                val reader = vm.paneReader
                reader.job = stream
                reader.started(elapsedRealtime(), checkNotNull(connection), 1)
                reader.heard(elapsedRealtime(), 0)
                val tap = elapsedRealtime()
                var visible = -1L
                var written = -1L
                var confirmed = -1L
                val answer = HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card, act, "Sample",
                    delivered = { confirmed = elapsedRealtime() })
                vm.heldAnswerPause = { advance(it) }
                vm.submitReceiptPause = { advance(it) }
                vm.tickIdlePause = { }
                roundTrip = {
                    if (visible < 0 && (vm.heldAnswer("fixture", "p1") != null || vm.tickCards.isNotEmpty())) visible = elapsedRealtime()
                    advance(rtt)
                }
                fun reacted(): String {
                    written = elapsedRealtime()
                    android.os.Handler(Looper.getMainLooper()).post {
                        advance(50)
                        val now = elapsedRealtime()
                        reader.heard(now, now - reader.startedAt)
                        reader.screens.take("fixture", PaneNews.Screen("p1", "t1", "",
                            if (kind == "typed") "done" else "blocked", "changed", 0, 0, next.lines(),
                            next.lines().size, null, false, agent = agent), now)
                    }
                    return next
                }
                afterKeys = { reacted() }
                afterTextFn = { reacted() }
                vm.giveAnswer(answer)
                drainUntil { written >= 0 && !vm.answerInFlight("p1") && vm.tickCards.isEmpty() &&
                    vm.heldAnswer("fixture", "p1")?.phase != AnswerPhase.SENDING }
                val end = elapsedRealtime()
                if (kind == "tick" && vm.tickCards.isEmpty()) confirmed = end
                val result = "timing $kind $rtt visible=${visible-tap} write=${written-tap} confirm=${confirmed-written} finish=${end-confirmed}"
                println(result)
                assertTrue("$result $sent ${answer.note}", confirmed >= written && written >= tap && visible in tap until tap+100)
                assertTrue(result, confirmed - tap < if (rtt == 60L) 1000L else 2500L)
            }
        } finally {
            stream.cancel()
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun queue(rtt: Long) {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1234abcd")
            rig.read()
            val row = rig.row("Q-1234abcd")
            val tap = elapsedRealtime()
            var written = -1L
            rig.a.beforeDecide = {
                assertTrue(rig.vm.waiting.busy(row))
                advance(rtt / 2)
                written = elapsedRealtime()
                advance(rtt / 2)
            }
            rig.decide(row, false)
            val end = elapsedRealtime()
            assertTrue(written >= tap && rig.vm.waiting.open().none { it.key == row.key })
            println("timing queue $rtt visible=0 write=${written-tap} confirm=${end-written} finish=0")
            assertTrue(end-tap <= rtt)
        } finally { rig.close() }
    }

    @Test fun permissionLan() = measure("permission", 60)
    @Test fun permissionSlow() = measure("permission", 450)
    @Test fun menuLan() = measure("menu", 60)
    @Test fun menuSlow() = measure("menu", 450)
    @Test fun tickLan() = measure("tick", 60)
    @Test fun tickSlow() = measure("tick", 450)
    @Test fun typedLan() = measure("typed", 60)
    @Test fun typedSlow() = measure("typed", 450)
    @Test fun approvalLan() = queue(60)
    @Test fun approvalSlow() = queue(450)
}
