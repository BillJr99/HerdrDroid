package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.SecretTarget
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.13 Send a secret: the Agent and Session drop-downs in the dialog (narrow width, see SendSecretDialog227Test). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class SendSecretDestination2213Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val claudeMini = SecretTarget("s1", "p1", "Mini", "Claude")
    private val claudeLab = SecretTarget("s2", "p4", "Lab", "Claude")
    private val codex = SecretTarget("s1", "p2", "Mini", "Codex")
    private val hermes = SecretTarget("s1", "hermes:a", "Mini", "Weekly plan", null, null, hermesId = "a")

    @Test fun theOpenPanesAgentAndSessionAreSelectedAndSavingGoesThere() {
        var sent: SecretTarget? = null
        rule.setContent {
            SendSecretDialog(listOf(claudeMini, claudeLab, codex), claudeLab, { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {})
        }
        rule.onNodeWithText("Agent: Claude", substring = true).assertExists()
        rule.onNodeWithText("Session: Claude on Lab", substring = true).assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertEquals(claudeLab, sent) }
    }

    @Test fun changingTheAgentOffersItsSessionsOnly() {
        var sent: SecretTarget? = null
        rule.setContent {
            SendSecretDialog(listOf(claudeMini, claudeLab, codex, hermes), claudeMini, { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {})
        }
        rule.onNodeWithText("Session: Claude on Mini", substring = true).performClick()
        rule.onNodeWithText("Claude on Lab").assertExists()
        rule.onAllNodesWithTextCount("Codex on Mini", 0)
        rule.onNodeWithText("Session: Claude on Mini", substring = true).performClick()
        rule.onNodeWithText("Agent: Claude", substring = true).performClick()
        rule.onNodeWithText("Hermes (Telegram)").performClick()
        rule.onNodeWithText("Agent: Hermes (Telegram)", substring = true).assertExists()
        rule.onNodeWithText("Session: Weekly plan on Mini", substring = true).assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertEquals(hermes, sent) }
    }

    @Test fun anAgentWithOneSessionHasNoSessionList() {
        rule.setContent { SendSecretDialog(listOf(claudeMini, codex), codex, { _, _, _ -> true }, { _, _, _ -> true }, {}) }
        rule.onNodeWithText("Session: Codex on Mini").assertExists().assertIsNotEnabled()
    }

    @Test fun nothingOpenSaysSoAndCannotSave() {
        rule.setContent { SendSecretDialog(emptyList(), null, { _, _, _ -> true }, { _, _, _ -> true }, {}) }
        rule.onNodeWithText(NO_SECRET_DESTINATION_TEXT).assertExists()
        rule.onNodeWithText("Agent: none available").assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").assertIsNotEnabled()
    }

    @Test fun whenHermesIsUnavailableTheDialogSaysWhy() {
        val note = "Hermes (Telegram) is unavailable: its gateway is offline."
        rule.setContent { SendSecretDialog(listOf(claudeMini, codex), claudeMini, { _, _, _ -> true }, { _, _, _ -> true }, {}, hermesNote = note) }
        rule.onNodeWithText(note).assertExists()
        rule.onNodeWithText("Agent: Claude", substring = true).performClick()
        rule.onNodeWithText("Codex").assertExists()
        rule.onAllNodesWithTextCount("Hermes (Telegram)", 0)
    }

    @Test fun aRefreshThatDropsTheChosenSessionDisablesSaveAndNeverRetargets() {
        // codex REVIEW2213SD BLOCK 1: removal, reconnect and pane reuse during the 1.5 s refresh.
        val pane = com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "claude", com.billmongan.herdrdroid.herdr.Status.IDLE, "", "/fixture", terminalId = "t1")
        val chosen = SecretTarget("s1", "p1", "Mini", "Claude", pane, "conn-1")
        val other = SecretTarget("s2", "p4", "Lab", "Claude", pane.copy(id = "p4", terminalId = "t4"), "conn-2")
        val list = androidx.compose.runtime.mutableStateOf(listOf(chosen, other))
        var sent: SecretTarget? = null
        rule.setContent { SendSecretDialog(list.value, chosen, { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {}) }
        rule.onNodeWithText("Session: Claude on Mini", substring = true).assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        for (replacement in listOf(
            listOf(other),                                                              // removed
            listOf(chosen.copy(connection = "conn-9"), other),                          // reconnected
            listOf(chosen.copy(pane = pane.copy(terminalId = "t-reused")), other),      // pane id reused by another process
        )) {
            list.value = replacement
            rule.waitForIdle()
            rule.onNodeWithText(SECRET_DESTINATION_LOST_TEXT).assertExists()
            rule.onNodeWithText("Session: no longer available", substring = true).assertExists()
            rule.onNodeWithText("Save on server").assertIsNotEnabled()
            rule.onAllNodesWithTextCount("Session: Claude on Lab", 0)
        }
        // The same destination again (the user's own connection and occupant): Save works and goes to the chosen target.
        list.value = listOf(chosen.copy(), other)
        rule.waitForIdle()
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertSame("the originally chosen target, never a refreshed copy", chosen, sent) }
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String, n: Int) =
        onAllNodesWithText(text).assertCountEquals(n)

    @Test fun aLostChoiceWithOneSessionLeftStillOffersItForTheUserToPick() {
        // codex REREVIEW2213SD 6fa5c432 BLOCK 3: one agent, one replacement session, the pinned one gone.
        val gone = SecretTarget("s1", "p9", "Mini", "Claude")
        val picks = secretPicks(listOf(claudeLab), "Claude", gone)
        assertTrue(picks.lost)
        assertNull("never auto-selected", picks.target)
        assertEquals(listOf(claudeLab), picks.sessions)
        assertTrue(secretSessionMenuEnabled(picks))
        // Not lost with a single session: nothing to choose.
        assertFalse(secretSessionMenuEnabled(secretPicks(listOf(claudeLab), "Claude", claudeLab)))
        // Lost and nothing left: nothing to offer.
        assertFalse(secretSessionMenuEnabled(secretPicks(emptyList(), "Claude", gone)))
    }

    @Test fun theSessionMenuOffersTheOnlyRemainingSessionWithoutDismissingTheDialog() {
        val gone = SecretTarget("s1", "p9", "Mini", "Claude")
        var sent: SecretTarget? = null
        rule.setContent {
            SendSecretDialog(listOf(claudeLab), gone, { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {})
        }
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").assertIsNotEnabled()
        rule.onNodeWithText("Session: no longer available", substring = true).performClick()
        rule.onNodeWithText("Claude on Lab").performClick()
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertEquals(claudeLab, sent) }
    }
}
