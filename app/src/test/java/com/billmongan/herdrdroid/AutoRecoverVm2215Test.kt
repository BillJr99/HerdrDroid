package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (card hd2215-auto-recover, the user 2026-12-04: "able to recover when panes are stuck automatically
 * preferably by auto detecting and responding automatically"). A message herdr took whose Enter the agent
 * never saw is found by reading the pane and submitted with one guarded Enter; when what the box shows is
 * anything other than exactly that text with the agent idle and nothing open, no key goes.
 *
 * Screens: the real Claude Code 2.1.336 composer and Ask from the 2.2.14 probe, and that composer with the
 * sent text left on its row (derived, one row changed).
 */
@RunWith(AndroidJUnit4::class)
class AutoRecoverVm2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val empty = capture("ordinary-after-cancel.txt")
    private val liveAsk = capture("question.txt")
    private fun left(text: String) = empty.lines().joinToString("\n") { if (it == "❯") "❯ $text" else it }

    @Test fun aLostEnterIsPressedOnceAndTheMessageGoesIn() = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        // herdr takes the prompt, but the agent's box still holds it: the Enter was lost.
        afterSend = left("please run the tests")
        // The guarded Enter empties the box, as the agent would.
        afterKeys = { keys -> if (keys == "enter") empty else null }
        vm.sendMessage(checkNotNull(vm.pane("p1")), "please run the tests")
        drainUntil { sent.isNotEmpty() }
        assertEquals(listOf("prompt:please run the tests"), sent)
        assertTrue(vm.lostEnterWatching("p1"))
        drainWithTime { "enter" in sent && !vm.lostEnterWatching("p1") }
        assertEquals("the text once, then one Enter", listOf("prompt:please run the tests", "enter"), sent)
        assertEquals(com.billmongan.herdrdroid.herdr.LostEnter.recovered("Claude"), vm.recoveryNoteFor("p1"))
        assertNull(vm.sendNoticeFor("p1"))
    }

    /** 2.2.20: the path message of Send a secret ends in a "/" word, which Send draft refuses; its lost Enter is pressed all the same. */
    @Test fun aLostEnterOnASecretPathIsPressedOnce() = lostEnterOnAPath("Secret file: /home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d.txt") { it }

    @Test fun aLostEnterOnASecretPathWrappedAfterTheColonIsPressedOnce() =
        lostEnterOnAPath("Secret file: /home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d-a-label-for-it.txt") { it.replace(": ", ":\n  ") }

    @Test fun aLostEnterOnASecretPathWrappedInsideThePathIsPressedOnce() =
        lostEnterOnAPath("Secret file: /home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d-a-label-for-it.txt") { it.replace(": ", ":\n  ").replace("secrets/", "sec\n  rets/") }

    @Test fun aLostEnterOnAnAttachedFileIsPressedOnce() =
        lostEnterOnAPath("Attached file: /home/u/.herdrdroid/inbox/20260101-000000-0a1b2c3d.png") { it.replace("inbox/", "in\n  box/") }

    private fun lostEnterOnAPath(message: String, box: (String) -> String) = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        afterSend = left(box(message))
        afterKeys = { keys -> if (keys == "enter") empty else null }
        vm.sendMessage(checkNotNull(vm.pane("p1")), message)
        drainUntil { sent.isNotEmpty() }
        drainWithTime { !vm.lostEnterWatching("p1") }
        assertEquals(listOf("prompt:$message", "enter"), sent)
    }

    /** Any other message that ends in a "/" word may have a list open: it is left to the user, as before. */
    @Test fun aLostEnterOnAnotherPathIsNotPressed() = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        afterSend = left("look in /tmp/notes.txt")
        vm.sendMessage(checkNotNull(vm.pane("p1")), "look in /tmp/notes.txt")
        drainUntil { sent.isNotEmpty() }
        drainWithTime { !vm.lostEnterWatching("p1") }
        assertEquals(listOf("prompt:look in /tmp/notes.txt"), sent)
    }

    @Test fun aMessageThatWentInIsLeftAlone() = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        // The box is empty after the send: the agent took it.
        vm.sendMessage(checkNotNull(vm.pane("p1")), "please run the tests")
        drainWithTime { sent.isNotEmpty() && !vm.lostEnterWatching("p1") }
        assertEquals(listOf("prompt:please run the tests"), sent)
        assertNull(vm.recoveryNoteFor("p1"))
    }

    @Test fun otherTextInTheBoxIsNeverSubmitted() = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        // The user typed something else at the computer before the app looked.
        afterSend = left("something Bill is typing")
        vm.sendMessage(checkNotNull(vm.pane("p1")), "please run the tests")
        drainWithTime { sent.isNotEmpty() && !vm.lostEnterWatching("p1") }
        assertEquals("no Enter, no retype", listOf("prompt:please run the tests"), sent)
        assertNull(vm.recoveryNoteFor("p1"))
    }

    @Test fun aQuestionThatOpensIsNeverAnswered() = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        // The agent opened an Ask right after the message: the watch never picks an option.
        afterSend = liveAsk
        afterPrompt = { status(Status.NEEDS_YOU) }
        vm.sendMessage(checkNotNull(vm.pane("p1")), "please run the tests")
        drainWithTime { sent.isNotEmpty() && !vm.lostEnterWatching("p1") }
        assertEquals(listOf("prompt:please run the tests"), sent)
    }

    @Test fun aBusyAgentWithTheTextStillThereIsReportedNotPressed() = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        // The text stays, but the agent reports working for every look: landing is uncertain, so no Enter.
        afterSend = left("please run the tests")
        afterPrompt = { status(Status.WORKING) }
        vm.sendMessage(checkNotNull(vm.pane("p1")), "please run the tests")
        drainWithTime { sent.isNotEmpty() && !vm.lostEnterWatching("p1") }
        assertEquals(listOf("prompt:please run the tests"), sent)
        // Recovery ran out: the user is told why, with Send draft as the way on.
        assertEquals(com.billmongan.herdrdroid.herdr.LostEnter.exhausted("Claude", "still not settled after 5 looks"),
            vm.sendNoticeFor("p1"))
    }

    @Test fun aCommandIsNeverWatched() = fixture("claude", empty) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        afterSend = left("/compact")
        vm.sendMessage(checkNotNull(vm.pane("p1")), "/compact")
        drainUntil { sent.isNotEmpty() }
        assertFalse(vm.lostEnterWatching("p1"))
        assertEquals(listOf("prompt:/compact"), sent)
    }

    @Test fun stashRefusesAnotherServerOccupantConnectionOrQuestion() = fixture("claude", empty) {
        val target = checkNotNull(vm.pane("p1"))
        val row = AppViewModel.PendingSend(7L, "p1", "message", 0L, 0, waiting = true, serverId = "fixture")
        val frame = left("draft")
        assertTrue(vm.stashAllowed(row, "fixture", frame))
        assertFalse(vm.stashAllowed(row, "other", frame))
        assertFalse(vm.stashAllowed(row, "fixture", liveAsk))
        val moved = AppViewModel.BoundSend(target.copy(terminalId = "other"), "message")
        assertFalse(vm.stashAllowed(row.copy(bound = moved), "fixture", frame))
        val stale = AppViewModel.BoundSend(target, "message", connection = Any())
        assertFalse(vm.stashAllowed(row.copy(bound = stale), "fixture", frame))
        assertTrue(sent.isEmpty())
    }

    @Test fun uncertainStashIsManualOnlyAndSavedTextIsPaneScoped() = fixture("claude", empty) {
        val seal = DraftSeal.seal
        val open = DraftSeal.open
        try {
            DraftSeal.seal = { it.reversedArray() }
            DraftSeal.open = { it.reversedArray() }
            val row = AppViewModel.PendingSend(7L, "p1", "message", 0L, 0, waiting = true, serverId = "fixture")
            val stopped = row.stashFailed(uncertain = true)
            assertFalse(stopped.waiting)
            assertTrue(stopped.canResend)
            assertEquals(MAY_HAVE_SENT, stopped.held)
            assertNotNull(kotlinx.coroutines.runBlocking { vm.savePaneDraft("fixture", "p1", "saved text") })
            assertNull(vm.savedPaneDraft("p2"))
            vm.dismissSendNotice("p1")
            assertEquals("saved text", vm.savedPaneDraft("p1"))
            vm.clearSavedPaneDraft("p1", "old text")
            assertEquals("saved text", vm.savedPaneDraft("p1"))
            vm.clearSavedPaneDraft("p1", "saved text")
            assertNull(vm.savedPaneDraft("p1"))
            assertTrue(sent.isEmpty())
        } finally {
            DraftSeal.seal = seal
            DraftSeal.open = open
        }
    }

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/$name")).readText().trimEnd()

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
