package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.6: the chat scrolls with a long question card on screen.
 *
 * One scroller: a drag that starts on the card's text moves the chat, not an inner box, and a
 * tall question is cut at the card's cap with one line that opens it in place.
 */
@RunWith(AndroidJUnit4::class)
class ChatScroll236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val longQuestion = (1..60).joinToString("\n") { "question line $it" }

    /** A transcript whose card sits part way down, so the list can be dragged. */
    @Composable
    private fun Transcript(card: @Composable () -> Unit) {
        val state = rememberLazyListState()
        val scope = rememberCoroutineScope()
        MaterialTheme {
            LazyColumn(state = state, modifier = Modifier.testTag("chat-list")) {
                items(40) { row ->
                    if (row == 5) card() else Text("message $row")
                }
            }
        }
        // The test reads the list through this hook; the drag is real either way.
        listState = state
        fling = { scope.launch { state.scrollBy(-2000f) } }
    }

    /** A drag that starts on the question text must move the chat, not the card. */
    @Test
    fun aDragOnTheQuestionTextScrollsTheChat() {
        Transcript {
            CardBody(QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, longQuestion))), null)
        }
        rule.waitForIdle()
        val start = listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset
        rule.onNodeWithTag("card-headline").performTouchInput { swipeUp() }
        rule.waitForIdle()
        val after = listState!!.firstVisibleItemIndex to listState!!.firstVisibleItemScrollOffset
        assertTrue("the chat moved when the drag started on the question: $start -> $after", start != after)
    }

    /** A tall question is cut at the cap, shows its end, and has one line to open it. */
    @Test
    fun aLongQuestionIsCutAtTheEndAndHasOneLineToOpenIt() {
        rule.setContent {
            MaterialTheme {
                CardBody(QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, longQuestion))), null)
            }
        }
        rule.onNodeWithText("Show the whole question").assertIsDisplayed()
        rule.onNodeWithText(longQuestion).assertDoesNotExist()
        rule.onNodeWithText("Show the whole question").performClick()
        rule.onNodeWithText(longQuestion).assertExists()
        rule.onNodeWithText("Show less").assertIsDisplayed()
    }

    /** A command is never cut without saying so. */
    @Test
    fun aLongCommandIsNotHiddenWithoutSayingSo() {
        val script = (1..40).joinToString("\n") { "echo line$it" }
        rule.setContent {
            MaterialTheme {
                CardBody(QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, script))), null)
            }
        }
        rule.onNodeWithText(script).assertExists()
    }

    companion object {
        var listState: LazyListState? = null
        var fling: (() -> Unit)? = null
    }
}
