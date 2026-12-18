package com.billmongan.herdrdroid.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.store.Vaults
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 2.2.20: a finger on its way to one question's button in the notification shade must not answer the next question of
 * the same agent. Seen on the emulator: "Yes" aimed at one approval approved the one that had just replaced it.
 * The grouping is kept for the whole process, so every test has its own pane.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ButtonsUnderFinger2220Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val choices = listOf(Choice("Yes", "1", false), Choice("No", "2", false))

    @Before fun perms() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
    }

    @After fun resetVault() { Vaults.setLockedOverrideForTest(null) }

    private fun shown(pane: String): Notification? = app.getSystemService(NotificationManager::class.java)
        .activeNotifications.singleOrNull { it.id == "srv|$pane".hashCode() }?.notification
    private fun text(pane: String) = shown(pane)?.extras?.getCharSequence(Notification.EXTRA_TEXT).toString()
    private fun buttons(pane: String) = shown(pane)?.actions.orEmpty().map { it.title.toString() }
    private fun ask(pane: String, question: String, quiet: Boolean = false) =
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", question, choices, quietUpdate = quiet, origin = "for $question")
    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun theNextQuestionShowsItsTextAtOnceAndItsButtonsLater() {
        ask("b1", "Delete one?")
        assertEquals("the first question waits for nothing", listOf("Yes", "No"), buttons("b1").take(2))
        ask("b1", "Delete two?")
        assertTrue(text("b1"), text("b1").startsWith("Delete two?"))
        assertEquals("no Yes where the last Yes was", emptyList<String>(), buttons("b1"))
        assertTrue("it sounds at once", shown("b1")!!.group == null && shown("b1")!!.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)
        later(1_900)
        assertEquals(emptyList<String>(), buttons("b1"))
        later(200)
        assertEquals(listOf("Yes", "No"), buttons("b1").take(2))
        assertTrue("the buttons come without a second sound", shown("b1")!!.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        val sends = shadowOf(shown("b1")!!.actions.first().actionIntent).savedIntent
        assertEquals("Delete two?", sends.getStringExtra("question"))
        assertEquals("for Delete two?", sends.getStringExtra("origin"))
    }

    /** The agent went back to work in between, which removes the first alert. */
    @Test fun aQuestionSoonAfterTheLastAlertWentWaitsToo() {
        ask("b2", "Delete one?")
        Notify.clear(app, "srv", "b2")
        later(3_000)
        ask("b2", "Delete two?")
        assertEquals(emptyList<String>(), buttons("b2"))
        later(2_100)
        assertEquals(listOf("Yes", "No"), buttons("b2").take(2))
    }

    /** The plain notice first, then the question in its place (2.2.2). */
    @Test fun aQuestionThatReplacesItsOwnPlainNoticeWaitsAfterAnotherQuestion() {
        ask("b3", "Delete one?")
        Notify.unread(app, "srv", "Fixture", "b3", "pi")
        ask("b3", "Delete two?", quiet = true)
        assertEquals(emptyList<String>(), buttons("b3"))
        later(2_100)
        assertEquals(listOf("Yes", "No"), buttons("b3").take(2))
    }

    @Test fun aQuestionLongAfterTheLastOneHasItsButtonsAtOnce() {
        ask("b4", "Delete one?")
        Notify.clear(app, "srv", "b4")
        later(10_500)
        ask("b4", "Delete two?")
        assertEquals(listOf("Yes", "No"), buttons("b4").take(2))
    }

    @Test fun theSameQuestionKeepsItsButtons() {
        ask("b5", "Delete one?")
        ask("b5", "Delete one?", quiet = true)
        assertEquals(listOf("Yes", "No"), buttons("b5").take(2))
        ask("b5", "Delete one?", quiet = true)
        assertEquals(listOf("Yes", "No"), buttons("b5").take(2))
    }

    @Test fun lateButtonsNeverBringAnAlertBackOrChangeAnotherOne() {
        ask("b6", "Delete one?"); ask("b6", "Delete two?")
        Notify.clear(app, "srv", "b6")
        later(3_000)
        assertNull("answered meanwhile", shown("b6"))

        ask("b7", "Delete one?"); ask("b7", "Delete two?")
        Notify.sending(app, "srv", "b7", "Answered", "Yes")
        later(3_000)
        assertEquals("Yes", text("b7"))
        assertEquals(emptyList<String>(), buttons("b7"))

        ask("b8", "Delete one?"); ask("b8", "Delete two?")
        app.getSystemService(NotificationManager::class.java).cancelAll()
        later(3_000)
        assertNull("swiped away", shown("b8"))
    }

    @Test fun noButtonsComeOnceTheAppIsLocked() {
        ask("b9", "Delete one?"); ask("b9", "Delete two?")
        Vaults.setLockedOverrideForTest(true)
        later(3_000)
        assertEquals(emptyList<String>(), buttons("b9"))
    }

    /** The app refuses a tap whose origin is not the last one it gave out; here the old button must keep its own. */
    @Test fun anOldButtonStaysBoundToItsOwnQuestion() {
        ask("b10", "Delete one?")
        val old = shown("b10")!!.actions.first().actionIntent
        ask("b10", "Delete two?")
        later(2_100)
        val sends = shadowOf(old).savedIntent
        assertEquals("Delete one?", sends.getStringExtra("question"))
        assertEquals("for Delete one?", sends.getStringExtra("origin"))
        assertEquals(alertIdentity(Prompt("Delete one?", choices)), sends.getStringExtra("identity"))
    }
}
