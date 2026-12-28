package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.plugins.ServerAdvice
import com.billmongan.herdrdroid.questions.questionAdvice
import com.billmongan.herdrdroid.questions.recommendations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.7 pre-release security audit red reproduction tests (hd237-security).
 *
 * H1: TickCard survives refreshAppLock without stopping or setting crossedLock, so queued ticks
 *     and Submit fire automatically after unlock.
 * M1: questionAdvice and WaitingOnYou.hintOf check paneIsPrivate == true instead of != false,
 *     so kept or in-memory coordinator recommendations remain active when a server is marked
 *     private or its private-pane file is unreadable (paneIsPrivate returns null).
 */
@RunWith(AndroidJUnit4::class)
class Security237ReproTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun capture(path: String) = checkNotNull(javaClass.getResource("/$path.ansi")).readText()

    @Test fun h1_queuedTicksAndSubmitMustStopWhenAppLocks() {
        val start = stripAnsi(capture("captures/hd2232-render/muse/two-q2"))
        val review = capture("captures/hd2232-render/muse/two-review")
        val f = SuccessiveCardAnswerTest.Fixture("muse", start)
        try {
            with(f) {
                vm.heldAnswerPause = { kotlinx.coroutines.delay(50) }
                foreground(true)
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val p = checkNotNull(detectPrompt(frame, true, "muse"))
                var focus = 1
                var checked = 0
                var lockedOnce = false
                fun redraw(): String {
                    var text = start.replace("⟩ 1.", "  1.").replace("  $focus. ", "⟩ $focus. ")
                        .replace("0 checked", "$checked checked")
                    repeat(checked) { text = text.replaceFirst("[ ]", "[x]") }
                    return text
                }
                var cardRef: TickCard? = null
                fun armLockOnTick2() {
                    afterGuardedVisibleRead = {
                        if (!lockedOnce && cardRef?.display?.sending?.size == 2) {
                            lockedOnce = true
                            vm.refreshAppLock(needsUnlock = true)
                        } else if (!lockedOnce) {
                            armLockOnTick2()
                        }
                    }
                }
                afterKeys = { keys ->
                    when {
                        keys == "enter" -> review
                        frame == review -> "Done"
                        else -> {
                            if (keys.startsWith("down")) focus += keys.split(" ").size
                            else checked++
                            redraw()
                        }
                    }
                }
                // Suspend the first read so the test can enqueue both ticks and Submit before any key goes out.
                slowReads = 1
                delayReadsMs = 50
                armLockOnTick2()
                val rows = p.choices.take(2) + p.choices.filter { p.isTickSubmit(it) }
                for (row in rows) vm.giveCardAnswer("p1", vm.pane("p1"), p, AnswerAct.Pick(row), row.label)
                val card = vm.tickCards.values.single()
                cardRef = card
                assertEquals("two ticks and Submit must be queued", 3, card.display.sending.size)
                // Wait until tick 1 finishes and tick 2 triggers app lock while tick 2 and Submit remain queued.
                drainWithTime { vm.locked || card.display.sending.isEmpty() }
                assertEquals("only the first tick may reach the pane", listOf("space"), sent)
                assertTrue("app should be locked while tick 2 and Submit are queued", vm.locked)
                assertTrue("the lock stops every queued step", card.display.sending.isEmpty())
                val sentAtLock = sent.toList()
                // Unlock the app; queued ticks and Submit tapped before lock must NOT fire automatically.
                vm.opened()
                drainWithTime { card.display.sending.isEmpty() }
                assertEquals(
                    "H1: queued ticks and Submit fired after unlock across an app lock (note=${card.display.note})",
                    sentAtLock,
                    sent,
                )
                assertNotNull("H1: TickCard should report that lock stopped remaining steps", card.display.note)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun m1_questionAdviceMustFailClosedWhenServerPrivacyIsUnknownOrUnreadable() = adviceRig {
        question(a, cleanupMenu)
        look()
        later()
        assertEquals(1, a.leadAnswers("Which cleanup", "Keep everything"))
        later()
        val p = checkNotNull(entry(a).prompt)
        assertEquals("Keep everything", vm.questionAdvice(a.server.id, "p1", p)?.answer)

        // Server now reports an unreadable/private config (the exact state produced by "private": true).
        vm.savePrivateMarks(a.server.id, ServerAdvice.PrivatePanes(emptyList(), emptyList(), unreadable = "this server is private"))
        ask.state("tmpProbeServerId", null)
        ask.state("tmpProbeResult", null)
        val workerPane = a.panes().single { it.id == "p1" }
        assertNull("privacy must be unknown/null when server config is private or unreadable", vm.paneIsPrivate(a.server.id, workerPane))

        assertNull(
            "M1: questionAdvice leaked a coordinator recommendation when paneIsPrivate is null",
            vm.questionAdvice(a.server.id, "p1", p),
        )
        assertTrue(
            "M1: AnswerRecommended still offered coordinator advice when paneIsPrivate is null",
            vm.recommendations().coordinator.isEmpty(),
        )
    }

    @Test fun m1_approvalHintMustFailClosedWhenServerPrivacyIsUnknownOrUnreadable() = adviceRig {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.1.0", true, "/srv/approvals")
        a.ask("Q-1")
        look()
        later()
        assertEquals(1, a.leadAnswers("Q-1", "yes"))
        later()
        val row = vm.waiting.open().single { it.item.id == "Q-1" }
        assertEquals(true, vm.waiting.hintOf(row)?.coordinator)

        // Server now reports an unreadable/private config (the exact state produced by "private": true).
        vm.savePrivateMarks(a.server.id, ServerAdvice.PrivatePanes(emptyList(), emptyList(), unreadable = "this server is private"))
        ask.state("tmpProbeServerId", null)
        ask.state("tmpProbeResult", null)
        val workerPane = a.panes().single { it.id == "p1" }
        assertNull("privacy must be unknown/null when server config is private or unreadable", vm.paneIsPrivate(a.server.id, workerPane))

        assertNull(
            "M1: WaitingOnYou.hintOf leaked a coordinator hint when paneIsPrivate is null",
            vm.waiting.hintOf(row),
        )
        assertTrue(
            "M1: AnswerRecommended still offered a coordinator approval hint when paneIsPrivate is null",
            vm.recommendations().coordinator.isEmpty(),
        )
    }

    @Test fun aMissingPaneHidesItsCachedCoordinatorReply() = adviceRig {
        question(a, cleanupMenu)
        look()
        later()
        assertEquals(1, a.leadAnswers("Which cleanup", "Keep everything"))
        later()
        val p = checkNotNull(entry(a).prompt)
        assertEquals("Keep everything", vm.questionAdvice(a.server.id, "p1", p)?.answer)
        ask.state("panes", a.panes().filterNot { it.id == "p1" })
        assertNull(vm.paneOn(a.server.id, "p1"))
        assertNull(vm.questionAdvice(a.server.id, "p1", p))
    }
}
