package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.12 (Bill: a question dialog at the bottom of a pane could not be seen or answered in the
 * Terminal view): the terminal view opens at, and keeps following, the live bottom of the pane.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TerminalFollow2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun screen(lines: Int, dialog: Boolean) = buildString {
        (1..lines).forEach { append("output line $it\n") }
        if (dialog) append("Allow tool?\n> Yes\n  No\n")
    }

    private class Handles { lateinit var scroll: ScrollState; lateinit var follow: TerminalFollow; var text by mutableStateOf("") }

    @Composable private fun Harness(h: Handles) {
        val scroll = rememberScrollState()
        val follow = remember { TerminalFollow() }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        h.scroll = scroll; h.follow = follow
        TerminalFollowEffects(scroll, follow, h.text)
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.height(200.dp).testTag("term").verticalScroll(scroll)) {
                h.text.lines().forEach { Text(it) }
            }
            if (!follow.following) TerminalJumpToBottom(scroll, follow, scope)
        }
    }

    private fun atBottom(h: Handles) = h.scroll.value >= h.scroll.maxValue - TERMINAL_BOTTOM_SLOP

    @Test fun openingTheViewShowsTheBottom() {
        val h = Handles().apply { text = screen(80, dialog = true) }
        rule.setContent { Harness(h) }
        rule.waitForIdle()
        assertTrue("max=" + h.scroll.maxValue, h.scroll.maxValue > 0)
        assertTrue(atBottom(h))
        rule.onNodeWithText("> Yes").assertIsDisplayed()
    }

    @Test fun aDialogAppearingWhileAtTheBottomStaysVisible() {
        val h = Handles().apply { text = screen(80, dialog = false) }
        rule.setContent { Harness(h) }
        rule.waitForIdle()
        assertTrue(atBottom(h))
        h.text = screen(80, dialog = true)
        rule.waitForIdle()
        assertTrue(atBottom(h))
        rule.onNodeWithText("> Yes").assertIsDisplayed()
        rule.onNodeWithText("  No").assertIsDisplayed()
    }

    @Test fun scrollingUpStopsFollowingAndTheJumpControlRestoresIt() {
        val h = Handles().apply { text = screen(80, dialog = true) }
        rule.setContent { Harness(h) }
        rule.waitForIdle()
        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)
        assertFalse(atBottom(h))
        val parked = h.scroll.value
        h.text = screen(90, dialog = true) // new output must not pull the view down
        rule.waitForIdle()
        assertEquals(parked, h.scroll.value)
        rule.onNodeWithContentDescription("Jump to the latest").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(h.follow.following)
        assertTrue(atBottom(h))
    }

    @Test fun reopenFollowsAgainAfterTheUserScrolledAway() {
        val f = TerminalFollow()
        f.onDragStart()
        f.onSettled(atBottom = false)
        assertFalse(f.following)
        f.reopen()
        assertTrue(f.following)
        f.onDragStart(); f.onSettled(atBottom = true)
        assertTrue(f.following)
    }

    @Test fun aStaleSettleCheckNeverOverridesANewerReopenOrDrag() {
        val f = TerminalFollow()
        f.onDragStart()
        val since = f.epoch
        f.reopen() // a key or the Latest chip arrives while the fling settles
        f.onSettled(atBottom = false, since = since)
        assertTrue(f.following)
        val s2 = f.epoch
        f.onDragStart() // a quick second drag
        f.onSettled(atBottom = true, since = s2)
        assertFalse(f.following)
    }

    @Test fun aDialogGoingAwayDoesNotPullBackAUserWhoScrolledUp() {
        val h = Handles().apply { text = screen(80, dialog = true) }
        var dialog by mutableStateOf(true)
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            h.scroll = scroll; h.follow = follow
            TerminalFollowEffects(scroll, follow, h.text)
            // The same wiring as AgentScreen: only a dialog appearing re-arms following.
            androidx.compose.runtime.LaunchedEffect(dialog) { if (dialog) follow.reopen() }
            Column(Modifier.height(200.dp).testTag("term").verticalScroll(scroll)) { h.text.lines().forEach { Text(it) } }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)
        dialog = false
        rule.waitForIdle()
        assertFalse(h.follow.following)
        dialog = true
        rule.waitForIdle()
        assertTrue(h.follow.following)
    }

    @Test fun theKeyPadButtonsEmitRealKeyNames() {
        val keys = mutableListOf<String>()
        rule.setContent {
            HerdrTheme(dark = false) { KeyPad(ctrl = Hold.OFF, alt = Hold.OFF, onCtrl = {}, onAlt = {}, onKey = { keys += it }, onCtrlC = {}) }
        }
        listOf("↑", "↓", "←", "→", "Enter").forEach { rule.onNodeWithText(it).performClick() }
        assertEquals(listOf("up", "down", "left", "right", "enter"), keys)
    }
}
