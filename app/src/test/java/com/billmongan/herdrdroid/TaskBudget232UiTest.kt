package com.billmongan.herdrdroid

import android.app.NotificationManager
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.ChatMenuKeys
import com.billmongan.herdrdroid.ui.ChatMenuState
import com.billmongan.herdrdroid.ui.chatMenuItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 2.3.2: "Quota limit" from the chat menu to the Stop and the question after it. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h2000dp")
class TaskBudget232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun SuccessiveCardAnswerTest.Fixture.reads(percent: Double) {
        val field = AppViewModel::class.java.getDeclaredField("quotas\$delegate").apply { isAccessible = true }
        (field.get(vm) as MutableState<Any?>).value =
            mapOf("claude" to QuotaReading(System.currentTimeMillis(), listOf(QuotaItem("Current week (all models)", percent, null))))
    }

    @Test fun theMenuItemSaysWhyAnAgentWithNoReadingCanHaveNoLimit() {
        val state = ChatMenuState(live = false, fullTerminal = false, hasPane = true, hasAgent = true, canFind = false, hasHistory = false,
            headerShowsModel = false, sessions = false, thinking = false, modeInfo = null, modeMenus = emptyList(), warningDetails = false,
            quotaLimit = true, quotaLimitBlocked = "This agent does not report its quota")
        val item = chatMenuItems(state).single { it.key == ChatMenuKeys.QUOTA_LIMIT }
        assertFalse(item.enabled)
        assertEquals("This agent does not report its quota", item.note)
    }

    @Test fun setStopAndLeaveStopped() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        com.billmongan.herdrdroid.notify.Notify.channels(app)
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        fun asked() = notes.allNotifications.any { it.extras.getCharSequence("android.title")?.toString() == "Stopped at 43%. Continue?" }
        val f = SuccessiveCardAnswerTest.Fixture("claude", "working on it")
        try {
            f.status(Status.WORKING)
            f.reads(31.0)
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithTag("chat-menu-quota-limit").performScrollTo().performClick()
            rule.onNodeWithText("Now: 31% of the weekly window.").assertExists()
            rule.onNodeWithText("The figure is for the whole account, so other agents count too.").assertExists()
            rule.onNodeWithTag("budget-percent").performTextInput("10")
            rule.onNodeWithText("Stops at 41%.").assertExists()
            rule.onNodeWithTag("budget-set").performClick()
            rule.onNodeWithTag("budget-card").assertDoesNotExist()
            rule.runOnUiThread { f.reads(43.0); f.vm.checkTaskBudgets() }
            f.drainWithTime { asked() }
            rule.waitForIdle()
            assertEquals(listOf("esc"), f.sent)
            rule.onNodeWithText("Stopped at 43%. Continue?").assertExists()
            rule.onNodeWithTag("budget-leave").performClick()
            rule.onNodeWithTag("budget-card").assertDoesNotExist()
            assertNull(f.vm.taskBudget("p1"))
            assertFalse("the notification goes with it", asked())
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
