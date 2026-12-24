package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.1: a chat opens at its first unread message, except under a question card. */
@RunWith(AndroidJUnit4::class)
class NewLine231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val rows = (1..40).map { OneRow(TextItem("m$it", "message number $it")) }
    private val state = LazyListState()
    private var read: String? = null

    private fun open(last: String?, more: Boolean = false, card: Boolean = false) {
        rule.setContent {
            TranscriptChat(
                rows = rows, working = false, workingLabel = "", agentName = "Claude", pending = emptyList(), more = more,
                size = 13f, family = FontFamily.Default, actions = ChatActions(onQuote = {}), state = state,
                footer = if (card) ({ Text("the question") }) else null, footerKey = if (card) "q" else null,
                mark = ReadMark("chat", last, settled = true, cardUp = card) { read = it }, modifier = Modifier.height(400.dp),
            )
        }
        rule.waitForIdle()
    }

    @Test fun opensAtTheFirstUnreadUnderTheNewLine() {
        open("m10")
        rule.onNodeWithTag("new-line").assertIsDisplayed()
        rule.onNodeWithText("New").assertIsDisplayed()
        rule.onNodeWithText("message number 11").assertIsDisplayed()
        rule.runOnIdle { assertEquals(11, state.firstVisibleItemIndex) }
    }

    @Test fun aSearchResultsMessageWinsOverTheNewLine() {
        var shown by mutableStateOf(rows)
        var found by mutableStateOf(false)
        rule.setContent {
            TranscriptChat(
                rows = shown, working = false, workingLabel = "", agentName = "Claude", pending = emptyList(), more = false,
                size = 13f, family = FontFamily.Default, actions = ChatActions(onQuote = {}), state = state,
                mark = ReadMark("chat", "m10", settled = true, cardUp = false, found = found) { read = it }, modifier = Modifier.height(400.dp),
            )
        }
        rule.runOnIdle { assertEquals(11, state.firstVisibleItemIndex) }
        // As Find does once the message is there.
        rule.runOnIdle { found = true }
        rule.runOnIdle { state.requestScrollToItem(30) }
        rule.runOnIdle { shown = rows + OneRow(TextItem("m41", "message number 41")) }
        rule.runOnIdle { assertEquals(30, state.firstVisibleItemIndex) }
    }

    @Test fun aChatOpenedOnASearchResultDoesNotGoToTheNewLine() {
        rule.setContent {
            TranscriptChat(
                rows = rows, working = false, workingLabel = "", agentName = "Claude", pending = emptyList(), more = false,
                size = 13f, family = FontFamily.Default, actions = ChatActions(onQuote = {}), state = state,
                mark = ReadMark("chat", "m10", settled = true, cardUp = false, found = true) { read = it }, modifier = Modifier.height(400.dp),
            )
        }
        rule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }

    @Test fun everythingReadOpensAtTheBottom() {
        open("m40")
        rule.onNodeWithTag("new-line").assertDoesNotExist()
        rule.onNodeWithText("message number 40").assertIsDisplayed()
        rule.runOnIdle { assertFalse(state.canScrollForward) }
    }

    @Test fun aQuestionCardStillOpensAtItsEnd() {
        open("m10", card = true)
        rule.onNodeWithText("the question").assertIsDisplayed()
        rule.runOnIdle { assertFalse(state.canScrollForward) }
    }

    @Test fun anUnreadStartAboveTheLoadedPartOpensAtTheTopAndSaysSo() {
        open("gone", more = true)
        rule.onNodeWithText("Older new messages above").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
    }

    @Test fun whatWasOnScreenIsNotedAsRead() {
        open("m10")
        rule.runOnIdle {
            val at = read!!.removePrefix("m").toInt()
            assertTrue("read $at", at in 11..39)
        }
    }
}
