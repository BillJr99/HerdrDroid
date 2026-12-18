package com.billmongan.herdrdroid.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.19: agent messages go without a Yes/No question by default, also for someone who already used
 * cross-server messaging. The app says so once, in a banner with no dialog, until it is answered.
 */
@RunWith(AndroidJUnit4::class)
class AgentMessagesDefault2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val made = mutableListOf<AppViewModel>()
    private var vm by mutableStateOf<AppViewModel?>(null)
    private val notice = "Agent messages to other servers now go without asking you first."

    @After fun close() = rule.runOnUiThread { made.forEach { it.clearForTest() } }

    /** Starts the app again on the settings saved so far. */
    private fun launch(): AppViewModel = rule.runOnUiThread { AppViewModel(app).also { made += it; vm = it } }.also { rule.waitForIdle() }
    private fun show() = rule.setContent { vm?.let { ServerBanners(it) } }

    @Test fun anUpdateWithMessagingOnSaysItUntilItIsDismissedAndThenNeverAgain() {
        prefs.edit().putBoolean("agentMessagingEnabled", true).commit()
        show()
        launch()
        rule.onNodeWithText(notice).assertIsDisplayed()
        launch()
        rule.onNodeWithText(notice).assertIsDisplayed()
        rule.onNodeWithText("OK").performClick()
        rule.onNodeWithText(notice).assertDoesNotExist()
        assertFalse(launch().askBeforeAgentMessages)
        rule.onNodeWithText(notice).assertDoesNotExist()
    }

    @Test fun askFirstInTheNoticeBringsTheQuestionBack() {
        prefs.edit().putBoolean("agentMessagingEnabled", true).commit()
        show()
        launch()
        rule.onNodeWithText("Ask first").performClick()
        rule.onNodeWithText(notice).assertDoesNotExist()
        assertTrue(launch().askBeforeAgentMessages)
        rule.onNodeWithText(notice).assertDoesNotExist()
    }

    @Test fun aChoiceAlreadyMadeIsKeptWithNoNotice() {
        show()
        for (ask in listOf(true, false)) {
            prefs.edit().putBoolean("agentMessagingEnabled", true).putBoolean("askBeforeAgentMessages", ask).commit()
            assertTrue(launch().askBeforeAgentMessages == ask)
            rule.onNodeWithText(notice).assertDoesNotExist()
        }
    }

    @Test fun someoneWhoTurnsMessagingOnInThisVersionSeesNoNotice() {
        show()
        val first = launch()
        rule.onNodeWithText(notice).assertDoesNotExist()
        rule.runOnUiThread { first.changeAgentMessaging(true) }
        rule.waitForIdle()
        rule.onNodeWithText(notice).assertDoesNotExist()
        launch()
        rule.onNodeWithText(notice).assertDoesNotExist()
    }
}
