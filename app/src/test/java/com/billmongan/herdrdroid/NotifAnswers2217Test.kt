package com.billmongan.herdrdroid

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Arrival
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.notify.AppBus
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.notify.NotifyAction
import com.billmongan.herdrdroid.notify.alertIdentity
import com.billmongan.herdrdroid.notify.alertOptionsSig
import com.billmongan.herdrdroid.notify.alertPlan
import com.billmongan.herdrdroid.notify.notificationAnswerStillFits
import com.billmongan.herdrdroid.notify.notificationOffersReply
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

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

    private val server = Server("s1", "Fixture", "127.0.0.1", 22, "fake", "/fixture/herdr")

    @Test fun aTypedReplyIsDeliveredAsLiteralTextNotKeys() {
        // Delta review High: dispatch a real NotifyAction(isReply = true) through AppViewModel's
        // notification handler with a fake transport; assert "yes; ls" arrives intact in one
        // send-text argument and never as send-keys.
        val fake = FakeTransport("Which file should I edit?")
        open(fake)
        val p = checkNotNull(detectPrompt(fake.screen, true, "claude"))
        pump()
        assertTrue(AppBus.emit(vm.bindFixtureAlert(
            NotifyAction(server.id, fake.pane.id, "yes; ls", true, p.question, agent = "claude",
                isReply = true, options = alertOptionsSig(p.choices), identity = alertIdentity(p)),
            fake.client,
        )))
        pump()
        assertEquals("expected one send-text write: ${fake.sendTexts}",
            listOf("'send-text' 'w1:p1' 'yes; ls'"), fake.sendTexts)
        assertTrue("typed reply must never go as send-keys: ${fake.sendKeys}",
            fake.sendKeys.none { "yes" in it || "ls" in it })
        assertEquals(Arrival.ARRIVED, kept())
    }

    @Test fun aTypedReplyWithInternalNewlineWritesNothing() {
        // Delta review High: a typed reply containing an internal newline must be refused by
        // AppViewModel's notification handler with zero writes to the transport.
        val fake = FakeTransport("Which file should I edit?")
        open(fake)
        val p = checkNotNull(detectPrompt(fake.screen, true, "claude"))
        pump()
        assertTrue(AppBus.emit(vm.bindFixtureAlert(
            NotifyAction(server.id, fake.pane.id, "yes\nls", true, p.question, agent = "claude",
                isReply = true, options = alertOptionsSig(p.choices), identity = alertIdentity(p)),
            fake.client,
        )))
        pump()
        assertTrue("newline reply must produce no writes: ${fake.writes}", fake.writes.isEmpty())
        assertEquals(Arrival.NOT_SENT, kept())
    }

    @Test fun aReplyWhoseConnectionBrokeIsKeptAsNotConfirmed() {
        val fake = FakeTransport("Which file should I edit?")
        fake.sendExit = -2
        open(fake)
        val p = checkNotNull(detectPrompt(fake.screen, true, "claude"))
        pump()
        assertTrue(AppBus.emit(vm.bindFixtureAlert(
            NotifyAction(server.id, fake.pane.id, "yes", true, p.question, agent = "claude",
                isReply = true, options = alertOptionsSig(p.choices), identity = alertIdentity(p)),
            fake.client,
        )))
        pump()
        assertEquals(Arrival.UNCONFIRMED, kept())
    }

    private fun kept() = answerHistory(ApplicationProvider.getApplicationContext()).single().arrival

    private fun open(fake: FakeTransport) {
        field("herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(fake.pane))
    }

    private fun pump() {
        repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250)); Thread.sleep(15) }
    }

    private fun field(name: String) = vm.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    /** Fake Herdr transport for a single Claude pane waiting on [screen]'s free-text prompt. */
    private inner class FakeTransport(val screen: String) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 3, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        val pane = Pane("w1:p1", "w1:t1", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", scrollOffset = 0, terminalId = "t1")
        private val paneJson = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        var sendExit = 0
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val sendTexts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val sendKeys = java.util.Collections.synchronizedList(mutableListOf<String>())

        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)

        @Synchronized private fun answer(command: String): ExecResult {
            if ("boot_id" in command) return ok("")
            runAlertFixtureGuard(command, "w1:p1", paneJson, screen, ::answer)?.let { return it }
            return when {
                "'pane' 'list'" in command -> ok("""{"result":{"panes":[$paneJson]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"claude"}]}}""")
                "'pane' 'get' 'w1:p1'" in command -> ok("""{"result":{"pane":$paneJson}}""")
                "'--source' 'recent'" in command || "'--source' 'visible'" in command -> ok(screen)
                "'send-text'" in command -> {
                    writes += command
                    sendTexts += command.substringAfter("'pane' ")
                    ExecResult(sendExit, "", "")
                }
                "'send-keys'" in command -> {
                    writes += command
                    sendKeys += command.substringAfter("'pane' ")
                    ok("")
                }
                "'agent' 'prompt'" in command -> {
                    writes += command
                    ok("")
                }
                else -> ExecResult(1, "", "not in the fake: $command")
            }
        }

        private fun ok(out: String) = ExecResult(0, out, "")
    }

    @Test fun recommendedButtonTitleSaysRecommendedWithTheCleanLabel() {
        // First review Med: the button reads "Recommended: <label>" with the marker stripped,
        // within the 24-char button limit, on the plain (non-overflow) path too.
        val p = prompt("Which color?",
            Choice("Red", "1", false),
            Choice("Green", "2", false),
            Choice("Blue (Recommended)", "3", false),
            selected = "3",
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
            selected = "1",
        )
        val plan = alertPlan(p, agent = "codex")
        val titles = plan.buttons.map { it.title }
        val rec = titles.firstOrNull { it.startsWith("Recommended") }
        assertNotNull("recommended button present: $titles", rec)
        assertTrue("recommended title within 24 chars: $rec", rec!!.length <= 24)
        assertFalse("marker must not survive into the title: $rec", rec.contains("(Recommended)"))
        assertTrue("title names the option: $rec", rec.contains("Deploy"))
    }

    @Test fun needsYouFallbackCardStillEarnsTheRecommendedButton() {
        // Finding 1: needsYou's app-owned fallback (no prompt, or a question that differs from the
        // parsed one) is the only construction site that still earns the Recommended button. Pin it
        // end to end so a regression in the takeIf cannot silently re-open L5.
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notify.channels(app)
        val nm = shadowOf(app.getSystemService(NotificationManager::class.java))
        Notify.needsYou(app, "s1", "Fixture", "w1:p1", "OpenCode", "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No, cancel", "2", false)),
            "opencode")
        val n = nm.allNotifications.single()
        val title = n.actions!!.first().title.toString()
        assertTrue("recommended button present: $title", title.startsWith("Recommended:"))
        assertTrue("recommended names the option: $title", title.contains("Yes, procee"))
        assertFalse("marker must not survive into the title: $title", title.contains("(Recommended)"))
    }

    @After fun close() {
        vm.clearForTest()
    }

    private fun prompt(question: String, vararg choices: Choice, parts: QuestionParts? = null, selected: String? = null) =
        Prompt(question = question, choices = choices.toList(), parts = parts, selected = selected, appOwned = true)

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
            selected = "6",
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
            selected = "4",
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
            selected = "4",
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
