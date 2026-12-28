package com.billmongan.herdrdroid.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h900dp-xhdpi")
class ChatHighlight235UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun spans(text: String) = rule.onNodeWithText(text, useUnmergedTree = true)
        .fetchSemanticsNode().config[SemanticsProperties.Text].single().spanStyles

    private fun marks(text: String) = spans(text).filter { it.item.background == Palette.Blue }
        .map { text.substring(it.start, it.end) }

    @Test fun onlyTheSelectedMessageMarksMatchesAndKeepsFormatting() {
        var focus by mutableStateOf<String?>("reply")
        val rows = listOf(
            OneRow(UserItem("request", "Find hit")),
            OneRow(TextItem("reply", "**HIT** and hit\n\n```sh\necho hit\n```\n\n| Name | Value |\n| --- | --- |\n| row | Hit |")),
        )
        rule.setContent {
            TranscriptChat(rows, working = false, workingLabel = "", agentName = "Claude", pending = emptyList(),
                more = false, size = 13f, family = FontFamily.Default, state = rememberLazyListState(),
                actions = ChatActions(onQuote = {}, focusKey = focus, focusText = "hit"))
        }
        assertTrue(marks("Find hit").isEmpty())
        assertEquals(listOf("HIT", "hit"), marks("HIT and hit"))
        assertTrue(spans("HIT and hit").any { it.item.fontWeight == FontWeight.SemiBold })
        assertEquals(listOf("hit"), marks("echo hit"))
        assertEquals(listOf("Hit"), marks("Hit"))
        rule.runOnIdle { focus = "request" }
        assertEquals(listOf("hit"), marks("Find hit"))
        assertTrue(marks("HIT and hit").isEmpty())
        rule.runOnIdle { focus = null }
        assertTrue(marks("Find hit").isEmpty())
    }
}
