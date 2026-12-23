package com.billmongan.herdrdroid.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.0: the note about fewer sounds is a Settings section, and the waiting list says nothing about a server that is off. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp")
class MenuBar230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    /** As after an update from a version that still had the one-time note. */
    private fun oldInstall() = ApplicationProvider.getApplicationContext<Application>()
        .getSharedPreferences("app", Context.MODE_PRIVATE).edit().putString("quietNote", "show").commit()

    private fun noNote() {
        rule.onAllNodesWithText("Fewer sounds", substring = true).assertCountEquals(0)
        rule.onAllNodesWithTag("quiet-note").assertCountEquals(0)
    }

    @Test fun theDrawerHasNoNote() = rig {
        oldInstall()
        rule.setContent { SessionDrawer(vm) }
        noNote()
    }

    @Test fun theAgentListHasNoNote() = rig {
        oldInstall()
        rule.mainClock.autoAdvance = false
        rule.setContent { TabsScreen(vm) }
        rule.mainClock.advanceTimeBy(500)
        noNote()
    }

    @Test fun settingsSaysWhatMakesASoundAboveQuietHoursEveryTime() = rig {
        var shown by androidx.compose.runtime.mutableStateOf(true)
        rule.setContent { if (shown) SettingsScreen(vm, Screen.Home) }
        repeat(2) {
            val heading = rule.onNodeWithText("Notifications").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
            val text = rule.onNodeWithText("The app makes a sound only when", substring = true).assertExists().getUnclippedBoundsInRoot()
            val quiet = rule.onAllNodesWithText("Quiet hours")[0].getUnclippedBoundsInRoot()
            assertTrue("$heading $text $quiet", heading.top < text.top && text.bottom <= quiet.top)
            noNote()
            rule.runOnIdle { shown = false }
            rule.runOnIdle { shown = true }
        }
    }

    @Test fun anEmptyListSaysNothingAboutAServerThatIsOff() = rig {
        seed(error = "Connection refused")
        rule.setContent { QuestionsScreen(vm) }
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
        rule.onAllNodesWithText("isn't connected", substring = true).assertCountEquals(0)
        rule.onAllNodesWithText("Reconnect").assertCountEquals(0)
    }
}
