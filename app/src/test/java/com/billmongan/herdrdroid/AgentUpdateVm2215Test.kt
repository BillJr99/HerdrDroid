package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UpdatePhase
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (Bill, 2026-12-04: "handles all agent updates robustly by asking the user and executing the update and
 * restarting when approved"): from Codex's own update card, Update now goes as the card's guarded keys, the app
 * follows the update, restarts Codex on its own session once the update said it worked and the pane is at its shell
 * prompt, and confirms Codex is back. A failure shows its lines and Retry, and nothing more is typed until Retry.
 */
@RunWith(AndroidJUnit4::class)
class AgentUpdateVm2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(p: String) = checkNotNull(javaClass.getResource(p)) { p }.readText().replace("\r", "").trimEnd()
    private val offer = stripAnsi(res("/screens/update-2.2.13/codex-0.172-update.ansi"))
    private fun codex(name: String) = res("/screens/update-2.2.15/codex/$name.txt")
    private val sessionId = "0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b"

    private fun approve(f: SuccessiveCardAnswerTest.Fixture, after: String) = with(f) {
        vm.updatePollMs = 10
        status(Status.NEEDS_YOU)
        repeat(3) { readSelectedPane() }
        // The card as the pane shows it (Codex's own update prompt, read from its capture).
        val card = shown()
        assertTrue(card.question, card.updateAvailable)
        val target = checkNotNull(vm.cardTarget("p1"))
        afterKeys = { keys ->
            assertEquals("Update now is the highlighted row: Enter only", "enter", keys)
            status(Status.DONE)
            after
        }
        vm.answerChoice("p1", card, card.choices.first { it.label.startsWith("Update now") }, target = target)
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("sent: $sent; screen now: ${vm.paneText.lines().takeLast(3)}", listOf("enter"), sent)
        card
    }

    @Test fun approvalUpdatesFollowsToCompletionAndRestartsOnItsOwnSession() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", offer)
        try {
            with(f) {
                val card = approve(f, codex("updating"))
                drainWithTime { vm.updateRunFor("p1") != null }
                assertEquals(UpdatePhase.UPDATING, vm.updateRunFor("p1")?.phase)
                assertEquals("0.173.0", vm.updateRunFor("p1")?.to)

                // Nothing is typed while the update runs.
                repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals(listOf("enter"), sent)

                afterAgentStart = {
                    frame = codex("back")
                    status(Status.IDLE)
                }
                frame = codex("success")
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.BACK }
                assertEquals("one resume launch, of this pane's own session",
                    listOf("enter", "agent-start:codex --kind codex --pane p1 --timeout 90000 -- resume $sessionId"), sent)

                // The old card is spent: a second tap sends nothing and starts no second update.
                vm.answerChoice("p1", card, card.choices.first(), target = vm.cardTarget("p1"))
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(2, sent.size)
                vm.dismissUpdate("p1")
                assertNull(vm.updateRunFor("p1"))
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun failureShowsTheErrorLinesAndRetryRestartsOnlyWhenTapped() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", offer)
        try {
            with(f) {
                approve(f, codex("updating"))
                drainWithTime { vm.updateRunFor("p1") != null }
                frame = codex("failed-77")
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.FAILED }
                val failed = checkNotNull(vm.updateRunFor("p1"))
                assertTrue(failed.needsYou)
                assertTrue(failed.lines.last(), failed.lines.last().endsWith("failed with status exit status: 77"))
                assertEquals("The update failed.", failed.note)

                // No restart by itself after a failure.
                repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals(listOf("enter"), sent)

                afterAgentStart = { frame = offer; status(Status.NEEDS_YOU) }
                assertTrue(vm.retryUpdate("p1"))
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.BACK }
                assertEquals(listOf("enter", "agent-start:codex --kind codex --pane p1 --timeout 90000 -- resume $sessionId"), sent)
                assertEquals(2, vm.updateRunFor("p1")?.attempt)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun skipStartsNoFollow() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", offer)
        try {
            with(f) {
                vm.updatePollMs = 10
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val card = shown()
                afterKeys = { codex("back") }
                vm.answerChoice("p1", card, card.choices.single { it.label == "Skip" }, target = checkNotNull(vm.cardTarget("p1")))
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(1, sent.size)
                assertFalse(sent.single().contains("agent-start"))
                assertNull(vm.updateRunFor("p1"))
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
