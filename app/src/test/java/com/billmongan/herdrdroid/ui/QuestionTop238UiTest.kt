package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.3.8 (hd238-question-top): tall questions open at their end (answers in view), never cut off
 * question text with a cap or "Show the whole question", scroll smoothly up to line 1 via real
 * swipes, stay at line 1 across redraws and new chat rows, and swipe back to pick an answer.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class QuestionTop238UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun maskedAnsi(): String =
        checkNotNull(javaClass.getResource("/screens/claude/hd238-question-top/question-top-masked.ansi")).readText()

    /** Builds the ~687-char 8-row AskUserQuestion from the masked capture. */
    private fun longQuestionAnsi(): String {
        val base = maskedAnsi()
        val extraGutter = listOf(
            "  \u001b[0m\u001b[2m│\u001b[0m First lead line alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi",
            "  \u001b[0m\u001b[2m│\u001b[0m Second lead line omicron pi rho sigma tau upsilon phi chi psi omega alpha beta gamma delta",
            "  \u001b[0m\u001b[2m│\u001b[0m Third lead line reviewing every constraint and branch before the release train moves ahead",
            "  \u001b[0m\u001b[2m│\u001b[0m Fourth lead line confirming how the server and phone agree on the exact options shown here",
        ).joinToString("\n")
        val target = "  \u001b[0m\u001b[2m│\u001b[0m Lo'rs itam"
        assertTrue("capture contains expected gutter anchor", target in base)
        return base.replace(target, "$extraGutter\n$target")
    }

    private fun question3000Prompt(): Prompt {
        val text = generateSequence(1) { it + 1 }
            .map { "Part $it describes the exact deployment checks needed before release." }
            .runningReduce { a, b -> "$a $b" }
            .first { it.length >= 3000 } + " Which option should run?"
        val note = "This option " + "runs the verification path cleanly. ".repeat(6).trim()
        return Prompt(
            text,
            listOf(
                Choice("River", "1", false, description = note),
                Choice("Hill", "2", false, description = note),
                Choice("Submit", "3", false),
            ),
            selected = "1",
        )
    }

    private data class Case(
        val name: String,
        val prompt: Prompt,
        val firstWords: String,
        val lastButtonLabel: String,
        val pickLabel: String,
        val pickKey: String,
    )

    private fun maskedCase() = Case(
        "masked",
        detectPrompt(maskedAnsi(), true, "claude", "2.1.354")!!,
        firstWords = "Lo'rs itam 55%",
        lastButtonLabel = "Type something else",
        pickLabel = "Sitam etcon sec tetu",
        pickKey = "3",
    )

    private fun long687Case() = Case(
        "687",
        detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!,
        firstWords = "First lead line alpha",
        lastButtonLabel = "Type something else",
        pickLabel = "Sitam etcon sec tetu",
        pickKey = "3",
    )

    private fun long3000Case() = Case(
        "3000",
        question3000Prompt(),
        firstWords = "Part 1 describes",
        lastButtonLabel = "Submit",
        pickLabel = "Hill",
        pickKey = "2",
    )

    private fun sampleRows() = (1..12).map { i ->
        OneRow(TextItem("msg-$i", "Earlier conversation message number $i with enough text to fill the viewport."))
    }

    private fun headlineNode(c: Case) =
        rule.onNode(hasTestTag("card-headline") and hasText(c.firstWords, substring = true), useUnmergedTree = true)

    /** Controlled real finger drag on [scrollerTag] so swipes move steadily without a wild fling overshoot. */
    private fun dragStep(scrollerTag: String, down: Boolean) {
        rule.onNodeWithTag(scrollerTag).performTouchInput {
            val cx = centerX
            val fromY = if (down) height * 0.25f else height * 0.75f
            val toY = if (down) height * 0.68f else height * 0.32f
            down(Offset(cx, fromY))
            val steps = 8
            for (s in 1..steps) {
                advanceEventTime(35L)
                moveTo(Offset(cx, fromY + (toY - fromY) * s / steps))
            }
            advanceEventTime(160L)
            up()
        }
        rule.waitForIdle()
    }

    private fun swipeDownUntilHeadlineInView(scrollerTag: String, viewportTag: String, c: Case) {
        var lastTop = Float.NaN
        var stuck = 0
        repeat(45) {
            val viewport = rule.onNodeWithTag(viewportTag).getUnclippedBoundsInRoot()
            val headline = headlineNode(c).getUnclippedBoundsInRoot()
            if (headline.top >= viewport.top - 1.dp && headline.top < viewport.bottom) return
            val topVal = headline.top.value
            if (!lastTop.isNaN() && kotlin.math.abs(topVal - lastTop) < 0.5f) {
                if (++stuck >= 2) return
            } else {
                stuck = 0
            }
            lastTop = topVal
            dragStep(scrollerTag, down = headline.top < viewport.top)
        }
    }

    private fun swipeUpUntilButtonInView(scrollerTag: String, viewportTag: String, label: String) {
        var lastBottom = Float.NaN
        var stuck = 0
        repeat(45) {
            val viewport = rule.onNodeWithTag(viewportTag).getUnclippedBoundsInRoot()
            val btn = rule.onNode(hasText(label, substring = true) and hasClickAction()).getUnclippedBoundsInRoot()
            if (btn.top >= viewport.top - 1.dp && btn.bottom <= viewport.bottom + 1.dp) return
            val bottomVal = btn.bottom.value
            if (!lastBottom.isNaN() && kotlin.math.abs(bottomVal - lastBottom) < 0.5f) {
                if (++stuck >= 2) return
            } else {
                stuck = 0
            }
            lastBottom = bottomVal
            dragStep(scrollerTag, down = btn.top < viewport.top)
        }
    }

    private fun checkChat(c: Case, scale: Float) {
        val tag = "chat-${c.name}-$scale"
        var rows by mutableStateOf(sampleRows())
        var working by mutableStateOf(false)
        var active by mutableStateOf(c.prompt)
        val picked = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.fillMaxSize().testTag("chat-viewport")) {
                    val state = rememberLazyListState()
                    val follow = remember { ChatFollow() }
                    TranscriptChat(
                        rows = rows,
                        working = working,
                        workingLabel = if (working) "Thinking" else "",
                        agentName = "Claude",
                        pending = emptyList(),
                        more = false,
                        size = 15f,
                        family = FontFamily.Default,
                        actions = ChatActions(onQuote = {}),
                        footer = {
                            Column {
                                PromptQuestion(active, "Claude")
                                PromptCard(active, agent = "Claude", onChoice = { picked += it.keys }, onKey = {}, onTypeAnswer = {})
                            }
                        },
                        footerKey = chatFooterKey(active),
                        state = state,
                        follow = follow,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()

        // a. Opens at the end with the last answer button in view.
        val viewport = rule.onNodeWithTag("chat-viewport").getUnclippedBoundsInRoot()
        val lastBtn = rule.onNode(hasText(c.lastButtonLabel, substring = true) and hasClickAction())
        lastBtn.assertIsDisplayed()
        val lastBounds = lastBtn.getUnclippedBoundsInRoot()
        assertTrue(
            "$tag (a): last button (${lastBounds.top}..${lastBounds.bottom}) must be in viewport (${viewport.top}..${viewport.bottom})",
            lastBounds.bottom <= viewport.bottom + 2.dp && lastBounds.top >= viewport.top - 1.dp,
        )

        // b. Swipe down until the first line: no cut, first line fully displayed inside viewport.
        swipeDownUntilHeadlineInView("chat-viewport", "chat-viewport", c)
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        val body = rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot()
        val headline = headlineNode(c).getUnclippedBoundsInRoot()
        assertTrue(
            "$tag (b): question prose must not show card-body-more cut button",
            rule.onAllNodesWithTag("card-body-more").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "$tag (b): headline top (${headline.top}) must not be clipped above card-body top (${body.top})",
            headline.top >= body.top - 1.dp,
        )
        assertTrue(
            "$tag (b): first line (${headline.top}) must be inside viewport (${viewport.top}..${viewport.bottom})",
            headline.top >= viewport.top - 1.dp && headline.top < viewport.bottom,
        )
        headlineNode(c).assertIsDisplayed()

        // c. Redraw the card and append a chat row: first line stays in view, no pull-back.
        rule.runOnIdle {
            rows = rows + OneRow(TextItem("msg-after", "Agent wrote another status line while reading the top."))
            working = true
            active = active.copy(choices = active.choices.toList())
        }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        val headlineAfter = headlineNode(c).getUnclippedBoundsInRoot()
        assertTrue(
            "$tag (c): first line (${headlineAfter.top}) must stay inside viewport (${viewport.top}..${viewport.bottom}) after redraw + new row",
            headlineAfter.top >= viewport.top - 1.dp && headlineAfter.top < viewport.bottom,
        )
        headlineNode(c).assertIsDisplayed()

        // d. Swipe back down: answers reachable and tapping picks the right one.
        swipeUpUntilButtonInView("chat-viewport", "chat-viewport", c.pickLabel)
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        val pickBtn = rule.onNode(hasText(c.pickLabel, substring = true) and hasClickAction())
        pickBtn.assertIsDisplayed()
        pickBtn.performClick()
        rule.waitForIdle()
        assertEquals("$tag (d): tapping ${c.pickLabel} must pick key ${c.pickKey}", listOf(c.pickKey), picked)
    }

    private fun checkWaiting(c: Case, scale: Float) {
        val tag = "waiting-${c.name}-$scale"
        val source1 = QuestionSource(
            "s1", "Server", current = true,
            pane = Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "Claude", "/work", tabLabel = "claude", terminalId = "t1"),
        )
        val source2 = QuestionSource(
            "s1", "Server", current = true,
            pane = Pane("p2", "t2", "w1", "claude", Status.NEEDS_YOU, "Claude 2", "/work", tabLabel = "claude-2", terminalId = "t2"),
        )
        var entries by mutableStateOf(listOf(QuestionEntry(source1, EntryState.READY, 9_900_000L, prompt = c.prompt, target = Any())))
        var now by mutableLongStateOf(10_000_000L)
        val picked = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.fillMaxSize().testTag("waiting-viewport")) {
                    QuestionsList(
                        entries = entries,
                        now = now,
                        sending = { false },
                        scanningTallAsk = { false },
                        onScanTallAsk = {},
                        onOpen = {},
                        onPress = { _, _ -> },
                        onChoice = { _, _, choice -> picked += choice.keys },
                        onKey = { _, _, _ -> },
                        onType = { _, _, _ -> },
                    )
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()

        // a. Opens at the end with the last answer button in view.
        val viewport = rule.onNodeWithTag("waiting-viewport").getUnclippedBoundsInRoot()
        val lastBtn = rule.onNode(hasText(c.lastButtonLabel, substring = true) and hasClickAction())
        lastBtn.assertIsDisplayed()
        val lastBounds = lastBtn.getUnclippedBoundsInRoot()
        assertTrue(
            "$tag (a): last button (${lastBounds.top}..${lastBounds.bottom}) must be in viewport (${viewport.top}..${viewport.bottom})",
            lastBounds.bottom <= viewport.bottom + 2.dp && lastBounds.top >= viewport.top - 1.dp,
        )

        // b. Swipe down until the first line: no cut, first line fully displayed inside viewport.
        swipeDownUntilHeadlineInView("questions-list", "waiting-viewport", c)
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        val body = rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot()
        val headline = headlineNode(c).getUnclippedBoundsInRoot()
        assertTrue(
            "$tag (b): question prose must not show card-body-more cut button",
            rule.onAllNodesWithTag("card-body-more").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "$tag (b): headline top (${headline.top}) must not be clipped above card-body top (${body.top})",
            headline.top >= body.top - 1.dp,
        )
        assertTrue(
            "$tag (b): first line (${headline.top}) must be inside viewport (${viewport.top}..${viewport.bottom})",
            headline.top >= viewport.top - 1.dp && headline.top < viewport.bottom,
        )
        headlineNode(c).assertIsDisplayed()

        // c. Redraw the card and append another waiting entry: first line stays in view, no pull-back.
        rule.runOnIdle {
            now += 15_000L
            val redrawn = entries.first().let { e ->
                e.copy(readAt = e.readAt + 1_000L, prompt = e.prompt?.copy(choices = e.prompt!!.choices.toList()))
            }
            val extra = QuestionEntry(
                source2, EntryState.READY, now - 1_000L,
                prompt = Prompt("Second waiting question?", listOf(Choice("Okay", "1", false)), selected = "1"),
                target = Any(),
            )
            entries = listOf(redrawn, extra)
        }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        val headlineAfter = headlineNode(c).getUnclippedBoundsInRoot()
        assertTrue(
            "$tag (c): first line (${headlineAfter.top}) must stay inside viewport (${viewport.top}..${viewport.bottom}) after redraw",
            headlineAfter.top >= viewport.top - 1.dp && headlineAfter.top < viewport.bottom,
        )
        headlineNode(c).assertIsDisplayed()

        // d. Swipe back down: answers reachable and tapping picks the right one.
        swipeUpUntilButtonInView("questions-list", "waiting-viewport", c.pickLabel)
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        val pickBtn = rule.onNode(hasText(c.pickLabel, substring = true) and hasClickAction())
        pickBtn.assertIsDisplayed()
        pickBtn.performClick()
        rule.waitForIdle()
        assertEquals("$tag (d): tapping ${c.pickLabel} must pick key ${c.pickKey}", listOf(c.pickKey), picked)
    }

    @Test fun parserKeepsEveryQuestionRowOnBothCapturesAndReplacesPartialWithComplete() {
        val p1 = detectPrompt(maskedAnsi(), true, "claude", "2.1.354")
        assertNotNull("328-char capture must parse", p1)
        assertFalse("328-char capture must not be terminalReview", p1!!.terminalReview)
        assertTrue("328-char capture starts at first word: ${p1.question}", p1.question.startsWith("Lo'rs itam 55%"))
        assertTrue("328-char capture ends at question mark: ${p1.question}", p1.question.endsWith("Psumdolo?"))
        assertEquals(4, p1.choices.size)

        val p2 = detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")
        assertNotNull("687-char 8-row capture must parse", p2)
        assertFalse("687-char 8-row capture must not be terminalReview", p2!!.terminalReview)
        assertTrue("687-char capture starts at row 1: ${p2.question}", p2.question.startsWith("First lead line alpha"))
        assertTrue("687-char capture keeps original rows too: ${p2.question}", "Lo'rs itam 55%" in p2.question)
        assertEquals(4, p2.choices.size)

        val lines = longQuestionAnsi().lines()
        val partialScreen = lines.dropWhile { "nsect etur lore." !in it }.joinToString("\n")
        val partial = detectPrompt(partialScreen, true, "claude", "2.1.354")
        val complete = detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!
        assertTrue("complete prompt replaces partial and starts at row 1", complete.question.startsWith("First lead line alpha"))
        if (partial != null) {
            assertFalse("partial and complete must not share identical question text", partial.question == complete.question)
        }
    }

    @Test fun chatMaskedFont10() = checkChat(maskedCase(), 1.0f)
    @Test fun chatMaskedFont13() = checkChat(maskedCase(), 1.3f)
    @Test fun chatMaskedFont20() = checkChat(maskedCase(), 2.0f)
    @Test fun chat687Font10() = checkChat(long687Case(), 1.0f)
    @Test fun chat687Font13() = checkChat(long687Case(), 1.3f)
    @Test fun chat687Font20() = checkChat(long687Case(), 2.0f)
    @Test fun chat3000Font10() = checkChat(long3000Case(), 1.0f)
    @Test fun chat3000Font13() = checkChat(long3000Case(), 1.3f)
    @Test fun chat3000Font20() = checkChat(long3000Case(), 2.0f)

    @Test fun waitingMaskedFont10() = checkWaiting(maskedCase(), 1.0f)
    @Test fun waitingMaskedFont13() = checkWaiting(maskedCase(), 1.3f)
    @Test fun waitingMaskedFont20() = checkWaiting(maskedCase(), 2.0f)
    @Test fun waiting687Font10() = checkWaiting(long687Case(), 1.0f)
    @Test fun waiting687Font13() = checkWaiting(long687Case(), 1.3f)
    @Test fun waiting687Font20() = checkWaiting(long687Case(), 2.0f)
    @Test fun waiting3000Font10() = checkWaiting(long3000Case(), 1.0f)
    @Test fun waiting3000Font13() = checkWaiting(long3000Case(), 1.3f)
    @Test fun waiting3000Font20() = checkWaiting(long3000Case(), 2.0f)
}
