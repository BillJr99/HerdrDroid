package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ProseWait
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * hd-written-question-0101 UI tests at 320 dp width and 200 percent font scale:
 * full question title with no ellipsis, readable tables, numbered item checkboxes, and plain-text yes/no reply.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WrittenQuestion2324UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun `narrow 320dp 200 percent font shows full title without ellipsis, tables, and ticks single items`() {
        val q = checkNotNull(TextQuestion.of(WrittenQuestion2324Test.LONG_SUMMARY, "claude"))
        val sent = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 2f)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TextQuestionCard(
                        q = q,
                        onSend = { sent += it },
                        onDismiss = {},
                    )
                }
            }
        }
        rule.waitForIdle()

        // Title shows the entire question with no ellipsis cut.
        val out = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(WrittenQuestion2324Test.QUESTION, useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        val layout = out.single()
        assertFalse("question title must not overflow or ellipsize", layout.hasVisualOverflow)
        assertEquals(WrittenQuestion2324Test.QUESTION.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))

        // Both tables before the question are readable.
        rule.onNodeWithTag("text-question-table-0").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("text-question-table-1").performScrollTo().assertIsDisplayed()

        // Numbered items 1 through 6 are shown; item 7 is excluded.
        for (n in 1..6) rule.onNodeWithTag("text-question-item-$n").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("text-question-item-7").assertDoesNotExist()

        // Send selection starts disabled, then sends plain-text yes/no after ticking 1, 3, and 5.
        rule.onNodeWithTag("text-question-send-items").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("text-question-item-1").performScrollTo().performClick()
        rule.onNodeWithTag("text-question-item-3").performScrollTo().performClick()
        rule.onNodeWithTag("text-question-item-5").performScrollTo().performClick()
        rule.onNodeWithTag("text-question-send-items").performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf("Yes to 1, 3, and 5; no to 2, 4, and 6."), sent)

        // Yes, No, and free text also work.
        rule.onNodeWithTag("text-question-choice-0").performScrollTo().performClick()
        rule.onNodeWithTag("text-question-choice-1").performScrollTo().performClick()
        rule.onNodeWithTag("text-question-text").performScrollTo().performTextInput("Hold 4 until Friday")
        rule.onNodeWithTag("text-question-send").performScrollTo().performClick()
        assertEquals(
            listOf("Yes to 1, 3, and 5; no to 2, 4, and 6.", "Yes", "No", "Hold 4 until Friday"),
            sent,
        )
    }

    @Test fun `waiting on you prose card renders full title and items at 320dp and 200 percent font`() {
        val q = checkNotNull(TextQuestion.of(WrittenQuestion2324Test.LONG_SUMMARY, "claude"))
        val pane = Pane("p1", "claude", "w1", "claude", Status.IDLE, "", "/work")
        val wait = ProseWait("s1", "Far", pane, q, "m1", 0L, moved = false)
        val sent = mutableListOf<String>()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, fontScale = 2f)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ProseCard(wait, 0L, onOpen = {}, onDismiss = {}, onSend = { sent += it })
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("prose-card").assertIsDisplayed()
        rule.onNodeWithTag("text-question-item-2").performScrollTo().performClick()
        rule.onNodeWithTag("text-question-send-items").performScrollTo().performClick()
        assertEquals(listOf("Yes to 2; no to 1, 3, 4, 5, and 6."), sent)
    }
}
