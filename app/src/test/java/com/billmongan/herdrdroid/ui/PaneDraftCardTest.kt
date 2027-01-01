package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.IdleMainLooperRule
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowToast

/** 2.1.0: the draft card sends only on a tap and clears only after a confirmation. */
@RunWith(AndroidJUnit4::class)
class PaneDraftCardTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var sends = 0
    private var clears = 0
    private val cleared = mutableListOf<String>()
    private val text = androidx.compose.runtime.mutableStateOf("first line\nsecond line")

    private fun show(canAct: Boolean = true, canClear: Boolean = true, sendNote: String? = null,
                     verified: Boolean = true, holdNote: String? = null, blockedNote: String? = null,
                     lastVerified: Boolean = false, literalLabel: Boolean = false, automaticNotice: Boolean = false,
                     partial: Boolean = false) = rule.setContent {
        val t = text.value.takeIf { verified }
        PaneDraftCard("Hermes", draft = t, text = text.value.takeIf { verified || lastVerified }, canAct = canAct, canClear = canClear, busy = null, sendNote = sendNote,
            onSend = { sends++ }, onClear = { clears++; cleared += it }, onShowTerminal = {}, holdNote = holdNote, blockedNote = blockedNote, lastVerified = lastVerified, literalLabel = literalLabel,
            automaticNotice = automaticNotice, partial = partial)
    }

    private fun clip(): String? {
        val cm = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
        return cm.primaryClip?.getItemAt(0)?.text?.toString()
    }

    @Test fun confirmClearsTheCapturedDraftAndADraftChangeDismissesIt() {
        show()
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithTag("pane-draft-confirm-text").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-clear").performClick()
        assertEquals(listOf("first line\nsecond line"), cleared)

        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithText("Clear the draft?").assertIsDisplayed()
        text.value = "something else"
        rule.waitForIdle()
        rule.onAllNodesWithText("Clear the draft?").assertCountEquals(0)
        assertEquals(1, clears)
    }

    @Test fun aVerifiedSlashDraftShowsTheExactTextInChatAndBeforeClear() {
        text.value = "/exit"
        show()
        rule.onNodeWithText("/exit").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithTag("pane-draft-confirm-text").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-clear").performClick()
        assertEquals(listOf("/exit"), cleared)
    }

    @Test fun theOpenSendQuestionSendsTheCurrentDraftAndClosesForAnotherPane() {
        val held = androidx.compose.runtime.mutableStateOf("pane1:old link")
        val sent = mutableListOf<String>()
        rule.setContent {
            PaneDraftCard("Hermes", draft = held.value, text = "hello there", canAct = true, canClear = true, busy = null, sendNote = null,
                onSend = { sent += it }, onClear = {}, onShowTerminal = {},
                sameTarget = { a, b -> a.substringBefore(':') == b.substringBefore(':') })
        }
        rule.onNodeWithTag("pane-draft-send").performClick()
        held.value = "pane1:new link"
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        assertEquals(listOf("pane1:new link"), sent)
        rule.onNodeWithTag("pane-draft-send").performClick()
        held.value = "pane2:new link"
        rule.waitForIdle()
        rule.onAllNodesWithText("Send the draft?").assertCountEquals(0)
    }

    @Test fun theOpenSendQuestionClosesWhenAnotherAgentTakesThePane() {
        val claude = com.billmongan.herdrdroid.herdr.Pane("p1", "t1", "w1", "claude", com.billmongan.herdrdroid.herdr.Status.IDLE, "demo", "/tmp/demo")
        val held = androidx.compose.runtime.mutableStateOf("srv" to claude)
        var sent = 0
        rule.setContent {
            PaneDraftCard("Claude", draft = held.value, text = "continue", canAct = true, canClear = true, busy = null, sendNote = null,
                onSend = { sent++ }, onClear = {}, onShowTerminal = {},
                sameTarget = { a, b -> sameDraftPane(a.first, a.second, b.first, b.second) })
        }
        rule.onNodeWithTag("pane-draft-send").performClick()
        held.value = "srv" to claude.copy(agent = "codex")
        rule.waitForIdle()
        rule.onAllNodesWithText("Send the draft?").assertCountEquals(0)
        assertEquals(0, sent)
    }

    @Test fun theOpenSendQuestionClosesWhenATypedRuleGrowsButNotForARedraw() {
        val words = androidx.compose.runtime.mutableStateOf("draw A─B")
        var sent = 0
        rule.setContent {
            PaneDraftCard("Claude", draft = "pane", text = words.value, canAct = true, canClear = true, busy = null, sendNote = null,
                onSend = { sent++ }, onClear = {}, onShowTerminal = {}, sameTarget = { _, _ -> true })
        }
        rule.onNodeWithTag("pane-draft-send").performClick()
        words.value = "draw\nA─B"
        rule.waitForIdle()
        rule.onAllNodesWithText("Send the draft?").assertCountEquals(1)
        words.value = "draw A──B"
        rule.waitForIdle()
        rule.onAllNodesWithText("Send the draft?").assertCountEquals(0)
        assertEquals(0, sent)
    }

    /** 2.3.0: an automatic message the app typed itself says so, instead of calling it the user's draft. */
    @Test fun anAutomaticMessageStillInTheBoxSaysSo() {
        text.value = "[FROM:inbox] inbox: 1. Run the inbox read, act on it, then continue your task."
        show(automaticNotice = true)
        rule.onNodeWithText("An automatic message is still in this box", substring = true).assertIsDisplayed()
    }

    /** 2.3.6: the note says why a tap waits, and Send stays tappable to take it at once. */
    @Test fun aSendNoteSaysWhyATapWaitsAndSendStaysTappable() {
        val note = "Sending waits: Enter could pick a highlighted command or suggestion instead. Finish it, or clear the draft."
        show(sendNote = note)
        rule.onNodeWithText(note).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled().performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        assertEquals(1, sends)
        rule.onNodeWithTag("pane-draft-clear").assertIsDisplayed()
    }

    @Test fun clearAsksFirstAndKeepItDoesNothing() {
        show()
        rule.onNodeWithText("Draft in the pane").assertIsDisplayed()
        rule.onNodeWithText("first line\nsecond line").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithText("Clear the draft?").assertIsDisplayed()
        assertEquals(0, clears)
        rule.onNodeWithText("Keep it").performClick()
        assertEquals(0, clears)
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithTag("pane-draft-confirm-clear").performClick()
        assertEquals(1, clears)
        assertEquals(0, sends)
        rule.onNodeWithText("Send draft").performClick()
        assertEquals(0, sends)
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        assertEquals(1, sends)
    }

    @Test fun sendAsksFirstCancelDoesNothingAndDraftChangeDismissesDialog() {
        show()
        rule.onNodeWithTag("pane-draft-send").performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-send-text").assertIsDisplayed()
        assertEquals(0, sends)
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(0, sends)

        rule.onNodeWithTag("pane-draft-send").performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        text.value = "edited before send"
        rule.waitForIdle()
        rule.onAllNodesWithText("Send the draft?").assertCountEquals(0)
        assertEquals(0, sends)
    }

    @Test fun noClearWithoutAKnownSafeClear() {
        show(canClear = false)
        rule.onNodeWithText("Send draft").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-clear").assertIsNotEnabled()
    }

    @Test fun anUnboundedDraftStillOffersSendAndTheTerminal() {
        show(canAct = false)
        rule.onNodeWithText("Show terminal").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled()
        rule.onAllNodesWithText("verify", substring = true).assertCountEquals(0)
        rule.onNodeWithTag("pane-draft-clear").assertIsNotEnabled()
    }

    /** 2.3.6: nothing was verified, so there is no text to act on and both buttons stay off. */
    @Test fun aHeldSendOffersNoActionsWhileNothingIsVerified() {
        show(verified = false, canAct = true, canClear = true, holdNote = "A held message is waiting for this draft.")
        rule.onNodeWithText("A held message is waiting for this draft.").assertIsDisplayed()
        rule.onNodeWithText("Waiting for a verified view of the draft.").assertIsDisplayed()
        rule.onNodeWithText("There may be unsent text in Hermes's input box at the computer.").assertIsDisplayed()
        rule.onAllNodesWithTag("pane-draft-send").assertCountEquals(0)
        rule.onAllNodesWithTag("pane-draft-clear").assertCountEquals(0)
        assertEquals(0, sends + clears)
    }

    /** A verified draft with no stable occupant has no text either, so neither button shows. */
    @Test fun noTextMeansNoButtonsEvenWhenTheCardShows() {
        show(verified = false, canAct = false, canClear = true)
        rule.onAllNodesWithTag("pane-draft-send").assertCountEquals(0)
    }

    @Test fun aQueuedMessageOffersTheVerifiedDraftActions() {
        show(holdNote = "A queued message is waiting for this draft.")
        rule.onNodeWithText("A queued message is waiting for this draft.").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").performClick()
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithTag("pane-draft-confirm-clear").performClick()
        assertEquals(1, sends)
        assertEquals(1, clears)
    }

    /** 2.3.6: a real question covers the input box, where Enter would answer it: the card says so and offers no send. */
    @Test fun anOpenQuestionHoldsTheTapUntilItIsAnswered() {
        // What AgentScreen passes for a draft held under an open question: [lastVerified] is its own display-only state.
        show(verified = false, lastVerified = true, canAct = true, canClear = true,
            blockedNote = "Answer the open question before sending or clearing the draft.")
        rule.onNodeWithText("Last verified draft. The open question covers the input box.").assertIsDisplayed()
        rule.onAllNodesWithTag("pane-draft-send").assertCountEquals(0)
        rule.onAllNodesWithTag("pane-draft-clear").assertCountEquals(0)
        rule.onNodeWithTag("pane-draft-blocked-note").assertIsDisplayed()
        rule.onAllNodesWithText("Clear the draft?").assertCountEquals(0)
        assertEquals(0, sends + clears)
    }

    /**
     * 2.3.6 A: with no draft left in the box, the watch's line still shows, alone, so "Sending" and the
     * honest unconfirmed verdict are not lost when the card's buttons go.
     */
    @Test fun theWatchLineShowsWithNoDraftAndNoButtons() {
        rule.setContent {
            PaneDraftCard("Hermes", draft = null, text = null, canAct = true, canClear = true, busy = null, sendNote = null,
                onSend = {}, onClear = {}, onShowTerminal = {},
                watching = "Couldn't confirm it went. The input box may still hold the draft.")
        }
        rule.onNodeWithTag("pane-draft-watching").assertIsDisplayed()
        rule.onAllNodesWithTag("pane-draft-send").assertCountEquals(0)
        rule.onAllNodesWithTag("pane-draft-clear").assertCountEquals(0)
    }

    /** 2.3.6: a panel left open is a wait, and a tap takes it at once. */
    @Test fun anOpenPanelIsANoteBesideTappableButtonsAndItsTapGoes() {
        show(blockedNote = "Close the open panel before sending or clearing the draft.")
        rule.onNodeWithTag("pane-draft-blocked-note").assertIsDisplayed()
        rule.onNodeWithText("Close the open panel before sending or clearing the draft.").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled().performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        assertEquals(1, sends)
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithTag("pane-draft-confirm-clear").performClick()
        assertEquals(1, clears)
    }

    @Test fun aLabelOnlyDraftSaysThePastedTextIsOutOfReachAndNeverCallsTheLabelTheMessage() {
        text.value = "[Pasted Content 1341 chars]"
        show()
        rule.onNodeWithTag("pane-draft-note").assertIsDisplayed()
        rule.onNodeWithText("shows only a label for pasted content", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        rule.onAllNodesWithText("This presses Enter once to send this text", substring = true).assertCountEquals(0)
        rule.onNodeWithText("what is in Hermes's input box", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        assertEquals(1, sends)
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithTag("pane-draft-confirm-clear").performClick()
        assertEquals(listOf("[Pasted Content 1341 chars]"), cleared)
    }

    @Test fun aLiteralTypedLabelIsNamedAsTypedWordsAndOrdinaryDraftsHaveNoNote() {
        text.value = "[Pasted Content 1341 chars]"
        show(literalLabel = true)
        rule.onNodeWithText("typed as plain text", substring = true).assertIsDisplayed()
    }

    @Test fun anOrdinaryDraftHasNoLabelNote() {
        show()
        rule.onAllNodesWithTag("pane-draft-note").assertCountEquals(0)
    }

    // ---- 2.3.6 (D): the pink card's Send draft stays tappable in every state --------------------

    /** 2.3.6: a status left stale by the server is a note, not a grey button. */
    @Test fun sendAndClearStayTappableUnderAStaleBlockedStatusWithNoQuestionOnScreen() {
        show(blockedNote = "Hermes is busy.")
        rule.onNodeWithTag("pane-draft-blocked-note").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled().performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-confirm-send").performClick()
        assertEquals(1, sends)
        rule.onNodeWithTag("pane-draft-clear").assertIsEnabled()
    }

    /** 2.3.6: the whole box out of view is a wait; the note says so and the tap opens. */
    @Test fun sendStaysEnabledWhenTheBoxHoldsMoreRowsThanTheScreenShows() {
        val note = "Sending waits: the box holds more rows than the screen shows, so the app reads it again. You can also send it at the computer."
        show(sendNote = note)
        rule.onNodeWithText(note).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled().performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
    }

    /** 2.3.6: Enter could pick a highlighted command or suggestion, so a tap waits rather than runs it. */
    @Test fun sendStaysEnabledWhereEnterWouldPickACommandOrSuggestion() {
        val note = "Sending waits: Enter could pick a highlighted command or suggestion instead. Finish it, or clear the draft."
        show(sendNote = note)
        rule.onNodeWithText(note).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled().performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
    }

    /** 2.3.6: a working agent is waited out by itself, so the tap is taken at once. */
    @Test fun sendStaysEnabledWhenTheAgentIsNotIdleYet() {
        val note = "Sending waits until Hermes is idle."
        show(sendNote = note)
        rule.onNodeWithText(note).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled().performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
    }

    /** 2.3.6: a read that failed is a wait, so both buttons stay tappable; an unknown box still takes Clear away. */
    @Test fun sendStaysEnabledWhenThePaneCouldNotBeReadAndClearKeepsItsOwnRule() {
        show(blockedNote = "The pane couldn't be read. Wait for a fresh view of the draft.")
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled()
        rule.onNodeWithTag("pane-draft-clear").assertIsEnabled()
    }

    /** 2.3.6: [canAct] is still what takes Clear away, and Send goes with it. */
    @Test fun clearIsOffWhileTheBoxIsUnknownAndSendGoesWithIt() {
        show(canAct = false)
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled()
        rule.onNodeWithTag("pane-draft-clear").assertIsNotEnabled()
    }

    /** 2.3.6: a send already running says so on the button and its waiting row goes with it. */
    @Test fun sendKeepsItsTapWhileASendIsAlreadyRunning() {
        rule.setContent {
            PaneDraftCard("Hermes", draft = "first line\nsecond line", text = "first line\nsecond line", canAct = true, canClear = true,
                busy = "send", sendNote = null, onSend = { sends++ }, onClear = {}, onShowTerminal = {})
        }
        rule.onNodeWithText("Sending…").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled().performClick()
        rule.onNodeWithText("Send the draft?").assertIsDisplayed()
    }

    /** 2.3.6: the waiting row offers Cancel while the send keeps its own lane. */
    @Test fun aWaitingSendStillSaysItGoesByItselfAndCanBeCancelled() {
        rule.setContent {
            PaneDraftCard("Hermes", draft = "first line\nsecond line", text = "first line\nsecond line", canAct = true, canClear = true,
                busy = com.billmongan.herdrdroid.DRAFT_WAITS, sendNote = null, onSend = { sends++ }, onClear = {}, onShowTerminal = {},
                onCancel = {})
        }
        rule.onNodeWithText("Waiting for the pane. It goes by itself.").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-cancel").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsEnabled()
    }

    @Test fun aLiteralLabelsDialogsUseTheOrdinaryWordsAndNeverSayTheAppCannotShowIt() {
        text.value = "[Pasted Content 1341 chars]"
        show(literalLabel = true)
        rule.onNodeWithTag("pane-draft-send").performClick()
        rule.onNodeWithText("This presses Enter once to send this text", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("can't show it", substring = true).assertCountEquals(0)
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithTag("pane-draft-clear").performClick()
        rule.onNodeWithText("This deletes this text", substring = true).assertIsDisplayed()
        rule.onAllNodesWithText("can't show or copy", substring = true).assertCountEquals(0)
    }

    @Test fun theNoteOnlyOffersClearWhenClearIsOn() {
        text.value = "[Pasted Content 1341 chars]"
        show(literalLabel = true, canClear = false)
        rule.onAllNodesWithText("Clear draft removes them", substring = true).assertCountEquals(0)
        rule.onNodeWithTag("pane-draft-note").assertIsDisplayed()
    }

    @Test fun anImageLabelIsCalledPastedContentNotPastedText() {
        text.value = "[Image #1]"
        show()
        rule.onNodeWithText("label for pasted content", substring = true).assertIsDisplayed()
    }

    // ---- 2.3.24: Copy puts the draft on the phone's clipboard --------------------------------

    /** 2.3.24: Copy takes the whole text the card shows, line breaks kept, and writes nothing to the pane. */
    @Test fun copyPutsTheWholeDraftOnTheClipboardWithItsLineBreaks() {
        show()
        rule.onNodeWithTag("pane-draft-copy").performClick()
        assertEquals("first line\nsecond line", clip())
        assertEquals("Copied", ShadowToast.getTextOfLatestToast())
        assertEquals(0, sends + clears)
    }

    /** 2.3.24: Copy works while Send and Clear are both off, since it never touches the pane. */
    @Test fun copyWorksWhenSendAndClearAreOff() {
        show(canAct = false, canClear = false)
        rule.onNodeWithTag("pane-draft-copy").assertIsEnabled().performClick()
        assertEquals("first line\nsecond line", clip())
        assertEquals("Copied", ShadowToast.getTextOfLatestToast())
    }

    /** 2.3.24: a box taller than its screen copies only what the app can see, and the notice says so. */
    @Test fun aPartialDraftCopySaysOnlyTheVisibleRowsWent() {
        show(partial = true)
        rule.onNodeWithTag("pane-draft-copy").performClick()
        assertEquals("first line\nsecond line", clip())
        assertEquals("Copied the visible rows", ShadowToast.getTextOfLatestToast())
    }

    /** 2.3.24: a paste label has no text the app can copy, so there is no Copy button and the note says why. */
    @Test fun aPasteLabelOffersNoCopyBecauseThePastedTextIsNotVisible() {
        text.value = "[Pasted Content 1341 chars]"
        show()
        rule.onAllNodesWithTag("pane-draft-copy").assertCountEquals(0)
        rule.onNodeWithText("shows only a label for pasted content", substring = true).assertIsDisplayed()
    }

    /** 2.3.24: words typed as plain text are real text, so Copy takes them like any other draft. */
    @Test fun aLiteralTypedLabelIsCopiedLikeAnyOtherDraft() {
        text.value = "[Pasted Content 1341 chars]"
        show(literalLabel = true)
        rule.onNodeWithTag("pane-draft-copy").performClick()
        assertEquals("[Pasted Content 1341 chars]", clip())
    }
}
