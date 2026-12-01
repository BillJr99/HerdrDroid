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

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String, n: Int) =
        onAllNodesWithText(text).assertCountEquals(n)
}
