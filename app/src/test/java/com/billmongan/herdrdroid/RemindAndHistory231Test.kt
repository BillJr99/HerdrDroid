package com.billmongan.herdrdroid

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.AnswerLog
import com.billmongan.herdrdroid.herdr.Arrival
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Reminder
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.Reminders
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.store.ServerStore
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.AnswerHistoryPage
import com.billmongan.herdrdroid.ui.RemindRow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/** 2.3.1: "Remind me later" and the history of answers, on the phone. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class RemindAndHistory231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms

    @Before fun setUp() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        ServerStore(app).save(Server(id = "s", name = "Fixture", host = "h", port = 22, user = "u", herdrPath = "herdr"))
        AppPrefs(app).reminders = ""
        AppPrefs(app).answerLog = ""
    }

    @After fun tearDown() = manager.cancelAll()

    private fun reminder() = Reminder("s", "p1", "claude", "Fixture", "Go on?", System.currentTimeMillis() + 3_600_000, Status.NEEDS_YOU)
    private fun ask(question: String) = Notify.needsYou(app, "s", "Fixture", "p1", "claude", question, emptyList(),
        prompt = Prompt(question, emptyList()))
    private fun titles() = manager.activeNotifications.map { it.notification.extras.getCharSequence("android.title").toString() }
    private fun pane(status: Status) = Pane("p1", "t1", "w1", "claude", status, "claude", "/tmp")

    @Test fun alertsAreQuietUntilTheTimeThenThereIsOneNotification() {
        ask("Go on?")
        Reminders.set(app, reminder())
        assertEquals("the alert that was up goes", emptyList<String>(), titles())
        assertEquals(1, alarms.size)
        ask("Go on?")
        Notify.unread(app, "s", "Fixture", "p1", "claude")
        assertEquals(emptyList<String>(), titles())
        Reminders.fire(app, "s", "p1")
        assertEquals("too early does nothing", emptyList<String>(), titles())
        AppPrefs(app).reminders = AppPrefs(app).reminders.replace(Regex(""""at":\d+"""), "\"at\":1")
        Reminders.fire(app, "s", "p1")
        assertEquals(listOf("Reminder: claude asked you · Fixture"), titles())
        assertNull(Reminders.of(app, "s", "p1"))
    }

    @Test fun anAnsweredOrGoneQuestionGetsNoReminder() {
        Reminders.set(app, reminder())
        Reminders.seen(app, "s", listOf(pane(Status.NEEDS_YOU)), complete = true)
        Reminders.seen(app, "s", emptyList(), complete = false)
        assertNotNull(Reminders.of(app, "s", "p1"))
        Reminders.seen(app, "s", listOf(pane(Status.WORKING)), complete = true)
        assertNull(Reminders.of(app, "s", "p1"))
        Reminders.set(app, reminder())
        Reminders.seen(app, "s", emptyList(), complete = true)
        assertNull(Reminders.of(app, "s", "p1"))
        assertEquals(0, alarms.size)
    }

    @Test fun anotherQuestionAlertsAndEndsTheReminder() {
        Reminders.set(app, reminder())
        ask("Delete the folder?")
        assertEquals(1, titles().size)
        assertNull(Reminders.of(app, "s", "p1"))
    }

    /** The words of a password prompt are not kept, and it is still told apart from the next question. */
    @Test fun aPasswordPromptStaysQuietAndTheNextQuestionAlerts() {
        Reminders.set(app, reminder().copy(question = "Enter your password for the shed:"))
        assertFalse(AppPrefs(app).reminders.contains("shed"))
        ask("Enter your password  for the shed:")
        assertEquals(emptyList<String>(), titles())
        assertNotNull(Reminders.of(app, "s", "p1"))
        ask("Delete the branch?")
        assertEquals(1, titles().size)
        assertNull(Reminders.of(app, "s", "p1"))
    }

    @Test fun aCardWhoseQuestionCouldNotBeReadDoesNotHideARealOne() {
        Reminders.set(app, reminder().copy(question = ""))
        Notify.unread(app, "s", "Fixture", "p1", "claude")
        assertEquals("an alert with no question stays quiet", emptyList<String>(), titles())
        ask("Delete the branch?")
        assertEquals(1, titles().size)
        assertNull(Reminders.of(app, "s", "p1"))
    }

    @Test fun answersAndRemindersMadeAtOnceAreAllKept() {
        val vm = AppViewModel(app)
        try {
            together { vm.recordAnswer("s", "claude", "Go on $it?", "Yes", Arrival.ARRIVED, server = "Fixture") }
            assertEquals(160, answerHistory(app).size)
            together { Reminders.set(app, reminder().copy(paneId = "p$it")) }
            assertEquals(160, Reminders.all(app).size)
        } finally {
            vm.clearForTest()
        }
    }

    private fun together(work: (Int) -> Unit) =
        (0 until 8).map { t -> kotlin.concurrent.thread { repeat(20) { work(t * 20 + it) } } }.forEach { it.join() }

    @Test fun aRestartSetsTheAlarmAgain() {
        Reminders.set(app, reminder())
        alarms.clear()
        Reminders.armAll(app)
        assertEquals(1, alarms.size)
    }

    @Test fun theRowSetsShowsAndCancelsAReminder() {
        rule.setContent { RemindRow("s", "p1", "claude", "Fixture", "Go on?", Status.NEEDS_YOU, closes = true) }
        rule.onNodeWithText("This prompt closes by itself, maybe before you get back to it.").assertExists()
        rule.onNodeWithTag("remind-later").performClick()
        rule.onNodeWithTag("remind-hour").performClick()
        rule.onNodeWithTag("remind-mark").assertExists()
        assertNotNull(Reminders.of(app, "s", "p1"))
        rule.onNodeWithTag("remind-cancel").performClick()
        rule.onNodeWithTag("remind-later").assertExists()
        assertNull(Reminders.of(app, "s", "p1"))
    }

    @Test fun theHistoryPageListsAndClears() {
        val now = System.currentTimeMillis()
        AppPrefs(app).answerLog = AnswerLog.add("", checkNotNull(AnswerLog.entry("claude", "Fixture", "Go on?", "", "Yes", now, Arrival.NOT_SENT)), now)
        rule.setContent { AnswerHistoryPage {} }
        rule.onNodeWithText("You answered: Yes").assertExists()
        rule.onNodeWithText("Not sent").assertExists()
        rule.onNodeWithTag("history-clear").performClick()
        rule.onNodeWithTag("history-clear-yes").performClick()
        rule.onNodeWithText("No answers yet").assertExists()
        assertEquals(emptyList<Any>(), answerHistory(app))
    }

    /** The hook: a tapped card answer is written down once, when it is known to have gone. */
    @Test fun aCardAnswerThatGoesInIsWrittenDownOnce() {
        val frame = checkNotNull(javaClass.getResource("/reverify-2219/perm-before.visible.ansi")).readText()
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread { f.vm.holdReconnectForTest(); f.vm.openPane("p1") }
            f.readSelectedPane(); f.readSelectedPane()
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            rule.waitForIdle()
            f.afterSend = "● Done.\n\n❯ "
            rule.onNode(hasText("Yes", substring = true) and hasClickAction()).performClick()
            f.drainWithTime { answerHistory(app).isNotEmpty() }
            rule.waitForIdle()
            val kept = answerHistory(app).single()
            assertEquals(Arrival.ARRIVED, kept.arrival)
            assertEquals("Yes", kept.answer)
            assertEquals("Fixture", kept.server)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
