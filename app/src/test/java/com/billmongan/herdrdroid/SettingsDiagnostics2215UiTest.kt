package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.ui.SettingsPart
import com.billmongan.herdrdroid.ui.SettingsPartScreen
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.2.15 (the user, 2026-12-04: "Debug bundle menus can go to settings screen with diagnostics instead"): Settings,
 * Diagnostics holds the debug bundle (copy and share), Export pane screen and Pane reads, for the agent Settings was
 * opened from or another one picked there. Copy and Share give the same text, clip label and chooser as the old menu.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class SettingsDiagnostics2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "diag2215", name = "D", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun twoPanes(): AppViewModel = rule.runOnUiThread {
        // The connection log under these tools is process-wide: lines other tests left (an agent's name in a
        // menu note) would match the agent picker's text, so each test starts with an empty log.
        com.billmongan.herdrdroid.diag.DiagLog.clear()
        AppViewModel(app).also { v ->
            state(v, "current", server)
            v.holdReconnectForTest()
            state(v, "panes", listOf(
                Pane("p1", "t1", "w1", "claude", Status.IDLE, "", "/fixture/one", terminalId = "x1"),
                Pane("p2", "t2", "w1", "codex", Status.IDLE, "", "/fixture/two", terminalId = "x2"),
            ))
        }
    }.also { vm = it }

    private fun clip(): Pair<String, String> {
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val c = checkNotNull(cm.primaryClip)
        return c.description.label.toString() to c.getItemAt(0).text.toString()
    }

    @Test fun copyGivesTheBundleOfThePaneSettingsCameFrom() {
        val v = twoPanes()
        rule.setContent { SettingsPartScreen(v, Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Agent("p2"))) }
        rule.onNodeWithText("Diagnostics").assertIsDisplayed()
        rule.onNodeWithText("Copy bundle").performScrollTo().performClick()
        val (label, text) = rule.runOnIdle { clip() }
        assertEquals("HerdrDroid debug bundle", label)
        assertTrue(text, text.lines().first().endsWith("debug bundle, pane p2"))
        assertEquals(rule.runOnIdle { v.debugBundle("p2") }, text)
        rule.onNodeWithText("Debug bundle copied (", substring = true).assertExists()
    }

    @Test fun anotherAgentCanBePickedAndShareOpensTheSameChooser() {
        val v = twoPanes()
        rule.setContent { SettingsPartScreen(v, Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Agent("p2"))) }
        rule.onNodeWithTag("diag-agent").performScrollTo().performClick()
        val first = rule.runOnIdle { com.billmongan.herdrdroid.ui.sessionName(v.pane("p1")!!) }
        rule.onNodeWithText(first, substring = true).performClick()
        rule.onNodeWithContentDescription("Agent for debug tools: $first", substring = true).assertExists()
        rule.onNodeWithText("Share bundle").performScrollTo().performClick()
        val started = rule.runOnIdle { shadowOf(app).nextStartedActivity }
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        assertEquals("Share debug bundle", started.getCharSequenceExtra(Intent.EXTRA_TITLE).toString())
        @Suppress("DEPRECATION") val send = started.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        val text = send.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(text, text.lines().first().endsWith("debug bundle, pane p1"))
    }

    @Test fun exportPaneScreenAndPaneReadsOpenTheirDialogs() {
        val v = twoPanes()
        rule.setContent { SettingsPartScreen(v, Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Agent("p1"))) }
        rule.onNodeWithText("More tools").performScrollTo().performClick()
        rule.onNodeWithText("Pane reads…").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Pane reads").assertIsDisplayed()
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithText("Export pane screen…").performScrollTo().performClick()
        rule.onNodeWithText("Not connected, so the screen couldn't be read.").assertIsDisplayed()
    }

    @Test fun withNoAgentItSaysSoAndKeepsPaneReads() {
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }.also { vm = it }
        rule.setContent { SettingsPartScreen(v, Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Tabs)) }
        rule.onNodeWithText("No agent to report on", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("More tools").performScrollTo().performClick()
        rule.onNodeWithText("Pane reads…").performScrollTo().assertIsDisplayed()
    }
}
