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
 * 2.2.20 (card hd2220-bench-mode): the accessible bench screen under Settings, Diagnostics. Every check
 * starts Untested and carries its screen, steps, pass line and a timer; a mark records the time; the
 * report is built only when the user taps Share, and it holds no identifiers or screen text.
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

    @Test fun everyCheckIsUntestedWithItsScreenAndPassLine() {
        openBench()
        rule.onNodeWithText("Bench mode").assertIsDisplayed()
        for (c in benchChecks) {
            rule.onNodeWithTag("bench-${c.id}").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("bench-${c.id}-mark").assertTextEquals("Mark: UNTESTED")
            rule.onNodeWithTag("bench-${c.id}-screen").assertTextEquals("Screen: ${c.screen}")
            rule.onNodeWithTag("bench-${c.id}-pass").assertTextEquals("Pass: ${c.pass}")
        }
        rule.onNodeWithTag("bench-summary").performScrollTo().assertTextEquals("Pass 0 · Fail 0 · Untested 9 · Time 0s")
    }

    @Test fun startThenMarkRecordsTheTimeAndTheSummary() {
        openBench()
        rule.onNodeWithTag("bench-B01-start").performScrollTo().performClick()
        now = 42_000
        rule.onNodeWithTag("bench-B01-PASS").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B01-mark").assertTextEquals("Mark: PASS")
        rule.onNodeWithTag("bench-B01-time").assertTextEquals("Time: 42s")
        rule.onNodeWithTag("bench-summary").performScrollTo().assertTextEquals("Pass 1 · Fail 0 · Untested 8 · Time 42s")
    }

    @Test fun markingFailClearsBackToUntestedOnASecondTap() {
        openBench()
        rule.onNodeWithTag("bench-B02-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B02-mark").assertTextEquals("Mark: FAIL")
        rule.onNodeWithTag("bench-B02-FAIL").performScrollTo().performClick()
        rule.onNodeWithTag("bench-B02-mark").assertTextEquals("Mark: UNTESTED")
        rule.onNodeWithTag("bench-summary").performScrollTo().assertTextEquals("Pass 0 · Fail 0 · Untested 9 · Time 0s")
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
        assertTrue(text, text.contains("B01 PASS"))
        assertTrue(text, text.contains("B02 FAIL"))
        assertFalse(text, text.contains("pane "))
        assertFalse(text, text.contains("https://"))
        assertFalse(text, text.contains("@"))
    }

    @Test fun backReturnsToSettings() {
        openBench()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals(Screen.Settings(Screen.Home), vm!!.screen) }
    }

    @Test fun markButtonsSayWhichCheckAndMarkTheySet() {
        openBench()
        val c = benchChecks.first()
        val pass = "Mark ${c.id} ${c.title} as pass"
        val fail = "Mark ${c.id} ${c.title} as fail"
        rule.onNodeWithContentDescription(pass).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription(fail).performScrollTo().assertIsDisplayed()
    }
}
