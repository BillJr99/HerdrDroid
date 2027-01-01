package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (the user, 2026-12-05: "Make sure hermes pane questions and approvals render right both regular and telegram"):
 * a card on the herdr "Hermes Telegram" pane (no agent herdr knows) types exactly the pane's command for the button,
 * naming the block's own number, then Enter, once, through the screen check.
 */
@RunWith(AndroidJUnit4::class)
class HermesTelegramCard2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun pendingApprovalsReachChatAndWaitingAtBothWidths() {
        val header = "== approval #7 ==\n"
        val full = "command (redacted by Hermes, shown in full):\n"
        val body = "  | echo hello\n-- end of command #7 --\n"
        val end = "choices: once, session, always, deny   (/approve 7 CHOICE, /deny 7)"
        val tail = "\nhermes> working\n  [tool] progress\nSent (queued)\nLab>"
        for (width in listOf(40, 80)) for ((block, keys) in listOf(
            header + full + body + end to listOf("/approve 7 once", "/deny 7"),
            header + full + body.replace("hello", "x".repeat(125)) + end to listOf("/deny 7"),
            header + "command: (cannot show verbatim; deny only)  echo sample\nchoices: deny   (/approve 7 CHOICE, /deny 7)" to listOf("/deny 7"),
            body + end to emptyList(),
            full + body + end to emptyList(),
            header + body + end to emptyList(),
        )) {
            val screen = (block + tail).lines().flatMap { it.chunked(width) }.joinToString("\n")
            fixture(screen) {
                status(Status.UNKNOWN)
                repeat(2) { readSelectedPane() }
                val chat = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Hermes Telegram")) { screen }
                val pane = com.billmongan.herdrdroid.herdr.markScreenNeedsYou(listOf(checkNotNull(vm.pane("p1"))), mapOf("p1" to screen)).single()
                assertEquals(screen, Status.NEEDS_YOU, pane.status)
                vm.screen = Screen.Questions
                val source = com.billmongan.herdrdroid.questions.QuestionSource(vm.current!!.id, "Server", true, pane)
                val agg = vm.questionsFeed.aggregator
                agg.update(listOf(source))
                agg.applyRead(source, com.billmongan.herdrdroid.questions.QuestionRead(shown(), checkNotNull(vm.questionsCardTarget("p1"))))
                for (card in listOf(chat, checkNotNull(agg.entries().single().prompt))) {
                    assertEquals(screen, keys, card.choices.map { it.keys })
                    assertEquals(screen, keys.isEmpty(), card.terminalReview)
                    assertFalse(card.question.contains("progress"))
                }
                assertTrue(sent.isEmpty())
            }
        }
    }

    private fun pending() =
        checkNotNull(javaClass.getResource("/screens/hermes-telegram/captured-2.2.12-render/pending-134.txt")).readText()

    /** The approval block alone, as the pane showed it before the question arrived. */
    private fun approval(): String {
        val rows = pending().lines()
        val at = rows.indexOfFirst { it == "choices: once, session, always, deny   (/approve 1 CHOICE, /deny 1)" }
        return (rows.take(at + 1) + "Lab phone chat about>").joinToString("\n")
    }

    @Test fun telegramQuestionLeavesReadingAfterTwoMatchingLiveReads() = fixture(
        "== question #8 ==\nWhich color?\n  #1 Blue\n  #2 Green\n(/answer @8 TEXT or #K, /skip @8)\nLab>"
    ) {
        status(Status.UNKNOWN)
        fun card() = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Hermes Telegram"))
        readSelectedPane()
        assertTrue(card().readingQuestion)
        readSelectedPane()
        assertEquals(listOf("Blue", "Green", "Skip"), card().choices.map { it.label })
        assertTrue(sent.isEmpty())
    }

    @Test fun telegramApprovalLeavesReadingAfterTwoMatchingLiveReads() = fixture(approval()) {
        status(Status.UNKNOWN)
        repeat(2) { readSelectedPane() }
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Hermes Telegram"))
        assertEquals(listOf("Allow once", "Deny"), card.choices.map { it.label })
        assertTrue(sent.isEmpty())
    }

    @Test fun allowOnceTypesTheApproveCommandForThatNumber() = fixture(approval()) {
        status(Status.UNKNOWN)
        readSelectedPane()
        val card = displayed()
        assertEquals(listOf("Allow once", "Deny"), card.choices.map { it.label })
        afterSend = approval() + " /approve 1 once\napproval answered: once\nLab phone chat about>"
        answer(card, index = 0)
        drainUntil { !vm.answerInFlight("p1") && sent.isNotEmpty() }
        assertEquals("text:/approve 1 once", sent.first())
        assertTrue("$sent", sent.count { it == "enter" } == 1)
        assertEquals(0, cardChecksRefused)
    }

    /**
     * Final review of 2.2.15 (codex finding 7): the command and its Enter go as one checked request (`pane run`), never
     * as a paste and a separate Enter, so input that changes at the computer between the two can never get the Enter.
     */
    @Test fun theApprovalGoesAsOneCheckedRequestSoAChangedInputNeverGetsEnter() = fixture(approval()) {
        status(Status.UNKNOWN)
        readSelectedPane()
        val card = displayed()
        var pastedAlone = false
        // Were the text pasted on its own, the input would change before its Enter (typed at the computer meanwhile).
        afterTextFn = { pastedAlone = true; approval() + " /approve 1 once and more typed" }
        afterSend = approval() + " /approve 1 once\napproval answered: once\nLab phone chat about>"
        answer(card, index = 0)
        drainUntil { !vm.answerInFlight("p1") && sent.isNotEmpty() }
        assertFalse("no separate paste that a change could follow before Enter: $sent", pastedAlone)
        assertEquals(1, submits)
        assertEquals(listOf("text:/approve 1 once", "enter"), sent)
        assertEquals(0, cardChecksRefused)
    }

    @Test fun denyTypesTheDenyCommand() = fixture(approval()) {
        status(Status.UNKNOWN)
        readSelectedPane()
        val card = displayed()
        answer(card, index = card.choices.indexOfFirst { it.label == "Deny" })
        drainUntil { !vm.answerInFlight("p1") && sent.isNotEmpty() }
        assertEquals("text:/deny 1", sent.first())
    }

    @Test fun aQuestionChoiceTypesItsAnswerCommand() = fixture(pending()) {
        status(Status.UNKNOWN)
        readSelectedPane()
        val card = displayed()
        assertEquals(listOf("main", "dev", "Skip"), card.choices.map { it.label })
        answer(card, index = 1)
        drainUntil { !vm.answerInFlight("p1") && sent.isNotEmpty() }
        assertEquals("text:/answer @2 #2", sent.first())
    }

    @Test fun aScreenThatChangedBeforeTheCheckSendsNothing() = fixture(approval()) {
        status(Status.UNKNOWN)
        readSelectedPane()
        val card = displayed()
        // Typed at the computer after the card was read: the check refuses, nothing is typed.
        beforeCheck = { ansiOverride = approval() + " /de" }
        answer(card, index = 0)
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue("$sent", sent.none { it.startsWith("text:") })
        assertEquals(1, cardChecksRefused)
    }

    /** Final review of 2.2.15 (agy finding 6): the same block in a plain shell (not the Hermes Telegram pane) is no card. */
    @Test fun aPlainShellShowingAnApprovalBlockGetsNoCardAndNoCommand() = fixture(approval()) {
        agentlessTitle = "zsh"
        status(Status.UNKNOWN)
        readSelectedPane()
        assertNull(vm.cardParse("p1", frame))
        // A card read while the pane was the Telegram pane, answered after it became a plain shell: nothing typed.
        agentlessTitle = "Hermes Telegram"
        status(Status.UNKNOWN)
        readSelectedPane()
        val card = displayed()
        agentlessTitle = "zsh"
        status(Status.UNKNOWN)
        answer(card, index = 0, target = checkNotNull(vm.cardTarget("p1")))
        drainUntil { !vm.answerInFlight("p1") }
        assertTrue("$sent", sent.isEmpty())
    }

    /**
     * Final review round 2 (agy 2): a notification for a Telegram block never carries answer buttons, on the Telegram
     * pane or in a plain shell: an agentless pane has no stable occupant, so its alert gets no origin to bind a tap to
     * (and noticeChanges raises no needs-you alert for a pane with no agent). The alert's screen reads are also gated
     * by HermesTelegramPrompt.forPane, and its answer path sends a Telegram answer as one guarded submit, as second
     * lines of defence that this gate leaves unreachable today.
     */
    @Test fun aTelegramBlocksAlertNeverCarriesAnswerButtons() = fixture(approval()) {
        for (title in listOf("Hermes Telegram", "zsh")) {
            agentlessTitle = title
            status(Status.NEEDS_YOU)
            assertNull(title, alertOrigin())
        }
        assertTrue("$sent", sent.isEmpty())
    }

    /** The control for the test above: an agent's pane does get an alert origin. */
    @Test fun anAgentsPaneAlertGetsAnOrigin() {
        val f = SuccessiveCardAnswerTest.Fixture("claude", "Thinking about the build\n")
        try {
            f.status(Status.NEEDS_YOU)
            assertTrue(f.alertOrigin() != null)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun fixture(screen: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("", screen)
        com.billmongan.herdrdroid.diag.DiagLog.clear()
        try {
            f.test()
        } catch (e: AssertionError) {
            throw AssertionError("${e.message}\nsent=${f.sent}\n" + com.billmongan.herdrdroid.diag.DiagLog.text(), e)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
