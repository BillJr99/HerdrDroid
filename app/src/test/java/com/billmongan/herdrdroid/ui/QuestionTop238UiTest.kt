package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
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
 * 2.3.8 (hd238-question-top): proves why the first lines of a tall Claude AskUserQuestion were hidden
 * and verifies that parsing, CardBody, chat opening, and Waiting on you always show the question from
 * its first word across font scales 1.0, 1.3, and 2.0.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class QuestionTop238UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun maskedAnsi(): String =
        checkNotNull(javaClass.getResource("/screens/claude/hd238-question-top/question-top-masked.ansi")).readText()

    /** Builds the ~687-char 8-row AskUserQuestion (with 113/104/71-char descriptions) from the masked capture. */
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

    private fun sampleRows() = (1..12).map { i ->
        OneRow(TextItem("msg-$i", "Earlier conversation message number $i with enough text to fill the viewport."))
    }

    private fun checkChatOpensAtQuestionTop(prompt: Prompt, scale: Float, tag: String) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.fillMaxSize().height(500.dp).testTag("chat-viewport")) {
                    val state = rememberLazyListState()
                    val follow = remember { ChatFollow() }
                    TranscriptChat(
                        rows = sampleRows(),
                        working = false,
                        workingLabel = "",
                        agentName = "Claude",
                        pending = emptyList(),
                        more = false,
                        size = 15f,
                        family = FontFamily.Default,
                        actions = ChatActions(onQuote = {}),
                        footer = {
                            Column {
                                PromptQuestion(prompt, "Claude")
                                PromptCard(prompt, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
                            }
                        },
                        footerKey = chatFooterKey(prompt),
                        state = state,
                        follow = follow,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        rule.waitForIdle()
        val viewport = rule.onNodeWithTag("chat-viewport").getUnclippedBoundsInRoot()
        val body = rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot()
        val headline = rule.onNodeWithTag("card-headline", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "$tag: headline top (${headline.top}) must not be clipped above card-body top (${body.top})",
            headline.top >= body.top - 1.dp,
        )
        assertTrue(
            "$tag: first line of question (${headline.top}) must be visible inside chat viewport (${viewport.top}..${viewport.bottom})",
            headline.top >= viewport.top - 1.dp && headline.top < viewport.bottom,
        )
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

        // Half-drawn screen (top of dialog cut off, only last 2 gutter rows + options) followed by complete screen.
        val lines = longQuestionAnsi().lines()
        val partialScreen = lines.dropWhile { "nsect etur lore." !in it }.joinToString("\n")
        val partial = detectPrompt(partialScreen, true, "claude", "2.1.354")
        // Once the complete screen arrives, detectPrompt produces the full prompt with row 1 intact.
        val complete = detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!
        assertTrue("complete prompt replaces partial and starts at row 1", complete.question.startsWith("First lead line alpha"))
        if (partial != null) {
            assertFalse("partial and complete must not share identical question text", partial.question == complete.question)
        }
    }

    @Test fun chatOpensAtQuestionTopForMaskedCaptureFont1() =
        checkChatOpensAtQuestionTop(detectPrompt(maskedAnsi(), true, "claude", "2.1.354")!!, 1.0f, "masked-1.0")

    @Test fun chatOpensAtQuestionTopForMaskedCaptureFont13() =
        checkChatOpensAtQuestionTop(detectPrompt(maskedAnsi(), true, "claude", "2.1.354")!!, 1.3f, "masked-1.3")

    @Test fun chatOpensAtQuestionTopForLongQuestionFont1() =
        checkChatOpensAtQuestionTop(detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!, 1.0f, "long-1.0")

    @Test fun chatOpensAtQuestionTopForLongQuestionFont2() =
        checkChatOpensAtQuestionTop(detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!, 2.0f, "long-2.0")

    @Test fun waitingOnYouOpensAtFirstLineOfTallQuestion() {
        val p = detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                Box(Modifier.fillMaxSize().height(500.dp).testTag("waiting-viewport")) {
                    QuestionsList(
                        entries = listOf(
                            QuestionEntry(
                                QuestionSource(
                                    "s1", "Server", current = true,
                                    pane = Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "Claude", "/work", tabLabel = "claude", terminalId = "t1"),
                                ),
                                EntryState.READY, 9_900_000L, prompt = p, target = Any(),
                            ),
                        ),
                        now = 10_000_000L,
                        sending = { false },
                        scanningTallAsk = { false },
                        onScanTallAsk = {},
                        onOpen = {},
                        onPress = { _, _ -> },
                        onChoice = { _, _, _ -> },
                        onKey = { _, _, _ -> },
                        onType = { _, _, _ -> },
                    )
                }
            }
        }
        rule.waitForIdle()
        val viewport = rule.onNodeWithTag("waiting-viewport").getUnclippedBoundsInRoot()
        val body = rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot()
        val headline = rule.onNodeWithTag("card-headline", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("waiting: headline top (${headline.top}) >= card-body top (${body.top})", headline.top >= body.top - 1.dp)
        assertTrue("waiting: first line (${headline.top}) visible inside viewport (${viewport.top}..${viewport.bottom})",
            headline.top >= viewport.top - 1.dp && headline.top < viewport.bottom)
    }

    @Test fun question1ThenQuestion2ShowsSecondFromItsFirstLine() {
        val q1 = detectPrompt(maskedAnsi(), true, "claude", "2.1.354")!!
        val q2 = detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!
        var active by mutableStateOf(q1)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                Box(Modifier.fillMaxSize().height(500.dp).testTag("chat-viewport")) {
                    val state = rememberLazyListState()
                    val follow = remember { ChatFollow() }
                    TranscriptChat(
                        rows = sampleRows(),
                        working = false,
                        workingLabel = "",
                        agentName = "Claude",
                        pending = emptyList(),
                        more = false,
                        size = 15f,
                        family = FontFamily.Default,
                        actions = ChatActions(onQuote = {}),
                        footer = {
                            Column {
                                PromptQuestion(active, "Claude")
                                PromptCard(active, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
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
        rule.runOnIdle { active = q2 }
        rule.waitForIdle()
        val viewport = rule.onNodeWithTag("chat-viewport").getUnclippedBoundsInRoot()
        val headline = rule.onNodeWithTag("card-headline", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Q2 first line (${headline.top}) visible inside chat viewport (${viewport.top}..${viewport.bottom})",
            headline.top >= viewport.top - 1.dp && headline.top < viewport.bottom)
    }

    @Test fun partialReadReplacedByCompleteShowsFirstLine() {
        val complete = detectPrompt(longQuestionAnsi(), true, "claude", "2.1.354")!!
        val partial = complete.copy(
            question = complete.question.substringAfter("Lo'rs itam "),
            parts = complete.parts?.copy(
                blocks = complete.parts!!.blocks.map { it.copy(text = it.text.substringAfter("Lo'rs itam ")) },
            ),
            topOffScreen = true,
        )
        var active by mutableStateOf(partial)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                Box(Modifier.fillMaxSize().height(500.dp).testTag("chat-viewport")) {
                    val state = rememberLazyListState()
                    val follow = remember { ChatFollow() }
                    TranscriptChat(
                        rows = sampleRows(),
                        working = false,
                        workingLabel = "",
                        agentName = "Claude",
                        pending = emptyList(),
                        more = false,
                        size = 15f,
                        family = FontFamily.Default,
                        actions = ChatActions(onQuote = {}),
                        footer = {
                            Column {
                                PromptQuestion(active, "Claude")
                                PromptCard(active, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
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
        rule.runOnIdle { active = complete }
        rule.waitForIdle()
        val viewport = rule.onNodeWithTag("chat-viewport").getUnclippedBoundsInRoot()
        val headline = rule.onNodeWithTag("card-headline", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Complete question first line (${headline.top}) visible inside chat viewport (${viewport.top}..${viewport.bottom})",
            headline.top >= viewport.top - 1.dp && headline.top < viewport.bottom)
    }
}
