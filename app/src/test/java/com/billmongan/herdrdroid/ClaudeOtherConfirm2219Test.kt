package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.isClaudeTypeSomethingLabel
import com.billmongan.herdrdroid.herdr.claudeAskFooter
import com.billmongan.herdrdroid.herdr.claudeGutteredTabAsk
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.claudeChatAnswerFits
import com.billmongan.herdrdroid.herdr.maskClaudeWriteIn
import com.billmongan.herdrdroid.herdr.isClaudeWriteInChoice
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class ClaudeOtherConfirm2219Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /**
     * hd2219-custom-answer-confirm (the user, 2026-12-17: "Typing a custom answer to a question seemed to work. But then
     * herdrdroid said it couldn't confirm it was sent and wanted to send it again"). Real Claude Code 2.1.352 screens:
     * the question, its "Type something else" row focused, the typed answer, and the screen right after Enter. herdr
     * still says blocked for a moment after the answer goes, so the screen after Enter is read as a blocked pane.
     */
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/hd2219/claude-other/$n.visible.ansi")) { n }.readText()

    private fun Fixture.answerOther(first: String, field: String, typed: String, after: String, text: String): Boolean {
        frame = cap(first); recent = frame
        onSendKeys = {
            when (sent.lastOrNull()) {
                "down down" -> { frame = cap(field); recent = frame }
                "enter" -> { frame = cap(after); recent = frame }
            }
        }
        onSendText = { if (it == text) { frame = cap(typed); recent = frame } }
        vm.questionsFeed.hide()
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        val other = card.choices.last()
        assertTrue("the last row is the typed answer: ${card.choices.map { it.label }}", isClaudeTypeSomethingLabel(other.label))
        val target = checkNotNull(vm.cardTarget("p1"))
        val draft = AppViewModel.ChatAnswerDraft(target, card, other, text)
        vm.setChatAnswerDraft(target.server, "p1", draft)
        var done = false
        vm.sendChatAnswerDraft(target, card, draft) { done = true }
        settle()
        assertEquals("keys: $sent / text $sentText / notice ${vm.notice}", listOf("down down", "enter"), sent)
        assertEquals(listOf(text), sentText)
        assertFalse("no unconfirmed-answer notice: ${vm.notice}", vm.notice.orEmpty().contains("did not confirm"))
        return done
    }

    // One question: Claude closes the dialog and prints its receipt; your sent message is still on screen above it.
    @Test fun aTypedAnswerToOneQuestionIsConfirmedByItsReceipt() = fixture {
        assertTrue("the typed answer was confirmed",
            answerOther("q7-t1", "q7-field", "q7-typed", "q7-after-0", "Internal testers only"))
    }

    // Two questions: the typed answer moves the dialog on to the next question, its tab checked.
    @Test fun aTypedAnswerOnTheFirstOfTwoQuestionsIsConfirmedByTheNextStep() = fixture {
        assertTrue("the typed answer was confirmed",
            answerOther("q8-t1", "q8-t1-field", "q8-t1-typed", "q8-t2-a", "Internal testers only"))
    }

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture-sq", name = "FixtureSQ", host = "127.0.0.1", port = 1, user = "fixsq", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var frame: String = "Idle"
        var recent: String? = null
        var onSendKeys: (() -> Unit)? = null
        val sent = mutableListOf<String>()
        val sentText = mutableListOf<String>()
        var onSendText: ((String) -> Unit)? = null

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "claude", scrollOffset = 0, terminalId = "t1")))
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun settle() {
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
            """.trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                val occupantNow = cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !cardGuardScreenMatches(frame, m.groupValues[2], "claude")) {
                    return ExecResult(CARD_CHANGED_EXIT, CARD_REFUSED_MARK + "\n", "")
                }
                var out = ""
                var last = ok("")
                for (part in m.groupValues[3].split(" && ")) {
                    last = if (part.startsWith("echo ")) ok(part.removePrefix("echo ") + "\n") else immediate(part, timeoutSeconds, expectedConnection)
                    out += last.out
                    if (last.exit != 0) break
                }
                return last.copy(out = out)
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$pane}}""")
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(recent ?: frame)
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    sent += command.substringAfter("'p1' ").replace("'", "")
                    onSendKeys?.invoke()
                    ok("")
                }
                command.contains("'pane' 'send-text' 'p1' ") -> {
                    val t = command.substringAfter("'p1' ").trim().removeSurrounding("'")
                    sentText += t
                    onSendText?.invoke(t)
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() =
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }
}
