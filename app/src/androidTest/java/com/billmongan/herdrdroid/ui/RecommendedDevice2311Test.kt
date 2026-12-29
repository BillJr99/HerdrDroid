package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.questions.QuestionAdvice
import com.billmongan.herdrdroid.questions.Recommended
import com.billmongan.herdrdroid.questions.Recommendations
import com.billmongan.herdrdroid.questions.recommendedChoice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecommendedDevice2311Test {
    @get:Rule val rule = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun tearDown() {
        vm?.let { rule.runOnUiThread { it.clearForTest() } }
        vm = null
    }

    private fun card(prompt: Prompt, advice: QuestionAdvice?, sent: MutableList<String>) {
        val source = QuestionAdviceSource({ advice }, { null })
        rule.setContent {
            HerdrTheme(dark = false) {
                Surface {
                    CompositionLocalProvider(LocalQuestionAdvice provides source) {
                        PromptCard(prompt, agent = "Codex", onChoice = { sent += it.label }, onKey = {}, onTypeAnswer = {})
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun trustedCodexRecommendationIsMarkedGreenNotWords() {
        val sent = mutableListOf<String>()
        val prompt = checkNotNull(com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.detect("""
            |• Queued follow-up inputs
            |  Which cache should the build use?
            |  › 1. Rotate the Ferrite cache (Recommended)
            |    2. Keep the cache
            |    3. Other
            |  enter submit   ^] skip   shift+→ main prompt
        """.trimMargin()))
        card(prompt, advice = null, sent = sent)

        // The marker is not the raw words any more.
        rule.onAllNodesWithText("(Recommended)", substring = true, ignoreCase = true).assertCountEquals(0)
        // A recommendation semantics node exists on the card.
        val marked = rule.onNode(hasContentDescription("Codex recommends Rotate the Ferrite cache", substring = true))
        marked.assertIsDisplayed()
        assertTrue(
            "no recommendation content description on the marked choice",
            rule.onAllNodes(hasContentDescription("recommend", substring = true, ignoreCase = true)).fetchSemanticsNodes().isNotEmpty(),
        )
        // And the mark is drawn green: scan the choice's own image for a green pixel.
        val bitmap = marked.captureToImage().asAndroidBitmap().copy(android.graphics.Bitmap.Config.ARGB_8888, false)!!
        var green = false
        for (x in 0 until bitmap.width step 2) {
            for (y in 0 until bitmap.height step 2) {
                val c = bitmap.getPixel(x, y)
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff
                if (g > r + 25 && g > b + 25) { green = true; break }
            }
            if (green) break
        }
        assertTrue("the trusted recommendation mark is not green", green)
    }

    @Test fun queuedCoordinatorChoiceIsReadyBeforeOpeningThePicker() {
        val prompt = checkNotNull(com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.detect("""
            |? Which cache?
            |  • Rotate (Recommended)
            |  • Keep
            |
            |• Queued follow-up inputs
            |  ? 1 question · 8s
            |    shift+← to answer
        """.trimMargin()))
        val sent = mutableListOf<String>()
        card(prompt, checkNotNull(com.billmongan.herdrdroid.questions.ownRecommendation(prompt)), sent)
        rule.onNode(hasContentDescription("Coordinator recommends Rotate")).assertIsDisplayed()
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag("send-recommended").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Rotate (Recommended)"), sent)
    }

    @Test fun oneRecommendedQuestionSendsExactlyThatAnswer() {
        val sent = mutableListOf<String>()
        val prompt = Prompt("Which cache should the build use?", listOf(Choice("Rotate", "1", false), Choice("Keep", "2", false)), selected = "1")
        card(prompt, advice = QuestionAdvice(listOf("Rotate"), "It fits the plan."), sent = sent)

        rule.onNodeWithTag("send-recommended").assertIsDisplayed()
            .assertTextContains("Send recommended: Rotate", substring = true)
        rule.onAllNodesWithTag("send-recommended").assertCountEquals(1)
        rule.onNodeWithTag("send-recommended").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Rotate"), sent)
    }

    @Test fun museManualPermissionShowsAdviceWithoutABatchButton() {
        rule.runOnUiThread { vm = AppViewModel(app) }
        val once = "Allow this stage once (y)"
        val manual = com.billmongan.herdrdroid.questions.LeftOut(
            "Muse on Desk", com.billmongan.herdrdroid.questions.OwnWhy.PERMISSION,
            QuestionAdvice(listOf(once), "Read the status once."),
        )
        val drawn = Recommendations(emptyList(), listOf(manual), total = 1)
        rule.setContent { HerdrTheme(dark = false) { Surface { RecommendedBar(vm!!, drawn, "list") } } }
        rule.onNodeWithTag("manual-recommendation").assertIsDisplayed().assertTextContains(once, substring = true)
        rule.onAllNodesWithTag("answer-coordinator").assertCountEquals(0)
        rule.onAllNodesWithTag("answer-recommended").assertCountEquals(0)
    }

    @Test fun severalRecommendationsShowOneAnswerAllButton() {
        rule.runOnUiThread { vm = AppViewModel(app) }
        val picks = listOf(
            Recommended("q1", "srv", "Desk", "Codex", "Which cache?", "Rotate", "Codex", listOf("stamp-1")),
            Recommended("q2", "srv", "Desk", "Codex", "Which target?", "Staging", "Codex", listOf("stamp-2")),
        )
        val drawn = Recommendations(picks, left = emptyList(), note = null, total = 2)
        rule.setContent { HerdrTheme(dark = false) { Surface { RecommendedBar(vm!!, drawn, "list") } } }
        rule.waitForIdle()

        rule.onAllNodesWithTag("recommended-row").assertCountEquals(2)
        rule.onAllNodesWithTag("answer-recommended").assertCountEquals(1)
        rule.onNodeWithTag("answer-recommended").assertIsDisplayed()
            .assertTextContains("Send all recommended (2)", substring = true)
    }

    @Test fun aChangedPromptTakesTheSendButtonWithIt() {
        val sent = mutableListOf<String>()
        var prompt by mutableStateOf(Prompt("Which cache?", listOf(Choice("Rotate", "1", false), Choice("Keep", "2", false)), selected = "1"))
        var advice by mutableStateOf<QuestionAdvice?>(QuestionAdvice(listOf("Rotate"), "It fits."))
        val source = QuestionAdviceSource({ advice }, { null })
        rule.setContent {
            HerdrTheme(dark = false) {
                Surface {
                    CompositionLocalProvider(LocalQuestionAdvice provides source) {
                        PromptCard(prompt, agent = "Codex", onChoice = { sent += it.label }, onKey = {}, onTypeAnswer = {})
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("send-recommended").assertExists()

        // The prompt changes under the card: the old answer and its send go together.
        rule.runOnIdle {
            prompt = Prompt("Which target?", listOf(Choice("Staging", "1", false), Choice("Production", "2", false)), selected = "1")
            advice = null
        }
        rule.waitForIdle()
        rule.onNodeWithTag("send-recommended").assertDoesNotExist()
        rule.onAllNodesWithText("Send recommended: Rotate", substring = true).assertCountEquals(0)
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun onlyTheHighlightedRecommendedRowIsTrusted() {
        val marked = Choice("Rotate the Ferrite cache (Recommended)", "1", false)
        val prompt = Prompt(
            "Which cache?", listOf(marked, Choice("Keep the cache", "2", false)),
            selected = "1", selectedAssumed = false, codexQuestion = true, codexQueued = true, codexPickerOpen = true,
        )
        assertEquals("1", recommendedChoice(prompt)?.keys)
        assertNull("another highlighted row is not the recommendation", recommendedChoice(prompt.copy(selected = "2")))
        assertNull("an assumed highlight vouches for nothing", recommendedChoice(prompt.copy(selectedAssumed = true)))
        assertEquals("an app-owned card with the same highlight is trusted", "1", recommendedChoice(prompt.copy(appOwned = true))?.keys)
    }
}
