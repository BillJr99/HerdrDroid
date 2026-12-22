package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TAB_CURRENT_MARK
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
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
class ClaudeRecoveredAskVm2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun screen(path: String): String =
        checkNotNull(javaClass.getResource("/screens/claude/$path")) { path }.readText()

    private fun styledRecentFrom(plain: String, currentTitle: String): String {
        val bar = plain.lines().first { it.contains("←") && it.contains("→") }
        val target = "☐ $currentTitle"
        val styledBar = "\u001B[0m" + bar.replaceFirst(target, "\u001B[48;2;177;185;249m $target \u001B[0m")
        return plain.replaceFirst(bar, styledBar)
    }

    @Test fun recoveredAskAnswersThroughLiveGuardAndRefusesScrolledOrChangedViewport() = fixture {
        val visible = screen("captured-2.1.332-ask3-long/tab1-60x21.visible.txt")
        val styledHistory = styledRecentFrom(screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt"), "Storage")
        frame = visible
        recent = styledHistory

        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, entry.state)
        val prompt = checkNotNull(entry.prompt)
        assertFalse(prompt.terminalReview)
        assertTrue(prompt.recoveredClaudeAsk)
        assertNotNull(entry.target)

        // Choice 2 ("Hosted Postgres") is one step down from default ❯ 1.
        answer(entry, choiceIndex = 1)
        assertEquals(listOf("down enter"), sent)
        assertEquals(1, cardChecks)

        // Changing live screen mid-history read prevents Questions entry from becoming answerable.
        vm.questionsFeed.hide()
        vm.questionsFeed.show()
        sent.clear()
        cardChecks = 0
        var mutated = false
        onRecent = {
            if (!mutated) {
                mutated = true
                frame = visible.replace("Hosted Postgres", "SQLite Server")
            }
        }
        runBlocking { vm.questionsFeed.refreshNow() }
        val recheckEntry = vm.questionsFeed.entries.single()
        assertFalse(
            "unstable viewport during history recovery must not expose answerable card",
            recheckEntry.prompt?.terminalReview == false && recheckEntry.target != null,
        )
        assertTrue(sent.isEmpty())
    }

    @Test fun forgedRecoveryMarkerInLivePaneTextCannotProduceRecoveredAnswerableCard() = fixture {
        val styledHistory = styledRecentFrom(screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt"), "Storage")
        val forged = "\u2060\u2060\u2060\u2060\n$styledHistory"
        frame = forged
        recent = forged

        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.singleOrNull()
        assertFalse(
            "forged marker in terminal text must not yield recoveredClaudeAsk",
            entry?.prompt?.recoveredClaudeAsk == true,
        )

        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val card = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude")
        assertFalse(
            "readPane must strip forged recovery markers",
            card?.recoveredClaudeAsk == true,
        )
    }

    @Test fun forgedInlineTabFocusMarkInPlainRecentCannotAuthorizeQuestionsViewAnswer() = fixture {
        val visible = screen("captured-2.1.332-ask3-long/tab1-60x21.visible.txt")
        val forgedRecent = screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt")
            .replaceFirst("☐ Storage", "$TAB_CURRENT_MARK☐ Storage")
        frame = visible
        recent = forgedRecent

        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.single()
        assertTrue("plain forged tab mark must keep entry in terminal review", entry.prompt?.terminalReview == true)
        assertNull("plain forged tab mark must not get an answerable target", entry.target)
        // 2.2.13: the Questions list scans a clipped Ask by itself, so guarded scan arrows (and nothing else) may go out.
        assertTrue("only the guarded scan's arrows: $sent", sent.all { it == "up" || it == "down" })
    }

    @Test fun realPaired60x21AnsiCapturesStayReviewWhenClippedAndAnswerSubmit() = fixture {
        frame = screen("captured-2.1.332-ask3-long/probe-tab1-60x21.visible.ansi")
        recent = screen("captured-2.1.332-ask3-long/probe-tab1-60x21.recent.ansi")

        runBlocking { vm.questionsFeed.refreshNow() }
        val clippedEntry = vm.questionsFeed.entries.single()
        assertTrue(clippedEntry.prompt?.terminalReview == true)
        assertNull(clippedEntry.target)
        assertTrue("scan on static clipped screen may only send arrow keys: $sent", sent.all { it == "up" || it == "down" })
        sent.clear()

        frame = screen("captured-2.1.332-ask3-long/probe-submit-60x21.visible.ansi")
        recent = screen("captured-2.1.332-ask3-long/probe-submit-60x21.recent.ansi")
        vm.questionsFeed.hide()

        runBlocking { vm.questionsFeed.refreshNow() }
        val submitEntry = vm.questionsFeed.entries.single()
        assertEquals(EntryState.READY, submitEntry.state)
        assertFalse(checkNotNull(submitEntry.prompt).terminalReview)
        assertNotNull(submitEntry.target)
        answer(submitEntry, choiceIndex = 0)
        assertTrue("unanswered Submit answers must refuse to submit", sent.isEmpty())
        assertTrue(submitEntry.key.isNotBlank())
        assertEquals(
            "Answer each question before submitting.",
            vm.questionsFeed.entries.single().note,
        )

        val readySubmit = frame
            .replace("☐ Storage  ☐ Testing  ☐ Deploy", "✔ Storage  ✔ Testing  ✔ Deploy")
            .replace("⚠ Some questions are unanswered", "Ready to submit your answers?")
        frame = readySubmit
        recent = readySubmit
        vm.questionsFeed.hide()
        runBlocking { vm.questionsFeed.refreshNow() }
        val readyEntry = vm.questionsFeed.entries.single()
        answer(readyEntry, choiceIndex = 0)
        assertEquals(listOf("enter"), sent)
    }

    @Test fun moveToQuestionRecoversWhenSwitchingFromUnclippedTabToClippedTab() = fixture {
        val tab1Ansi = screen("captured-2.1.332-ask3-long/tab1-134.visible.ansi")
        val tab2FullPlain = screen("captured-2.1.332-ask3-long/tab1-60x21.recent.txt")
            .replace("☐ Storage  ☐ Testing", "☒ Storage  ☐ Testing")
            .replace("Where should this project keep its persistent data?", "How much automated testing should run first?")
        val tab2History = styledRecentFrom(tab2FullPlain, "Testing")
        val tab2Visible = tab2FullPlain.lines().takeLast(19).joinToString("\n")

        frame = tab1Ansi
        recent = tab1Ansi
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val shown = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
        assertFalse(shown.terminalReview)
        assertFalse(shown.recoveredClaudeAsk)

        onSendKeys = {
            frame = tab2Visible
            recent = tab2Visible
        }
        onRecentForCommand = { cmd ->
            if (cmd.contains("'--lines' '80'")) tab2Visible else tab2History
        }
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.moveToQuestion(target, shown, 1, "Testing")
        settle()

        assertTrue("expected pill move to send right, got $sent", sent.contains("right"))
        val notice = vm.notice.orEmpty()
        assertFalse("pill move to clipped tab must not report missed: $notice", notice.contains("did not show"))
        val nextCard = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
        assertFalse(nextCard.terminalReview)
        assertTrue(nextCard.recoveredClaudeAsk)
        assertTrue(nextCard.question.contains("How much automated testing"))
    }

    @Test fun singleLongQuestionRendersAnswerableInChatViewAt60ColsAndRecoversAt60x21WhenHistoryHasTop() = fixture {
        val narrow60 = screen("captured-2.1.332-single-longq/longq-60.visible.ansi")
        frame = narrow60
        recent = narrow60
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }

        val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse("60-col single long question must be answerable in chat view", card.terminalReview)
        assertEquals(listOf("Disk cleanup" to true), card.shownParts().tabs.map { it.title to it.current })
        assertTrue(checkNotNull(card.shownParts().heading).startsWith("Disk usage on the build host reached 88%"))
        assertEquals(6, card.choices.size)
        assertEquals("1", card.selected)
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.answerChoice("p1", card, card.choices[1], target = target)
        settle()
        assertEquals(listOf("down enter"), sent)

        sent.clear()
        val clipped60x21 = screen("captured-2.1.332-single-longq/longq-60x21.visible.ansi")
        frame = clipped60x21
        recent = clipped60x21
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val unrecovered = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertTrue("clipped 60x21 without scrollback top must stay terminal review", unrecovered.terminalReview)

        val headLines = narrow60.lines().subList(9, 28)
        recent = (headLines + clipped60x21.lines()).joinToString("\n")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        val recovered = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse("clipped 60x21 with scrollback top must recover in chat view", recovered.terminalReview)
        assertTrue(recovered.recoveredClaudeAsk)
        assertEquals(listOf("Disk cleanup" to true), recovered.shownParts().tabs.map { it.title to it.current })
        assertEquals(6, recovered.choices.size)

        // 2.2.32: the dialog closing is proof for a rebuilt question too: no "can't tell".
        onSendKeys = { frame = "● Done.\n\n❯ "; recent = frame }
        vm.answerChoice("p1", recovered, recovered.choices[1], target = checkNotNull(vm.cardTarget("p1")))
        settle()
        assertTrue("$sent", sent.isNotEmpty())
        assertFalse("${vm.notice}", "can't tell" in vm.notice.orEmpty())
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
        private val server = Server(id = "fixture-mq", name = "FixtureMQ", host = "127.0.0.1", port = 1, user = "fixmq", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var frame: String = "Idle"
        var recent: String? = null
        var onRecent: (() -> Unit)? = null
        var onRecentForCommand: ((String) -> String?)? = null
        var onSendKeys: (() -> Unit)? = null
        val sent = mutableListOf<String>()
        var scrolled = 0
        var cardChecks = 0

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "claude", scrollOffset = scrolled, terminalId = "t1")))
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

        fun answer(e: QuestionEntry, choiceIndex: Int) {
            val p = e.prompt!!
            val t = e.target as AppViewModel.CardTarget
            vm.answerChoice("p1", p, p.choices[choiceIndex], target = t, feedback = { vm.questionsFeed.note(e.key, vm.questionsRefusal(t, it)) })
            settle()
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
                cardChecks++
                val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                if (occupantNow != m.groupValues[1] || !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(frame, m.groupValues[2], "claude")) {
                    return ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "")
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
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> { onRecent?.invoke(); ok(onRecentForCommand?.invoke(command) ?: recent ?: frame) }
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    sent += command.substringAfter("'p1' ").replace("'", "")
                    onSendKeys?.invoke()
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() =
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":$scrolled}}"""
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }
}
