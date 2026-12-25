package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.BuildConfig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.17 (hd2217-parser-selfcheck, L1): opening Parser self-check from Settings must return to
 * Settings on Back while preserving the underlying screen and initial Agent pane selection.
 * Verified failing on pre-fix commit 035b73ee9 before the SettingsScreen/ParserSelfCheckScreen fix.
 */
@RunWith(AndroidJUnit4::class)
class ParserSelfCheckNavigation2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())

    @After fun tearDown() {
        vm.clearForTest()
    }

    @Test fun sevenTapsInSettingsTargetsSettingsAsSelfCheckBackScreen() {
        val origin = Screen.Agent("p1")
        rule.setContent { SettingsPartScreen(vm, Screen.Part(SettingsPart.UPDATES, Screen.Settings(origin))) }
        val versionNode = rule.onNodeWithText("HerdrDroid ${BuildConfig.VERSION_NAME}").performScrollTo()
        repeat(7) { versionNode.performClick() }
        rule.runOnIdle {
            assertEquals(Screen.ParserSelfCheck(Screen.Part(SettingsPart.UPDATES, Screen.Settings(origin))), vm.screen)
        }
    }

    @Test fun backFromParserSelfCheckReturnsToSettings() {
        val target = Screen.Settings(Screen.Agent("p1"))
        rule.setContent { ParserSelfCheckScreen(vm, back = target) }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle {
            assertEquals(target, vm.screen)
        }
    }

    @Test fun settingsWrappedBackPreselectsInitialAgentPane() {
        rule.setContent { ParserSelfCheckScreen(vm, back = Screen.Part(SettingsPart.UPDATES, Screen.Settings(Screen.Agent("p1")))) }
        rule.onNodeWithText("Agent: p1  ▾").assertIsDisplayed()
        rule.onNodeWithText("No agent to read. Open an agent, then come back here.").assertDoesNotExist()
    }
}
