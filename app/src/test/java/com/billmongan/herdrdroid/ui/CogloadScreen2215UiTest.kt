package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.cogload.CogloadAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1100dp")
class CogloadScreen2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun statusSummaryQuietSwitchAndBlankSend() {
        var section by mutableStateOf("Status")
        var quiet by mutableStateOf(false)
        var sendEnabled by mutableStateOf(false)
        var sent = 0
        rule.setContent {
            CogloadBody(
                coordinator = "claude",
                quiet = quiet,
                section = section,
                summary = "Needs you: 1. Doing: 0. Blocked: 0. Waiting: 0 (0 ready). Review: 0. Done: 0.",
                lines = emptyList(),
                actions = emptyList(),
                draft = "",
                notice = null,
                pluginNote = null,
                sendEnabled = sendEnabled,
                onSection = { section = it },
                onQuiet = { quiet = it },
                onCoordinator = {},
                onDraft = {},
                onSend = { sent += 1 },
                onDictate = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onMenu = {},
                onBack = {},
            )
        }
        rule.onNodeWithText("Coordinator").assertExists()
        rule.onNodeWithTag("cogload-summary").assertExists()
        rule.onNodeWithText("Needs you: 1. Doing: 0. Blocked: 0. Waiting: 0 (0 ready). Review: 0. Done: 0.").assertExists()
        rule.onNodeWithTag("cogload-quiet-switch").performClick()
        rule.runOnIdle { assertTrue(quiet) }
        rule.onNodeWithText("To coordinator").performClick()
        rule.onNodeWithTag("cogload-send").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(0, sent) }
        sendEnabled = true
        rule.onNodeWithTag("cogload-send").assertIsEnabled()
        rule.onNodeWithTag("cogload-send").performClick()
        rule.runOnIdle { assertEquals(1, sent) }
    }

    @Test fun queueControlsLeaveWithTheSectionAndAFailureStaysVisible() {
        var section by mutableStateOf("Queue")
        rule.setContent {
            CogloadBody(
                coordinator = "claude",
                quiet = false,
                section = section,
                summary = "",
                lines = listOf("Queue worker: running"),
                actions = listOf(CogloadAction("q1", "claude", "cancel", "Cancel q1")),
                draft = "",
                notice = "Cancel is not available on this server yet.",
                pluginNote = null,
                sendEnabled = false,
                onSection = { section = it },
                onQuiet = {},
                onCoordinator = {},
                onDraft = {},
                onSend = {},
                onDictate = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onMenu = {},
                onBack = {},
            )
        }
        rule.onNodeWithText("Cancel q1").assertExists()
        rule.onNodeWithTag("cogload-notice").assertExists()
        rule.onNodeWithText("Queue worker: running").assertExists()
        rule.onNodeWithText("Decisions").performClick()
        rule.onNodeWithText("Cancel q1").assertDoesNotExist()
        rule.onNodeWithTag("cogload-notice").assertExists()
    }
}
