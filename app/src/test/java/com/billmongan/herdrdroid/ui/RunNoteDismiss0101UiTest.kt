package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.3.24: a run note has no **Dismiss** button, on an agent screen ([OverChat]) and on a server screen
 * ([ServerBanners]); a near miss keeps it. See [RunNoteDismiss0101Test] for the timing.
 */
@RunWith(AndroidJUnit4::class)
class RunNoteDismiss0101UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val made = mutableListOf<AppViewModel>()

    @After fun close() = rule.runOnUiThread { made.forEach { it.clearForTest() } }

    private val commandSent = "Command sent to Claude. Check the chat for the result."
    private val nearMiss = "Could not send. Claude ran the command: no"

    /** [OverChat] takes no height of its own, so it is drawn over a sized frame as the app draws it. */
    private fun showOverChat(notice: String) {
        rule.setContent {
            Box(Modifier.size(360.dp, 640.dp)) {
                OverChat(notice, onDismiss = {})
            }
        }
    }

    @Test fun overChatDrawsARunNoteWithNoDismissButton() {
        showOverChat(commandSent)
        rule.onNodeWithText(commandSent).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").assertDoesNotExist()
    }

    @Test fun overChatKeepsTheDismissButtonForANearMiss() {
        showOverChat(nearMiss)
        rule.onNodeWithText(nearMiss).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").assertIsDisplayed()
    }

    /** Fault 1: the run note is drawn here at last, as the quiet line with no button, and it goes away by itself. */
    @Test fun settingsDrawsARunNoteWithNoButtonAndItGoesAwayByItself() {
        val vm = rule.runOnUiThread { AppViewModel(app).also { made += it } }.also { rule.waitForIdle() }
        rule.setContent { ServerBanners(vm) }
        rule.runOnUiThread { vm.flashNote(commandSent) }
        rule.waitForIdle()
        rule.onNodeWithText(commandSent).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").assertDoesNotExist()
        rule.runOnUiThread { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(7_000)) }
        rule.waitForIdle()
        rule.onNodeWithText(commandSent).assertDoesNotExist()
    }

    /** An error is still a banner with **Dismiss**, and it stays up until it is dismissed. */
    @Test fun settingsKeepsTheErrorBannerUntilItIsDismissed() {
        val vm = rule.runOnUiThread { AppViewModel(app).also { made += it } }.also { rule.waitForIdle() }
        rule.setContent { ServerBanners(vm) }
        rule.runOnUiThread { vm.error = nearMiss }
        rule.waitForIdle()
        rule.onNodeWithText(nearMiss).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").assertIsDisplayed()
        rule.runOnUiThread { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(7_000)) }
        rule.waitForIdle()
        rule.onNodeWithText(nearMiss).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").assertIsDisplayed()
    }

    @Test fun settingsKeepsTheDismissButtonForANearMiss() {
        val vm = rule.runOnUiThread { AppViewModel(app).also { made += it } }.also { rule.waitForIdle() }
        rule.setContent { ServerBanners(vm) }
        rule.runOnUiThread { vm.notice = nearMiss }
        rule.waitForIdle()
        rule.onNodeWithText(nearMiss).assertIsDisplayed()
        rule.onNodeWithText("Dismiss").assertIsDisplayed()
    }
}
