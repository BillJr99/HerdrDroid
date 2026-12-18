package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE

/** 2.2.19: the long-press menu of an agent's message lists each "! command" as an Execute item that sends it as written. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ExecuteMenu2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun eachBangCommandIsAnExecuteItemThatSendsItsExactLine() {
        val sent = mutableListOf<String>()
        rule.setContent {
            CopyMenu(true, "text", emptyList(), onDismiss = {}, executes = listOf("! pwd", "! ls -la"), onExecute = { sent += it })
        }
        rule.onNodeWithText("Execute: pwd").assertIsDisplayed()
        rule.onNodeWithText("Execute: ls -la").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf("! ls -la"), sent) }
    }

    @Test fun noExecuteItemWithoutACommandOrASender() {
        rule.setContent {
            CopyMenu(true, "text", emptyList(), onDismiss = {}, executes = emptyList(), onExecute = {})
        }
        rule.onAllNodesWithTag("execute-item").assertCountEquals(0)
    }
}
