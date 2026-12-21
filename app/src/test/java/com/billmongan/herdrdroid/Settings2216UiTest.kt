package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.EditServerScreen
import com.billmongan.herdrdroid.ui.SettingsScreen
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class Settings2216UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    @Test fun settingsHasNoUsageLimitsSectionAndShowsUpdatedCoordinatorControls() {
        com.billmongan.herdrdroid.cogload.CogloadPrefs.setQuiet(app, false)
        val v = rule.runOnUiThread {
            AppViewModel(app).also { it.holdReconnectForTest() }
        }.also { vm = it }
        rule.setContent { SettingsScreen(v, Screen.Home) }
        rule.onNodeWithText("Usage limits").assertDoesNotExist()
        rule.onNodeWithText("Pause messages for 15 minutes").performScrollTo().assertExists()
        rule.onNodeWithText("Hold automatic messages for 15 minutes").assertDoesNotExist()
        rule.onNodeWithText("Open Coordinator").performScrollTo().assertExists()
        rule.onNodeWithText("Quiet while I type").assertDoesNotExist()
        rule.onNodeWithText("Usage alerts").performScrollTo().assertExists()
    }

    @Test fun settingsHasNoPacketSizeControls() {
        val v = rule.runOnUiThread {
            AppViewModel(app).also { it.holdReconnectForTest() }
        }.also { vm = it }
        rule.setContent { SettingsScreen(v, Screen.Home) }
        rule.onNodeWithText("Usage alerts").performScrollTo().assertExists()
        rule.onNodeWithText("Small packets on", substring = true).assertDoesNotExist()
    }

    @Test fun serverEditorHasNoPacketSizeControls() {
        val v = rule.runOnUiThread {
            AppViewModel(app).also { it.holdReconnectForTest() }
        }.also { vm = it }
        val server = Server(id = "fixture", name = "Test server", host = "127.0.0.1",
            user = "fixture", port = 22, herdrPath = "herdr", smallPackets = true)
        rule.setContent { EditServerScreen(v, server) }
        rule.onNodeWithText("Signing in").performScrollTo().assertExists()
        rule.onNodeWithText("Small packets (for lossy Wi-Fi)").assertDoesNotExist()
        rule.onNodeWithText("Packet size (MSS, bytes)").assertDoesNotExist()
    }
}
