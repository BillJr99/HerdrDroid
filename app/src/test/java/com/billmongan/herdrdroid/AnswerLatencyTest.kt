package com.billmongan.herdrdroid

import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(AndroidJUnit4::class)
class AnswerLatencyTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun permission(rtt: Long, change: Boolean) {
        val screen = checkNotNull(javaClass.getResource("/reverify-2219/perm-before.visible.ansi")).readText()
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            with(f) {
                readSelectedPane()
                val card = displayed()
                val choice = card.choices.first()
                fun advance(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
                vm.submitReceiptPause = { advance(it) }
                vm.heldAnswerPause = { advance(it) }
                val tap = elapsedRealtime()
                var written = -1L
                afterKeys = {
                    written = elapsedRealtime()
                    if (change) screen.replace("ls -1", "ls -2") else screen
                }
                var sending = -1L
                roundTrip = {
                    if (sending < 0 && vm.heldAnswer("fixture", "p1")?.phase == AnswerPhase.SENDING)
                        sending = elapsedRealtime()
                    advance(rtt)
                }
                var confirmed = -1L
                vm.giveAnswer(HeldAnswer("fixture", checkNotNull(vm.pane("p1")), card, AnswerAct.Pick(choice),
                    choice.label, delivered = { confirmed = elapsedRealtime() }))
                assertTrue("timely sending state", sending in tap until tap+100)
                drainUntil { !vm.answerInFlight("p1") && vm.heldAnswer("fixture", "p1")?.phase != AnswerPhase.SENDING }
                val end = if (change) confirmed else elapsedRealtime()
                assertTrue("result follows write", end >= written && written >= tap)
                assertEquals(listOf("enter"), sent)
                val budget = if (!change) 2500L else if (rtt == 60L) 1000L else 2500L
                val times = "permission rtt=$rtt changed=$change tapToWrite=${written-tap} writeToResult=${end-written}"
                println(times)
                if (change) assertNull(times, vm.heldAnswer("fixture", "p1"))
                else assertEquals(times, AnswerPhase.DROPPED, vm.heldAnswer("fixture", "p1")?.phase)
                assertTrue(times, (if (change) end-tap else end-written) < budget)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun permissionLan() = permission(60, true)
    @Test fun permissionSlow() = permission(450, true)
    @Test fun unchangedPermissionLan() = permission(60, false)
    @Test fun unchangedPermissionSlow() = permission(450, false)
}
