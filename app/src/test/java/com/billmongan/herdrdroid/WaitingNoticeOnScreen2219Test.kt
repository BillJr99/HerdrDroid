package com.billmongan.herdrdroid

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.2.19 (Bill, 2026-12-18: "In herdrdroid don't say xxx is waiting for your question when I'm in that agents
 * terminal view"): nothing over the terminal and no notification says that the agent on screen waits. The same
 * alert still comes for every other agent, and for this one once its pane or the app is left.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1200dp")
class WaitingNoticeOnScreen2219Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val server = Server(id = "fixture-w", name = "FixtureW", host = "127.0.0.1", port = 1, user = "fixw", herdrPath = "herdr")
    private val here = Pane("w1:p1", "w1:t1", "w1", "claude", Status.NEEDS_YOU, "", "/fixture")
    private val other = here.copy(id = "w1:p2", tabId = "w1:t2")

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        vm.holdReconnectForTest()
        vm.changeWatching(true)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
    }

    @After fun close() {
        listOf(here, other).forEach { Notify.clear(app, server.id, it.id) }
        vm.clearForTest()
        idle()
    }

    // ---- the terminal view ----------------------------------------------------------------------

    @Test fun theTerminalViewNeverSaysItsOwnAgentIsWaiting() = terminalView(
        checkNotNull(javaClass.getResource("/screens/claude/captured-2026-11-13/bash-permission.txt")).readText())

    /** A question the app can't read has its own "waiting for you" card in the chat, and nothing in the terminal. */
    @Test fun norWhenTheQuestionCannotBeRead() = terminalView("")

    private fun terminalView(text: String) {
        rule.runOnUiThread {
            state("foreground", false) // rendering only: no polls
            state("panes", listOf(here))
            vm.openPane(here.id)
            state("transcriptState", TranscriptMode.ON)
            state("paneText", text)
        }
        rule.setContent { AgentScreen(vm, here.id, readScreen = { }) }
        rule.onNodeWithText("Show terminal").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Terminal").assertIsDisplayed()
        for (said in listOf("is waiting", "waiting for your answer", "waiting for you", "Needs you", "Back to the question", "Send after answer"))
            rule.onAllNodesWithText(said, substring = true, ignoreCase = true).assertCountEquals(0)
        // The card is one tap away, and is itself again in the chat view.
        rule.onNodeWithText("Back to chat").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Terminal").assertDoesNotExist()
        rule.onNodeWithText("Show terminal").assertExists()
    }

    // ---- the system notification ----------------------------------------------------------------

    @Test fun openingThePaneTakesItsAlertBackAndLeavingItBringsTheAlertBack() {
        asks(here)
        asks(other)
        assertTrue(shows(here) && shows(other))
        vm.openPane(here.id)
        idle()
        assertFalse("no alert for the agent on screen", shows(here))
        assertTrue("another agent's alert stays", shows(other))
        poll()
        assertFalse(shows(here))
        vm.screen = Screen.Tabs
        idle()
        assertTrue("left with its question open", shows(here))
    }

    @Test fun aQuestionThatComesUpOnScreenIsAnnouncedOnceThePaneIsLeft() {
        vm.openPane(here.id)
        asks(here)
        assertFalse(shows(here))
        vm.openPane(other.id)
        idle()
        assertTrue(shows(here))
    }

    @Test fun theAppGoingToTheBackgroundBringsTheAlertAndReturningTakesItBack() {
        vm.openPane(here.id)
        asks(here)
        assertFalse(shows(here))
        vm.onBackground()
        idle()
        assertTrue(shows(here))
        vm.onForeground()
        idle()
        assertFalse(shows(here))
    }

    @Test fun anAnsweredQuestionIsNotAnnouncedLater() {
        vm.openPane(here.id)
        asks(here)
        poll(here.copy(status = Status.WORKING))
        vm.screen = Screen.Tabs
        idle()
        assertFalse(shows(here))
    }

    @Test fun anAlertStillBeingReadIsDroppedWhenItsPaneOpens() {
        poll(here.copy(status = Status.WORKING))
        state("panes", listOf(here))
        vm.noticeChanges(server.id, server.label, listOf(here)) { null }
        vm.openPane(here.id)
        idle()
        assertFalse(shows(here))
        vm.screen = Screen.Tabs
        idle()
        assertTrue(shows(here))
    }

    /** It shares the pane's notification, and is feedback on a tap, not an announcement. */
    @Test fun theOutcomeOfAnAnswerTappedOnTheAlertStays() {
        Notify.sending(app, server.id, here.id, "Not sent", "The question changed.")
        vm.openPane(here.id)
        asks(here)
        assertTrue(shows(here))
    }

    /** [p] works, then waits for an answer, as two polls see it. */
    private fun asks(p: Pane) {
        poll(p.copy(status = Status.WORKING))
        poll(p)
    }

    private fun poll(p: Pane = here) {
        state("panes", vm.panes.filterNot { it.id == p.id } + p)
        vm.noticeChanges(server.id, server.label, listOf(p)) { null }
        idle()
    }

    private fun shows(p: Pane) = Notify.isShowing(app, server.id, p.id)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }
}
