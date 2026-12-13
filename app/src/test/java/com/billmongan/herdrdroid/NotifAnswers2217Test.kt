package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.alertPlan
import com.billmongan.herdrdroid.notify.notificationOffersReply
import com.billmongan.herdrdroid.store.Server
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
    private val server = Server(id = "fixture-a", name = "FixtureA", host = "[IP_ADDRESS]", port = 1, user = "fixa", herdrPath = "/fixture/herdr")
    private val codex = Pane("w1:p1", "w1:t1", "w1", "codex", Status.IDLE, "Codex · 1", "/fixture", scrollOffset = 0, terminalId = "t1")

    @Test fun replySlotStaysBesideTheChoiceButtons() {
        // RemoteInput reply slots (4,5,6) are unchanged: a free-text prompt still offers Reply,
        // and a typed reply (isReply) refuses control characters, so it can only go as literal text.
        assertTrue(notificationOffersReply(prompt("What next?")))
        val controls = alertPlan(prompt("What next?"), agent = "claude").buttons
        assertTrue(controls.any { it.reply })
    }

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun prompt(question: String, vararg choices: Choice, parts: QuestionParts? = null) =
        Prompt(question = question, choices = choices.toList(), parts = parts)

    @Test fun approvalGetsAllowDenyAndRecommendedButtons() {
        // Five options: the first three shown are fills, so the guaranteed slots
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

    private fun state(owner: Any, name: String, value: Any?) {
        val field = owner.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(owner) as MutableState<Any?>).value = value
    }
}
