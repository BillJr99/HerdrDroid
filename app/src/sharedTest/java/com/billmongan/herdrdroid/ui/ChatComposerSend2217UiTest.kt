package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.idleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.17 (hd2217-chat-send): the chat composer's own send path (the Send button, typing plus
 * Send, and the [canSend] gate), running on both Robolectric and the instrumented emulator.
 * 2.2.18 (hd2218-enter-newline): the keyboard's Enter is a line break again, not a send, so the
 * IME Send cases that `c391ef672` added are gone; [ChatComposerEnterNewline2218UiTest] covers it.
 */
@RunWith(AndroidJUnit4::class)
class ChatComposerSend2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = idleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun composer(canSend: Boolean, onSend: () -> Unit) {
        rule.setContent {
            ChatComposer(
                value = "hello",
                onValueChange = { },
                placeholder = "Message",
                canSend = canSend,
                onSend = onSend,
            )
        }
    }

    @Test fun theSendButtonSendsWhenCanSend() {
        var sent = 0
        composer(canSend = true) { sent++ }
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitForIdle()
        assertEquals("the send button called onSend once", 1, sent)
    }

    @Test fun theSendButtonDoesNotFireWhenCanSendIsFalse() {
        var sent = 0
        composer(canSend = false) { sent++ }
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitForIdle()
        assertEquals("a disabled composer sends nothing", 0, sent)
    }

    @Test fun typingIntoComposerAndTappingSendDeliversText() {
        val sent = mutableListOf<String>()
        rule.setContent {
            var draft by remember { mutableStateOf("") }
            ChatComposer(
                value = draft,
                onValueChange = { draft = it },
                placeholder = "Message",
                canSend = draft.isNotBlank(),
                onSend = {
                    sent += draft
                    draft = ""
                },
            )
        }
        rule.onNodeWithText("Message").performTextInput("after question")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitForIdle()
        assertEquals(listOf("after question"), sent)
    }
}
