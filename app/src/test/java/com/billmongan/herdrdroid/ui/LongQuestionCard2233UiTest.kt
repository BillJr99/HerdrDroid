package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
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

/** 2.2.33 (reported: "should allow scrolling of the question text"): all of a long question, a word that it scrolls, and its answers in reach. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // The text is measured, so that it wraps.
@Config(qualifiers = "w360dp-h640dp")
class LongQuestionCard2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun question(n: Int) = generateSequence(1) { it + 1 }.map { "Part $it tells what the garden plan needs before work starts." }
        .runningReduce { a, b -> "$a $b" }.first { it.length >= n } + " Which one?"
    private val note = "This choice " + "takes a while and needs care. ".repeat(12).trim()
    private fun ask(n: Int) = Prompt(question(n), listOf(Choice("River", "1", false, description = note), Choice("Hill", "2", false, description = note),
        Choice("Submit", "3", false)), selected = "1")

    private val picked = mutableListOf<String>()

    private fun check(n: Int, inQuestions: Boolean, scale: Float) {
        val p = ask(n)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                if (inQuestions) QuestionsList(entries = listOf(QuestionEntry(QuestionSource("laptop", "Laptop", current = true,
                    pane = Pane("p1", "tab-p1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1")),
                    EntryState.READY, 9_900_000L, prompt = p, target = Any())), now = 10_000_000L, sending = { false }, scanningTallAsk = { false },
                    onScanTallAsk = { }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, c -> picked += c.keys }, onKey = { _, _, _ -> }, onType = { _, _, _ -> })
                else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PromptQuestion(p, "Claude")
                    PromptCard(p, agent = "Claude", onChoice = { picked += it.keys }, onKey = {}, onTypeAnswer = {})
                }
            }
        }
        rule.waitForIdle()
        // 2.3.6: the cut shows the question's END next to the answers, the whole text stays composed
        // for a screen reader, and the card has no scroll box of its own.
        val text = rule.onNodeWithTag("card-headline", useUnmergedTree = true)
        text.assertTextContains(question(n))
        val bounds = text.getUnclippedBoundsInRoot()
        val preview = rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot()
        assertEquals(preview.bottom, bounds.bottom)
        val end = question(n).takeLast(40)
        rule.onNodeWithTag("card-headline", useUnmergedTree = true).assertTextContains(end, substring = true)
        val axis = rule.onNodeWithTag("card-body").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("the card body has no vertical scroll range: $axis", axis == null)
        if (inQuestions) rule.onNode(hasText("Submit", substring = true) and hasClickAction()).assertIsDisplayed()
        val cue = rule.onAllNodesWithTag("card-body-more").fetchSemanticsNodes().isNotEmpty()
        assertEquals("the cue appears exactly when text is cut", bounds.top < preview.top, cue)
        if (n >= 3000) assertTrue(cue)
        if (cue) {
            text.assertTextContains(question(n))
            rule.onNodeWithTag("card-body-more").performScrollTo().performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Show less").performScrollTo().assertIsDisplayed()
            assertEquals(text.getUnclippedBoundsInRoot().top, rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot().top)
            rule.onNodeWithText("Show less").performClick()
            rule.onNodeWithTag("card-body-more").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Show the whole question").assertExists()
            assertEquals(text.getUnclippedBoundsInRoot().bottom, rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot().bottom)
        }
        for (label in listOf("River", "Hill", "Submit")) {
            val b = rule.onNode(hasText(label, substring = true) and hasClickAction())
            b.performScrollTo().assertIsDisplayed()
        }
        rule.onNode(hasText("Submit", substring = true) and hasClickAction()).performClick()
        rule.runOnIdle { assertEquals(listOf("3"), picked) }
        val notes = rule.onAllNodesWithTag("choice-note", useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.Text].joinToString("") { t -> t.text } }
        assertEquals("the whole of both descriptions", listOf(note, note), notes)
    }

    @Test fun chat500() = check(500, false, 1f)
    @Test fun chat1000() = check(1000, false, 1f)
    @Test fun chat3000() = check(3000, false, 1f)
    @Test fun chat500LargeFont() = check(500, false, 1.8f)
    @Test fun chat3000LargeFont() = check(3000, false, 1.8f)
    @Test fun questions500() = check(500, true, 1f)
    @Test fun questions1000() = check(1000, true, 1f)
    @Test fun questions3000() = check(3000, true, 1f)
    @Test fun questions3000LargeFont() = check(3000, true, 1.8f)
    @Test @Config(qualifiers = "w900dp-h360dp") fun chat1000OnItsSide() = check(1000, false, 1f)
}
