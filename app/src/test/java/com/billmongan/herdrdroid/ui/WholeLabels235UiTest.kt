package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.3.5: a small phone cut the terminal keys to "Es", "Ta" and "Spa", and larger letters broke "New session" in two. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // Real letter widths.
class WholeLabels235UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private var letters by mutableFloatStateOf(1f)

    /** [label] is on one line, whole. */
    private fun whole(label: String) {
        val out = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        val l = out.single()
        assertEquals("$label at $letters: lines", 1, l.lineCount)
        assertEquals("$label at $letters: letters shown", label.length, l.getLineEnd(0, visibleEnd = true))
        assertTrue("$label at $letters: runs over its key", l.getLineRight(0) <= l.size.width + 1)
    }

    private fun each(vararg labels: String) = listOf(1f, 1.3f, 2f).forEach { size ->
        letters = size
        rule.waitForIdle()
        labels.forEach(::whole)
    }

    @Test fun theTerminalKeysShowTheirWholeNames() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, letters)) {
                // The width that the chat leaves on a phone of 320 dp.
                Box(Modifier.width(300.dp)) { KeyPad(Hold.OFF, Hold.OFF, Hold.OFF, {}, {}, {}, {}, {}, background = true) }
            }
        }
        each("Esc", "Tab", "Space", "⌫", "Enter", "Ctrl+B", "Ctrl+C")
    }

    @Test fun theTwoButtonsOfTheMenuKeepTheirWordsTogether() {
        val rig = AskRig()
        try {
            rule.setContent { CompositionLocalProvider(LocalDensity provides Density(2f, letters)) { SessionDrawer(rig.vm) } }
            each("＋ New session", "＋ New task")
        } finally { rule.runOnUiThread { rig.close() } }
    }

    @Test fun theReplyMenuKeepsItsLabelsReadable() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(2f, letters)) {
                TranscriptChat(listOf(OneRow(TextItem("r1", "The build is running."))), working = false, workingLabel = "", agentName = "Claude", pending = emptyList(),
                    more = false, size = 15f, family = FontFamily.Default, actions = ChatActions(onQuote = {}, onOpen = {}), state = rememberLazyListState())
            }
        }
        rule.onNodeWithText("The build is running.").performTouchInput { longClick() }
        each("Copy", "Share", "Quote in reply", "Read aloud", "Select text")
    }

    /** In the largest letters what stands above the checks filled the screen: "Share report" was broken in four, and no check could be reached. */
    @Test fun theChecksOfBenchModeAreReachable() {
        val rig = AskRig()
        try {
            rule.setContent { CompositionLocalProvider(LocalDensity provides Density(2f, letters)) { BenchScreen(rig.vm, com.billmongan.herdrdroid.Screen.Home) } }
            each("Run bench tests", "Share report")
            rule.onNodeWithTag("bench-A01-pass").performScrollTo().assertIsDisplayed()
        } finally { rule.runOnUiThread { rig.close() } }
    }

    @Test fun theRecommendedAnswerIsReadableOnASmallPhone() {
        val label = "Send recommended: Approve it for this once"
        rule.setContent { Box(Modifier.width(250.dp)) { SendRecommended("Approve it for this once", true, 1) {} } }
        val out = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        val l = out.single()
        assertEquals("letters shown", label.length, l.getLineEnd(l.lineCount - 1, visibleEnd = true))
        assertTrue("cut", !l.isLineEllipsized(l.lineCount - 1) && !l.didOverflowHeight)
    }
}
