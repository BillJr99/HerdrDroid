package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.AgentExit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.17: the exited-agent card latches Restart disabled per pane after one tap. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class AgentExitCard2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun restartLatchesDisabledAfterTapAndIsFreshForAnotherPane() {
        var taps = 0
        var paneId by mutableStateOf<String?>("p1")
        val exit = AgentExit("copilot", "Copilot", null)
        rule.setContent { AgentExitCard(exit, note = null, paneId = paneId) { taps++ } }
        rule.onNodeWithText("Restart").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(1, taps) }
        rule.onNodeWithText("Restart").assertIsNotEnabled()
        // A different pane (same agent, no session id) gets a fresh, enabled button.
        rule.runOnIdle { paneId = "p2" }
        rule.waitForIdle()
        rule.onNodeWithText("Restart").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(2, taps) }
        rule.onNodeWithText("Restart").assertIsNotEnabled()
    }
}
