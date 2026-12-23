package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.LostEnter
import com.billmongan.herdrdroid.store.AppPrefs
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.33: which alerts sound, quiet hours, and the one silent notification for the rest. */
@RunWith(AndroidJUnit4::class)
class AlertRules2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val prefs = AppPrefs(app)
    private val clock = AlertRules.clock

    /** Monday, 21 December 2026, at noon: outside the quiet hours below. */
    private var now = LocalDateTime.of(2026, 12, 21, 12, 0)

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        AlertRules.clock = { now }
    }

    @After fun tearDown() {
        AlertRules.clock = clock
        listOf("p1", "p2").forEach { Notify.clear(app, "s", it) }
        manager.cancelAll()
    }

    private fun shown() = manager.activeNotifications.toList()
    private fun only(): Notification = shown().single().notification
    private fun Notification.silent() = group == NotificationCompat.GROUP_KEY_SILENT
    private fun Notification.text() = extras.getCharSequence("android.text")?.toString()
    private fun Notification.lines() = extras.getCharSequenceArray("android.textLines").orEmpty().map { it.toString() }

    private fun alertOf(kind: AlertKind, pane: String = "p1") = when (kind) {
        AlertKind.NEEDS_YOU -> Notify.needsYou(app, "s", "Fixture", pane, "claude", "Go on?", emptyList())
        AlertKind.FAILED_SEND -> Notify.sendFailed(app, "s", "Fixture", pane, "Not sent to claude: a question is open.")
        AlertKind.AGENT_ERROR -> Notify.agentError(app, "s", "Fixture", pane, "claude", "rate limited")
        AlertKind.FOLLOWED -> Notify.done(app, "s", "Fixture", pane, "claude", "All tests passed")
    }

    // ---- what sounds -------------------------------------------------------------------------------

    @Test fun theFourKindsSoundAndEverythingElseIsALineInOneSilentNotification() {
        Notify.channels(app)
        AlertKind.entries.forEachIndexed { i, kind ->
            manager.cancelAll()
            alertOf(kind, "sound-$i")
            assertFalse("$kind", only().silent())
            assertEquals(Notify.ATTENTION, only().channelId)
        }
        manager.cancelAll()
        Notify.usage(app, "s", "claude", "Weekly", "claude is at 81% · Fixture", "Weekly: 81% used")
        Notify.locked(app, "s2", "Other")
        val n = only()
        assertTrue(n.silent())
        assertEquals(QuietSummary.CHANNEL, n.channelId)
        assertEquals("2 quiet updates", n.extras.getCharSequence("android.title").toString())
        assertTrue(n.lines()[0], n.lines()[0].endsWith("Other isn't being watched until you unlock the app"))
        assertTrue(n.lines()[1], n.lines()[1].endsWith("claude is at 81% · Fixture · Weekly: 81% used"))
    }

    @Test fun theSameThingAgainUpdatesItsLineAndItsAlert() {
        Notify.channels(app)
        Notify.usage(app, "s", "claude", "Weekly", "claude is at 81% · Fixture", "Weekly: 81% used")
        Notify.usage(app, "s", "claude", "Weekly", "claude is at 95% · Fixture", "Weekly: 95% used")
        assertEquals("1 quiet update", only().extras.getCharSequence("android.title").toString())
        assertTrue(only().text()!!.contains("95%"))
        manager.cancelAll()

        Notify.agentError(app, "s", "Fixture", "again", "claude", "rate limited, retry in 20 s")
        assertFalse(only().silent())
        Notify.agentError(app, "s", "Fixture", "again", "claude", "rate limited, retry in 40 s")
        assertTrue("the same error again makes no second sound", only().silent())
        assertTrue(only().text()!!.contains("40 s"))
        Notify.agentError(app, "s", "Fixture", "again", "claude", "out of credits")
        assertFalse("another error does", only().silent())
    }

    @Test fun anErrorSoundsAgainAfterAWhile() {
        assertFalse(AlertRules.repeated("k", "same", 1_000))
        assertTrue(AlertRules.repeated("k", "same", 2_000))
        assertFalse(AlertRules.repeated("k2", "same", 2_000))
        assertFalse(AlertRules.repeated("k", "same", 2_000 + AlertRules.REPEAT_MS))
    }

    @Test fun aFailedAnswerSoundsAndProgressDoesNot() {
        Notify.channels(app)
        Notify.sending(app, "s", "p1", "Sending your answer", "Yes")
        assertTrue(only().silent())
        Notify.sending(app, "s", "p1", "Open HerdrDroid to answer", "The question changed.", failed = true)
        assertFalse(only().silent())
        assertEquals("sounds although the alert is already there", 0, only().flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    @Test fun aFailedSendLeavesTheQuestionAlertInPlace() {
        Notify.channels(app)
        alertOf(AlertKind.NEEDS_YOU)
        alertOf(AlertKind.FAILED_SEND)
        assertEquals(2, shown().size)
        Notify.clearSendFailed(app, "s", "another")
        assertEquals("another pane's", 2, shown().size)
        Notify.clearSendFailed(app, "s", "p1")
        assertTrue(only().extras.getCharSequence("android.title").toString().contains("needs you"))
    }

    @Test fun onlyNotesAboutAMessageThatFailedCount() {
        listOf("Not sent to claude: busy.", "Not confirmed: the message to claude may have gone in", "Could not send to claude.",
            "Delivery to claude is uncertain.", LostEnter.uncertain("claude"), LostEnter.exhausted("claude", "busy"),
            LostEnter.prefixLeft("claude")).forEach { assertTrue(it, AlertRules.failedSend(it)) }
        listOf("Waiting to send /usage to claude: it opens its usage screen.", LostEnter.partiallyCleared("claude"),
            "Sent to claude, but the draft could not be restored.", "HerdrDroid couldn't confirm that claude's usage screen closed",
            "Cross-server notice was not sent to claude: busy.").forEach { assertFalse(it, AlertRules.failedSend(it)) }
    }

    // ---- channels ------------------------------------------------------------------------------------

    @Test fun aChannelTheUserMadeLoudOrTurnedOffKeepsItsChoice() {
        Notify.channels(app)
        manager.getNotificationChannel(Notify.USAGE).importance = NotificationManager.IMPORTANCE_DEFAULT
        Notify.usage(app, "s", "claude", "Weekly", "claude is at 81%", "Weekly: 81% used")
        assertEquals(Notify.USAGE, only().channelId)
        assertFalse(only().silent())
        manager.cancelAll()
        manager.getNotificationChannel(Notify.USAGE).importance = NotificationManager.IMPORTANCE_NONE
        Notify.usage(app, "s", "claude", "Weekly", "claude is at 95%", "Weekly: 95% used")
        assertTrue("turned off stays off, in the summary too", shown().isEmpty())
    }

    @Test fun theChangeIsExplainedOnceAndOnlyToSomeoneWhoHadTheApp() {
        Notify.channels(app)
        assertEquals("a new install", com.billmongan.herdrdroid.ui.QUIET_NOTE_SEEN, prefs.quietNote)
        prefs.quietNote = null // as after an update from 2.2.32, whose channel exists
        Notify.channels(app)
        assertEquals(com.billmongan.herdrdroid.ui.QUIET_NOTE_SHOW, prefs.quietNote)
        prefs.quietNote = com.billmongan.herdrdroid.ui.QUIET_NOTE_SEEN
        Notify.channels(app)
        assertEquals(com.billmongan.herdrdroid.ui.QUIET_NOTE_SEEN, prefs.quietNote)
    }

    @Test fun theAttentionChannelIsNeverChanged() {
        manager.createNotificationChannel(NotificationChannel(Notify.ATTENTION, "Mine", NotificationManager.IMPORTANCE_LOW))
        Notify.channels(app)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(Notify.ATTENTION).importance)
    }

    // ---- quiet hours -----------------------------------------------------------------------------------

    private val weekNights = QuietHours(true, 22 * 60, 7 * 60, setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY))
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute)

    @Test fun quietHoursRunOverMidnightFromTheDayTheyStart() {
        // 21 December 2026 is a Monday.
        assertFalse(weekNights.covers(at(21, 21, 59)))
        assertTrue(weekNights.covers(at(21, 22)))
        assertTrue(weekNights.covers(at(21, 23, 59)))
        assertTrue("Tuesday morning belongs to Monday night", weekNights.covers(at(22, 0)))
        assertTrue(weekNights.covers(at(22, 6, 59)))
        assertFalse(weekNights.covers(at(22, 7)))
        assertFalse("Tuesday night was not chosen", weekNights.covers(at(22, 23)))
        assertFalse("nor was Sunday night", weekNights.covers(at(21, 3)))
        assertTrue("over the weekend's start", weekNights.covers(at(26, 5)))
    }

    @Test fun quietHoursWithinADayAndAllDay() {
        val lunch = weekNights.copy(start = 12 * 60, end = 13 * 60)
        assertTrue(lunch.covers(at(21, 12)))
        assertFalse(lunch.covers(at(21, 13)))
        assertFalse(lunch.covers(at(22, 12)))
        val day = weekNights.copy(start = 8 * 60, end = 8 * 60)
        assertTrue("the same start and end is a whole day", day.covers(at(21, 8)) && day.covers(at(22, 7, 59)))
        assertFalse(day.covers(at(22, 8)))
        assertFalse(weekNights.copy(days = emptySet()).covers(at(21, 23)))
        assertFalse(weekNights.copy(on = false).covers(at(21, 23)))
    }

    /** The same moment is quiet in one zone and not in the other: the phone's own clock decides. */
    @Test fun aTripMovesQuietHoursWithThePhone() {
        val saved = java.util.TimeZone.getDefault()
        try {
            AlertRules.clock = clock
            val moment = Instant.parse("2026-12-22T04:00:00Z")
            assertTrue(weekNights.covers(moment.atZone(ZoneId.of("America/New_York")).toLocalDateTime()))
            assertFalse(weekNights.covers(moment.atZone(ZoneId.of("Asia/Tokyo")).toLocalDateTime()))
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Tokyo"))
            val tokyo = AlertRules.clock()
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            val hours = java.time.Duration.between(AlertRules.clock(), tokyo).toHours()
            assertTrue("read afresh each time, $hours h apart", hours in 12..14)
        } finally {
            java.util.TimeZone.setDefault(saved)
        }
    }

    @Test fun inQuietHoursAlertsComeWithoutASoundAndNeedsYouHasItsOwnSwitch() {
        Notify.channels(app)
        now = at(21, 23)
        prefs.quietHours = weekNights.save()
        AlertKind.entries.forEachIndexed { i, kind ->
            manager.cancelAll()
            alertOf(kind, "night-$i")
            assertEquals("$kind", kind != AlertKind.NEEDS_YOU, only().silent())
        }
        prefs.quietHours = weekNights.copy(needsYou = false).save()
        manager.cancelAll()
        alertOf(AlertKind.NEEDS_YOU, "night-late")
        assertTrue(only().silent())
        now = at(22, 7)
        manager.cancelAll()
        alertOf(AlertKind.NEEDS_YOU, "morning")
        assertFalse(only().silent())
    }

    @Test fun quietHoursAreSavedAndADamagedValueTurnsThemOff() {
        assertEquals(weekNights, QuietHours.read(weekNights.save()))
        assertFalse(QuietHours.read("").on)
        assertFalse(QuietHours.read("{\"on\":true,\"start\":9999,\"end\":1,\"days\":[1],\"needsYou\":true}").on)
    }

    // ---- the summary -----------------------------------------------------------------------------------

    /** The lines are on disk, so a new process adds to them; a swipe or a return ends them. */
    @Test fun theSummaryGoesOnAfterTheAppWasEndedAndIsEmptiedByASwipe() {
        Notify.channels(app)
        QuietSummary.add(app, "a", "claude finished", 1_000_000)
        assertEquals(listOf("claude finished"), QuietSummary.read(AppPrefs(app).quietLines).map { it.text })
        QuietSummary.add(app, "b", "pi finished", 1_060_000)
        assertEquals(2, only().lines().size)
        ActionReceiver().onReceive(app, android.content.Intent().setAction(QuietSummary.SWIPED))
        assertTrue(QuietSummary.read(prefs.quietLines).isEmpty())
        QuietSummary.add(app, "c", "codex finished", 1_120_000)
        assertEquals("1 quiet update", only().extras.getCharSequence("android.title").toString())
    }

    @Test fun theSummaryKeepsTheNewestLinesOfOneDay() {
        val day = 24 * 60 * 60_000L
        val old = QuietSummary.Line("old", "old", 0)
        assertEquals(listOf("new"), QuietSummary.with(listOf(old), QuietSummary.Line("new", "new", day)).map { it.key })
        val many = (1..30).fold(emptyList<QuietSummary.Line>()) { l, i -> QuietSummary.with(l, QuietSummary.Line("$i", "$i", i.toLong())) }
        assertEquals(20, many.size)
        assertEquals("30", many.first().key)
        assertTrue(QuietSummary.read("not json").isEmpty())
    }

    @Test fun theLockScreenShowsOnlyTheCount() {
        Notify.channels(app)
        QuietSummary.add(app, "a", "claude finished · Fixture")
        assertEquals(Notification.VISIBILITY_PRIVATE, only().visibility)
        val public = only().publicVersion
        assertEquals("1 quiet update", public.extras.getCharSequence("android.title").toString())
        assertNull(public.text())
    }
}
