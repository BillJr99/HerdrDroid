package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.17: a typed "! command" draft in the composer shows the "Run as command" label and dispatches on tap. */
@RunWith(AndroidJUnit4::class)
class ClaudeBangComposer2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun typedBangDraftShowsRunAsCommandLabelAndDispatches() {
        val label = composerBangSendLabel(
            fullTerminal = false,
            typingAnswer = false,
            questionCard = null,
            agent = "claude",
            message = "! ls",
        )
        assertEquals("Run as command", label)
        assertNull(composerBangSendLabel(false, false, null, "claude", "hello"))
        assertNull(composerBangSendLabel(true, false, null, "claude", "! ls"))
        assertNull(composerBangSendLabel(false, true, null, "claude", "! ls"))
        assertNull(composerBangSendLabel(false, false, Prompt("q", emptyList()), "claude", "! ls"))
        assertNull(composerBangSendLabel(false, false, null, "hermes", "! ls"))

        var sent = 0
        rule.setContent {
            ChatComposer(
                value = "! ls",
                onValueChange = {},
                placeholder = "Message Claude",
                canSend = true,
                onSend = { sent++ },
                compact = true,
                sendLabel = label,
            )
        }
        rule.onNodeWithText("Run as command").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, sent) }
    }
}
