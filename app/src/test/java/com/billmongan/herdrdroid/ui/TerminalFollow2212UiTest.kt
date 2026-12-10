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
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private class Handles { lateinit var scroll: ScrollState; lateinit var follow: TerminalFollow; lateinit var scope: kotlinx.coroutines.CoroutineScope; var text by mutableStateOf("") }

    @Composable private fun Harness(h: Handles) {
        val scroll = rememberScrollState()
        val follow = remember { TerminalFollow() }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        h.scroll = scroll; h.follow = follow; h.scope = scope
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

    private fun claudeApprovalScreen(prefixLines: Int, cmd: String, desc: String): String = buildString {
        (1..prefixLines).forEach { append("output line $it\n") }
        append("────────────────────────────────────\n")
        append(" Bash command\n\n")
        append("   $cmd\n")
        append("   $desc\n\n")
        append(" Do you want to proceed?\n")
        append(" ❯ 1. Yes\n")
        append("   2. No (esc)\n\n")
        append(" Esc to cancel · Tab to amend\n")
    }

    @Test fun aDialogGoingAwayDoesNotPullBackAUserWhoScrolledUp() {
        val h = Handles().apply { text = screen(80, dialog = true) }
        var dialog by mutableStateOf(true)
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            h.scroll = scroll; h.follow = follow
            TerminalFollowEffects(scroll, follow, h.text)
            TerminalDialogFollowEffect(fullTerminal = true, dialogIdentity = if (dialog) "dialog:test" else null, follow = follow)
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

    @Test fun reopenDuringFlingScrollsToBottomOnceScrollBecomesIdleWithNoNewFrames() {
        val h = Handles().apply { text = screen(80, dialog = true) }
        rule.setContent { Harness(h) }
        rule.waitForIdle()
        assertTrue(atBottom(h))

        val scrollHeld = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseScroll = kotlinx.coroutines.CompletableDeferred<Unit>()
        val scrollJob = h.scope.launch {
            h.scroll.scroll {
                val mis = h.scroll.interactionSource as? androidx.compose.foundation.interaction.MutableInteractionSource
                val drag = androidx.compose.foundation.interaction.DragInteraction.Start()
                mis?.tryEmit(drag)
                scrollBy(-500f)
                mis?.tryEmit(androidx.compose.foundation.interaction.DragInteraction.Stop(drag))
                scrollHeld.complete(Unit)
                releaseScroll.await()
            }
        }
        rule.waitUntil(5_000) { scrollHeld.isCompleted }
        rule.waitForIdle()
        assertTrue(h.scroll.isScrollInProgress)
        assertFalse(atBottom(h))

        // Re-arm follow while fling/scroll and settle delay are in progress; no new frames arrive afterwards.
        h.follow.reopen()
        rule.waitForIdle()
        assertTrue(h.follow.following)

        releaseScroll.complete(Unit)
        rule.waitUntil(5_000) { scrollJob.isCompleted }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        assertTrue(h.follow.following)
        assertTrue("expected scroll to reach bottom once fling settled: value=${h.scroll.value} max=${h.scroll.maxValue}", atBottom(h))
        rule.onNodeWithContentDescription("Jump to the latest").assertDoesNotExist()
    }

    @Test fun consecutiveDifferentDialogsAndStaleNeedsYouRestoreFollowWhileSameDialogRedrawKeepsScroll() {
        val dialogA = claudeApprovalScreen(80, "ls /tmp", "List temp files")
        val dialogAExtra = claudeApprovalScreen(86, "ls /tmp", "List temp files")
        val dialogB = claudeApprovalScreen(80, "git status", "Check repo status")
        val idleScreen = screen(92, dialog = false)
        assertNotNull(detectPrompt(dialogA, blocked = false, agent = "claude"))
        assertNotNull(detectPrompt(dialogB, blocked = false, agent = "claude"))

        val idA = terminalDialogIdentity(dialogA, "claude", null, null, Status.NEEDS_YOU)
        val idARedraw = terminalDialogIdentity(dialogAExtra, "claude", null, null, Status.NEEDS_YOU)
        val idB = terminalDialogIdentity(dialogB, "claude", null, null, Status.NEEDS_YOU)
        assertEquals(idA, idARedraw)
        assertNotEquals(idA, idB)

        val h = Handles().apply { text = dialogA }
        var status by mutableStateOf(Status.NEEDS_YOU)
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            h.scroll = scroll; h.follow = follow
            val dialogIdentity = remember(h.text, status) {
                terminalDialogIdentity(h.text, "claude", null, null, status)
            }
            TerminalFollowEffects(scroll, follow, h.text)
            TerminalDialogFollowEffect(fullTerminal = true, dialogIdentity = dialogIdentity, follow = follow)
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.height(200.dp).testTag("term").verticalScroll(scroll)) { h.text.lines().forEach { Text(it) } }
                if (!follow.following) TerminalJumpToBottom(scroll, follow, androidx.compose.runtime.rememberCoroutineScope())
            }
        }
        rule.waitForIdle()
        assertTrue(atBottom(h))

        // 1) User scrolls up; redrawing the same Dialog A preserves manual scroll.
        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)
        val parked = h.scroll.value
        h.text = dialogAExtra
        rule.waitForIdle()
        assertFalse("same dialog redraw must preserve manual scroll", h.follow.following)
        assertEquals(parked, h.scroll.value)

        // 2) Dialog B directly replaces Dialog A without any idle frame -> restores follow to bottom.
        h.text = dialogB
        rule.waitForIdle()
        assertTrue("consecutive different dialog must re-arm follow", h.follow.following)
        assertTrue(atBottom(h))

        // 3) User scrolls up, then Dialog B vanishes while status stays stale NEEDS_YOU -> must NOT pull back.
        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)
        val parkedBeforeIdle = h.scroll.value
        h.text = idleScreen
        rule.waitForIdle()
        assertFalse("stale NEEDS_YOU after dialog vanished must preserve manual scroll", h.follow.following)
        assertEquals(parkedBeforeIdle, h.scroll.value)

        // 4) A new verified dialog appearing while status is still stale NEEDS_YOU -> restores follow.
        h.text = dialogA
        rule.waitForIdle()
        assertTrue("new dialog appearing under stale NEEDS_YOU must re-arm follow", h.follow.following)
        assertTrue(atBottom(h))
    }

    private fun tallClaudeAskScreen(focusOption: Int): String {
        fun mark(n: Int) = if (focusOption == n) "❯" else " "
        val desc = listOf(
            "     This option is described at length on purpose, so that",
            "     the description wraps across several rows at narrow",
            "     widths and makes this single-question dialog taller",
            "     than a phone viewport when three long options stack.",
            "     Keeping descriptions multi-line mirrors the live pane",
            "     capture shape where option 1 starts above bottom.",
        )
        return buildList {
            (1..18).forEach { add("prior output line $it") }
            add("──────────────────────────────────────────────────────────")
            add(" ☐ Layout")
            add("")
            add("How should cards show long questions?")
            add("")
            add("${mark(1)} 1. Scroll inside the card")
            addAll(desc)
            add("${mark(2)} 2. Expand on tap")
            addAll(desc)
            add("${mark(3)} 3. Open the terminal")
            addAll(desc)
            add("  4. Type something.")
            add("──────────────────────────────────────────────────────────")
            add("  5. Chat about this")
            add("")
            add("Enter to select · Tab/Arrow keys to navigate · Esc to cancel")
        }.joinToString("\n")
    }

    @Test fun tallClaudeAskShowsFocusedOptionAndFollowsDownArrowInTerminalView() {
        var focus = 1
        val h = Handles().apply { text = tallClaudeAskScreen(focus) }
        val keys = mutableListOf<String>()
        rule.setContent {
            HerdrTheme(dark = false) {
                val scroll = rememberScrollState()
                val follow = remember { TerminalFollow() }
                h.scroll = scroll
                h.follow = follow
                val dialogState = remember(h.text) {
                    terminalDialogState(h.text, "claude", null, null, Status.NEEDS_YOU)
                }
                Column(Modifier.fillMaxSize()) {
                    TerminalFollowEffects(scroll, follow, h.text, focusedLine = dialogState.focusedLine)
                    Box(Modifier.height(220.dp)) {
                        Column(Modifier.fillMaxSize().testTag("term").verticalScroll(scroll)) {
                            TerminalView(h.text, readProblem = null, size = 14f)
                        }
                        if (!follow.following) {
                            TerminalJumpToBottom(scroll, follow, androidx.compose.runtime.rememberCoroutineScope(),
                                target = terminalFollowTarget(scroll, h.text, dialogState.focusedLine))
                        }
                    }
                    KeyPad(
                        ctrl = Hold.OFF,
                        alt = Hold.OFF,
                        shift = Hold.OFF,
                        onCtrl = {},
                        onAlt = {},
                        onShift = {},
                        onKey = { k ->
                            keys += k
                            if (k == "down") focus = (focus + 1).coerceAtMost(3)
                            if (k == "up") focus = (focus - 1).coerceAtLeast(1)
                            h.text = tallClaudeAskScreen(focus)
                            follow.reopen()
                        },
                        onCtrlC = {},
                    )
                }
            }
        }
        rule.waitForIdle()

        fun assertFocusedLineVisible(expectedOption: Int) {
            val state = terminalDialogState(h.text, "claude", null, null, Status.NEEDS_YOU)
            val focusedIdx = checkNotNull(state.focusedLine)
            val totalLines = h.text.lines().size.coerceAtLeast(1)
            val lineHeightPx = (h.scroll.maxValue + h.scroll.viewportSize).toFloat() / totalLines.toFloat()
            val focusTopPx = focusedIdx * lineHeightPx
            assertTrue(
                "option $expectedOption line $focusedIdx (y=$focusTopPx) must be within viewport [${h.scroll.value}..${h.scroll.value + h.scroll.viewportSize}]",
                focusTopPx >= h.scroll.value - TERMINAL_BOTTOM_SLOP &&
                    focusTopPx + lineHeightPx <= h.scroll.value + h.scroll.viewportSize + TERMINAL_BOTTOM_SLOP,
            )
        }

        // Dialog is taller than viewport; opening shows focused option 1 above maxValue.
        val initialState = terminalDialogState(h.text, "claude", null, null, Status.NEEDS_YOU)
        assertNotNull(initialState.focusedLine)
        assertTrue("expected tall dialog scroll range, max=${h.scroll.maxValue}", h.scroll.maxValue > h.scroll.viewportSize / 2)
        assertTrue("expected option 1 scroll target above bottom",
            terminalFollowTarget(h.scroll, h.text, initialState.focusedLine) < h.scroll.maxValue)
        assertFocusedLineVisible(1)

        // Pressing Down in Terminal view emits 'down', moves focus to option 2, and keeps it visible.
        rule.onNodeWithText("↓").performClick()
        rule.waitForIdle()
        assertEquals(listOf("down"), keys)
        assertFocusedLineVisible(2)

        // Pressing Down again moves to option 3 and keeps it in view.
        rule.onNodeWithText("↓").performClick()
        rule.waitForIdle()
        assertEquals(listOf("down", "down"), keys)
        assertFocusedLineVisible(3)

        // Pressing Up brings focus back above bottom and keeps option 1 in view.
        rule.onNodeWithText("↑").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("↑").performClick()
        rule.waitForIdle()
        assertEquals(listOf("down", "down", "up", "up"), keys)
        assertFocusedLineVisible(1)
    }

    @Test fun composerRowWithStatusLineBelowTargetsLiveBottom() {
        val composerScreen = buildList {
            (1..45).forEach { add("assistant output line $it") }
            add("──────────────────────────────────────────────────────────")
            add("> pending draft")
            add("──────────────────────────────────────────────────────────")
            add("  model ready · 42% ctx · ask")
            (1..25).forEach { add("") }
        }.joinToString("\n")
        assertEquals(null, terminalDialogState(composerScreen, "claude", null, null, Status.IDLE).focusedLine)

        val h = Handles().apply { text = composerScreen }
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val state = remember(h.text) { terminalDialogState(h.text, "claude", null, null, Status.IDLE) }
            h.scroll = scroll; h.follow = follow; h.scope = scope
            TerminalFollowEffects(scroll, follow, h.text, focusedLine = state.focusedLine)
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.height(200.dp).testTag("term").verticalScroll(scroll)) {
                    h.text.lines().forEach { Text(it) }
                }
                if (!follow.following) {
                    TerminalJumpToBottom(scroll, follow, scope,
                        target = terminalFollowTarget(scroll, h.text, state.focusedLine))
                }
            }
        }
        rule.waitForIdle()
        assertTrue("composer screen must start at live bottom: value=${h.scroll.value} max=${h.scroll.maxValue}", atBottom(h))

        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)
        assertFalse(atBottom(h))

        rule.onNodeWithContentDescription("Jump to the latest").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(h.follow.following)
        assertTrue("Latest must return to live bottom: value=${h.scroll.value} max=${h.scroll.maxValue}", atBottom(h))
    }

    @Test fun historicalOptionFollowedByUndecoratedOutputTargetsLiveBottom() {
        val oldDialogWithOutput = buildList {
            (1..40).forEach { add("earlier line $it") }
            add("Should this old step continue?")
            add("❯ 1. Yes")
            add("  2. No")
            add("Esc to cancel")
            add("Done running the build cleanly.")
            add("All checks passed with exit 0.")
            (1..24).forEach { add("") }
        }.joinToString("\n")
        val oldSingleOptionWithOutput = buildList {
            (1..40).forEach { add("earlier line $it") }
            add("❯ 1. Previous choice")
            add("Done running the build cleanly.")
            add("All checks passed with exit 0.")
            add("Ready for the next instruction.")
            (1..24).forEach { add("") }
        }.joinToString("\n")
        assertEquals(null, terminalDialogState(oldDialogWithOutput, "claude", null, null, Status.IDLE).focusedLine)
        assertEquals(null, terminalDialogState(oldSingleOptionWithOutput, "claude", null, null, Status.IDLE).focusedLine)

        val h = Handles().apply { text = oldSingleOptionWithOutput }
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val state = remember(h.text) { terminalDialogState(h.text, "claude", null, null, Status.IDLE) }
            h.scroll = scroll; h.follow = follow; h.scope = scope
            TerminalFollowEffects(scroll, follow, h.text, focusedLine = state.focusedLine)
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.height(200.dp).testTag("term").verticalScroll(scroll)) {
                    h.text.lines().forEach { Text(it) }
                }
                if (!follow.following) {
                    TerminalJumpToBottom(scroll, follow, scope,
                        target = terminalFollowTarget(scroll, h.text, state.focusedLine))
                }
            }
        }
        rule.waitForIdle()
        assertTrue("historical option screen must stay at live bottom: value=${h.scroll.value} max=${h.scroll.maxValue}", atBottom(h))

        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)

        rule.onNodeWithContentDescription("Jump to the latest").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(h.follow.following)
        assertTrue("Latest on historical option screen must jump to live bottom", atBottom(h))
    }

    @Test fun screenBuiltChatIgnoresRawTerminalDialogFocusAndTargetsLiveBottom() {
        val fullTerminal = false
        val rawTallScreen = tallClaudeAskScreen(1)
        val renderedChatRows = (1..70).map { "rendered chat row $it" }
        val h = Handles().apply { text = rawTallScreen }
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val dialogState = remember(fullTerminal, h.text) {
                if (!fullTerminal) TerminalDialogState(identity = null, focusedLine = null)
                else terminalDialogState(h.text, "claude", null, null, Status.NEEDS_YOU)
            }
            val terminalFocusedLine = if (fullTerminal) dialogState.focusedLine else null
            assertEquals(null, terminalFocusedLine)
            h.scroll = scroll; h.follow = follow; h.scope = scope
            TerminalFollowEffects(scroll, follow, h.text, focusedLine = terminalFocusedLine)
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.height(200.dp).testTag("chat").verticalScroll(scroll)) {
                    renderedChatRows.forEach { Text(it) }
                }
                if (!follow.following) {
                    TerminalJumpToBottom(scroll, follow, scope,
                        target = terminalFollowTarget(scroll, h.text, terminalFocusedLine))
                }
            }
        }
        rule.waitForIdle()
        assertTrue("screen-built chat must follow live bottom: value=${h.scroll.value} max=${h.scroll.maxValue}", atBottom(h))

        rule.onNodeWithTag("chat").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)

        rule.onNodeWithContentDescription("Jump to the latest").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(h.follow.following)
        assertTrue("Latest on screen-built chat must jump to live bottom", atBottom(h))
    }

    @Test fun footerlessHistoricalTwoOptionMenuFollowedByOutputTargetsLiveBottom() {
        val historicalMenu = buildList {
            (1..40).forEach { add("earlier line $it") }
            add("Should this old step continue?")
            add("❯ 1. Yes")
            add("  2. No")
            add("Done running the build cleanly.")
            add("All checks passed with exit 0.")
            (1..24).forEach { add("") }
        }.joinToString("\n")
        val rawParsed = detectPrompt(historicalMenu, blocked = false, agent = "claude")
        assertNotNull("generic parser still accepts footerless historical menu", rawParsed)
        assertEquals("1", rawParsed?.selected)

        val state = terminalDialogState(historicalMenu, "claude", null, null, Status.IDLE)
        assertNull("footerless historical menu must not carry active dialog identity", state.identity)
        assertNull("footerless historical menu must not focus above live bottom", state.focusedLine)

        val h = Handles().apply { text = historicalMenu }
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val dialogState = remember(h.text) {
                terminalDialogState(h.text, "claude", null, null, Status.IDLE)
            }
            h.scroll = scroll; h.follow = follow; h.scope = scope
            TerminalFollowEffects(scroll, follow, h.text, focusedLine = dialogState.focusedLine)
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.height(200.dp).testTag("term").verticalScroll(scroll)) {
                    h.text.lines().forEach { Text(it) }
                }
                if (!follow.following) {
                    TerminalJumpToBottom(scroll, follow, scope,
                        target = terminalFollowTarget(scroll, h.text, dialogState.focusedLine))
                }
            }
        }
        rule.waitForIdle()
        assertTrue("footerless historical menu must open at live bottom: value=${h.scroll.value} max=${h.scroll.maxValue}", atBottom(h))

        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)

        rule.onNodeWithContentDescription("Jump to the latest").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(h.follow.following)
        assertTrue("Latest on footerless historical menu must jump to live bottom", atBottom(h))
    }

    @Test fun duplicateChoiceLabelOutsideActiveDialogNeverPullsFocusAboveLiveBottom() {
        val buttonRowDuplicateScreen = buildList {
            (1..25).forEach { add("scrollback line $it") }
            add("❯ Allow once")
            add("● Allow once")
            (1..10).forEach { add("later build line $it") }
            add("──────────────────────────────────────────────────────────")
            add("Allow this folder?")
            add("  Allow once    Deny    ⇆ select")
            (1..20).forEach { add("") }
        }.joinToString("\n")
        val parsed = detectPrompt(buttonRowDuplicateScreen, blocked = false, agent = "vibe")
        assertNotNull(parsed)
        assertEquals("1", parsed?.selected)
        assertNull("button-row dialog has no dialogRows span", parsed?.dialogRows)
        assertNull("unpinned fallback choice must not match scrollback label",
            verifiedDialogFocusedLineIndex(buttonRowDuplicateScreen, parsed!!, "vibe"))
        val buttonState = terminalDialogState(buttonRowDuplicateScreen, "vibe", null, null, Status.NEEDS_YOU)
        assertNotNull(buttonState.identity)
        assertNull(buttonState.focusedLine)

        val h = Handles().apply { text = buttonRowDuplicateScreen }
        rule.setContent {
            val scroll = rememberScrollState()
            val follow = remember { TerminalFollow() }
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            val dialogState = remember(h.text) {
                terminalDialogState(h.text, "vibe", null, null, Status.NEEDS_YOU)
            }
            h.scroll = scroll; h.follow = follow; h.scope = scope
            TerminalFollowEffects(scroll, follow, h.text, focusedLine = dialogState.focusedLine)
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.height(200.dp).testTag("term").verticalScroll(scroll)) {
                    h.text.lines().forEach { Text(it) }
                }
                if (!follow.following) {
                    TerminalJumpToBottom(scroll, follow, scope,
                        target = terminalFollowTarget(scroll, h.text, dialogState.focusedLine))
                }
            }
        }
        rule.waitForIdle()
        assertTrue("button-row fallback screen must start at live bottom: value=${h.scroll.value} max=${h.scroll.maxValue}", atBottom(h))

        rule.onNodeWithTag("term").performTouchInput { swipeDown() }
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        assertFalse(h.follow.following)

        rule.onNodeWithContentDescription("Jump to the latest").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(h.follow.following)
        assertTrue("Latest on button-row fallback screen must jump to live bottom", atBottom(h))

        val duplicatePrefix = "❯ 1. Scroll inside the card\n● Expand on tap\nprior continuation row\n"
        val tallFocus1 = duplicatePrefix + tallClaudeAskScreen(1)
        val lines1 = tallFocus1.lines()
        val state1 = terminalDialogState(tallFocus1, "claude", null, null, Status.NEEDS_YOU)
        assertEquals(lines1.lastIndexOf("❯ 1. Scroll inside the card"), state1.focusedLine)
        assertTrue(state1.focusedLine!! > 2)

        val tallFocus2 = duplicatePrefix + tallClaudeAskScreen(2)
        val lines2 = tallFocus2.lines()
        val state2 = terminalDialogState(tallFocus2, "claude", null, null, Status.NEEDS_YOU)
        assertEquals(lines2.lastIndexOf("❯ 2. Expand on tap"), state2.focusedLine)
        assertTrue(state2.focusedLine!! > 2)
    }

    @Test fun theKeyPadButtonsEmitRealKeyNames() {
        val keys = mutableListOf<String>()
        rule.setContent {
            HerdrTheme(dark = false) { KeyPad(ctrl = Hold.OFF, alt = Hold.OFF, shift = Hold.OFF, onCtrl = {}, onAlt = {}, onShift = {}, onKey = { keys += it }, onCtrlC = {}) }
        }
        listOf("↑", "↓", "←", "→", "Enter").forEach { rule.onNodeWithText(it).performClick() }
        assertEquals(listOf("up", "down", "left", "right", "enter"), keys)
    }

    /**
     * HD2217 virtual keyboard Shift: the Shift modifier is visible and accessible, tap-latches
     * for one key only, and routes through the same guarded key send as Ctrl/Alt. One shifted
     * Left selects ("shift+left"); after that one-shot reset the next Left is plain ("left").
     * The wiring under test is AgentScreen's `press`/`chord` latch, exercised here through the
     * real KeyPad with the same Hold semantics; no live keys are pressed.
     */
    /**
     * M2 table coverage over the real chord(): every modifier combination in production order,
     * with each Hold state composed before any reset (the pure name builder). The latch/reset
     * and locked-persistence semantics are proven by the clicked tests below on the real KeyPad
     * and the full AgentScreen fake wire; this table only pins the names.
     */
    @Test fun chordNamesEveryModifierCombination() {
        val off = Hold.OFF; val once = Hold.ONCE; val locked = Hold.LOCKED
        val cases = listOf(
            Triple(off, off, off) to "left",
            Triple(once, off, once) to "ctrl+shift+left",
            Triple(off, once, once) to "alt+shift+left",
            Triple(locked, locked, locked) to "ctrl+alt+shift+left",
            Triple(off, off, once) to "shift+left",
            Triple(once, once, off) to "ctrl+alt+left",
            Triple(locked, off, off) to "ctrl+left",
            Triple(off, locked, off) to "alt+left",
        )
        for ((holds, expected) in cases) {
            assertEquals("$holds", expected, chord(holds.first, holds.second, holds.third, "left"))
        }
    }

    @Test fun shiftLatchesForOneArrowThenResets() {
        val sent = mutableListOf<String>()
        // Compose state so ModifierKey recomposes on tap (locked shows "Shift ●"). The guarded
        // wire path is proven by TerminalSendUi2215Test.shiftThenLeft...; this test pins latch
        // names and ONCE reset through the real KeyPad.
        var shiftState by mutableStateOf(Hold.OFF)
        var ctrlState by mutableStateOf(Hold.OFF)
        var altState by mutableStateOf(Hold.OFF)
        // The exact latch AgentScreen.press applies after a send: the chord is recorded through
        // the real chord() helper BEFORE the one-shot reset, so a cleared latch cannot eat it.
        fun press(key: String) {
            sent += chord(ctrlState, altState, shiftState, key)
            if (ctrlState == Hold.ONCE) ctrlState = Hold.OFF
            if (altState == Hold.ONCE) altState = Hold.OFF
            if (shiftState == Hold.ONCE) shiftState = Hold.OFF
        }
        rule.setContent {
            HerdrTheme(dark = false) {
                KeyPad(
                    ctrl = ctrlState, alt = altState, shift = shiftState,
                    onCtrl = { ctrlState = it }, onAlt = { altState = it },
                    onShift = { shiftState = it },
                    onKey = ::press, onCtrlC = {},
                )
            }
        }
        rule.onNodeWithTag("key-shift").assertIsDisplayed()
        rule.onNodeWithText("Shift").performClick()
        // Tap-latch: ON for the next key only; the recorded name comes from the real chord().
        rule.onNodeWithText("←").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("←").performClick()
        assertEquals(listOf("shift+left", "left"), sent)
        assertEquals(Hold.OFF, shiftState)
    }

    /**
     * M2 locked Shift: long-press latches Shift held ("Shift ●"), and it persists across two
     * keys through the same press latch (only ONCE clears). The guarded wire proof for the
     * one-shot path is TerminalSendUi2215Test.shiftThenLeft...; this pins locked persistence
     * on the real KeyPad.
     */
    @Test fun lockedShiftPersistsAcrossTwoKeys() {
        val sent = mutableListOf<String>()
        var shiftState by mutableStateOf(Hold.OFF)
        var ctrlState by mutableStateOf(Hold.OFF)
        var altState by mutableStateOf(Hold.OFF)
        fun press(key: String) {
            sent += chord(ctrlState, altState, shiftState, key)
            if (ctrlState == Hold.ONCE) ctrlState = Hold.OFF
            if (altState == Hold.ONCE) altState = Hold.OFF
            if (shiftState == Hold.ONCE) shiftState = Hold.OFF
        }
        rule.setContent {
            HerdrTheme(dark = false) {
                KeyPad(
                    ctrl = ctrlState, alt = altState, shift = shiftState,
                    onCtrl = { ctrlState = it }, onAlt = { altState = it },
                    onShift = { shiftState = it },
                    onKey = ::press, onCtrlC = {},
                )
            }
        }
        rule.onNodeWithTag("key-shift").assertIsDisplayed()
        rule.onNodeWithText("Shift").performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals(Hold.LOCKED, shiftState)
        rule.onNodeWithText("Shift ●").assertIsDisplayed()
        rule.onNodeWithText("←").performClick()
        rule.waitForIdle()
        assertEquals(Hold.LOCKED, shiftState)
        rule.onNodeWithText("→").performClick()
        rule.waitForIdle()
        assertEquals(listOf("shift+left", "shift+right"), sent)
        assertEquals(Hold.LOCKED, shiftState)
    }
}
