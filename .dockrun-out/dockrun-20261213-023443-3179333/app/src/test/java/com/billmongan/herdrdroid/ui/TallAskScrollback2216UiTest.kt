package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.CLIPPED_TOP_UNAVAILABLE_NOTE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QUESTION_CONTINUES_ABOVE_NOTE
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.completeTallDialogStyled
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.withLoggedAskReview
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class TallAskScrollback2216UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val widthRule = "─".repeat(88)
    private val visibleTail = listOf(
        "│ restored Docker's runtime setting. How should devbox1 handle this for good?",
        "❯ 1. Forward, but block Wi-Fi bridging (Recommended)",
        "     Keep forwarding on for build containers and block traffic between both LANs.",
        "  2. Keep IP forwarding off at boot",
        "     Preserve strict isolation even if container builds need manual toggle.",
        "  3. Type something.",
        widthRule,
        "  4. Chat about this",
        "↑ 5 more lines",
        "Enter to select · ↑/↓ to navigate · Esc to cancel",
    ).joinToString("\n")

    private val scrollbackFull = listOf(
        widthRule,
        "☐ Networking",
        "│ On Oct 25 you turned off IP forwarding on devbox1 (90-host-no-forwarding.conf) so it",
        "│ can never route between the home LAN Wi-Fi and the NAS Wi-Fi. But Docker turns",
        "│ forwarding back on whenever it starts, and every build container needs it for downloads,",
        "│ so in practice it has been on whenever Docker runs. Tonight's reload put your setting back",
        "│ in force and cut builds off until I restored Docker's runtime setting.",
        visibleTail,
    ).joinToString("\n")

    private fun assertNoTerminalFallbackNotice() {
        rule.onAllNodesWithText("above what the app can see", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("above what the app can read", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText(CLIPPED_TOP_UNAVAILABLE_NOTE, substring = true).assertCountEquals(0)
        rule.onAllNodesWithTag("card-review-note").assertCountEquals(0)
    }

    @Test
    fun scrollbackRecoveredTallAskRendersFullTextAndButtonsWithoutOpenTerminalNotice() {
        val rebuilt = runBlocking {
            checkNotNull(completeTallDialogStyled(visibleTail, blocked = true, version = null) { scrollbackFull })
        }
        val card = checkNotNull(detectPrompt(rebuilt.plain, blocked = true, agent = "claude")).forCard()
        assertFalse(card.terminalReview)

        var chosen: String? = null
        val pane = Pane("p1", "tab-p1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1")
        val entry = QuestionEntry(
            QuestionSource("s1", "Devbox", current = true, pane = pane),
            EntryState.READY,
            10_000L,
            prompt = card,
            target = Any(),
        )
        rule.setContent {
            Column {
                QuestionsList(
                    entries = listOf(entry),
                    now = 10_100L,
                    sending = { false },
                    scanningTallAsk = { false },
                    onScanTallAsk = {},
                    onOpen = {},
                    onPress = { _, _ -> },
                    onChoice = { _, _, c -> chosen = c.label },
                    onKey = { _, _, _ -> },
                    onType = { _, _, _ -> },
                )
            }
        }

        assertNoTerminalFallbackNotice()
        rule.onNodeWithText("On Oct 25 you turned off IP forwarding on devbox1", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Forward, but block Wi-Fi bridging (Recommended)").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals("Forward, but block Wi-Fi bridging (Recommended)", chosen) }
    }

    @Test
    fun unrecoverableTopWithVisibleOptionsShowsContinuesAboveNoteAndStaysClickableInChat() {
        val card = checkNotNull(withLoggedAskReview(detectPrompt(visibleTail, blocked = true, agent = "claude"), visibleTail, null)).forCard()
        assertFalse(card.terminalReview)

        var chosen: String? = null
        rule.setContent {
            Column {
                PromptQuestion(p = card, agent = "Claude")
                PromptCard(
                    p = card,
                    agent = "Claude",
                    onChoice = { chosen = it.label },
                    onKey = {},
                    onTypeAnswer = {},
                    onShowTerminal = {},
                )
            }
        }

        assertNoTerminalFallbackNotice()
        rule.onNodeWithText(QUESTION_CONTINUES_ABOVE_NOTE).assertIsDisplayed()
        rule.onNodeWithText("How should devbox1 handle this for good?", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Keep IP forwarding off at boot").assertIsDisplayed().assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals("Keep IP forwarding off at boot", chosen) }
    }
}
