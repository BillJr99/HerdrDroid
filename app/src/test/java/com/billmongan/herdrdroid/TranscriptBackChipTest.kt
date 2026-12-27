package com.billmongan.herdrdroid

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontFamily
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.ui.ChatActions
import com.billmongan.herdrdroid.ui.TranscriptChat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Item 10 (hd232-place): a question card that pulls the chat down offers Back to the row left behind. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class TranscriptBackChipTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun rows(n: Int) = (0 until n).map { OneRow(TextItem("m$it", "message $it")) }

    @Test fun jumpedChatOffersBackAndReturnsOnce() {
        val state = LazyListState()
        val footerKey = mutableStateOf<Any?>(null)
        rule.setContent {
            TranscriptChat(
                rows = rows(40), working = false, workingLabel = "", agentName = "claude",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}), footerKey = footerKey.value, state = state,
            )
        }
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
        runBlocking { state.scrollToItem(5) }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()

        rule.runOnUiThread { footerKey.value = "q1" }
        rule.mainClock.advanceTimeBy(5000)
        rule.waitForIdle()
        rule.onNodeWithText(" Back", substring = true).assertExists()

        rule.onNodeWithText(" Back", substring = true).performClick()
        rule.mainClock.advanceTimeBy(5000)
        rule.waitForIdle()
        rule.onNodeWithText(" Back", substring = true).assertDoesNotExist()
    }

    @Test fun backGoesAwayWhenTheQuestionIsOverAndTheChatGoesOn() {
        val state = LazyListState()
        val footerKey = mutableStateOf<Any?>(null)
        val count = mutableStateOf(40)
        rule.setContent {
            TranscriptChat(
                rows = rows(count.value), working = false, workingLabel = "", agentName = "claude",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}), footerKey = footerKey.value, state = state,
            )
        }
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
        runBlocking { state.scrollToItem(5) }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        rule.runOnUiThread { footerKey.value = "q1" }
        rule.mainClock.advanceTimeBy(5000)
        rule.waitForIdle()
        rule.onNodeWithText(" Back", substring = true).assertExists()

        rule.runOnUiThread { footerKey.value = null; count.value = 42 }
        rule.mainClock.advanceTimeBy(5000)
        rule.waitForIdle()
        rule.onNodeWithText(" Back", substring = true).assertDoesNotExist()
    }

    @Test fun noBackChipWhenAlreadyAtTheBottom() {
        val state = LazyListState()
        val footerKey = mutableStateOf<Any?>(null)
        rule.setContent {
            TranscriptChat(
                rows = rows(40), working = false, workingLabel = "", agentName = "claude",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}), footerKey = footerKey.value, state = state,
            )
        }
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()

        rule.runOnUiThread { footerKey.value = "q1" }
        rule.mainClock.advanceTimeBy(5000)
        rule.waitForIdle()
        rule.onNodeWithText(" Back", substring = true).assertDoesNotExist()
    }
}
