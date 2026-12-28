package com.billmongan.herdrdroid.notify

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.away.SummaryCounts
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.2: the daily "Morning summary". */
@RunWith(AndroidJUnit4::class)
class MorningSummary2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val prefs = AppPrefs(app)
    private val zone = ZoneId.of("America/New_York")
    private fun at(day: Int, hour: Int, minute: Int = 0, z: ZoneId = zone) = ZonedDateTime.of(2026, 3, day, hour, minute, 0, 0, z)
    private fun ZonedDateTime.ms() = toInstant().toEpochMilli()
    private fun alarms() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private fun posted() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    @Before fun setUp() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        prefs.morningOn = false
        prefs.morningAt = 7 * 60
        prefs.morningDue = 0
        prefs.morningSent = ""
        prefs.morningCounts = ""
    }

    @Test fun theNextTimeFollowsTheClockAcrossDaysAndTheTimeChange() {
        assertEquals(at(5, 7), MorningSummary.nextAt(at(5, 6, 59), 7 * 60))
        assertEquals(at(6, 7), MorningSummary.nextAt(at(5, 7), 7 * 60))
        // The clocks go forward on 8 March 2026: still 7:00, one hour sooner.
        assertEquals(at(8, 7), MorningSummary.nextAt(at(7, 8), 7 * 60))
    }

    @Test fun offSetsNothingAndTurningItOffTakesTheAlarmAway() {
        MorningSummary.arm(app, fresh = true, now = at(5, 6).ms(), zone = zone)
        assertTrue(alarms().isEmpty())
        prefs.morningOn = true
        MorningSummary.arm(app, fresh = true, now = at(5, 6).ms(), zone = zone)
        assertEquals(at(5, 7).ms(), alarms().single().triggerAtTime)
        prefs.morningOn = false
        MorningSummary.arm(app, fresh = true, now = at(5, 6).ms(), zone = zone)
        assertTrue(alarms().isEmpty())
    }

    @Test fun aNewTimeZoneMovesTheAlarm() {
        prefs.morningOn = true
        MorningSummary.arm(app, now = at(5, 6).ms(), zone = zone)
        val west = ZoneId.of("America/Los_Angeles")
        MorningSummary.arm(app, fresh = true, now = at(5, 6).ms(), zone = west)
        assertEquals(at(5, 7, z = west).ms(), alarms().single().triggerAtTime)
    }

    @Test fun aStartAfterTheTimeKeepsALateAlarmForToday() {
        prefs.morningOn = true
        MorningSummary.arm(app, now = at(5, 6).ms(), zone = zone)
        MorningSummary.arm(app, now = at(5, 7, 5).ms(), zone = zone)
        assertEquals(at(5, 7).ms(), prefs.morningDue)
        // Much later, such as after the phone was off all day, it waits for tomorrow.
        MorningSummary.arm(app, now = at(5, 20).ms(), zone = zone)
        assertEquals(at(6, 7).ms(), prefs.morningDue)
    }

    @Test fun itComesOnceADayWithThreeCountsAndSetsTheNext() {
        prefs.morningOn = true
        prefs.morningCounts = SummaryCounts(2, 1, 3, at(4, 23).ms()).save()
        MorningSummary.fire(app, at(5, 7).ms(), zone)
        val text = posted().single().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text, text.startsWith("Waiting on you: 2. Stuck: 1. Finished: 3. From the last connection, "))
        assertEquals(at(6, 7).ms(), alarms().single().triggerAtTime)
        app.getSystemService(NotificationManager::class.java).cancelAll()
        MorningSummary.fire(app, at(5, 9).ms(), zone)
        assertTrue(posted().isEmpty())
    }

    @Test fun freshCountsNeedNoTimeAndNoneSaysSo() {
        assertEquals("Waiting on you: 0. Stuck: 0. Finished: 0.", MorningSummary.text(SummaryCounts(0, 0, 0, 1000), 2000) { "x" })
        assertEquals("Open HerdrDroid to connect. There are no counts yet.", MorningSummary.text(null, 2000) { "x" })
    }

    @Test fun theTapOpensTheSummary() {
        prefs.morningOn = true
        MorningSummary.fire(app, at(5, 7).ms(), zone)
        val open: Intent = shadowOf(posted().single().contentIntent).savedIntent
        assertTrue(open.getBooleanExtra(Notify.EXTRA_SUMMARY, false))
    }
}
