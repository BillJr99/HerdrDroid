package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.IdleMainLooperRule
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
                     lastVerified: Boolean = false, literalLabel: Boolean = false, automaticNotice: Boolean = false) = rule.setContent {
        val t = text.value.takeIf { verified }
        PaneDraftCard("Hermes", draft = t, text = text.value.takeIf { verified || lastVerified }, canAct = canAct, canClear = canClear, busy = null, sendNote = sendNote,
            onSend = { sends++ }, onClear = { clears++; cleared += it }, onShowTerminal = {}, holdNote = holdNote, blockedNote = blockedNote, lastVerified = lastVerified, literalLabel = literalLabel,
            automaticNotice = automaticNotice)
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
        text.value = "[FROM:inbox] inbox: 1. Run bill-inbox read, act on it, then continue your task."
        show(automaticNotice = true)
        rule.onNodeWithText("An automatic message is still in this box", substring = true).assertIsDisplayed()
    }

    @Test fun aSendNoteDisablesSendDraft() {
        show(sendNote = "Send draft is off: Enter could pick a highlighted command or suggestion instead.")
        rule.onNodeWithTag("pane-draft-send").assertIsNotEnabled()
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

    @Test fun aHeldSendShowsActionsDisabledWhileTheDraftIsUnverified() {
        show(verified = false, holdNote = "A held message is waiting for this draft.")
        rule.onNodeWithText("A held message is waiting for this draft.").assertIsDisplayed()
        rule.onNodeWithText("Waiting for a verified view of the draft.").assertIsDisplayed()
        rule.onNodeWithText("There may be unsent text in Hermes's input box at the computer.").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsNotEnabled()
        rule.onNodeWithTag("pane-draft-clear").assertIsNotEnabled()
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

    @Test fun anOpenQuestionShowsBothActionsButNeverTypesIntoIt() {
        show(verified = false, lastVerified = true,
            blockedNote = "Answer the open question before sending or clearing the draft.")
        rule.onNodeWithText("Last verified draft. The open question covers the input box.").assertIsDisplayed()
        rule.onNodeWithText("first line\nsecond line").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-send").assertIsNotEnabled()
        rule.onNodeWithTag("pane-draft-clear").assertIsNotEnabled()
        rule.onNodeWithText("Answer the open question before sending or clearing the draft.").assertIsDisplayed()
        rule.onAllNodesWithText("Clear the draft?").assertCountEquals(0)
        assertEquals(0, sends + clears)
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
}
