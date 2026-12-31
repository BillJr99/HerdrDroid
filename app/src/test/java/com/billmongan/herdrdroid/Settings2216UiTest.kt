package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import com.billmongan.herdrdroid.ui.DarkPalette
import com.billmongan.herdrdroid.ui.LightPalette
import com.billmongan.herdrdroid.ui.MarkdownText
import com.billmongan.herdrdroid.ui.ReadingFont
import org.junit.Assert.assertEquals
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

    @Test fun lightAndDarkPalettesSurviveReopeningIndependently() {
        rule.runOnUiThread {
            val first = AppViewModel(app).also { it.holdReconnectForTest(); vm = it }
            val light = LightPalette.entries.first { it != LightPalette.STANDARD }
            val dark = DarkPalette.entries.first { it != DarkPalette.STANDARD }
            first.chooseLightPalette(light)
            first.chooseDarkPalette(dark)
            first.clearForTest()
            val next = AppViewModel(app).also { it.holdReconnectForTest(); vm = it }
            assertEquals(light, next.lightPalette)
            assertEquals(dark, next.darkPalette)
            next.chooseLightPalette(LightPalette.STANDARD)
            assertEquals(dark, next.darkPalette)
        }
    }

    @Test fun changingTheReadingFaceAndSizeLeavesCodeAndTableCellsMonospaced() {
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }.also { vm = it }
        val size = androidx.compose.runtime.mutableStateOf(13f)
        val sample = "Prose\n\n```\nfixedCode\n```\n\n| Key | Value |\n| --- | --- |\n| cell | 7 |"
        rule.setContent { MarkdownText(sample, size.value, v.readingFont.family) }
        fun style(text: String): androidx.compose.ui.text.TextStyle {
            val results = mutableListOf<TextLayoutResult>()
            rule.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            return results.single().layoutInput.style
        }
        assertEquals(13.sp, style("Prose").fontSize)
        rule.runOnUiThread {
            v.chooseReadingFont(ReadingFont.SERIF)
            size.value = 18f
        }
        assertEquals(18.sp, style("Prose").fontSize)
        assertEquals(ReadingFont.SERIF.family, style("Prose").fontFamily)
        assertEquals(ReadingFont.MONO.family, style("fixedCode").fontFamily)
        assertEquals(ReadingFont.MONO.family, style("cell").fontFamily)
    }

    @Test fun settingsHasNoUsageLimitsSectionAndNoCoordinatorControls() {
        com.billmongan.herdrdroid.cogload.CogloadPrefs.setQuiet(app, false)
        val v = rule.runOnUiThread {
            AppViewModel(app).also { it.holdReconnectForTest() }
        }.also { vm = it }
        rule.setContent { SettingsScreen(v, Screen.Home) }
        rule.onNodeWithText("Usage limits").assertDoesNotExist()
        rule.onNodeWithText("Pause messages for 15 minutes").assertDoesNotExist()
        rule.onNodeWithText("Hold automatic messages for 15 minutes").assertDoesNotExist()
        rule.onNodeWithText("Open Coordinator").assertDoesNotExist()
        rule.onNodeWithText("Quiet while I type").assertDoesNotExist()
        rule.onNodeWithText("Appearance").performScrollTo().assertExists()
    }

    @Test fun settingsHasNoPacketSizeControls() {
        val v = rule.runOnUiThread {
            AppViewModel(app).also { it.holdReconnectForTest() }
        }.also { vm = it }
        rule.setContent { SettingsScreen(v, Screen.Home) }
        rule.onNodeWithText("Appearance").performScrollTo().assertExists()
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
