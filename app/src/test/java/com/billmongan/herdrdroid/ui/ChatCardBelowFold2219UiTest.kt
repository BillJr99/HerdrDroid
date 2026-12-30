package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.font.FontFamily
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * hd2219-opencode-perm (the user, 2026-12-17: "Opencode permission didn't render in chat view"): in a long chat that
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

    /** 2.3.0: a card taller than the screen opens at its end, where its answers are, in a chat just opened and in one that is open. */
    private fun aTallCardOpensAtItsEnd(late: Boolean) {
        val rows = (1..80).map { OneRow(TextItem("t$it", "Reply line $it, long enough to fill a row of the chat.")) }
        val card = mutableStateOf(if (late) null else "tall")
        val state = LazyListState()
        val follow = ChatFollow()
        rule.setContent {
            TranscriptChat(
                rows = rows, working = false, workingLabel = "", agentName = "Claude",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}),
                footer = { card.value?.let { androidx.compose.foundation.layout.Column { (1..90).forEach { n -> Text("Card row $n") } } } },
                footerKey = card.value,
                state = state, follow = follow, modifier = Modifier.fillMaxSize(),
            )
        }
        rule.waitForIdle()
        if (late) { rule.runOnIdle { card.value = "tall" }; rule.waitForIdle() }
        rule.onNodeWithText("Card row 90").assertIsDisplayed()
        rule.onNodeWithText("Card row 1").assertIsNotDisplayed()
    }

    private fun readTallQueuedQuestion(late: Boolean) {
        val rows = (1..30).map { OneRow(TextItem("t$it", "Previous message $it")) }
        val full = "Should I check " + (1..75).joinToString(", ") { "sample $it" } + " before publishing?"
        val raw = """
            |• Queued follow-up inputs
            |
            |  1 of 2
            |  $full
            |
            |  › 1. Verify
            |    2. Hold
            |    3. Other
            |
            |  enter submit   ^] skip   shift+→ main prompt   shift+← next question
        """.trimMargin()
        val card = checkNotNull(detectPrompt(raw, false, "codex"))
        val visible = mutableStateOf(!late)
        val state = LazyListState()
        rule.setContent {
            val prompt = card.takeIf { visible.value }
            TranscriptChat(rows = rows, working = true, workingLabel = "", agentName = "Codex",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}), state = state, modifier = Modifier.fillMaxSize(),
                footerKey = chatFooterKey(prompt), readQuestionFirst = prompt?.codexQueued == true,
                footer = { if (prompt != null) {
                    PromptQuestion(prompt, "Codex", raw)
                    Text("Answer below the question")
                } })
        }
        if (late) rule.runOnIdle { visible.value = true }
        rule.waitForIdle()
        rule.onNodeWithText("Question 1 of 2").assertIsDisplayed()
        rule.onNodeWithText(full).assertExists()
        rule.onNodeWithText("Answer below the question").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Question 1 of 2").performScrollTo().assertIsDisplayed()
    }

    @Test fun queuedQuestionStartsAtTheTopWhenChatOpens() = readTallQueuedQuestion(false)
    @Test fun queuedQuestionStartsAtTheTopWhenItArrivesInChat() = readTallQueuedQuestion(true)

    @Test fun aTallCardInAChatJustOpened() = aTallCardOpensAtItsEnd(late = false)
    @Test fun aTallCardThatComesIntoAnOpenChat() = aTallCardOpensAtItsEnd(late = true)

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

    /**
     * 2.2.20 (the user: "OpenCode blocked approval did not render in Chat"): two real OpenCode approvals
     * for distinct commands share the "Permission required" heading, with no null frame between them.
     * The footer key is the Chat's production key (chatFooterKey): the two approvals share a heading
     * but carry distinct dialog identities, so the second is a new card and the chat must come down to it.
     */
    @Test fun aSecondApprovalWithTheSameHeadingIsBroughtIntoView() {
        val rows = (1..80).map { OneRow(TextItem("t$it", "Reply line $it, long enough to fill a row of the chat.")) }
        val first = checkNotNull(detectPrompt(wideScreen(), blocked = true, agent = "opencode")) { "251 wide did not parse" }.forCard()
        val second = checkNotNull(detectPrompt(longChainScreen(), blocked = true, agent = "opencode")) { "2220 long chain did not parse" }.forCard()
        assertEquals("Permission required", first.question.lines().first())
        assertEquals("Permission required", second.question.lines().first())
        val card = mutableStateOf("Permission required: git clean")
        val key = mutableStateOf(chatFooterKey(first))
        val working = mutableStateOf(true)
        val state = LazyListState()
        val follow = ChatFollow()
        rule.setContent {
            TranscriptChat(
                rows = rows, working = working.value, workingLabel = "", agentName = "OpenCode",
                pending = emptyList(), more = false, size = 14f, family = FontFamily.Default,
                actions = ChatActions(onQuote = {}),
                footer = { Text("Card: ${card.value}") },
                footerKey = key.value,
                state = state, follow = follow, modifier = Modifier.fillMaxSize(),
            )
        }
        rule.waitForIdle()
        // You scrolled up to read: the chat no longer follows the bottom.
        rule.runOnIdle { follow.stick.value = false }
        rule.onNode(hasScrollAction()).performScrollToIndex(0)
        rule.waitForIdle()
        rule.onNodeWithText("Reply line 1, long enough to fill a row of the chat.").assertIsDisplayed()
        // The second approval arrives for another command; its key matches the first one's heading.
        rule.runOnIdle {
            working.value = false
            card.value = "Permission required: mkdir chain"
            key.value = chatFooterKey(second)
        }
        rule.waitForIdle()
        rule.onNodeWithText("Card: Permission required: mkdir chain").assertIsDisplayed()
    }

    private fun wideScreen() =
        checkNotNull(javaClass.getResource("/captures/hd2219/opencode/251-permission-wide.ansi")) { "251 wide" }.readText()

    private fun longChainScreen() =
        checkNotNull(javaClass.getResource("/captures/hd2220/opencode/permission-blocked-longchain.ansi")) { "2220 long chain" }.readText()

    @Test fun openCodeApprovalsWithDistinctCommandsHaveDistinctFooterKeys() {
        val first = checkNotNull(detectPrompt(wideScreen(), blocked = true, agent = "opencode")) { "251 wide did not parse" }.forCard()
        val second = checkNotNull(detectPrompt(longChainScreen(), blocked = true, agent = "opencode")) { "2220 long chain did not parse" }.forCard()
        assertEquals(first.question, second.question)
        assertEquals(first.approvalIdentity != null, true)
        assertEquals(second.approvalIdentity != null, true)
        assertNotEquals(chatFooterKey(first), chatFooterKey(second))
    }

    @Test fun theSameApprovalReparsedKeepsItsFooterKey() {
        val a = checkNotNull(detectPrompt(longChainScreen(), blocked = true, agent = "opencode")) { "2220 long chain did not parse" }.forCard()
        val b = checkNotNull(detectPrompt(longChainScreen(), blocked = true, agent = "opencode")) { "2220 long chain did not parse" }.forCard()
        assertEquals(chatFooterKey(a), chatFooterKey(b))
    }

    @Test fun footerKeyFallsBackToQuestionWithoutAnIdentity() {
        assertNull(chatFooterKey(null))
        assertEquals("Q?", chatFooterKey(com.billmongan.herdrdroid.herdr.Prompt("Q?", emptyList())))
    }
}
