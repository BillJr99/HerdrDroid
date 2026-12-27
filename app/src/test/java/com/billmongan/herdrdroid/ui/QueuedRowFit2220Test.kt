package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.2.20: a queued message's menu items stay whole and on screen on a 320 dp phone with text at 200%, in real font metrics. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QueuedRowFit2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun fits(label: String) {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                HerdrTheme(dark = false) {
                    // The message box area's own side margins.
                    Box(Modifier.width(320.dp).padding(horizontal = 10.dp)) {
                        Box(Modifier.testTag("row")) {
                            PendingMessageRow(title = "Queued: sends when ready", text = "A queued message", onRemove = {},
                                sendLabel = label, onSend = {})
                        }
                    }
                }
            }
        }
        val row = rule.onNodeWithTag("row").getUnclippedBoundsInRoot()
        rule.onNodeWithText(label).assertDoesNotExist()
        rule.onNodeWithText("Remove").assertDoesNotExist()
        rule.onNodeWithText("A queued message").performSemanticsAction(SemanticsActions.OnLongClick)
        for (name in listOf(label, "Remove")) {
            val button = rule.onNodeWithText(name).performScrollTo()
            val layouts = mutableListOf<TextLayoutResult>()
            button.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val text = layouts.single()
            // A long label may wrap inside its button, but no word of it may be cut. Robolectric reports
            // hasVisualOverflow for text that fits, so compare the space the text got with its longest word.
            for (line in 0 until text.lineCount) assertFalse("$name is shortened", text.isLineEllipsized(line))
            val got = rule.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode().size.width
            val needs = text.multiParagraph.minIntrinsicWidth
            assertTrue("$name is cut: needs $needs, got $got", needs <= got + 1f)
            val at = button.getUnclippedBoundsInRoot()
            assertTrue("$name fits the phone: $at", at.right - at.left <= row.right - row.left)
        }
    }

    @Test fun sendImmediatelyAndRemoveFit() = fits("Send immediately")
    @Test fun forceSendImmediatelyAndRemoveFit() = fits("Force send immediately")

    /** The whole of a long refusal can be read: the row grows, and its area scrolls. */
    @Test fun aLongReasonIsNotCut() {
        val why = "Not sent: the pasted text couldn't be put on the computer whole (the connection was reset while the file was " +
            "being written). Tap Send immediately to try again, or Edit to take the message back into the message box."
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                HerdrTheme(dark = false) {
                    Box(Modifier.width(320.dp)) {
                        PendingMessageRow(title = "Not sent", text = "A queued message", note = why, onRemove = {}, sendLabel = "Send immediately", onSend = {})
                    }
                }
            }
        }
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(why, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val text = layouts.single()
        assertTrue("needs more than four lines here", text.lineCount > 4)
        assertFalse("its end is cut", text.isLineEllipsized(text.lineCount - 1))
        assertTrue(text.getLineEnd(text.lineCount - 1) == why.length)
    }
}
