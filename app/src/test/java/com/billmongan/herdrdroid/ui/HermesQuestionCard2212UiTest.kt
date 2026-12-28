package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import com.billmongan.herdrdroid.hermes.HermesNativePromptStatus
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesNativePromptTarget
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.questions.GatewayPromptKey
import com.billmongan.herdrdroid.questions.HermesPromptActivity
import com.billmongan.herdrdroid.questions.HermesPromptCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.12: Hermes messaging prompts in the Questions view. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class HermesQuestionCard2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val now = 10_000_000L
    private val session = HermesSession("tg-one", "Telegram conversation", "", 0.0, "telegram", true, null)
    private fun card(native: HermesNativePrompt? = null) =
        HermesPromptCard("server", GatewayPromptKey("tg-one", "p", 3), session, approval = true, since = now - 60_000, native = native)

    @Test fun aMissingPreviewRetriesWithoutAnswering() {
        var shown = 0
        var answered = 0
        rule.setContent {
            QuestionsList(emptyList(), now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> },
                onKey = { _, _, _ -> }, onType = { _, _, _ -> }, hermes = listOf(card()),
                hermesCard = { c -> HermesQuestionCard(c, now, null, actionsAvailable = true, onShow = { shown++ }, onOpen = {}) { _, _ -> answered++ } })
        }
        rule.onNodeWithTag("questions-empty").assertDoesNotExist()
        rule.onNodeWithText("Hermes · Telegram").assertIsDisplayed()
        rule.onNodeWithTag("hermes-question-summary").assertIsDisplayed()
        rule.onNodeWithText("tg-one", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Show question").assertDoesNotExist()
        rule.onNodeWithText("Retry loading").performClick()
        rule.runOnIdle {
            assertEquals(1, shown)
            assertEquals(0, answered)
        }
    }

    @Test fun telegramQuestionIsVisibleBeforeAttachment() {
        val preview = com.billmongan.herdrdroid.questions.HermesPreview("Which garden?")
        rule.setContent {
            HermesQuestionCard(card().copy(approval = false, preview = preview), now, null, false,
                onShow = { error("unexpected attachment") }, onOpen = {}) { _, _ -> error("unexpected answer") }
        }
        rule.onNodeWithText("Which garden?").assertIsDisplayed()
        rule.onNodeWithText("Show question").assertDoesNotExist()
        rule.onNodeWithText("Reply").assertIsDisplayed()
    }

    @Test fun anAttachedPromptShowsItsCommandAndAnswersThroughTheGivenPath() {
        val answers = mutableListOf<String>()
        val native = HermesNativePrompt(HermesNativePromptTarget("tg-one", "p", 3, 0, Any(), Any()), HermesNativePromptKind.APPROVAL,
            "Permission required", "printf sample", null, listOf("once", "deny"), false)
        rule.setContent {
            HermesQuestionCard(card(native), now, null, actionsAvailable = true, onShow = {}, onOpen = {}) { v, _ -> answers += v }
        }
        rule.onNodeWithText("printf sample", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Deny").performClick()
        rule.runOnIdle { assertEquals(listOf("deny"), answers) }
    }

    @Test fun aRefusalRestoresTheDraftOnlyForThatPrompt() {
        val target = HermesNativePromptTarget("tg-one", "p", 3, 0, Any(), Any())
        val prompt = mutableStateOf(HermesNativePrompt(target, HermesNativePromptKind.CLARIFY,
            "Which checks?", null, null, listOf("Links", "Style"), true))
        val status = mutableStateOf<HermesNativePromptStatus?>(null)
        rule.setContent {
            HermesQuestionCard(card(prompt.value), now, status.value, true, {}, {}) { _, _ -> }
        }
        fun refuse() {
            rule.runOnIdle { status.value = HermesNativePromptStatus.SENDING }
            rule.onNodeWithTag("hermes-question-entry").assertDoesNotExist()
            rule.runOnIdle { status.value = HermesNativePromptStatus.REFUSED }
        }
        rule.onNodeWithText("Links").performClick()
        refuse()
        rule.onNodeWithText("Links").assertIsOn()
        rule.onNode(hasSetTextAction()).performTextInput("My reply")
        refuse()
        rule.onNodeWithText("My reply").assertExists()
        rule.runOnIdle { prompt.value = prompt.value.copy(target = target.copy(promptId = "next")) }
        rule.onNodeWithText("My reply").assertDoesNotExist()
    }

    @Test fun theEmptyViewListsAnswersFromThisPhone() {
        rule.setContent {
            QuestionsList(emptyList(), now, sending = { false }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> },
                onKey = { _, _, _ -> }, onType = { _, _, _ -> },
                hermesActivity = listOf(HermesPromptActivity(now - 5_000, "Telegram", true, "once")))
        }
        rule.onNodeWithTag("questions-empty").assertIsDisplayed()
        rule.onNodeWithText("Approved a Telegram command once", substring = true).assertIsDisplayed()
    }
}
