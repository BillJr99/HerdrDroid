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
import com.billmongan.herdrdroid.herdr.claudeAskFooter
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.claudeChatAnswerFits
import com.billmongan.herdrdroid.herdr.maskClaudeWriteIn
import com.billmongan.herdrdroid.herdr.withSpanOf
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
class OtherAnswer2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/hd2217/claude/$n.txt") ?: javaClass.getResource("/captures/hd2217/claude/$n.ansi")).readText()

    /** The whole first screen with the highlight moved to the Type row, as Claude Code 2.1.339 draws it. */
    private fun onTypeRow() = cap("multi-q1").replace("  ❯ 1. Red", "    1. Red").replace("    3. Type something else", "  ❯ 3. Type something else")
        .replace("Enter to select · Esc", "Enter to submit · ctrl+g to edit in Vim · Esc").replace("↑/↓ to navigate · ←/→ to switch · Enter", "↑/↓ to navigate · Enter")

    private fun dump(n: String): String {
        val p = detectPrompt(cap(n), blocked = true, agent = "claude") ?: return "$n: null"
        return "$n: review=${p.terminalReview} ask=${p.claudeAsk} sel=${p.selected} focused=${p.claudeWriteInFocused} " +
            "writeIn=${p.claudeWriteIn} max=${p.claudeWriteInMax} tabs=${p.shownParts().tabs} choices=${p.choices.map { it.label }} q=${p.question.take(30)}"
    }

    @Test fun typeRowFooterIsStillTheAskDialogInEveryState() {
        val all = listOf("multi-q1", "multi-q1-on-type-row", "multi-q1-typed").joinToString("\n") { dump(it) }
        for (n in listOf("multi-q1", "multi-q1-on-type-row", "multi-q1-typed")) {
            val p = detectPrompt(cap(n), blocked = true, agent = "claude")
            assertTrue(all, p != null && !p.terminalReview && p.claudeAsk && p.choices.size == 3)
        }
        assertEquals("3", detectPrompt(cap("multi-q1-on-type-row"), blocked = true, agent = "claude")?.selected)
        assertTrue(claudeAskFooter("  ↑/↓ to navigate · Enter to submit · ctrl+g to edit in Vim · Esc to cancel"))
    }

    @Test fun writeInStatesReadBackOnTheWholeScreen() {
        val on = onTypeRow()
        val typed = on.replace("3. Type something else", "3. hello there")
        fun d(t: String) = detectPrompt(t, blocked = true, agent = "claude")?.let {
            "review=${it.terminalReview} ask=${it.claudeAsk} sel=${it.selected} focused=${it.claudeWriteInFocused} writeIn=${it.claudeWriteIn} max=${it.claudeWriteInMax} tabs=${it.shownParts().tabs} choices=${it.choices.map { c -> c.label }}"
        }
        val msg = "on: ${d(on)}\ntyped: ${d(typed)}"
        val o = detectPrompt(on, blocked = true, agent = "claude")
        val t = detectPrompt(typed, blocked = true, agent = "claude")
        assertTrue(msg, o != null && o.claudeWriteInFocused && o.claudeWriteIn == null && o.selected == "3")
        assertTrue(msg, t != null && t.claudeWriteInFocused && t.claudeWriteIn == "hello there" && t.selected == "3")
    }

    @Test fun plainTabBarGivesStepsAndNotTabNamesInTheQuestion() {
        val q1 = checkNotNull(detectPrompt(cap("tabbar-q1"), blocked = true, agent = "claude"))
        assertFalse(q1.terminalReview)
        assertEquals("Pick a colour?", q1.question)
        val t1 = q1.shownParts().tabs
        assertEquals(listOf("Colour", "Shape", "Submit"), t1.map { it.title })
        assertEquals(listOf(true, false, false), t1.map { it.current })
        assertEquals(listOf(false, false, false), t1.map { it.done })
        val q2 = checkNotNull(detectPrompt(cap("tabbar-q2"), blocked = true, agent = "claude"))
        assertEquals("Pick a shape?", q2.question)
        val t2 = q2.shownParts().tabs
        assertEquals(listOf(true, false, false), t2.map { it.done })
        assertEquals(listOf(false, true, false), t2.map { it.current })
        assertEquals(listOf("Round", "Square", "Type something else"), q2.choices.map { it.label })
    }

    @Test fun typedAnswerThroughChatDraftSendsKeysTextEnter() = fixture {
        frame = cap("multi-q1"); recent = frame
        onSendKeys = {
            when (sent.lastOrNull()) {
                "down down" -> { frame = onTypeRow(); recent = frame }
                "enter" -> { frame = cap("tabbar-q2"); recent = frame }
            }
        }
        onSendText = { if (it == "hello there") { frame = onTypeRow().replace("3. Type something else", "3. hello there"); recent = frame } }
        vm.questionsFeed.hide()
        vm.screen = Screen.Agent("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        val other = card.choices.last()
        // the card button for a typed row opens a draft; Send then answers through it
        val target = checkNotNull(vm.cardTarget("p1"))
        val draft = AppViewModel.ChatAnswerDraft(target, card, other, "hello there")
        vm.setChatAnswerDraft(target.server, "p1", draft)
        var done = false
        vm.sendChatAnswerDraft(target, card, draft) { done = true }
        settle()
        val tp = detectPrompt(frame, blocked = true, agent = "claude")
        val a = card.maskClaudeWriteIn("3").withSpanOf(card)
        val b = tp?.maskClaudeWriteIn("3")?.withSpanOf(tp)
        val why = "frameNow=${frame.lines().takeLast(4)} fits=${b?.let { cardAnswerStillFits(a, it) }} chat=${b?.let { claudeChatAnswerFits(a, it) }} " +
            "tabsA=${a.shownParts().tabs} tabsB=${b?.shownParts()?.tabs} qA=${a.question} qB=${b?.question} cA=${a.choices} cB=${b?.choices} selA=${a.selected} selB=${b?.selected} wiB=${tp?.claudeWriteIn} foc=${tp?.claudeWriteInFocused}"
        assertEquals("keys and text sent: $sent / $sentText / flash=${vm.notice} / $why", listOf("down down", "enter"), sent)
        assertEquals(listOf("hello there"), sentText)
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
