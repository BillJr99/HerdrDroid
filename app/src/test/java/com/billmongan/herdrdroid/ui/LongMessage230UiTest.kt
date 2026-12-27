package com.billmongan.herdrdroid.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performScrollTo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontFamily
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.Row as ChatRow
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.0: a long message shows its first lines until it is expanded; everything else uses the whole text. On a phone-sized
 * screen: on the 320 by 470 default a long press at the middle of a tall message leaves no menu open.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h900dp-xhdpi")
class LongMessage230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val long = (1..60).joinToString("\n") { "entry $it of the message" }
    private fun copied() = (rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
        .primaryClip?.getItemAt(0)?.text?.toString()

    @Test fun onlyALongMessageIsCut() {
        assertNull(longMessage("Done."))
        assertNull(longMessage((1..24).joinToString("\n") { "row $it" }))
        val cut = longMessage(long)!!
        assertEquals((1..8).joinToString("\n") { "entry $it of the message" }, cut.text)
        assertEquals(52, cut.more)
    }

    @Test fun oneVeryLongParagraphIsCutBetweenWords() {
        val cut = longMessage("word ".repeat(600))!!
        assertTrue(cut.text.endsWith("word…"))
        assertTrue(cut.text.length <= 8 * 44 + 1)
        assertTrue(cut.more > 50)
        // A pair of characters that is one sign is not split.
        assertTrue(longMessage("x" + "\uD83D\uDE00".repeat(900))!!.text.dropLast(1).last().isLowSurrogate())
    }

    @Test fun aCodeBlockThatIsCutIsClosed() {
        assertTrue(longMessage("Run:\n```sh\n$long\n```\nDone")!!.text.endsWith("\n```"))
        assertTrue(longMessage("~~~~\n```\n$long\n~~~~")!!.text.endsWith("\n~~~~"))
        // One that ended before the cut gets no second end.
        assertEquals(2, longMessage("```\nls\n```\n$long")!!.text.lines().count { it == "```" })
    }

    @Test fun yourLongMessageExpandsAndCollapsesFromItsMenuAndCopiesWhole() {
        rule.setContent { UserBubble(long, 15f, onQuote = {}) }
        rule.onNodeWithText("entry 60 of the message", substring = true).assertDoesNotExist()
        val menu = { rule.onNodeWithText("entry 1 of", substring = true).performTouchInput { longClick() } }
        menu(); rule.onNodeWithText("Copy").performClick()
        rule.runOnIdle { assertEquals(long, copied()) }
        menu(); rule.onNodeWithText("Expand message").performClick()
        rule.onNodeWithText("entry 60 of the message", substring = true).assertExists()
        rule.onNodeWithTag("message-more").assertDoesNotExist()
        menu(); rule.onNodeWithText("Collapse message").performClick()
        rule.onNodeWithText("entry 60 of the message", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("message-more").performClick()
        rule.onNodeWithText("entry 60 of the message", substring = true).assertExists()
    }

    @Test fun aShortMessageHasNoExpand() {
        rule.setContent { UserBubble("Check the build", 15f, onQuote = {}) }
        rule.onNodeWithText("Check the build").performTouchInput { longClick() }
        rule.onNodeWithText("Copy").assertExists()
        rule.onNodeWithTag("message-expand").assertDoesNotExist()
    }

    @Test fun theNewestReplyIsWholeUntilYouWriteAgain() {
        var rows by mutableStateOf<List<ChatRow>>(listOf(OneRow(TextItem("a", long))))
        rule.setContent {
            TranscriptChat(rows, working = false, workingLabel = "", agentName = "Claude", pending = emptyList(), more = false, size = 15f,
                family = FontFamily.Default, actions = ChatActions(onQuote = {}), state = rememberLazyListState())
        }
        rule.onNodeWithTag("message-more").assertDoesNotExist()
        rule.runOnIdle { rows = rows + OneRow(UserItem("b", "Thanks")) }
        rule.onNodeWithTag("message-more").assertExists()
    }

    @Test fun findInChatShowsTheWholeMessageItIsOn() {
        var on by mutableStateOf<String?>(null)
        val rows = listOf(OneRow(UserItem("a", long)), OneRow(TextItem("b", long)), OneRow(TextItem("c", "Done.")))
        rule.setContent {
            TranscriptChat(rows, working = false, workingLabel = "", agentName = "Claude", pending = emptyList(), more = false, size = 6f,
                family = FontFamily.Default, actions = ChatActions(onQuote = {}, focusKey = on), state = rememberLazyListState())
        }
        rule.onAllNodesWithTag("message-more").assertCountEquals(2)
        rule.runOnIdle { on = "b" }
        rule.onNodeWithText("entry 60 of the message", substring = true).assertExists()
        rule.onAllNodesWithTag("message-more").assertCountEquals(1)
        // Also your own message, and it is short again when Find has moved on.
        rule.runOnIdle { on = "a" }
        rule.onNodeWithText("entry 60 of the message", substring = true).assertExists()
        rule.runOnIdle { on = null }
        rule.onAllNodesWithTag("message-more").assertCountEquals(2)
    }

    /** Question cards, command cards, export and the phone's copy read the whole message: only the chat's drawing may cut one. */
    @Test fun onlyTheDrawingUsesTheShortText() {
        val users = java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" && "longMessage(" in it.readText() }.map { it.name }.toSet()
        assertEquals(setOf("LongMessage.kt", "ChatTranscript.kt"), users)
    }

    @Test fun findGoesToTheMatchInsideATallMessage() {
        lateinit var state: androidx.compose.foundation.lazy.LazyListState
        val tall = (1..200).joinToString("\n") { "- entry $it of the message" }
        val rows = listOf(OneRow(TextItem("a", tall)), OneRow(TextItem("b", "Done.")))
        assertTrue(rows[0].findable()!!.contains("entry 150"))
        rule.setContent {
            state = rememberLazyListState()
            TranscriptChat(rows, working = false, workingLabel = "", agentName = "Claude", pending = emptyList(), more = false, size = 15f,
                family = FontFamily.Default, actions = ChatActions(onQuote = {}, focusKey = "a"), state = state)
            androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(500); state.showMatch(1, tall, "ENTRY 150 of") }
        }
        rule.mainClock.advanceTimeBy(3_000)
        rule.onNodeWithText("entry 150 of the message").assertIsDisplayed()
        rule.onNodeWithText("entry 1 of the message").assertIsNotDisplayed()
    }
    @Test @Config(qualifiers = "w320dp-h900dp-xhdpi")
    fun replyActionsUseTheMenuAtDoubleFontSize() {
        var quoted = ""
        rule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 2f)
            ) {
                TranscriptChat(listOf(OneRow(TextItem("a", "Quick reply"))), working = false, workingLabel = "",
                    agentName = "Assistant", pending = emptyList(), more = false, size = 15f,
                    family = FontFamily.Default, actions = ChatActions(onQuote = { quoted = it }, onOpen = {}),
                    state = rememberLazyListState())
            }
        }
        for (label in listOf("Expand", "Copy", "Share", "Quote", "Read")) rule.onNodeWithText(label).assertDoesNotExist()
        rule.onNodeWithTag("message-more").assertDoesNotExist()
        fun menu() = rule.onNodeWithText("Quick reply").performTouchInput { longClick() }
        menu()
        rule.onNodeWithTag("message-expand").assertDoesNotExist()
        for (label in listOf("Share", "Read aloud", "Select text")) rule.onNodeWithText(label).assertExists()
        rule.onNodeWithText("Copy").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Quick reply", copied()) }
        menu()
        rule.onNodeWithText("Quote in reply").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("Quick reply", quoted) }
        menu()
        rule.onNodeWithText("Share").performScrollTo().performClick()
        val chooser = rule.runOnIdle { org.robolectric.Shadows.shadowOf(rule.activity.application).nextStartedActivity }
        @Suppress("DEPRECATION") val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("Quick reply", send.getStringExtra(Intent.EXTRA_TEXT))
        menu()
        rule.onNodeWithText("Select text").performScrollTo().performClick()
        rule.onNodeWithText("Done selecting").assertExists()
    }

    @Test fun olderReplyHasOnlyTheHiddenLineCountAndTalkBackUsesTheWholeText() {
        var quoted = ""
        rule.setContent {
            TranscriptChat(listOf(OneRow(TextItem("a", long)), OneRow(TextItem("b", "Done."))),
                working = false, workingLabel = "", agentName = "Assistant", pending = emptyList(), more = false,
                size = 8f, family = FontFamily.Default, actions = ChatActions(onQuote = { quoted = it }, onOpen = {}),
                state = rememberLazyListState())
        }
        rule.onNodeWithText("Expand").assertDoesNotExist()
        rule.onNodeWithText("About 52 more lines").assertExists()
        fun action(label: String) {
            val key = androidx.compose.ui.semantics.SemanticsActions.CustomActions
            val node = rule.onNode(androidx.compose.ui.test.SemanticsMatcher("has $label") {
                it.config.getOrNull(key)?.any { action -> action.label == label } == true
            }).fetchSemanticsNode()
            rule.runOnIdle { assertTrue(node.config[key].single { it.label == label }.action()) }
        }
        action("Expand message")
        rule.onNodeWithTag("message-more").assertDoesNotExist()
        action("Collapse message")
        rule.onNodeWithTag("message-more").assertExists()
        rule.onNodeWithText("entry 1 of", substring = true).performTouchInput { longClick() }
        rule.onNodeWithText("Quote in reply").performClick()
        rule.runOnIdle { assertEquals(long, quoted) }
    }

    @Test fun userMessageRetainsQueueAndReadingActions() {
        rule.setContent { UserBubble("Pending", 15f, sending = true, onQuote = {}, onSendNow = {}, onRemove = {}) }
        val bubble = rule.onNodeWithText("Pending")
        val labels = bubble.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].map { it.label }
        assertTrue(labels.toString(), labels.containsAll(listOf("Send immediately", "Remove from queue", "Copy", "Share", "Quote in reply", "Read aloud")))
        bubble.performTouchInput { longClick() }
        rule.onNodeWithText("Read aloud").performScrollTo().performClick()
        try {
            rule.runOnIdle { assertEquals("Pending".hashCode().toString(), Speaker.speakingKey) }
        } finally {
            rule.runOnIdle { Speaker.stop() }
        }
    }
}
