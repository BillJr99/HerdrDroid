package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.SettingsScreen
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.32: the switch in Settings, its one sentence on battery and its state line. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class KeepConnected2232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    @Test fun theSwitchTurnsOnAndSaysWhatIsTrue() {
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }.also { vm = it }
        rule.setContent { SettingsScreen(v, Screen.Home) }
        rule.onNodeWithText("this uses some battery", substring = true).performScrollTo().assertExists()
        rule.onNodeWithTag("keep-connected").performScrollTo().assertIsOff().performClick()
        rule.onNodeWithTag("keep-connected").assertIsOn()
        rule.onNodeWithTag("keep-connected-state").assertTextContains("On. No server is open.")
        assertTrue(AppPrefs(app).keepConnected)
    }
}
