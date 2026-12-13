package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.IdleMainLooperRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.PaneControls
import com.billmongan.herdrdroid.herdr.PastSession
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.0: the Mode, Thinking and Sessions dialogs on screen. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1200dp")
class PaneControlDialogs220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun claudesBypassAsksFirst() {
        val picked = mutableListOf<String>()
        rule.setContent { ModeDialog("Claude", PaneControls.modes("claude")!!, "default", idle = true, onPick = { picked += it }, onDismiss = {}) }
        rule.onNodeWithText("Default (asks before edits and commands)  (now)").assertIsDisplayed()
        rule.onNodeWithText("Plan mode").performClick()
        rule.runOnIdle { assertEquals(listOf("plan"), picked) }
    }

    @Test fun bypassNeedsTheConfirmation() {
        val picked = mutableListOf<String>()
        rule.setContent { ModeDialog("Claude", PaneControls.modes("claude")!!, "default", idle = true, onPick = { picked += it }, onDismiss = {}) }
        rule.onNodeWithText("Bypass permissions (approves every tool)").performClick()
        rule.runOnIdle { assertEquals(emptyList<String>(), picked) }
        rule.onNodeWithText("Turn it on").performClick()
        rule.runOnIdle { assertEquals(listOf("bypass"), picked) }
    }

    @Test fun vibeNeverListsAutoApprove() {
        rule.setContent { ModeDialog("Vibe", PaneControls.modes("vibe")!!, "default", idle = true, onPick = {}, onDismiss = {}) }
        rule.onNodeWithText("Accept edits").assertIsDisplayed()
        rule.onNodeWithText("Auto approve (approves every tool)").assertDoesNotExist()
    }

    @Test fun thinkingSendsTheLevel() {
        val picked = mutableListOf<String>()
        rule.setContent { ThinkingDialog("Grok", PaneControls.thinking("grok")!!, "high", idle = true, onPick = { picked += it }, onDismiss = {}) }
        rule.onNodeWithText("Now: high").assertIsDisplayed()
        rule.onNodeWithText("xhigh").performClick()
        rule.runOnIdle { assertEquals(listOf("xhigh"), picked) }
    }

    @Test fun sessionsMarkTheTerminalsOneAndOfferANewSession() {
        val a = PastSession("/p/a.jsonl", null, 1, "Fix the parser", 1)
        val b = PastSession("/p/b.jsonl", null, 2, "Write the docs", 1)
        val events = mutableListOf<String>()
        rule.setContent {
            SessionsDialog("Claude", listOf(b, a), null, isCurrent = { it == a }, canSwitch = true, switchNote = null,
                herdrOutOfDate = true, idle = true, onNew = { events += "new" }, onPick = { events += it.ref }, onPicker = null, onDismiss = {})
        }
        rule.onNodeWithText("Fix the parser  (now)").assertIsDisplayed()
        rule.onNodeWithText("herdr out of date", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Write the docs").performClick()
        rule.onNodeWithText("＋ New session").performClick()
        rule.runOnIdle { assertEquals(listOf("/p/b.jsonl", "new"), events) }
    }

    @Test fun liveHermesRowsChangeWithoutDismissingTheDialog() {
        val first = PastSession("session-a", "/demo/state.db", 1, "First stored session", 0)
        val next = PastSession("session-b", "/demo/state.db", 2, "Next stored session", 0)
        val rows = androidx.compose.runtime.mutableStateOf(listOf(first))
        val issue = androidx.compose.runtime.mutableStateOf<String?>(null)
        var dismissCount = 0
        rule.setContent {
            SessionsDialog("Hermes", rows.value, issue.value, isCurrent = { false }, canSwitch = true,
                switchNote = null, herdrOutOfDate = false, idle = true, onNew = {}, onPick = {
                    issue.value = "That session is no longer available."
                    rows.value = listOf(next)
                }, onPicker = null, dismissOnPick = false, onDismiss = { dismissCount++ })
        }
        rule.onNodeWithText("First stored session").performClick()
        rule.onNodeWithText("First stored session").assertDoesNotExist()
        rule.onNodeWithText("Next stored session").assertIsDisplayed()
        rule.onNodeWithText("That session is no longer available.").assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, dismissCount) }
    }

    @Test fun checkingASessionDoesNotSayTheAgentIsBusy() {
        rule.setContent {
            SessionsDialog(
                "Hermes", listOf(PastSession("session-a", "/demo/state.db", 1, "First stored session", 0)),
                null, isCurrent = { false }, canSwitch = true, switchNote = null, herdrOutOfDate = false,
                idle = false, checking = true, onNew = {}, onPick = {}, onPicker = null,
                dismissOnPick = false, onDismiss = {},
            )
        }
        rule.onNodeWithText("Checking session…").assertIsDisplayed()
        rule.onNodeWithText("Hermes is busy. Sessions can be changed once it's idle.").assertDoesNotExist()
    }

    @Test fun aBusyAgentStillSaysToWait() {
        rule.setContent {
            SessionsDialog(
                "Hermes", listOf(PastSession("session-a", "/demo/state.db", 1, "First stored session", 0)),
                null, isCurrent = { false }, canSwitch = true, switchNote = null, herdrOutOfDate = false,
                idle = false, onNew = {}, onPick = {}, onPicker = null, dismissOnPick = false, onDismiss = {},
            )
        }
        rule.onNodeWithText("Hermes is busy. Sessions can be changed once it's idle.").assertIsDisplayed()
        rule.onNodeWithText("Checking session…").assertDoesNotExist()
    }
}
