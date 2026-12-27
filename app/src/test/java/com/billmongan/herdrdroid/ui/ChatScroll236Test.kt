package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.3.6: the chat scrolls with a long question card on screen.
 *
 * One scroller: a drag that starts on the card's text moves the chat, not an inner box, and a tall
 * question is cut at the card's cap with one line that opens it in place.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // The text is measured, so that it wraps.
@Config(qualifiers = "w360dp-h640dp")
class ChatScroll236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val longQuestion = (1..60).joinToString("\n") { "question line $it" }
    private val script = (1..60).joinToString("\n") { "echo line$it" }

    private fun questionParts(text: String = longQuestion, kind: QKind = QKind.HEADING) =
        QuestionParts(emptyList(), listOf(QBlock(kind, text)))

    /** A transcript whose card sits part way down, so the list can be dragged. */
    @Composable
    private fun Transcript(parts: QuestionParts) {
        val state = rememberLazyListState()
        MaterialTheme {
            LazyColumn(state = state, modifier = Modifier.testTag("chat-list")) {
                items(40) { row ->
                    if (row == 5) CardBody(parts, null) else Text("message $row")
                }
            }
        }
        // The test reads the list through this hook; the drag is real either way.
        listState = state
    }

    /** The card alone, on screen. */
    @Composable
    private fun Question(parts: QuestionParts) {
        MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { CardBody(parts, null) } }
    }

    private fun checkFullQuestion() {
        val body = rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot()
        val text = rule.onNodeWithTag("card-headline").getUnclippedBoundsInRoot()
        assertEquals("the first line starts at the top of card-body", body.top, text.top)
        assertEquals("the final line ends at the bottom of card-body", body.bottom, text.bottom)
        rule.onNodeWithTag("card-headline").assertTextContains(QuestionText.prose(longQuestion))
        rule.onNodeWithTag("card-body-more").assertDoesNotExist()
        rule.onAllNodesWithText("Show the whole question").assertCountEquals(0)
    }

    /** A @Test body is not a composable context, so every setContent goes through these. */
    private fun question(parts: QuestionParts) {
        rule.setContent { Question(parts) }
        rule.waitForIdle()
    }

    private fun chat(parts: QuestionParts) {
        rule.setContent { Transcript(parts) }
        rule.waitForIdle()
    }

    /** A drag that starts on the question text must move the chat, not the card. */
    @Test
    fun aDragOnTheQuestionTextScrollsTheChat() {
        chat(questionParts())
        val start = listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset
        rule.onNodeWithTag("card-headline").performTouchInput { swipeUp() }
        rule.waitForIdle()
        val after = listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset
        assertTrue("the chat moved when the drag started on the question: $start -> $after", start != after)
    }

    /** A fling on the card scrolls the chat too, and the card has no scroller of its own. */
    @Test
    fun aFlingOnTheCardScrollsTheChatAndTheCardHasNoScroller() {
        chat(questionParts())
        val axis = rule.onNodeWithTag("card-body").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("the card body has no vertical scroll range: $axis", axis == null)
        val start = listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset
        rule.onNodeWithTag("card-body").performTouchInput { swipeUp() }
        rule.waitForIdle()
        val after = listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset
        assertTrue("a fling on the card moved the chat: $start -> $after", start != after)

    }

    /** 2.3.8: a tall question draws in full with no cut; its raw screen view keeps its own preview. */
    @Test
    fun aLongQuestionDrawsInFullAndRawViewKeepsItsPreview() {
        question(questionParts())
        checkFullQuestion()
        rule.onNodeWithTag("card-raw-toggle").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("card-body-more").assertIsDisplayed()
        rule.onNodeWithText("Show the whole raw view").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Show less").performScrollTo().assertIsDisplayed()
    }

    /** Opening and closing a command preview holds the place: the chat does not move. */
    @Test
    fun openingAndClosingHoldsThePlace() {
        chat(questionParts(text = script, kind = QKind.COMMAND))
        val at = listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset
        rule.onNodeWithText("Show the whole command").performClick()
        rule.waitForIdle()
        assertEquals(at, listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset)
        // The expanded text puts the button below the viewport. Invoke its action without
        // scrolling the list, so the position check measures only the change in card height.
        rule.onNodeWithText("Show less").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertEquals(at, listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset)
        rule.onNodeWithText("Show the whole command").assertIsDisplayed()
    }


    /** A new command starts shut, even when the one above it was left open. */
    @Test
    fun anotherCommandStartsShut() {
        val current = mutableStateOf(questionParts(text = script, kind = QKind.COMMAND))
        rule.setContent { Question(current.value) }
        rule.onNodeWithText("Show the whole command").performClick()
        rule.runOnIdle { current.value = questionParts(text = script + "\necho more", kind = QKind.COMMAND) }
        rule.onNodeWithText("Show less").assertExists()
        rule.runOnIdle { current.value = questionParts(text = (1..60).joinToString("\n") { "echo other$it" }, kind = QKind.COMMAND) }
        rule.onNodeWithText("Show the whole command").assertIsDisplayed()
        rule.onAllNodesWithText("Show less").assertCountEquals(0)
    }

    /** A command shows its START beside the Run button, and its line opens all of it. */
    @Test
    fun aCommandShowsItsStartAndOpensWithItsOwnLine() {
        question(questionParts(text = script, kind = QKind.COMMAND))
        rule.onNodeWithTag("card-code-more").assertIsDisplayed()
        val preview = rule.onNodeWithTag("card-code-cut").getUnclippedBoundsInRoot()
        val content = rule.onNodeWithTag("card-code-cut-content").getUnclippedBoundsInRoot()
        assertEquals(preview.top, content.top)
        assertTrue(content.bottom > preview.bottom)
        rule.onNodeWithText(script).assertExists()
        rule.onNodeWithTag("card-code-more").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(script, substring = true).assertExists()
        rule.onNodeWithText("Show less").performScrollTo().assertIsDisplayed()
    }

    /** The command's sideways scroll stays: a long row still reaches its end. */
    @Test
    fun aLongCodeRowStillScrollsSideways() {
        val row = "echo " + "x".repeat(400)
        question(questionParts(text = row, kind = QKind.COMMAND))
        val before = rule.onNodeWithTag("card-code-horizontal").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
        assertTrue("the code box has a sideways scroll range", before != null && before.maxValue() > 0f)
        rule.onNodeWithTag("card-code-horizontal").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        val after = rule.onNodeWithTag("card-code-horizontal").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
        assertTrue("the sideways scroll moved: $before -> $after", after != null && after.value() > 0f)
    }

    /** At 360 dp with a large font, question text still draws in full without a cut. */
    @Test
    fun aLargeFontStillDrawsTheFullQuestion() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                Question(questionParts())
            }
        }
        rule.waitForIdle()
        checkFullQuestion()
    }

    /** A card that fits has no edge and no line. */
    @Test
    fun aCardThatFitsHasNoEdgeAndNoLine() {
        question(questionParts(text = "Short question?"))
        rule.onNodeWithTag("card-body-more").assertDoesNotExist()
        rule.onNodeWithTag("card-body-more-edge").assertDoesNotExist()
    }

    /** One line of question: the card is exactly the text's height, with no spare room. */
    @Test
    fun aOneLineQuestionTakesOnlyItsOwnHeight() {
        val one = "One line?"
        question(questionParts(text = one))
        val body = rule.onNodeWithTag("card-body").fetchSemanticsNode().size.height
        val text = rule.onNodeWithTag("card-headline").fetchSemanticsNode().size.height
        assertEquals("the card body is the text's height, not the cap", text, body)
        rule.onNodeWithTag("card-body-more").assertDoesNotExist()
    }

    /** The keyboard up shrinks the window: question text still draws in full without a cut. */
    @Test
    @Config(qualifiers = "w360dp-h320dp")
    fun withTheKeyboardUpTheQuestionStillDrawsInFull() {
        question(questionParts())
        checkFullQuestion()
        rule.onNodeWithTag("card-body").assertHeightIsAtLeast(1.dp)
    }

    companion object {
        var listState: LazyListState? = null
    }
}
