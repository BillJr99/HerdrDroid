package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardDecision
import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionConfirm
import com.billmongan.herdrdroid.herdr.QuestionRead
import com.billmongan.herdrdroid.herdr.Verdict
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.shownCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.18 (the user, 2026-12-15: "I can't always respond to question cards please fix in 2.2.18"; card
 * hd2218-question-card-respond). A tap that met a fresh read differing from the card only in a row that
 * moves by itself (a timer, a spinner, the highlight), or a read taken mid-redraw, sent nothing and said
 * nothing. Keys still go only to the question the card shows.
 */
@RunWith(AndroidJUnit4::class)
class QuestionCardRespond2218Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val yesNo = listOf(Choice("Yes", "1", false), Choice("No", "2", false))
    private fun ask(vararg rows: String, choices: List<Choice> = yesNo) = Prompt(rows.joinToString("\n"), choices)
    private fun region(vararg rows: String) = Prompt("", emptyList(), region = rows.toList())

    // Cause 1: the fit match ignores rows that move by themselves.

    @Test fun aTickingTimerRowInTheQuestionStillFits() {
        val shown = ask("Bash command", "⠼ Running… (12s)", "Remove the build folder?")
        val fresh = ask("Bash command", "⠙ Running… (13s)", "Remove the build folder?")
        assertTrue(cardAnswerStillFits(shown, fresh))
        assertTrue(cardAnswerStillFits(shown, ask("Bash command", "⠙ Running… (1m 3s)", "Remove the build folder?")))
    }

    @Test fun anAgentStatusRowInTheRegionStillFits() {
        val shown = region("✻ Cogitating… (12s · esc to interrupt)", "Allow the edit? (y/n)")
        val fresh = region("✶ Pondering… (14s · esc to interrupt)", "Allow the edit? (y/n)")
        assertTrue(cardAnswerStillFits(shown, fresh))
    }

    @Test fun rawEnterRequiresTheSameHighlightedRow() {
        val shown = region("Proceed?", "❯ 1. Yes", "  2. No")
        val fresh = region("Proceed?", "  1. Yes", "❯ 2. No")
        assertFalse(cardAnswerStillFits(shown, fresh))
    }

    @Test fun statusLikeWordsAndTimeoutsAreQuestionContent() {
        assertFalse(cardAnswerStillFits(ask("Retry after (30s)?"), ask("Retry after (60s)?")))
        assertFalse(cardAnswerStillFits(ask("Archive [stop]?"), ask("Delete [stop]?")))
        assertFalse(cardAnswerStillFits(ask("Press esc to interrupt A?"), ask("Press esc to interrupt B?")))
        assertFalse(cardAnswerStillFits(region("Keep [stop]?"), region("Erase [stop]?")))
        assertFalse(cardAnswerStillFits(ask("⠼ Running… (12s) to archive"), ask("⠙ Running… (13s) to delete")))
    }

    @Test fun aDifferentQuestionNeverFits() {
        val shown = ask("Bash command", "⠼ Running… (12s)", "Remove the build folder?")
        assertFalse(cardAnswerStillFits(shown, ask("Bash command", "⠼ Running… (12s)", "Remove the home folder?")))
        assertFalse(cardAnswerStillFits(shown, ask("Bash command", "⠼ Running… (12s)", "Remove the build folder?",
            choices = listOf(Choice("Yes, and don't ask again", "1", false), Choice("No", "2", false)))))
        assertFalse(cardAnswerStillFits(shown, ask("Bash command", "⠼ Running… (12s)", "Remove the build folder?",
            choices = listOf(Choice("Yes", "2", false), Choice("No", "1", false)))))
        // A duration that is part of what the question says is never volatile.
        assertFalse(cardAnswerStillFits(ask("Wait (30s timeout) then retry?"), ask("Wait (60s timeout) then retry?")))
        assertFalse(cardAnswerStillFits(ask("Run sleep 12s?"), ask("Run sleep 13s?")))
        assertFalse(cardAnswerStillFits(region("Allow the edit? (y/n)"), region("Allow the delete? (y/n)")))
        // A number in a highlighted row is still compared.
        assertFalse(cardAnswerStillFits(region("Proceed?", "❯ 1. Delete 3 files"), region("Proceed?", "❯ 1. Delete 4 files")))
    }

    @Test fun tabTitlesAndApprovalIdentitiesStayExact() {
        fun tab(title: String) = com.billmongan.herdrdroid.herdr.QTab(title, done = false, current = true)
        val prompt = ask("Continue?")
        val parts = prompt.shownParts()
        val old = prompt.copy(parts = parts.copy(tabs = listOf(tab("Retry (30s)"))))
        val next = prompt.copy(parts = parts.copy(tabs = listOf(tab("Retry (60s)"))))
        assertFalse(cardAnswerStillFits(old, next))
        assertTrue(shownCard(next, CardDecision(old, Verdict(CardShows.CARD)), "Claude")!!.readingQuestion)
        assertFalse(cardAnswerStillFits(prompt.copy(approvalIdentity = "first"), prompt.copy(approvalIdentity = "second")))
    }

    @Test fun aCommandBlockStaysExact() {
        val parts = { cmd: String -> com.billmongan.herdrdroid.herdr.QuestionParts(emptyList(), listOf(
            com.billmongan.herdrdroid.herdr.QBlock(com.billmongan.herdrdroid.herdr.QKind.HEADING, "Bash command"),
            com.billmongan.herdrdroid.herdr.QBlock(com.billmongan.herdrdroid.herdr.QKind.COMMAND, cmd))) }
        val shown = Prompt("Bash command\necho (12s)", yesNo, parts = parts("echo (12s)"))
        val fresh = Prompt("Bash command\necho (13s)", yesNo, parts = parts("echo (13s)"))
        assertFalse(cardAnswerStillFits(shown, fresh))
    }

    // Cause 2: options show while only a counter differs.

    @Test fun readsThatDifferOnlyInATimerConfirmByTheThirdRead() {
        val confirm = QuestionConfirm()
        val shows = (12..14).map { s ->
            confirm.decide("k", QuestionRead(ask("Bash command", "⠼ Running… (${s}s)", "Remove the build folder?"), topped = true, complete = true)).shows
        }
        assertTrue(shows.toString(), CardShows.CARD in shows)
    }

    @Test fun readsOfDifferentQuestionsStillDoNotConfirm() {
        val confirm = QuestionConfirm()
        val a = confirm.decide("k", QuestionRead(ask("Remove the build folder?"), topped = true, complete = true))
        val b = confirm.decide("k", QuestionRead(ask("Remove the home folder?"), topped = true, complete = true))
        assertEquals(CardShows.READING, a.shows)
        assertEquals(CardShows.READING, b.shows)
    }

    @Test fun aConfirmedCardKeepsShowingWhenOnlyItsTimerTicked() {
        val confirmed = ask("Bash command", "⠼ Running… (12s)", "Remove the build folder?")
        val now = ask("Bash command", "⠙ Running… (13s)", "Remove the build folder?")
        val decision = CardDecision(confirmed, Verdict(CardShows.CARD))
        assertSame(now, shownCard(now, decision, "Claude"))
        val other = ask("Bash command", "⠙ Running… (13s)", "Remove the home folder?")
        assertTrue(shownCard(other, decision, "Claude")!!.readingQuestion)
    }

    // Cause 1 and 2: a tap is retried once, and a tap that still can't send says why.

    private val proceed = "Some earlier output\n\nDo you want to proceed?\n ❯ 1. Yes\n   2. No"

    @Test fun aChangedTimeoutCannotTakeTheOldYes() = fixture(proceed.replace("proceed?", "use the timeout (30s)?")) {
        readSelectedPane()
        val card = displayed()
        assertTrue(card.question.contains("(30s)"))
        frame = frame.replace("(30s)", "(60s)")
        assertTrue(shown().question.contains("(60s)"))
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test fun aStatusLiteralCannotHideAChangedQuestion() = fixture("Do you want to archive [stop]? (y/n)") {
        readSelectedPane()
        val card = displayed()
        assertTrue(card.question.contains("archive"))
        frame = frame.replace("archive", "delete")
        assertTrue(shown().question.contains("delete"))
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test fun aNamedChoiceUsesTheLiveHighlightAfterRedraw() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        afterGuardedVisibleRead = {
            frame = "Some earlier output"
            afterGuardedVisibleRead = { frame = proceed.replace("❯ 1.", "  1.").replace("  2.", "❯ 2.") }
        }
        answer(card)
        assertEquals(listOf("up enter"), sent)
    }

    @Test fun aTapThatMeetsAMidRedrawReadIsReadAgainAndSent() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        // The first fresh read lands mid-redraw (no dialog yet); the next one shows the dialog again.
        afterGuardedVisibleRead = {
            frame = "Some earlier output\n\n"
            afterGuardedVisibleRead = { frame = proceed }
        }
        answer(card, target)
        assertTrue("the second read's dialog is the card's question, so its keys go", sent.isNotEmpty())
    }

    @Test fun aTapOnAQuestionThatIsGoneSaysSo() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        afterGuardedVisibleRead = { frame = "Some earlier output\n\nDone." }
        answer(card, target)
        assertTrue(sent.toString(), sent.isEmpty())
        val note = checkNotNull(vm.notice)
        assertTrue(note, note.startsWith("Not sent."))
        assertEquals(QUESTION_GONE_NOTE, note)
    }

    @Test fun aTapOnAQuestionThatChangedSaysSoAndSendsNothing() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        // A different question whose options don't include the tapped one: no answer can be carried over to it.
        frame = "Some earlier output\n\nDo you want to delete everything?\n \u276f 1. Allow\n   2. Deny"
        answer(card, target)
        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(CURRENT_CARD_NOTE, vm.notice)
        assertTrue(CURRENT_CARD_NOTE.startsWith("Not sent."))
    }

    @Test fun aBlankLiveReadDoesNotClaimTheQuestionChanged() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        ansiOverride = ""
        answer(card)

        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals("Not sent. The question could not be verified. Wait for the card to refresh and try again.", vm.notice)
        assertEquals(null, vm.cardUpdatedAt)
    }

    private val writeIn get() = checkNotNull(javaClass.getResource("/screens/claude/captured-2214-robust/second.ansi")).readText()

    @Test fun aBlankLiveReadRefusesTypedInputWithoutClaimingAChange() = fixture(writeIn) {
        val card = shown()
        val other = card.choices.single { it.label == "Type something." }
        val feedback = mutableListOf<String>()
        ansiOverride = ""
        vm.answerTyped(vm.cardTarget("p1"), card, other, "Compact ledger", { feedback.add(it) }) {
            error("Unverified answer delivered")
        }
        drainUntil { vm.cardUpdatedAt != null || !vm.answerInFlight("p1") }

        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(listOf(QUESTION_UNVERIFIED_NOTE), feedback)
        assertEquals(QUESTION_UNVERIFIED_NOTE, vm.notice)
        assertEquals(null, vm.cardUpdatedAt)
    }

    @Test fun aBlankLiveReadKeepsTheStoredDraftAndItsOwnNote() = fixture(writeIn) {
        val card = shown()
        val target = checkNotNull(vm.cardTarget("p1"))
        val draft = AppViewModel.ChatAnswerDraft(target, card, card.choices.single { it.label == "Type something." }, "Compact ledger")
        vm.setChatAnswerDraft(target.server, "p1", draft)
        vm.flash(CHAT_DRAFT_STILL_WAITING)
        ansiOverride = ""
        vm.sendChatAnswerDraft(target, card, draft) { error("Unverified draft delivered") }
        drainUntil { vm.cardUpdatedAt != null || !vm.answerInFlight("p1") }

        assertTrue(sent.toString(), sent.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertEquals(draft, vm.chatAnswerDraft(target.server, "p1"))
        assertEquals(CHAT_DRAFT_STILL_WAITING, vm.notice)
        assertEquals(null, vm.cardUpdatedAt)
    }

    @Test fun aChangedQuestionWithTheSameOptionCarriesTheAnswerInsteadOfSending() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        frame = "Some earlier output\n\nDo you want to delete everything?\n \u276f 1. Yes\n   2. No"
        answer(card, target)
        assertTrue(sent.toString(), sent.isEmpty())
        // Never silent: the card's own carried-answer line says the question changed and what one tap does.
        assertEquals("Yes", vm.carriedAnswerFor("p1", displayed()))
    }

    @Test fun aCarriedAnswerDoesNotAlsoReportAChangedQuestion() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        val feedback = mutableListOf<String>()
        frame = proceed.replace("proceed?", "delete everything?")
        vm.answerChoice("p1", card, card.choices.first(), target = target, feedback = { feedback.add(it) })
        drainUntil { !vm.answerInFlight("p1") }

        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals("Yes", vm.carriedAnswerFor("p1", displayed()))
        assertTrue(feedback.toString(), feedback.isEmpty())
    }

    // Cause 6: each refusal says why.

    @Test fun aTapWhileLockedSaysTheAppIsLocked() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        locked(true)
        answer(card, target)
        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(LOCKED_ANSWER_NOTE, vm.notice)
    }

    @Test fun aTapAfterAnotherAgentTookThePaneSaysSo() = fixture(proceed) {
        readSelectedPane()
        val card = displayed()
        val target = checkNotNull(vm.paneTextTarget ?: vm.cardTarget("p1"))
        liveAgent = "codex"
        answer(card, target)
        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(OCCUPANT_REFUSAL, vm.notice)
    }

    private fun fixture(screen: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
