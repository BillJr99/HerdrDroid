package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class HermesExternalPrompt2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun standingAndSessionApprovalsRequireSeparateConfirmation() {
        val answers = mutableListOf<Pair<String, Boolean>>()
        rule.setContent {
            ExternalHermesApproval(
                title = "Run a command", command = "printf example", description = "Print a sample.",
                choices = listOf("once", "session", "always", "deny"), enabled = true, status = null,
            ) { value, confirmed -> answers += value to confirmed }
        }

        rule.onNodeWithText("Allow once").performClick()
        rule.onNodeWithText("Deny").performClick()
        rule.onNodeWithText("Allow for this session").performClick()
        rule.onNodeWithText("Allow for this session?").assertExists()
        rule.runOnIdle { assertEquals(listOf("once" to false, "deny" to false), answers) }
        rule.onNodeWithText("Confirm approval").performClick()

        rule.onNodeWithText("Always allow").performClick()
        rule.onNodeWithText("Always allow this approval?").assertExists()
        rule.onNodeWithText("permanent allowlist", substring = true).assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertEquals(listOf("once" to false, "deny" to false, "session" to true), answers) }
        rule.onNodeWithText("Always allow").performClick()
        rule.onNodeWithText("Confirm approval").performClick()
        rule.runOnIdle {
            assertEquals(listOf("once" to false, "deny" to false, "session" to true, "always" to true), answers)
        }
    }

    @Test fun clippedCommandOffersOnlyDenyEvenIfBroaderChoicesWereAdvertised() {
        val answers = mutableListOf<Pair<String, Boolean>>()
        rule.setContent {
            ExternalHermesApproval(
                title = "Run a command", command = null, description = "Print a sample.",
                choices = listOf("once", "session", "always", "deny"), enabled = true, status = null,
            ) { value, confirmed -> answers += value to confirmed }
        }
        rule.onNodeWithText("Allow once").assertDoesNotExist()
        rule.onNodeWithText("Allow for this session").assertDoesNotExist()
        rule.onNodeWithText("Always allow").assertDoesNotExist()
        rule.onNodeWithText("The full command is unavailable.", substring = true).assertExists()
        rule.onNodeWithText("Deny").performClick()
        rule.runOnIdle { assertEquals(listOf("deny" to false), answers) }
    }

    @Test fun missingBridgeKeepsPromptTextVisibleAndHidesAnswerControls() {
        rule.setContent {
            ExternalHermesApproval(
                title = "Run a command", command = "printf sample", description = "Print a sample.",
                choices = listOf("once", "session", "always", "deny"), enabled = true, status = null,
                actionsAvailable = false,
            ) { _, _ -> error("Unexpected approval answer") }
        }
        rule.onNodeWithText("Print a sample.").assertExists()
        rule.onNodeWithText("Approvals need the herdr-bridge plugin.", substring = true).assertExists()
        rule.onNodeWithText("Allow once").assertDoesNotExist()
        rule.onNodeWithText("Allow for this session").assertDoesNotExist()
        rule.onNodeWithText("Always allow").assertDoesNotExist()
        rule.onNodeWithText("Deny").assertDoesNotExist()
    }

    @Test fun multiSelectSubmitsAJsonArrayAndSkipSubmitsAnEmptyAnswer() {
        val answers = mutableListOf<String>()
        rule.setContent {
            ExternalHermesClarify(
                title = "Which checks should run?", description = null,
                choices = listOf("Style", "Unit tests", "Links"), multiSelect = true, enabled = true, status = null,
            ) { answers += it }
        }
        rule.onNodeWithText("Answer").assertIsNotEnabled()
        rule.onNodeWithText("Links").assertIsOff().performClick().assertIsOn()
        rule.onNodeWithText("Style").performClick().assertIsOn()
        rule.onNodeWithText("Unit tests").performClick().assertIsOn().performClick().assertIsOff()
        rule.onNodeWithText("Answer").performClick()
        rule.onNodeWithText("Skip").performClick()
        rule.runOnIdle { assertEquals(listOf("[\"Style\",\"Links\"]", ""), answers) }
    }
    @Test fun typingInMultiSelectClearsCheckboxesAndSubmitsOneLiteralAnswer() {
        val answers = mutableListOf<String>()
        val typed = """["literal","text"]"""
        rule.setContent {
            ExternalHermesClarify(
                title = "Choose or type", description = null,
                choices = listOf("Style", "Links"), multiSelect = true, enabled = true, status = null,
            ) { answers += it }
        }
        rule.onNodeWithText("Style").performClick().assertIsOn()
        rule.onNode(hasSetTextAction()).performTextInput(typed)
        rule.onNodeWithText("Style").assertIsOff()
        rule.onNodeWithText("Links").assertIsOff()
        rule.onNodeWithText("Answer").performClick()
        rule.runOnIdle {
            assertEquals(listOf(org.json.JSONArray(listOf(typed)).toString()), answers)
        }
    }
}
