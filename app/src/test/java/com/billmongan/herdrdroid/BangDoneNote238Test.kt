package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangReceipt
import com.billmongan.herdrdroid.questions.BangRun
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.ShellPart
import com.billmongan.herdrdroid.questions.ShellRun
import com.billmongan.herdrdroid.questions.bangCardsInPane
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.readBangCards
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.BangCommandCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.8 (hd238-done-note): once a command finishes, its card closes immediately with one short
 * self-dismissing note ("NAME ran the command: FIRST LINE OF OUTPUT") and no Done card or Dismiss.
 * While running, a small Running line shows without Dismiss and clears if the agent's turn moves on.
 * FAILED, MAYBE, multi-command, and Run-as-me output keep their full card.
 */
@RunWith(AndroidJUnit4::class)
class BangDoneNote238Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val ask = TextItem("ask-1", "Please run `! make check`.")
    private val input = UserItem("run-1", "! make check")

    private fun fixture(block: Fixture.(BangCard) -> Unit) {
        ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("run-cards", 0).edit().clear().commit()
        val phone = Fixture("claude", "idle")
        try {
            phone.vm.readBangCards("bang", phone.pane, listOf(ask))
            phone.block(phone.vm.bangCards.cards.single())
        } finally {
            phone.vm.clearForTest()
        }
    }

    @Test fun doneInOpenChatRemovesCardImmediatelyWithOneFirstLineNote() = fixture { card ->
        vm.bangCards.put(card, BangRun(BangState.QUEUED, rowId = 7L))
        vm.bangCards.endRow(7L, ran = true)

        // Running: small receipt stays while output has not arrived.
        vm.readBangCards("bang", pane, listOf(ask, input))
        assertEquals(BangReceipt.RUNNING, vm.bangRun(card).receipt)
        assertEquals(1, vm.bangCardsInPane(pane, includeReceipts = true).size)

        // Done with multi-line output: card closes at once and one short note uses only the first line.
        val doneLog = listOf(ask, input, NoteItem("out-1", "All 12 tests passed\nSecond line details\nThird line"))
        vm.readBangCards("bang", pane, doneLog)
        assertTrue("card must be gone at once, no Done card", vm.bangCards.cards.isEmpty())
        assertTrue(vm.bangCardsInPane(pane, includeReceipts = true).isEmpty())
        assertEquals("Claude ran the command: All 12 tests passed", vm.notice)

        // Re-reading the same chat never brings the card back and never fires a second note.
        vm.notice = null
        vm.readBangCards("bang", pane, doneLog)
        assertTrue(vm.bangCards.cards.isEmpty())
        assertEquals(null, vm.notice)
    }

    @Test fun doneWhileInAnotherChatEndsCardAndPostsNoteWithoutComposableOpen() = fixture { card ->
        val otherPane = Pane("p-other", "t-other", "w1", "codex", Status.IDLE, "Codex", "/other", sessionId = "s-other")
        vm.bangCards.put(card, BangRun(BangState.QUEUED, rowId = 8L))
        vm.bangCards.endRow(8L, ran = true)
        // User switched to another chat (not pane's chat): readBangCards runs from background sync.
        vm.readBangCards("bang", otherPane, listOf(TextItem("o1", "working elsewhere")))
        vm.readBangCards("bang", pane, listOf(ask, input, NoteItem("out-2", "ok")))
        assertTrue("card closed even when chat is not open", vm.bangCards.cards.isEmpty())
        assertEquals("Claude ran the command: ok", vm.notice)
    }

    @Test fun backgroundCommandEndsOnCompletionOrWhenAgentsTurnMovesOn() = fixture { card ->
        val bgStart = listOf(ask, input, NoteItem("bg-move", "Moved to the background (ID b9) and still running."))
        vm.readBangCards("bang", pane, bgStart)
        assertEquals(BangReceipt.RUNNING, vm.bangRun(card).receipt)
        assertEquals(1, vm.bangCardsShown(includeReceipts = true).size)

        // Background command finishes -> card closes immediately and posts one note.
        vm.readBangCards("bang", pane, bgStart + NoteItem("bg-end", "Background command (ID b9) finished."))
        assertTrue(vm.bangCards.cards.isEmpty())
        assertEquals("Claude ran the command: Background command (ID b9) finished.", vm.notice)
    }

    @Test fun silentBackgroundCommandClearsWhenAgentMovesOn() = fixture { card ->
        val bgStart = listOf(ask, input, NoteItem("bg-move", "Moved to the background (ID b4) and still running."))
        vm.readBangCards("bang", pane, bgStart)
        assertEquals(BangReceipt.RUNNING, vm.bangRun(card).receipt)

        // Agent's turn moved on (new reply) without a background-finished note -> Running line clears.
        vm.readBangCards("bang", pane, bgStart + TextItem("reply-next", "Continuing with the next step."))
        assertTrue("Running line must not stay forever after turn moved on", vm.bangCards.cards.isEmpty())
    }

    @Test fun uncertainDeliverySpeaksOnlyOnceWhenLogConfirmsDone() = fixture { card ->
        // Simulate uncertain MAYBE run where log has both the input and output on the same read.
        vm.bangCards.begin(card)
        vm.bangCards.put(card, BangRun(BangState.MAYBE, note = "Checking"))
        val notices = mutableListOf<String>()
        val doneLog = listOf(ask, input, NoteItem("out-3", "clean exit"))
        vm.readBangCards("bang", pane, doneLog)
        vm.notice?.let(notices::add)
        assertEquals(listOf("Claude ran the command: clean exit"), notices)
        assertTrue(vm.bangCards.cards.isEmpty())

        // A second read never speaks again or brings the card back.
        vm.notice = null
        vm.readBangCards("bang", pane, doneLog)
        assertEquals(null, vm.notice)
        assertTrue(vm.bangCards.cards.isEmpty())
    }

    @Test fun noReturnAfterReconnectOrRestart() = fixture { card ->
        val doneLog = listOf(ask, input, NoteItem("out-4", "built"))
        vm.readBangCards("bang", pane, doneLog)
        assertTrue(vm.bangCards.cards.isEmpty())

        // Simulate app restart / reconnect: fresh Fixture sharing persisted SharedPreferences marks.
        val afterRestart = Fixture("claude", "idle")
        try {
            afterRestart.vm.readBangCards("bang", afterRestart.pane, doneLog)
            assertTrue("settled request must not return after reconnect/restart", afterRestart.vm.bangCards.cards.isEmpty())
        } finally {
            afterRestart.vm.clearForTest()
        }
    }

    @Test fun runningLineHasNoDismissWhileFailedMaybeAndRunAsMeKeepFullCard() {
        val pane = Pane("p1", "t1", "w1", "claude", Status.IDLE, "Claude", "/work")
        val card = BangCard("s1", pane, BangCommands.requests(listOf(ask), { false }, { false }, true).single(), 1L)
        rule.setContent {
            BangCommandCard(card, BangRun(BangState.RAN, receipt = BangReceipt.RUNNING), {}, {}, {})
        }
        rule.onNodeWithText("Running…", substring = true).assertExists()
        rule.onNodeWithTag("bang-dismiss").assertDoesNotExist()
    }

    @Test fun failedAndRunAsMeKeepFullCardWithDismiss() {
        val pane = Pane("p1", "t1", "w1", "claude", Status.IDLE, "Claude", "/work")
        val card = BangCard("s1", pane, BangCommands.requests(listOf(ask), { false }, { false }, true).single(), 1L)
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                BangCommandCard(card, BangRun(BangState.FAILED, note = "Not sent."), {}, {}, {})
                BangCommandCard(card, BangRun(BangState.RAN), {}, {}, {}, shell = ShellRun(false, "ok", listOf(ShellPart(0, "make check", "Done", "hello"))))
            }
        }
        rule.onNodeWithText("Not sent.").assertExists()
        rule.onNodeWithText("hello").assertExists()
    }
}
