package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.SecretTarget
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.17 (the user, 2026-12-08: "one secret upload went to Claude instead of hermes even though I was on hermes").
 * Opened from a pane, the dialog took the first listed target when the open pane was not listed yet (its server
 * still reconnecting, so only another server's panes were listed): a Claude pane elsewhere. Now only the open pane,
 * or a destination the user picks, is ever the target.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class SendSecretOpenPane2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val claudeOther = SecretTarget("other", "w1:p5", "Other", "Claude")
    private val claudeHere = SecretTarget("mini", "w2:p5", "Mini", "Claude")
    private val hermesHere = SecretTarget("mini", "w2:p9", "Mini", "Hermes")
    private val hermesTelegram = SecretTarget("mini", "hermes:a", "Mini", "Weekly plan", null, null, hermesId = "a")
    private val open = { ts: List<SecretTarget> -> secretOpenTarget(ts, "mini", "w2:p9") }

    @Test fun onlyTheOpenPaneIsPreselected() {
        assertEquals(hermesHere, secretOpenTarget(listOf(claudeOther, claudeHere, hermesHere), "mini", "w2:p9"))
        assertNull(secretOpenTarget(listOf(claudeOther, claudeHere), "mini", "w2:p9"))
        assertNull(secretOpenTarget(listOf(hermesHere), null, "w2:p9"))
        assertNull(secretOpenTarget(listOf(hermesHere), "other", "w2:p9"))
        assertNull(secretOpenTarget(listOf(hermesTelegram), "mini", "hermes:a"))
    }

    @Test fun whileTheOpenHermesPaneIsNotListedNothingElseIsChosenOrSaved() {
        var sent: SecretTarget? = null
        rule.setContent {
            SendSecretDialog(listOf(claudeOther), null, { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {}, openPane = open)
        }
        rule.onNodeWithText(SECRET_OPEN_PANE_WAIT_TEXT).assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").assertIsNotEnabled()
        rule.runOnIdle { assertNull(sent) }
    }

    @Test fun afterAReconnectTheOpenHermesPaneIsPinnedNotTheFirstListed() {
        var sent: SecretTarget? = null
        var targets by mutableStateOf(listOf(claudeOther))
        rule.setContent {
            SendSecretDialog(targets, null, { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {}, openPane = open)
        }
        rule.runOnIdle { targets = listOf(claudeHere, hermesHere, claudeOther) }
        rule.onNodeWithText("Session: Hermes on Mini", substring = true).assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertEquals(hermesHere, sent) }
    }

    @Test fun switchingFromClaudeToHermesThenSendingGoesToHermes() {
        // The wrapper keys the dialog on the pane: opened on Hermes, the Claude pane listed first is never chosen.
        var sent: SecretTarget? = null
        rule.setContent {
            val ts = listOf(claudeHere, hermesHere)
            SendSecretDialog(ts, secretOpenTarget(ts, "mini", "w2:p9"), { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {}, openPane = open)
        }
        rule.onNodeWithText("Agent: Hermes", substring = true).assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertEquals(hermesHere, sent) }
    }

    @Test fun aReusedPaneIdOnReconnectIsLostNotSwapped() {
        var sent: SecretTarget? = null
        val conn1 = Any()
        val chosen = hermesHere.copy(connection = conn1)
        var targets by mutableStateOf(listOf(chosen))
        rule.setContent {
            SendSecretDialog(targets, chosen, { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {}, openPane = open)
        }
        rule.runOnIdle { targets = listOf(claudeOther, hermesHere.copy(connection = Any())) }
        rule.onNodeWithText(SECRET_DESTINATION_LOST_TEXT).assertExists()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").assertIsNotEnabled()
        rule.runOnIdle { assertNull(sent) }
    }

    @Test fun anExplicitPickOfAnotherAgentIsHonoured() {
        var sent: SecretTarget? = null
        rule.setContent {
            val ts = listOf(claudeHere, hermesHere)
            SendSecretDialog(ts, secretOpenTarget(ts, "mini", "w2:p9"), { t, _, _ -> sent = t; true }, { _, _, _ -> true }, {}, openPane = open)
        }
        rule.onNodeWithText("Agent: Hermes", substring = true).performClick()
        rule.onNodeWithText("Claude").performClick()
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertEquals(claudeHere, sent) }
    }

    /** 2.2.17 (the user, 2026-12-08): with the dialog open he wants to scroll the screen behind to see the latest output. */
    @Test fun hidingTheDialogLetsTheScreenBehindScrollAndKeepsTheSecret() {
        var sent: String? = null
        rule.setContent {
            Box {
                LazyColumn(Modifier.testTag("behind")) { items(100) { Text("output line $it") } }
                SendSecretDialog(listOf(hermesHere), hermesHere, { _, _, b -> sent = String(b); true }, { _, _, _ -> true }, {}, openPane = open)
            }
        }
        rule.onNode(hasContentDescription("Secret text") and hasSetTextAction()).performTextInput("value")
        rule.onNodeWithText("Hide to scroll").performClick()
        rule.onNodeWithText(SECRET_HIDDEN_TEXT).assertExists()
        rule.onNodeWithTag("behind").performScrollToIndex(90)
        rule.onNodeWithText("output line 90").assertIsDisplayed()
        rule.onNodeWithText("Show").performClick()
        rule.onNodeWithText("Save on server").performClick()
        rule.runOnIdle { assertEquals("what was entered before Hide is kept", "value", sent) }
    }
}
