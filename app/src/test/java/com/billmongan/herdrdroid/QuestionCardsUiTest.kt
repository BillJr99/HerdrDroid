package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.billmongan.herdrdroid.questions.QuestionAnswer
import com.billmongan.herdrdroid.questions.QuestionItem
import com.billmongan.herdrdroid.questions.QuestionOption
import com.billmongan.herdrdroid.questions.QuestionPrompt
import com.billmongan.herdrdroid.ui.QuestionDefaulted
import com.billmongan.herdrdroid.ui.QuestionDraft
import com.billmongan.herdrdroid.ui.QuestionField
import com.billmongan.herdrdroid.ui.withRecommendations
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** hd-async-questions-1231 part 4: the queue card's states, one Compose test each. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class QuestionCardsUiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun prompt(text: String = "Ship it?", default: String? = "Later") = QuestionPrompt(
        "A choice", text, listOf(QuestionOption("Yes", "go"), QuestionOption("No", "wait")),
        multi = false, freeText = true, default = default)

    @Test fun anOpenCardShowsTheWordsTheRecommendedMarkTheDefaultAndASkip() {
        var draft by mutableStateOf(QuestionDraft())
        rule.setContent { QuestionField(0, prompt(), draft) { draft = it } }
        rule.onNodeWithText("A choice").assertExists()
        rule.onNodeWithText("Ship it?").assertExists()
        rule.onNodeWithText("Yes").assertExists()
        rule.onNodeWithText("No").assertExists()
        rule.onNodeWithText("If you do not answer: Later").assertExists()
        rule.onNodeWithTag("question-skip-0").performClick()
        rule.onNodeWithText("Unskip").assertExists()
        assertTrue(0 in draft.skipped)
    }

    @Test fun typedTextIsKeptAsTheAnswer() {
        var draft by mutableStateOf(QuestionDraft())
        rule.setContent { QuestionField(0, prompt(), draft) { draft = it } }
        rule.onNodeWithTag("question-text-0").performTextInput("ship it myself")
        assertEquals("ship it myself", draft.texts[0])
    }

    @Test fun anAgentRecommendationShowsTheLabelTheReasonAndASendButton() {
        var sent = false
        var draft by mutableStateOf(QuestionDraft())
        val p = prompt(default = null).copy(recommended = listOf("Yes"), recommendedReason = "It is the safe way.")
        rule.setContent { QuestionField(0, p, draft, agentPick = "Yes",
            agentReason = p.recommendedReason, onSendRecommended = { sent = true }, card = "card", change = { draft = it }) }
        rule.onNodeWithText("Yes (recommended)").assertExists()
        rule.onNodeWithText("Agent recommends: Yes").assertExists()
        rule.onNodeWithText("It is the safe way.").assertExists()
        rule.onNodeWithTag("send-recommended").performClick()
        assertTrue(sent)
    }

    @Test fun sendRecommendedOnTheFirstMarksOnlyTheFirst() {
        val item = QuestionItem("QN-0123abcd", "0".repeat(64), "w9:p1", "w9:t1", "helper", "", false,
            1, 2, "open", listOf(
                QuestionPrompt("One", "First?", listOf(QuestionOption("A", ""), QuestionOption("B", "")),
                    multi = false, freeText = false, default = null, recommended = listOf("A"), recommendedReason = "first"),
                QuestionPrompt("Two", "Second?", listOf(QuestionOption("C", ""), QuestionOption("D", "")),
                    multi = false, freeText = false, default = null, recommended = listOf("C"), recommendedReason = "second")),
            emptyList(), null, delivered = false, acked = false, private = false)
        val filled = QuestionDraft().withRecommendations(item, 0)
        assertEquals(listOf("A"), filled.picks[0]?.toList())
        assertTrue(filled.picks[1].isNullOrEmpty())
        // The second is still open, so nothing is sent.
        assertNull(filled.answers(item))
        // A draft the user already made on the second counts as answered, so the set can send.
        val both = filled.copy(picks = filled.picks + (1 to setOf("C")))
        assertEquals(listOf("A", "C"), both.answers(item)?.map { it.label })
    }

    @Test fun sendingTheRecommendationClearsASkipOnThatQuestion() {
        val item = QuestionItem("QN-0123abcd", "0".repeat(64), "w9:p1", "w9:t1", "helper", "", false,
            1, 2, "open", listOf(
                QuestionPrompt("One", "First?", listOf(QuestionOption("A", ""), QuestionOption("B", "")),
                    multi = false, freeText = false, default = null, recommended = listOf("A"), recommendedReason = "first")),
            emptyList(), null, delivered = false, acked = false, private = false)
        val filled = QuestionDraft(skipped = setOf(0)).withRecommendations(item, 0)
        assertTrue(0 !in filled.skipped)
        assertEquals(listOf("A"), filled.answers(item)?.map { it.label })
    }

    @Test fun aDefaultedCardNeverLooksAnswered() {
        val item = QuestionItem("QN-0123abcd", "0".repeat(64), "w9:p1", "w9:t1", "helper", "", false,
            1, 2, "defaulted", listOf(prompt()), listOf(QuestionAnswer(0, "Later", null)), "default",
            delivered = false, acked = false, private = false)
        rule.setContent { QuestionDefaulted(item) }
        rule.onNodeWithText("No answer from the user. The agent goes on with its default: Later").assertExists()
        rule.onNodeWithTag("question-defaulted-QN-0123abcd").assertExists()
    }

}
