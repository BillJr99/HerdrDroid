package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertExists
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
        var draft = QuestionDraft()
        rule.setContent { QuestionField(0, prompt(), draft) { draft = it } }
        rule.onNodeWithText("A choice").assertExists()
        rule.onNodeWithText("Ship it?").assertExists()
        rule.onNodeWithText("Yes (recommended)").assertExists()
        rule.onNodeWithText("If you do not answer: Later").assertExists()
        rule.onNodeWithTag("question-skip-0").performClick()
        rule.onNodeWithText("Unskip").assertExists()
        assertTrue(0 in draft.skipped)
    }

    @Test fun typedTextIsKeptAsTheAnswer() {
        var draft = QuestionDraft()
        rule.setContent { QuestionField(0, prompt(), draft) { draft = it } }
        rule.onNodeWithTag("question-text-0").performTextInput("ship it myself")
        assertEquals("ship it myself", draft.texts[0])
    }

    @Test fun aDefaultedCardNeverLooksAnswered() {
        val item = QuestionItem("QN-0123abcd", "0".repeat(64), "w9:p1", "w9:t1", "helper", "", false,
            1, 2, "defaulted", listOf(prompt()), listOf(QuestionAnswer(0, "Later", null)), "default",
            delivered = false, acked = false, private = false)
        rule.setContent { QuestionDefaulted(item) }
        rule.onNodeWithText("No answer from the user. The agent goes on with its default: Later").assertExists()
        rule.onNodeWithTag("question-defaulted-QN-0123abcd").assertExists()
    }

    private fun assertTrue(value: Boolean) = org.junit.Assert.assertTrue(value)
    private fun assertEquals(a: Any?, b: Any?) = org.junit.Assert.assertEquals(a, b)
}
