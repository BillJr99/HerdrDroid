package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.hermes.CONFIRM_ALWAYS_PHRASE
import com.billmongan.herdrdroid.hermes.GatewayPrompt
import com.billmongan.herdrdroid.hermes.gatewayPromptsFromSnapshot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.12 (the user: every agent's questions in the Questions view too): a prompt one of Hermes's messaging
 * conversations waits on is its own card there, answered through the same path as on the Hermes pane,
 * with the same typed confirmations; multi-select questions are answered with the chosen labels.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class HermesGatewayQuestions2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val events = mutableListOf<String>()

    private fun prompt(p: JSONObject): GatewayPrompt = checkNotNull(gatewayPromptsFromSnapshot(
        JSONObject().put("session_id", "demo-chat").put("subscription_id", "sub").put("prompts", JSONArray(listOf(p))),
        "demo-chat", "telegram")).single()

    private val approval get() = prompt(JSONObject().put("kind", "approval").put("prompt_id", "p-1").put("execution_generation", 3)
        .put("command", "echo demo").put("description", "Demo reason.").put("choices", JSONArray(listOf("once", "deny", "session", "always"))))

    private val multi get() = prompt(JSONObject().put("kind", "clarify").put("prompt_id", "q-1").put("execution_generation", 3)
        .put("question", "Which checks should run?").put("choices", JSONArray(listOf("Unit tests", "Lint", "Docs")))
        .put("multi_select", true))

    @androidx.compose.runtime.Composable
    private fun list(gateway: List<GatewayPrompt>) = Column {
        QuestionsList(
            emptyList(), 0L, sending = { false }, onOpen = {}, onPress = { _, _ -> },
            onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
            gateway = gateway,
            onGateway = { p, choice, answer, confirmed -> events += "${p.promptId}:$choice:$answer:$confirmed" },
        )
    }

    @Test fun internalApprovalOnlyConfirmsAlways() {
        val ask = com.billmongan.herdrdroid.hermes.Ask.Approval(1, "echo demo", "", listOf("once", "session", "always", "deny"))
        rule.setContent { ApprovalCard(ask) { events += it } }
        for (label in listOf("Allow once", "Allow for this session", "Deny")) {
            rule.onNodeWithText(label).performClick()
        }
        rule.onNodeWithText("Always allow").performClick()
        assertEquals(listOf("once", "session", "deny"), events)
        rule.onNodeWithText("Confirm").assertIsNotEnabled()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Always allow").performClick()
        rule.onNodeWithTag("gateway-confirm-phrase").performTextInput(CONFIRM_ALWAYS_PHRASE)
        rule.onNodeWithText("Confirm").assertIsEnabled().performClick()
        assertEquals(listOf("once", "session", "deny", "always"), events)
    }

    @Test fun aTelegramApprovalIsACardInTheQuestionsViewWithAllFourChoices() {
        rule.setContent { list(listOf(approval)) }
        rule.onNodeWithText("HERMES (TELEGRAM) WANTS TO RUN").assertIsDisplayed()
        rule.onNodeWithTag("questions-empty").assertDoesNotExist()
        for (label in listOf("Approve once", "Deny", "Approve for this session", "Always approve")) rule.onNodeWithText(label).assertExists()
        rule.onNodeWithText("Approve once").performClick()
        assertEquals(listOf("p-1:once:null:null"), events)
    }

    @Test fun alwaysApproveSendsOnlyOnceItsPhraseIsTyped() {
        rule.setContent { list(listOf(approval)) }
        rule.onNodeWithText("Always approve").performClick()
        rule.onNodeWithText("Confirm").assertIsNotEnabled()
        assertEquals(emptyList<String>(), events)
        rule.onNodeWithTag("gateway-confirm-phrase").performTextInput(CONFIRM_ALWAYS_PHRASE)
        rule.onNodeWithText("Confirm").assertIsEnabled().performClick()
        assertEquals(listOf("p-1:always:null:$CONFIRM_ALWAYS_PHRASE"), events)
    }

    @Test fun aMultiSelectQuestionSendsTheChosenLabelsAsHermesReadsThem() {
        rule.setContent { list(listOf(multi)) }
        rule.onNodeWithText("Which checks should run?").assertIsDisplayed()
        rule.onNodeWithText("Answer").assertIsNotEnabled()
        rule.onNodeWithText("Unit tests").performClick()
        rule.onNodeWithText("Docs").performClick()
        rule.onNodeWithText("Answer").assertIsEnabled().performClick()
        assertEquals(listOf("q-1:answer:[\"Unit tests\",\"Docs\"]:null"), events)
    }

    @Test fun typedTextOnAMultiSelectQuestionIsOneChoice() {
        rule.setContent { list(listOf(multi)) }
        rule.onNodeWithTag("gateway-typed-answer").performTextInput("my own check")
        rule.onAllNodesWithText("Send typed answer")[0].performClick()
        assertEquals(listOf("q-1:answer:[\"my own check\"]:null"), events)
    }
}
