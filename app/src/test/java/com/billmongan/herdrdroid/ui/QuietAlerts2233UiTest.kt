package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.Follows
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.QuietHours
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: quiet hours in Settings, the one-time note and the follow item, with labels and at a large font. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h640dp")
class QuietAlerts2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val prefs = AppPrefs(ApplicationProvider.getApplicationContext<Application>())

    private fun saved() = QuietHours.read(prefs.quietHours)

    @Test fun quietHoursAreOffUntilTurnedOnAndKeepWhatIsChosen() {
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { QuietHoursSetting() } }
        rule.onNodeWithTag("quiet-hours").assertIsOff()
        rule.onNodeWithTag("quiet-start").assertDoesNotExist()
        rule.onNodeWithTag("quiet-hours").performClick()
        rule.onNodeWithTag("quiet-hours").assertIsOn()
        rule.onNodeWithText("the next day", substring = true).performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Saturday").performScrollTo().assertIsSelected().performClick()
        rule.onNodeWithTag("quiet-needs-you").performScrollTo().assertIsOn().performClick()
        rule.runOnIdle {
            assertTrue(saved().on)
            assertFalse(DayOfWeek.SATURDAY in saved().days)
            assertEquals(6, saved().days.size)
            assertFalse(saved().needsYou)
        }
    }

    @Test fun everyControlIsReachableAndNamedAtTheLargestFont() {
        prefs.quietHours = QuietHours(on = true, days = emptySet()).save()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Column(Modifier.verticalScroll(rememberScrollState())) { QuietHoursSetting() }
            }
        }
        DayOfWeek.entries.forEach { rule.onNodeWithTag("quiet-day-${it.value}").performScrollTo().assertIsDisplayed() }
        listOf("quiet-start", "quiet-end", "quiet-needs-you").forEach { rule.onNodeWithTag(it).performScrollTo().assertIsDisplayed() }
        rule.onNodeWithContentDescription("Still sound when an agent needs me").assertExists()
        rule.onNodeWithText("No day is chosen, so quiet hours never start.").performScrollTo().assertIsDisplayed()
    }

    @Test fun theNoteGoesForGood() {
        prefs.quietNote = QUIET_NOTE_SHOW
        rule.setContent {
            val note = rememberQuietNote()
            if (note.value) QuietNote(onSettings = {}, onSeen = { note.value = false })
        }
        rule.onNodeWithTag("quiet-note").assertIsDisplayed()
        rule.onNodeWithText("OK").performClick()
        rule.onNodeWithTag("quiet-note").assertDoesNotExist()
        rule.runOnIdle { assertEquals(QUIET_NOTE_SEEN, prefs.quietNote) }
    }

    @Test fun anAgentIsFollowedFromItsMenuOnlyWhileAlertsAreOn() {
        val pane = Pane("w1:p1", "w1:t1", "w1", "claude", Status.WORKING, "", "/fixture")
        var watching by androidx.compose.runtime.mutableStateOf(false)
        rule.setContent { Column { FollowItem(watching, "s", pane) {} } }
        rule.onNodeWithText("turn on alerts first", substring = true).assertIsNotEnabled()
        rule.runOnIdle { watching = true }
        rule.onNodeWithText("Tell me when it finishes").performClick()
        rule.runOnIdle { assertTrue(Follows.has(prefs, "s", pane)) }
    }
}
