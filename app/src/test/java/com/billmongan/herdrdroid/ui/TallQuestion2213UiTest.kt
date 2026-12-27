package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class TallQuestion2213UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun reviewPromptFromQ3LongDesc(): Prompt {
        val raw = checkNotNull(javaClass.getResource("/claudecorpus/q3-longdesc/t3-60x21.visible.ansi"))
            .readText()
        val prompt = detectPrompt(sanitizeStyledLivePaneText(raw), blocked = true, agent = "claude")!!.forCard()
        assertTrue(prompt.terminalReview)
        assertTrue(prompt.topOffScreen)
        assertTrue(prompt.choices.isEmpty())
        return prompt
    }

    private fun noTruncationUi() {
        rule.onAllNodesWithTag("card-scan-tall").assertCountEquals(0)
        rule.onAllNodesWithTag("card-scan-note").assertCountEquals(0)
        rule.onAllNodesWithText("Read the whole question", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Reading the whole question", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("taller than the terminal", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Show all").assertCountEquals(0)
    }

    @Test fun realTallReviewCardShowsNoReadButtonOrTallNoteAndKeepsShowTerminal() {
        val prompt = reviewPromptFromQ3LongDesc()
        var shown = 0
        rule.setContent {
            PromptCard(p = prompt, agent = "Claude", onScanTallAsk = { }, onChoice = {}, onKey = {}, onTypeAnswer = {},
                onShowTerminal = { shown++ })
        }
        noTruncationUi()
        // The incomplete card reports the clipped content and keeps explicit navigation available.
        rule.onNodeWithTag("card-review-note").assertIsDisplayed()
        rule.onNodeWithText("Start of the text is not available.").assertIsDisplayed()
        rule.onNodeWithText("Show terminal").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, shown) }
    }

    @Test fun clippedAskNoteShowsOnTheQuestionsListEntryToo() {
        val prompt = reviewPromptFromQ3LongDesc()
        val pane = Pane("p1", "tab-p1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1")
        val entry = QuestionEntry(QuestionSource("laptop", "Laptop", current = true, pane = pane), EntryState.READY, 9_900_000L,
            prompt = prompt, target = Any())
        rule.setContent {
            Column {
                QuestionsList(entries = listOf(entry), now = 10_000_000L, sending = { false }, scanningTallAsk = { false },
                    onScanTallAsk = { }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> })
            }
        }
        rule.onNodeWithText("Start of the text is not available.").performScrollTo().assertIsDisplayed()
    }

    @Test fun realTallReviewEntryInQuestionsListShowsItsWholeTextInAScrollAreaWithoutButtons() {
        val prompt = reviewPromptFromQ3LongDesc()
        val pane = Pane("p1", "tab-p1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1")
        val entry = QuestionEntry(QuestionSource("laptop", "Laptop", current = true, pane = pane), EntryState.READY, 9_900_000L,
            prompt = prompt, target = Any())
        rule.setContent {
            Column {
                QuestionsList(entries = listOf(entry), now = 10_000_000L, sending = { false }, scanningTallAsk = { false },
                    onScanTallAsk = { }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> })
            }
        }
        noTruncationUi()
        // 2.3.6: the body is cut, not clamped, and holds every block for a screen reader.
        rule.onNodeWithTag("card-body").assertExists()
        // Every text block of the question is composed (no 3-line clamp).
        val blocks = prompt.shownParts().blocks.filter { it.text.isNotBlank() }
        assertTrue(blocks.isNotEmpty())
        blocks.forEach { b ->
            val first = b.text.lines().first { it.isNotBlank() }.trim()
            assertTrue("missing: $first", rule.onAllNodesWithText(first, substring = true).fetchSemanticsNodes().isNotEmpty())
        }
        rule.onNodeWithText("Show terminal").performScrollTo().assertIsDisplayed()
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Measure wrapped text so the preview reaches its height limit.
    @Test fun veryTallAnswerableQuestionShowsEveryLineScrollsAndKeepsAnswersClickable() {
        val text = (1..120).joinToString("\n") { "Line $it of a very long question" }
        val prompt = Prompt(text, listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = "1")
        val pane = Pane("p1", "tab-p1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1")
        val entry = QuestionEntry(QuestionSource("laptop", "Laptop", current = true, pane = pane), EntryState.READY, 9_900_000L,
            prompt = prompt, target = Any())
        val picked = mutableListOf<String>()
        rule.setContent {
            Column {
                QuestionsList(entries = listOf(entry), now = 10_000_000L, sending = { false }, scanningTallAsk = { false },
                    onScanTallAsk = { }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, c -> picked += c.keys },
                    onKey = { _, _, _ -> }, onType = { _, _, _ -> })
            }
        }
        noTruncationUi()
        // 2.3.6: the END shows by the answers, the line opens all of it, and the answers stay clickable.
        rule.onNodeWithText("Line 120 of a very long question", substring = true).assertExists()
        rule.onNodeWithText("Show the whole question").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Line 1 of a very long question", substring = true).assertExists()
        rule.onNodeWithText("Yes", substring = true).performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf("1"), picked) }
    }
}
