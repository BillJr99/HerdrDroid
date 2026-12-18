package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.font.FontFamily
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * hd2219-opencode-perm (Bill, 2026-12-17: "Opencode permission didn't render in chat view"): in a long chat that
 * you have scrolled up, the question card (an OpenCode permission, a Claude question) appears in the chat's last
 * item, below the fold. Before 2.2.19 nothing moved and the "Latest" pill gave no hint, so the card looked
 * missing. A new card now brings the chat down to it once.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h700dp")
class ChatCardBelowFold2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun aNewQuestionCardBelowTheFoldIsBroughtIntoView() {
        val rows = (1..80).map { OneRow(TextItem("t$it", "Reply line $it, long enough to fill a row of the chat.")) }
        val card = mutableStateOf<String?>(null)
        val working = mutableStateOf(true)
        val state = LazyListState()
        val follow = ChatFollow()
        rule.setContent {
            TranscriptChat(
                rows = rows, working = working.value, workingLabel = "", agentName = "OpenCode",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}),
                footer = { card.value?.let { Text("Card: $it") } },
                footerKey = card.value,
                state = state, follow = follow, modifier = Modifier.fillMaxSize(),
            )
        }
        rule.waitForIdle()
        // You scrolled up to read: the chat no longer follows the bottom.
        rule.runOnIdle { follow.stick.value = false }
        rule.onNode(hasScrollAction()).performScrollToIndex(0)
        rule.waitForIdle()
        rule.onNodeWithText("Reply line 1, long enough to fill a row of the chat.").assertIsDisplayed()
        // The permission dialog appears: herdr stops saying working and the card is drawn.
        rule.runOnIdle { working.value = false; card.value = "Permission required: git clean -f -n" }
        rule.waitForIdle()
        rule.onNodeWithText("Card: Permission required: git clean -f -n").assertIsDisplayed()
    }

    @Test fun theSameCardDoesNotPullTheChatDownAgain() {
        val rows = (1..80).map { OneRow(TextItem("t$it", "Reply line $it, long enough to fill a row of the chat.")) }
        val card = mutableStateOf<String?>("Permission required: git status")
        val tick = mutableStateOf(0)
        val state = LazyListState()
        val follow = ChatFollow()
        rule.setContent {
            TranscriptChat(
                rows = rows, working = false, workingLabel = "", agentName = "OpenCode",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}),
                footer = { card.value?.let { Text("Card: $it ${tick.value}") } },
                footerKey = card.value,
                state = state, follow = follow, modifier = Modifier.fillMaxSize(),
            )
        }
        rule.waitForIdle()
        rule.runOnIdle { follow.stick.value = false }
        rule.onNode(hasScrollAction()).performScrollToIndex(0)
        rule.waitForIdle()
        // The same question redrawn (a highlight moved) leaves you where you are.
        rule.runOnIdle { tick.value = 1 }
        rule.waitForIdle()
        rule.onNodeWithText("Reply line 1, long enough to fill a row of the chat.").assertIsDisplayed()
    }
}
