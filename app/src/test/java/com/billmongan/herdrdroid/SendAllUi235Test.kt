package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.ChatComposer
import com.billmongan.herdrdroid.ui.SendAllProgressRow
import org.junit.Assert.assertEquals
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.5 (slice send-all): the ⋯ menu beside the message box offers
 * "Send all immediately (N)", and the queue shows "Sending all, 2 of 5" with
 * Stop, at normal letters and at the largest ones. Red first.
 */
@RunWith(AndroidJUnit4::class)
class SendAllUi235Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun scene(entry: String, tapped: (String) -> Unit) {
        rule.setContent {
            var draft by mutableStateOf("")
            ChatComposer(
                value = draft,
                onValueChange = { draft = it },
                placeholder = "Message test",
                canSend = false,
                onSend = {},
                compact = true,
                menuItems = listOf(entry to { tapped(entry) }),
            )
        }
    }

    @Test fun menuShowsSendAllEntry() {
        var tapped = ""
        scene("Send all immediately (3)") { tapped = it }
        rule.onNodeWithContentDescription("More: attach, commands, keys").performClick()
        rule.onNodeWithText("Send all immediately (3)").assertIsDisplayed()
        rule.onNodeWithText("Send all immediately (3)").performClick()
        assertEquals("Send all immediately (3)", tapped)
    }

    @Test fun menuShowsSendAllEntryAtLargestLetters() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            var tapped = ""
            scene("Send all immediately (3)") { tapped = it }
            rule.onNodeWithContentDescription("More: attach, commands, keys").performClick()
            rule.onNodeWithText("Send all immediately (3)").assertIsDisplayed()
            rule.onNodeWithText("Send all immediately (3)").performClick()
            assertEquals("Send all immediately (3)", tapped)
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun progressRowShowsCountAndStop() {
        var stopped = false
        rule.setContent {
            SendAllProgressRow(text = "Sending all, 2 of 5", onStop = { stopped = true })
        }
        rule.onNodeWithText("Sending all, 2 of 5").assertIsDisplayed()
        rule.onNodeWithText("Stop").performClick()
        assertTrue(stopped)
    }

    @Test fun progressRowAtLargestLetters() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            rule.setContent {
                SendAllProgressRow(text = "Sending all, 2 of 5", onStop = {})
            }
            rule.onNodeWithText("Sending all, 2 of 5").assertIsDisplayed()
            rule.onNodeWithText("Stop").assertIsDisplayed()
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }
}
