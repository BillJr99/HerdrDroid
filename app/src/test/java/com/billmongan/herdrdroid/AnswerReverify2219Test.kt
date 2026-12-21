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
import com.billmongan.herdrdroid.herdr.isClaudeTypeSomethingLabel
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * hd2219-answer-reverify (the user, 2026-12-17: "Sometimes clicking yes doesn't work because it says it can't verify the
 * question instead it should just verify the question and send automatically"). A tap reads the pane again and
 * sends when the same question still shows; it refuses only when the question is gone or different.
 *
 * Real captures (herdr `pane read --source visible --format ansi`, CR LF rows as herdr writes them) from a Claude
 * Code 2.1.352 tmp pane: a four-question AskUserQuestion on its third question ("File names"), the same question
 * with its "Type something else" field open, the typed answer, and the fourth question after Enter; and a Bash
 * permission prompt before a redraw, while the pane was split (the dialog clipped), and after (the tool dot blinked).
 */
@RunWith(AndroidJUnit4::class)
class AnswerReverify2219Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun cap(n: String) = checkNotNull(javaClass.getResource("/reverify-2219/$n.visible.ansi")) { n }.readText()

    // The user, 2026-12-17: on the "File names" step he chose "Send something else", typed his
    // answer, and the app said it could not verify the question. Claude's screen had moved to its own input row.
    private fun Fixture.typedAnswer(cardFrom: String, liveAtSend: String, text: String) {
        frame = cap(cardFrom)
        onSendKeys = {
            when (sent.lastOrNull()) {
                "down down" -> frame = cap("q3-field")
                "enter" -> frame = cap("q4")
            }
        }
        onSendText = { if (it == text) frame = cap("q3-typed") }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertTrue(card.question, card.question.contains("How should new files be named?"))
        val other = card.choices.last()
        assertTrue("the last row is the typed answer: ${card.choices.map { it.label }}", isClaudeTypeSomethingLabel(other.label))
        val target = checkNotNull(vm.cardTarget("p1"))
        val draft = AppViewModel.ChatAnswerDraft(target, card, other, text)
        vm.setChatAnswerDraft(target.server, "p1", draft)
        // While the answer was typed on the phone, Claude's screen moved on by itself (or by another tap).
        frame = cap(liveAtSend)
        vm.sendChatAnswerDraft(target, card, draft) {}
        settle()
    }

    @Test fun aTypedAnswerGoesWhenClaudeAlreadyShowsItsInputRowForTheSameQuestion() = fixture {
        typedAnswer("q3", "q3-field", "Lowercase kebab-case names")
        assertFalse("not refused: ${vm.notice}", vm.notice.orEmpty().startsWith("Not sent"))
        assertEquals("text $sentText / keys $sent / notice ${vm.notice}", listOf("Lowercase kebab-case names"), sentText)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun aTypedAnswerStillGoesWhenTheScreenIsUnchanged() = fixture {
        typedAnswer("q3", "q3", "Lowercase kebab-case names")
        assertEquals("text $sentText / keys $sent / notice ${vm.notice}", listOf("Lowercase kebab-case names"), sentText)
        assertEquals(listOf("down down", "enter"), sent)
    }

    @Test fun aTypedAnswerIsNeverSentToTheNextQuestion() = fixture {
        typedAnswer("q3", "q4", "Lowercase kebab-case names")
        assertTrue("nothing typed into another question: $sentText", sentText.isEmpty())
        assertTrue("no keys: $sent", sent.isEmpty())
    }

    // Claude has not redrawn at the first read after the keys that open its answer field (a slow computer or link).
    @Test fun aTypedAnswerWaitsForClaudeToOpenItsFieldSlowly() = fixture {
        frame = cap("q3")
        onSendKeys = {
            when (sent.lastOrNull()) {
                "down down" -> {
                    var reads = 0
                    onVisibleRead = { if (++reads == 2) frame = cap("q3-field") }
                }
                "enter" -> frame = cap("q4")
            }
        }
        onSendText = { frame = cap("q3-typed") }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        vm.answerTyped(checkNotNull(vm.cardTarget("p1")), card, card.choices.last(), "Lowercase kebab-case names") {}
        settle()
        assertEquals("keys $sent / notice ${vm.notice}", listOf("Lowercase kebab-case names"), sentText)
        assertEquals(listOf("down down", "enter"), sent)
    }

    /** Sends a typed answer on "File names"; [afterMove] and [afterPaste] see each screen read (1-based) after that write. */
    private fun Fixture.typeWhileLocking(afterMove: (Int) -> Unit, afterPaste: (Int) -> Unit = {}) {
        frame = cap("q3")
        fun watch(each: (Int) -> Unit) { var reads = 0; onVisibleRead = { each(++reads) } }
        onSendKeys = { if (sent.last() == "down down") watch(afterMove) }
        onSendText = { watch(afterPaste) }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        vm.answerTyped(checkNotNull(vm.cardTarget("p1")), card, card.choices.last(), "Lowercase kebab-case names") {}
        settle()
    }

    @Test fun lockingWhileClaudeOpensItsFieldTypesNothing() = fixture {
        typeWhileLocking(afterMove = { read -> if (read == 1) state("locked", true) else frame = cap("q3-field") })
        assertTrue("typed while locked: $sentText", sentText.isEmpty())
        assertEquals(listOf("down down"), sent)
    }

    @Test fun lockingDuringTheReadThatFindsTheFieldTypesNothing() = fixture {
        typeWhileLocking(afterMove = { frame = cap("q3-field"); state("locked", true) })
        assertTrue("typed while locked: $sentText", sentText.isEmpty())
        assertEquals(listOf("down down"), sent)
    }

    @Test fun lockingAfterTheTextIsTypedPressesNoEnter() = fixture {
        typeWhileLocking(afterMove = { frame = cap("q3-field") },
            afterPaste = { read -> if (read == 1) state("locked", true) else frame = cap("q3-typed") })
        assertEquals(listOf("Lowercase kebab-case names"), sentText)
        assertEquals("keys sent while locked", listOf("down down"), sent)
    }

    // The typed text never shows in the check's reads, only when the app would clear the field again.
    @Test fun lockingAfterTheTextIsTypedDoesNotClearTheField() = fixture {
        typeWhileLocking(afterMove = { frame = cap("q3-field") },
            afterPaste = { read -> if (read <= 1 + vm.answerRereads) frame = "" else { frame = cap("q3-typed"); state("locked", true) } })
        assertEquals(listOf("Lowercase kebab-case names"), sentText)
        assertEquals("keys sent while locked", listOf("down down"), sent)
    }

    // A Claude Code permission prompt: Yes goes when a fresh read, taken after a redraw, still shows it.

    private fun permission(test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", cap("perm-before"))
        try { f.test() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun yesGoesAfterABlankReadTakenMidRedraw() = permission {
        readSelectedPane()
        val card = displayed()
        assertEquals("Yes", card.choices.first().label)
        // The first fresh read lands while the pane redraws (nothing on it yet); the next one shows the prompt.
        afterGuardedVisibleRead = {
            ansiOverride = ""
            afterGuardedVisibleRead = { ansiOverride = null; frame = cap("perm-after2") }
        }
        answer(card)
        assertTrue("sent: $sent / notice ${vm.notice}", sent.isNotEmpty())
        assertFalse(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent"))
    }

    @Test fun yesGoesWhenTheScreenRedrewBeforeTheComputerCheck() = permission {
        readSelectedPane()
        val card = displayed()
        // The computer's check sees a redraw the app's read did not (a split pane clips the dialog); the
        // pane is back to the same prompt on the next read.
        var redraws = 1
        beforeCheck = {
            if (redraws-- > 0) {
                frame = cap("perm-split")
                afterGuardedVisibleRead = { frame = cap("perm-after2") }
            }
        }
        answer(card)
        assertTrue("sent: $sent / notice ${vm.notice}", sent.isNotEmpty())
        assertFalse(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent"))
    }

    /** The same prompt and options, for another command. */
    private fun otherCommand() = cap("perm-after2").replace("ls -1", "ls -2").also { assertFalse(it == cap("perm-after2")) }

    @Test fun yesNeverGoesToAnotherCommandThatShowsAfterABlankRead() = permission {
        readSelectedPane()
        val card = displayed()
        afterGuardedVisibleRead = {
            ansiOverride = ""
            afterGuardedVisibleRead = { ansiOverride = null; frame = otherCommand() }
        }
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test fun yesNeverGoesToAnotherCommandThatShowsAtTheComputerCheck() = permission {
        readSelectedPane()
        val card = displayed()
        beforeCheck = { frame = otherCommand() }
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(1, cardChecksRefused)
    }

    @Test fun lockingTheAppDuringTheWaitSendsNothing() = permission {
        readSelectedPane()
        val card = displayed()
        afterGuardedVisibleRead = {
            ansiOverride = ""
            locked(true)
            afterGuardedVisibleRead = { ansiOverride = null }
        }
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test fun lockingDuringTheReadThatShowsTheQuestionSendsNothing() = permission {
        readSelectedPane()
        val card = displayed()
        afterGuardedVisibleRead = { locked(true) }
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test fun lockingDuringTheSecondReadSendsNothing() = permission {
        readSelectedPane()
        val card = displayed()
        afterGuardedVisibleRead = {
            frame = otherCommand()
            afterGuardedVisibleRead = { frame = cap("perm-after2"); locked(true) }
        }
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test fun lockingDuringTheReadAfterTheComputerCheckRefusedSendsNothing() = permission {
        readSelectedPane()
        val card = displayed()
        var redraws = 1
        beforeCheck = {
            if (redraws-- > 0) {
                frame = cap("perm-split")
                afterGuardedVisibleRead = { frame = cap("perm-after2"); locked(true) }
            }
        }
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(1, cardChecksRefused)
    }

    @Test fun aBlankScreenThatStaysBlankIsStillRefused() = permission {
        readSelectedPane()
        val card = displayed()
        ansiOverride = ""
        answer(card)
        assertTrue(sent.toString(), sent.isEmpty())
        assertEquals(QUESTION_UNVERIFIED_NOTE, vm.notice)
    }

    // OpenCode 2.5.1's permission dialog while its tool row spins (three real reads, 0.7 s apart).

    private fun openCode(test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("opencode", cap("oc-perm-1"))
        try { f.test() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun allowOnceGoesWhileTheToolRowSpins() = openCode {
        readSelectedPane()
        val card = displayed()
        val allow = card.choices.indexOfFirst { it.label.startsWith("Allow once") }
        assertTrue(card.choices.map { it.label }.toString(), allow >= 0)
        afterGuardedVisibleRead = { frame = cap("oc-perm-2") }
        var redraws = 1
        beforeCheck = { if (redraws-- > 0) frame = cap("oc-perm-3") }
        answer(card, index = allow)
        assertTrue("sent: $sent / notice ${vm.notice}", sent.isNotEmpty())
        assertFalse(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent"))
    }

    @Test fun allowOnceGoesAfterABlankReadTakenMidRedraw() = openCode {
        readSelectedPane()
        val card = displayed()
        val allow = card.choices.indexOfFirst { it.label.startsWith("Allow once") }
        afterGuardedVisibleRead = {
            ansiOverride = ""
            afterGuardedVisibleRead = { ansiOverride = null; frame = cap("oc-perm-2") }
        }
        answer(card, index = allow)
        assertTrue("sent: $sent / notice ${vm.notice}", sent.isNotEmpty())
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
        private val server = Server(id = "fixture-rv", name = "FixtureRV", host = "127.0.0.1", port = 1, user = "fixrv", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var frame: String = "Idle"
        var onSendKeys: (() -> Unit)? = null
        var onVisibleRead: (() -> Unit)? = null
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
            vm.questionsFeed.hide()
            vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun settle() {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                if (!vm.answerInFlight("p1")) { shadowOf(Looper.getMainLooper()).idle(); return }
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
                command.contains("'pane' 'read' 'p1'") -> {
                    if ("'visible'" in command) onVisibleRead?.invoke()
                    ok(frame)
                }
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
