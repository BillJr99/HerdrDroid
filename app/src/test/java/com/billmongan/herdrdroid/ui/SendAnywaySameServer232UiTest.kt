package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.SendAnyway
import com.billmongan.herdrdroid.herdr.SendAnywayAsk
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A stale choice stays up for the pane it was for, never for a pane of another server with the same id. */
@RunWith(AndroidJUnit4::class)
class SendAnywaySameServer232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @After fun gone() = SendAnyway.dismiss()

    @Test fun staleChoiceStaysOnItsServerOnly() {
        val valid = mutableStateOf(true)
        val server = mutableStateOf("a")
        SendAnyway.offer(SendAnywayAsk("p1", "Stop agent?", listOf("the agent"), onConfirm = {}, valid = { valid.value }))
        rule.setContent { SendAnywayPrompt("p1", server.value) }
        rule.runOnUiThread { valid.value = false }
        rule.waitForIdle()
        rule.onNodeWithText("Stop agent?").assertExists()
        rule.runOnUiThread { server.value = "b" }
        rule.waitForIdle()
        rule.onNodeWithText("Stop agent?").assertDoesNotExist()
    }
}
