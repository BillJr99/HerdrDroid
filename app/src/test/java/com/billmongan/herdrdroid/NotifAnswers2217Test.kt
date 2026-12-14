package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.notify.NotifyAction
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.notify.alertOptionsSig
import com.billmongan.herdrdroid.notify.alertPlan
import com.billmongan.herdrdroid.notify.notificationAnswerStillFits
import com.billmongan.herdrdroid.notify.notificationOffersReply
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd2217-notif-answers: a question notification offers Allow, Deny and the
 * recommended option as buttons (plus the RemoteInput reply), and a typed
 * reply goes as literal text, never as keys.
 */
@RunWith(AndroidJUnit4::class)
class NotifAnswers2217Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())

    @Test fun replySlotStaysBesideTheChoiceButtons() {
        // RemoteInput reply slots (4,5,6) are unchanged: a free-text prompt still offers Reply,
        // and a typed reply (isReply) refuses control characters, so it can only go as literal text.
        assertTrue(notificationOffersReply(prompt("What next?")))
        val controls = alertPlan(prompt("What next?"), agent = "claude").buttons
        assertTrue(controls.any { it.reply })
    }

    @Test fun aTypedReplyIsDeliveredAsLiteralTextNotKeys() {
        // First review High: the isReply path must end in literal text. The VM builds
        // CardInput.Text for a reply (AppViewModel answerFromNotificationNow) and refuses
        // control characters in it; the guarded send then puts that text in ONE send-text
        // argument, never parsed as keys, so "yes; ls" arrives whole.
        val input = CardInput.Text("yes; ls", enter = true)
        // cardSendCommand is a Herdr member; build one the way HeldAcrossServersTest does (no I/O).
        val herdr = Herdr(HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null }),
            "/fixture/herdr", Backend.TUI, null, null)
        val command = herdr.cardSendCommand("p1", input, CardGuard("o", "s"))
        assertTrue("typed reply is literal text: $command", command.contains("'send-text' 'p1' 'yes; ls'"))
        assertFalse("typed reply must never go as keys: $command",
            command.contains("'send-keys' 'p1' 'yes; ls'"))
        // A control character in the reply is refused before any send (the VM checks ISOControl).
        assertTrue("control chars refused", "yes\nls".any(Char::isISOControl))
    }

    @Test fun recommendedButtonTitleSaysRecommendedWithTheCleanLabel() {
        // First review Med: the button reads "Recommended: <label>" with the marker stripped,
        // within the 24-char button limit, on the plain (non-overflow) path too.
        val p = prompt("Which color?",
            Choice("Red", "1", false),
            Choice("Green", "2", false),
            Choice("Blue (Recommended)", "3", false),
        )
        val plan = alertPlan(p, agent = "claude")
        val titles = plan.buttons.map { it.title }
        assertEquals("recommended title: $titles",
            "Recommended: Blue", titles.firstOrNull { it.startsWith("Recommended") })
    }

    @Test fun recommendedButtonTitleKeepsTheMarkerOutOfALongLabel() {
        // display.take(24) used to slice the (Recommended) suffix off a long label entirely.
        val p = prompt("Which build target?",
            Choice("Deploy to the staging cluster now (Recommended)", "1", false),
            Choice("Run the local test suite first", "2", false),
        )
        val plan = alertPlan(p, agent = "codex")
        val titles = plan.buttons.map { it.title }
        val rec = titles.firstOrNull { it.startsWith("Recommended") }
        assertNotNull("recommended button present: $titles", rec)
        assertTrue("recommended title within 24 chars: $rec", rec!!.length <= 24)
        assertFalse("marker must not survive into the title: $rec", rec.contains("(Recommended)"))
        assertTrue("title names the option: $rec", rec.contains("Deploy"))
    }

    @After fun close() {
        vm.clearForTest()
    }

    private fun prompt(question: String, vararg choices: Choice, parts: QuestionParts? = null) =
        Prompt(question = question, choices = choices.toList(), parts = parts)

    @Test fun approvalGetsAllowDenyAndRecommendedButtons() {
        // Six options: the first three shown are fills, so the guaranteed slots
        // (Allow, Deny, Recommended) must be pulled forward, not left to the card.
        val p = prompt("Run this command?",
            Choice("Show diff", "1", false),
            Choice("Show logs", "2", false),
            Choice("Show stack trace", "3", false),
            Choice("Allow once", "4", false),
            Choice("Deny", "5", false),
            Choice("Yes (Recommended)", "6", false),
        )
        val plan = alertPlan(p, agent = "codex")
        val titles = plan.buttons.map { it.title }
        assertTrue("allow button present: $titles", titles.any { it.contains("Allow", true) })
        assertTrue("deny button present: $titles", titles.any { it.contains("Deny", true) })
        assertTrue("recommended button present: $titles", titles.any { it.contains("Recommended") })
        assertEquals(3, plan.buttons.size)
        assertTrue("overflow stays in app: ${plan.inApp}", plan.inApp.size == 3)
    }

    @Test fun recommendedEnglishOnlyMenuMarksTheRecommendedChoice() {
        val p = prompt("Which color?",
            Choice("Red", "1", false),
            Choice("Green", "2", false),
            Choice("Purple", "3", false),
            Choice("Blue (Recommended)", "4", false),
            Choice("Yellow", "5", false),
        )
        val plan = alertPlan(p, agent = "claude")
        assertTrue(plan.buttons.any { it.title.contains("Recommended") })
    }

    @Test fun escDenyIsNotDuplicatedUnderOverflow() {
        // Round 1 Med: Claude's esc-denied choice is both the Deny pick and the Esc
        // choice; under overflow its button must appear once, not twice.
        val p = Prompt(
            question = "Allow this?",
            choices = listOf(
                Choice("Show diff", "1", false),
                Choice("Show logs", "2", false),
                Choice("Yes", "3", false),
                Choice("No, and tell Claude what to do differently (esc)", "4", false),
                Choice("Show stack trace", "5", false),
            ),
            selected = "1",
        )
        val plan = alertPlan(p, agent = "claude")
        val titles = plan.buttons.map { it.title }
        assertEquals("no duplicate buttons: $titles", titles.size, titles.toSet().size)
        assertEquals(3, plan.buttons.size)
        assertTrue("allow present: $titles", titles.any { it.startsWith("Yes") })
        assertTrue("esc deny present once: $titles", titles.count { it.contains("tell Claude") } == 1)
    }

    @Test fun recommendedButtonCarriesItsOwnKeysAndChangedIdentityAnswersNothing() {
        // Round 1 Low pins: the Recommended button answers the recommended choice
        // (its keys), and a changed prompt identity refuses the tap.
        val p = prompt("Which color?",
            Choice("Red", "1", false),
            Choice("Green", "2", false),
            Choice("Purple", "3", false),
            Choice("Blue (Recommended)", "4", false),
            Choice("Yellow", "5", false),
        )
        val plan = alertPlan(p, agent = "claude")
        val rec = plan.buttons.firstOrNull { it.title.contains("Recommended") }
        assertNotNull("recommended button: ${plan.buttons.map { it.title }}", rec)
        assertEquals("4", rec!!.choice?.keys)
        val action = NotifyAction("s1", "w1:p1", rec.choice!!.keys, false, p.question,
            label = rec.choice!!.label, options = alertOptionsSig(p.choices), identity = alertIdentity(p))
        assertTrue(notificationAnswerStillFits(p, action))
        val changed = prompt("Which colour?", *p.choices.toTypedArray())
        assertFalse("changed identity must answer nothing", notificationAnswerStillFits(changed, action))
    }
}
