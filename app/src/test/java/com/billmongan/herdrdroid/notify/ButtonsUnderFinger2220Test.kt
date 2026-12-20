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
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun shown(pane: String): Notification? = app.getSystemService(NotificationManager::class.java)
        .activeNotifications.singleOrNull { it.id == "srv|$pane".hashCode() }?.notification
    private fun text(pane: String) = shown(pane)?.extras?.getCharSequence(Notification.EXTRA_TEXT).toString()
    private fun buttons(pane: String) = shown(pane)?.actions.orEmpty().map { it.title.toString() }
    private fun ask(pane: String, question: String, quiet: Boolean = false) =
        Notify.needsYou(app, "srv", "Fixture", pane, "pi", question, choices, quietUpdate = quiet, origin = "for $question")
    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** The old Yes spot now opens the app, which answers nothing. */
    private fun assertOnlyOpens(why: String, pane: String) {
        assertEquals(why, listOf("Open"), buttons(pane))
        assertTrue(why, shadowOf(shown(pane)!!.actions.single().actionIntent).isActivityIntent)
    }

    @Test fun theNextQuestionShowsAtOnceAndOnlyOpensTheApp() {
        ask("b1", "Use one?")
        assertEquals("the first question can be answered", listOf("Yes", "No"), buttons("b1").take(2))
        ask("b1", "Use two?")
        assertTrue(text("b1"), text("b1").startsWith("Use two?"))
        assertTrue("it sounds at once", shown("b1")!!.flags and Notification.FLAG_ONLY_ALERT_ONCE == 0)
        for (ms in listOf(100L, 400L, 500L, 2_000L, 60_000L)) {
            later(ms)
            assertOnlyOpens("no Yes where the last Yes was", "b1")
        }
        ask("b1", "Use two?", quiet = true)
        assertOnlyOpens("the same question again brings no buttons", "b1")
        ask("b1", "Use three?", quiet = true)
        assertOnlyOpens("a finger may be on its way to Open", "b1")
    }

    /** The agent went back to work in between, which removes the first alert. */
    @Test fun aQuestionSoonAfterTheLastAlertWentOnlyOpensTheAppToo() {
        ask("b2", "Use one?")
        Notify.clear(app, "srv", "b2")
        later(9_000)
        ask("b2", "Use two?")
        assertOnlyOpens("9 seconds later", "b2")
    }

    /** Swiped away (Android sends the delete intent), or taken down because the user tapped it (the app then opens). */
    @Test fun aQuestionSoonAfterTheUserTookTheLastAlertAwayOnlyOpensTheAppToo() {
        for ((pane, leave) in listOf<Pair<String, () -> Unit>>(
            "b10" to { shown("b10")!!.deleteIntent.send() },
            "b11" to { Notify.alertGone("srv", "b11") },
        )) {
            fun goes() { leave(); later(0); app.getSystemService(NotificationManager::class.java).cancel("srv|$pane".hashCode()) }
            ask(pane, "Use one?")
            goes()
            later(9_000)
            ask(pane, "Use two?")
            assertOnlyOpens("9 seconds later", pane)
            goes()
            later(9_000)
            ask(pane, "Use three?")
            assertOnlyOpens("a finger may be on its way to Open", pane)
            goes()
            later(10_500)
            ask(pane, "Use four?")
            assertEquals("long after", listOf("Yes", "No"), buttons(pane).take(2))
        }
    }

    /** The plain notice first, then the question in its place (2.2.2). */
    @Test fun aQuestionThatReplacesItsOwnPlainNoticeOnlyOpensTheAppAfterAnotherQuestion() {
        ask("b3", "Use one?")
        Notify.unread(app, "srv", "Fixture", "b3", "pi")
        ask("b3", "Use two?", quiet = true)
        assertOnlyOpens("after the plain notice", "b3")
    }

    /** The notice may stand there for long before its question is read. */
    @Test fun theNoticeInBetweenMayLastAsLongAsItLikes() {
        ask("b8", "Use one?")
        Notify.unread(app, "srv", "Fixture", "b8", "pi")
        later(60_000)
        ask("b8", "Use two?", quiet = true)
        assertOnlyOpens("a minute after the plain notice", "b8")
        Notify.sending(app, "srv", "b8", "Answered", "Yes")
        later(60_000)
        ask("b8", "Use three?", quiet = true)
        assertOnlyOpens("after the result of the second one", "b8")
        Notify.clear(app, "srv", "b8")
        later(10_500)
        ask("b8", "Use four?")
        assertEquals("a new alert", listOf("Yes", "No"), buttons("b8").take(2))
    }

    @Test fun aQuestionWhoseAlertBeganAsAPlainNoticeCanBeAnswered() {
        Notify.unread(app, "srv", "Fixture", "b9", "pi")
        assertEquals(emptyList<String>(), buttons("b9"))
        ask("b9", "Use one?", quiet = true)
        assertEquals(listOf("Yes", "No"), buttons("b9").take(2))
        ask("b9", "Use two?", quiet = true)
        assertOnlyOpens("the one after it", "b9")
    }

    @Test fun aQuestionLongAfterTheLastOneCanBeAnswered() {
        ask("b4", "Use one?")
        Notify.clear(app, "srv", "b4")
        later(10_500)
        ask("b4", "Use two?")
        assertEquals(listOf("Yes", "No"), buttons("b4").take(2))
    }

    /** hd2220 L1: a plain notice tapped long after the buttons were cleared must not re-arm the window. */
    @Test fun aTapOnAPlainNoticeLongAfterTheButtonsLeftDoesNotArmTheWindowAgain() {
        ask("b12", "Use one?")
        Notify.clear(app, "srv", "b12")
        later(10_500)
        Notify.unread(app, "srv", "Fixture", "b12", "pi")
        Notify.alertGone("srv", "b12")
        app.getSystemService(NotificationManager::class.java).cancel("srv|b12".hashCode())
        ask("b12", "Use two?")
        assertEquals("no buttons were showing when it was tapped", listOf("Yes", "No"), buttons("b12").take(2))
    }

    @Test fun theSameQuestionKeepsItsButtons() {
        ask("b5", "Use one?")
        repeat(2) {
            ask("b5", "Use one?", quiet = true)
            assertEquals(listOf("Yes", "No"), buttons("b5").take(2))
        }
    }

    /** The app refuses a tap whose origin is not the last one it gave out; here the old button must keep its own. */
    @Test fun anOldButtonStaysBoundToItsOwnQuestion() {
        ask("b6", "Use one?")
        val old = shown("b6")!!.actions.first().actionIntent
        ask("b6", "Use two?")
        val sends = shadowOf(old).savedIntent
        assertEquals("Use one?", sends.getStringExtra("question"))
        assertEquals("for Use one?", sends.getStringExtra("origin"))
        assertEquals(alertIdentity(Prompt("Use one?", choices)), sends.getStringExtra("identity"))
    }

    /** A harmful answer is never one tap away, not even on a pane's first question. */
    @Test fun yesToARiskyQuestionOpensTheAppAndNoStillDeclines() {
        ask("b7", "Delete the tree?")
        assertEquals(listOf("Yes", "No"), buttons("b7").take(2))
        assertTrue("Yes opens the app", shadowOf(shown("b7")!!.actions[0].actionIntent).isActivityIntent)
        assertTrue("No answers", shadowOf(shown("b7")!!.actions[1].actionIntent).isBroadcastIntent)
    }

    @Test fun openCodesOwnTitleIsNoRiskButItsCommandIs() {
        val frame = checkNotNull(javaClass.getResource("/screens/opencode/live-2026-11-21/permission-shell-2.3.2.txt")).readText()
        fun card(text: String) = checkNotNull(detectPrompt(text, true, "opencode"))
        assertEquals("Permission required", card(frame).question)
        assertFalse(riskyAlert(card(frame)))
        assertTrue(riskyAlert(card(frame.replace("echo hi", "rm -rf x"))))
        assertTrue("no command was read", riskyAlert(card(frame).copy(parts = null)))
        assertFalse(riskyAlert(Prompt("Do you want to make this edit to sample.txt?", choices)))
    }
}
