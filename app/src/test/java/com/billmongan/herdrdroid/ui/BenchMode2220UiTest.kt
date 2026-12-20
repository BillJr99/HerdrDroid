package com.billmongan.herdrdroid.ui

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.diag.benchChecks
import com.billmongan.herdrdroid.holdReconnectForTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.2.20 (hd2220-bench-report): bench screen preloads pending checks, runs safe diagnostics only,
 * guides manual checks, preserves state across recreate, and shares a redacted report only on user action.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class BenchMode2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private var now = 0L

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    private fun openBench() {
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }
        vm = v
        rule.setContent { BenchScreen(v, Screen.Settings(Screen.Home), clock = { now }) }
    }

    @Test fun everyCheckIsPreloadedAsUnrunWithScreenAndPassLine() {
        openBench()
        rule.onNodeWithText("Bench mode").assertIsDisplayed()
        rule.onNodeWithTag("bench-run").assertIsDisplayed()
        rule.onNodeWithTag("bench-share").assertIsDisplayed()
        for (c in benchChecks) {
            rule.onNodeWithTag("bench-${c.id}").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("bench-${c.id}-mark").assertTextEquals("Mark: ${c.let { "UNRUN" }}")
            rule.onNodeWithTag("bench-${c.id}-screen").assertTextEquals("Screen: ${c.screen}")
            rule.onNodeWithTag("bench-${c.id}-pass").assertTextEquals("Pass: ${c.pass}")
        }
        rule.onNodeWithTag("bench-summary").performScrollTo().assertTextEquals("Pass 0 · Fail 0 · Unavailable 0 · Unrun 12 · Time 0s · Elapsed 0s")
    }

    @Test fun runBenchTestsRunsSafeDiagnosticsOnlyAndKeepsManualPending() {
        openBench()
        rule.onNodeWithTag("bench-run").performClick()
        rule.waitForIdle()
        // Manual pending release checks remain unrun.
        for (id in listOf("B01", "B02", "B03", "B04", "B05", "B06", "B07", "B08", "B09", "B10")) {
            rule.onNodeWithTag("bench-$id-mark").performScrollTo().assertTextEquals("Mark: UNRUN")
        }
        // Automated diagnostics are recorded.
        rule.onNodeWithTag("bench-A01-mark").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("bench-A02-mark").performScrollTo().assertIsDisplayed()
    }

    @Test fun manualMarkRecordsTimeAndCanBeCleared() {
        openBench()
        rule.onNodeWithTag("bench-B01-start").performScrollTo().performClick()
        now = 42_000
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: PASS")
        rule.onNodeWithTag("bench-B01-time").assertTextEquals("Time: 42s")
        rule.onNodeWithTag("bench-summary").performScrollTo().assertTextEquals("Pass 1 · Fail 0 · Unavailable 0 · Unrun 11 · Time 42s · Elapsed 0s")
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: UNRUN")
    }

    @Test fun unavailableIsDistinctFromFailAndUnrun() {
        openBench()
        rule.onNodeWithTag("bench-B02-UNAVAILABLE").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B02-mark").assertTextEquals("Mark: UNAVAILABLE")
        rule.onNodeWithTag("bench-B03-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B03-mark").assertTextEquals("Mark: FAIL")
        rule.onNodeWithTag("bench-summary").performScrollTo().assertTextEquals("Pass 0 · Fail 1 · Unavailable 1 · Unrun 10 · Time 0s · Elapsed 0s")
    }

    @Test fun shareIsUserInitiatedAndRedacted() {
        openBench()
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B02-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-share").performScrollTo().performClick()
        val started = rule.runOnIdle { shadowOf(app).nextStartedActivity }
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        @Suppress("DEPRECATION") val send = started.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        val text = send.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(text, text.contains("HERDRDROID BENCH REPORT version="))
        assertTrue(text, text.contains("B01 PASS"))
        assertTrue(text, text.contains("B02 FAIL"))
        assertTrue(text, text.contains("elapsed="))
        assertFalse(text, text.contains("pane "))
        assertFalse(text, text.contains("https://"))
        assertFalse(text, text.contains("@"))
        assertFalse(text, text.contains("/Users/"))
    }

    @Test fun backReturnsToSettings() {
        openBench()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals(Screen.Settings(Screen.Home), vm!!.screen) }
    }

    @Test fun markButtonsSayWhichCheckAndMarkTheySet() {
        openBench()
        val c = benchChecks.first()
        rule.onNodeWithContentDescription("Mark ${c.id} ${c.title} as pass").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Mark ${c.id} ${c.title} as fail").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Mark ${c.id} ${c.title} as unavailable").performScrollTo().assertIsDisplayed()
    }
}
