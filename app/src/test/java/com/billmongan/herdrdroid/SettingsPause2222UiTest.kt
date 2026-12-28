package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.cogload.TypingHold
import com.billmongan.herdrdroid.cogload.quietPost
import com.billmongan.herdrdroid.ui.MessagePauseSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class SettingsPause2222UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    private fun openSettings() {
        val v = rule.runOnUiThread {
            AppViewModel(app).also { it.holdReconnectForTest() }
        }.also { vm = it }
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { MessagePauseSettings(v) } }
    }

    @Test fun thePauseButtonOffersPauseAgainWhenThePauseEndsWhileSettingsStaysOpen() {
        CogloadPrefs.setQuietAt(app, true, System.currentTimeMillis() - CogloadPrefs.PAUSE_MS + 30_000)
        val stored = CogloadPrefs.quietUntil(app)
        openSettings()
        rule.onNodeWithText("Resume messages now").performScrollTo().assertExists()
        // The one wait runs out (the Compose clock advances; wall time need not).
        rule.mainClock.advanceTimeBy(31_000L)
        rule.onNodeWithText("Pause messages for 15 minutes").performScrollTo().assertExists()
        // The refresh clears the captured value only; the stored preference is left as it was.
        assertEquals(stored, CogloadPrefs.quietUntil(app))
    }

    @Test fun oldQuietFlagOffersResumeAndStaysQuietUntilTapped() {
        app.getSharedPreferences("cogload", android.content.Context.MODE_PRIVATE).edit()
            .remove("quiet_until").putBoolean("quiet", true).apply()
        openSettings()
        assertTrue(CogloadPrefs.quiet(app))
        rule.onNodeWithTag("settings-resume-messages").performScrollTo().performClick()
        assertFalse(CogloadPrefs.quiet(app))
        rule.onNodeWithTag("settings-pause-messages").performScrollTo().assertExists()
    }

    @Test fun pauseAndResumeAreNotKeystrokes() {
        CogloadPrefs.setQuiet(app, false)
        openSettings()
        TypingHold.reset()
        rule.onNodeWithTag("settings-pause-messages").performScrollTo().performClick()
        assertEquals(0L, TypingHold.lastPulseMs)
        rule.onNodeWithTag("settings-resume-messages").performScrollTo().performClick()
        val post = quietPost(CogloadPrefs.quiet(app), TypingHold.held(System.currentTimeMillis()))
        assertFalse(post.typing)
        assertFalse(post.forced)
    }

    @Test fun resumeKeepsTheLastRealKeystroke() {
        CogloadPrefs.setQuiet(app, true)
        openSettings()
        val typed = System.currentTimeMillis() - 5000L
        TypingHold.pulse(typed)
        rule.onNodeWithTag("settings-resume-messages").performScrollTo().performClick()
        assertEquals(typed, TypingHold.lastPulseMs)
    }

    @Test fun aNewPauseSurvivesTheCancelledDeadline() {
        CogloadPrefs.setQuietAt(app, true, System.currentTimeMillis() - CogloadPrefs.PAUSE_MS + 30_000)
        openSettings()
        rule.onNodeWithTag("settings-resume-messages").performScrollTo().performClick()
        assertEquals(0L, CogloadPrefs.quietUntil(app))
        rule.onNodeWithTag("settings-pause-messages").performScrollTo().performClick()
        rule.mainClock.advanceTimeBy(31_000L)
        rule.onNodeWithTag("settings-resume-messages").performScrollTo().assertExists()
        assertTrue(CogloadPrefs.quiet(app))
    }
}
