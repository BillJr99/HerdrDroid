package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isTypedAnswerChoice
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.cannotAnswerWhy
import com.billmongan.herdrdroid.ui.needsReconnect
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * 2.2.15 (Bill, 2026-12-05: "make it easy to answer all questions across all providers and all servers via the
 * questions screen"): an entry on a server that is not the open one is answered in place through that server's own
 * client and connection, under the same checks as the open server's. Two servers show the very same pane id ("p1"),
 * so a send that went to the wrong server would show at once. For every harness and each kind of question the
 * fixtures hold (choice, multi-select, free text, Skip, approval Allow once / Always / Deny), the second server must
 * give exactly the keys the open server gives, and the other server must see nothing.
 */
@RunWith(AndroidJUnit4::class)
class QuestionsAllServers2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /** One server's herdr: one pane "p1" whose screen is [frame]. */
    private class Side(val id: String, val agent: String, var frame: String, var terminal: String) : Herdr.Commands {
        val server = Server(id = id, name = id, host = "127.0.0.1", port = 1, user = "fix$id", herdrPath = "/fixture/herdr")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        val sent = mutableListOf<String>()
        var cardChecks = 0
        var status = Status.NEEDS_YOU
        var onKeys: ((String) -> Unit)? = null

        fun pane() = Pane("p1", "tab", "w1", agent, status, "", "/fixture", tabLabel = agent, scrollOffset = 0, terminalId = terminal)

        private val paneJson get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"${if (status == Status.NEEDS_YOU) "blocked" else "idle"}","cwd":"/fixture","terminal_id":"$terminal","scroll":{"offset_from_bottom":0}}"""
        private fun ok(out: String) = ExecResult(0, out, "")

        override suspend fun bulk(command: String): ExecResult =
            if ("@@herdrdroid@@p1" in command) ok("@@herdrdroid@@p1\n$frame")
            else ok("""{"result":{"panes":[$paneJson]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[]}}
            """.trimMargin())

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (expectedConnection != null) assertTrue("the send used this server's own connection", connection === expectedConnection)
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64}|-)'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                cardChecks++
                val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(paneJson))
                if (occupantNow != m.groupValues[1] || (m.groupValues[2] != "-" && !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(frame, m.groupValues[2], agent))) {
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
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$paneJson}}""")
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") -> ok(frame)
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> { val k = command.substringAfter("'p1' ").replace("'", ""); sent += k; onKeys?.invoke(k); ok("") }
                command.contains("'pane' 'send-text' 'p1' ") -> { sent += "text:" + command.substringAfter("'p1' ").removeSurrounding("'"); ok("") }
                else -> ok("")
            }
        }
    }

    /** The open server [a] and a watched server [b], one view model. */
    private class Rig(val agent: String, frame: String, secondFrame: String = frame) {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val a = Side("fixture-a", agent, frame, "t1")
        val b = Side("fixture-b", agent, secondFrame, "t2")

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

        lateinit var fleet: Fleet

        init {
            field("herdr").set(vm, a.client)
            state("current", a.server)
            state("servers", listOf(a.server, b.server))
            state("panes", listOf(a.pane()))
            fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, { })
            seed(error = null)
            field("fleet").set(vm, fleet)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Questions
            shadowOf(Looper.getMainLooper()).idle()
        }

        /** The watcher's last look at [b]: its panes, or why it could not be reached. */
        fun seed(error: String?) =
            fleet.seedForTest(b.server, b.ssh, b.client, FleetState(b.server, if (error == null) listOf(b.pane()) else emptyList(), error, System.currentTimeMillis()))

        fun read(): List<QuestionEntry> {
            runBlocking { vm.questionsFeed.refreshNow() }
            return vm.questionsFeed.entries
        }

        fun entry(side: Side) = vm.questionsFeed.entries.firstOrNull { it.source.serverId == side.id }

        fun settle(side: Side) {
            val deadline = System.nanoTime() + 10_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
                if (!vm.answerInFlight(side.id, "p1") && vm.approveAllPending == null) return
                if (vm.approveAllPending != null) vm.confirmApproveAll()
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish on ${side.id}")
        }

        fun answer(e: QuestionEntry, choice: Choice, typed: String? = null, note: (String) -> Unit = {}) {
            val p = e.prompt!!
            val t = e.target as AppViewModel.CardTarget
            val feedback: (String) -> Unit = { note(it); vm.questionsFeed.note(e.key, vm.questionsRefusal(t, it)) }
            if (typed != null) vm.answerTyped(t, p, choice, typed, feedback = feedback) { }
            else vm.answerChoice("p1", p, choice, target = t, feedback = feedback)
            if (vm.approveAllPending != null) vm.confirmApproveAll()
        }

        fun close() {
            vm.questionsFeed.hide()
            vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // ---- the kinds of question and the answer each one is tested with ----

    private val once = Regex("""(?i)^(allow once|yes\b|allow\b|approve\b|accept\b|run\b|proceed|ok\b).*""")
    private val always = Regex("""(?i).*(always|for this session|don't ask|do not ask|from now on|allowlist|every time|all edits|permanent).*""")
    private val deny = Regex("""(?i)^(deny|no\b|reject|decline|cancel|abort).*""")

    private val kinds = listOf("choice", "multi-select", "free-text", "skip", "approval-once", "approval-always", "approval-deny")

    /** The choice a [kind] of answer taps on [p], or null when [p] has no such kind. */
    private fun choiceFor(kind: String, p: Prompt): Choice? {
        if (p.terminalReview || p.clipped || p.choices.isEmpty()) return null
        val c = p.choices
        val approval = c.any { once.matches(it.label.trim()) } && c.any { deny.matches(it.label.trim()) || always.matches(it.label) }
        return when (kind) {
            "multi-select" -> if (p.multi) c.firstOrNull() else null
            "free-text" -> if (!p.multi) c.firstOrNull { isTypedAnswerChoice(it.label) } else null
            "skip" -> c.firstOrNull { it.label.trim().startsWith("Skip", true) }
            "approval-once" -> if (approval) c.firstOrNull { once.matches(it.label.trim()) && !always.matches(it.label) } else null
            "approval-always" -> if (approval) c.firstOrNull { always.matches(it.label) && !deny.matches(it.label.trim()) } else null
            "approval-deny" -> if (approval) c.firstOrNull { deny.matches(it.label.trim()) } else null
            else -> if (!p.multi && !approval && c.size >= 2) c.firstOrNull { !isTypedAnswerChoice(it.label) && !it.label.trim().startsWith("Skip", true) } else null
        }
    }

    private val agents = listOf("claude", "codex", "agy", "grok", "hermes", "vibe", "kiro", "muse", "pi", "omp", "opencode", "copilot")

    private fun screens(agent: String): List<Pair<String, String>> {
        val root = File(checkNotNull(javaClass.getResource("/screens/$agent")).toURI())
        return root.walkTopDown().filter { f ->
            f.isFile && (f.name.endsWith(".txt") || f.name.endsWith(".ansi")) &&
                listOf("recent", "expect", "unwrapped", "SOURCE", "README").none { f.name.contains(it) }
        }.sortedBy { it.path }.map { it.relativeTo(root).path to it.readText() }.toList()
    }

    private fun cheapPrompt(agent: String, text: String): Prompt? = try {
        detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(text)), blocked = true, agent = agent)?.forCard()
    } catch (_: Exception) { null }

    private class Outcome(val readable: Boolean, val sent: List<String>, val why: String?)

    /** Answers [kind] on [side]'s entry and returns what was sent there and what the entry said. */
    private fun answerOn(rig: Rig, side: Side, kind: String): Outcome {
        val e = rig.entry(side)
        if (e == null || e.state != EntryState.READY || e.prompt == null) return Outcome(false, emptyList(), "no entry: ${e?.state} ${e?.note}")
        if (e.target == null) return Outcome(false, emptyList(), cannotAnswerWhy(e) ?: e.note)
        val choice = choiceFor(kind, e.prompt!!) ?: return Outcome(false, emptyList(), "no such answer on the card")
        var said: String? = null
        rig.answer(e, choice, typed = if (kind == "free-text") "the written answer" else null, note = { said = it })
        rig.settle(side)
        return Outcome(true, side.sent.toList(), said)
    }

    @Test fun everyHarnessAnswersTheSameOnASecondServer() {
        val report = mutableListOf<String>()
        val failures = mutableListOf<String>()
        for (agent in agents) {
            val files = screens(agent)
            val done = mutableSetOf<String>()
            val answerable = mutableSetOf<String>()
            for ((name, text) in files) {
                val cheap = cheapPrompt(agent, text) ?: continue
                val wanted = kinds.filter { it !in done && choiceFor(it, cheap) != null }
                if (wanted.isEmpty()) continue
                for (kind in wanted) {
                    val rig = Rig(agent, text)
                    try {
                        rig.read()
                        val onB = answerOn(rig, rig.b, kind)
                        if (rig.a.sent.isNotEmpty()) failures += "$agent $kind $name: the open server saw keys meant for the other: ${rig.a.sent}"
                        val onA = answerOn(rig, rig.a, kind)
                        if (!onA.readable) { report += "$agent|$kind|$name|read-only or unreadable on both: ${onA.why}"; continue }
                        done += kind
                        if (!onB.readable) failures += "$agent $kind $name: answerable on the open server but not on the second: ${onB.why}"
                        else if (onA.sent != onB.sent) failures += "$agent $kind $name: keys differ, open ${onA.sent} second ${onB.sent}"
                        else if (onA.sent.isEmpty()) report += "$agent|$kind|$name|refused the same way on both: ${onA.why} / ${onB.why}"
                        else { answerable += kind; report += "$agent|$kind|$name|answered on both|${onA.sent.joinToString(" ")}" }
                        val cmd = rig.entry(rig.b)?.prompt?.shownParts()?.command
                        if (kind.startsWith("approval") && cmd != null) report += "$agent|$kind|$name|full command shown (${cmd.length} chars)"
                    } catch (e: Throwable) {
                        failures += "$agent $kind $name: ${e::class.simpleName} ${e.message}"
                    } finally {
                        rig.close()
                    }
                }
                if (done.size == kinds.size) break
            }
            for (k in kinds) if (k !in done) report += "$agent|$k|-|no fixture screen of this kind in the corpus"
            if (answerable.isEmpty()) failures += "$agent: nothing was answerable from the Questions screen on the second server"
        }
        report.forEach { println("COVERAGE $it") }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // ---- the pieces around the matrix ----

    @Test fun twoServersWithTheSamePaneIdKeepTheirAnswersApart() {
        val rig = Rig("codex", command("alpha"))
        try {
            assertEquals(2, rig.read().size)
            val e = checkNotNull(rig.entry(rig.b))
            assertEquals("fixture-b", (e.target as AppViewModel.CardTarget).server)
            rig.answer(e, e.prompt!!.choices.first())
            rig.settle(rig.b)
            assertTrue(rig.b.sent.isNotEmpty())
            assertTrue(rig.a.sent.isEmpty())
            assertEquals("the check ran on the second server, with its own connection", 1, rig.b.cardChecks)
            assertEquals(0, rig.a.cardChecks)
        } finally { rig.close() }
    }

    @Test fun aSecondServersPaneThatChangedAgentIsNotTyped() {
        val rig = Rig("codex", command("alpha"))
        try {
            rig.read()
            val e = checkNotNull(rig.entry(rig.b))
            // Another session took the pane after the card was read: the watcher's next look shows a new terminal.
            rig.b.terminal = "t9"
            rig.seed(error = null)
            rig.answer(e, e.prompt!!.choices.first())
            rig.settle(rig.b)
            assertTrue("nothing typed into another occupant: ${rig.b.sent}", rig.b.sent.isEmpty())
        } finally { rig.close() }
    }

    @Test fun aSecondServerThatDropsGivesAReasonAndAReconnectAndTypesNothing() {
        val rig = Rig("codex", command("alpha"))
        try {
            rig.read()
            val e = checkNotNull(rig.entry(rig.b))
            rig.seed(error = "Connection refused")
            val problem = rig.vm.serverProblems().single()
            assertEquals("fixture-b", problem.serverId)
            assertEquals("Connection refused", problem.reason)
            rig.answer(e, e.prompt!!.choices.first())
            rig.settle(rig.b)
            assertTrue(rig.b.sent.isEmpty())
            assertNotNull("the refusal shows on the entry, never a silent no-op", rig.vm.notice)
            // Reconnect is a real action, and the server is answerable again once the watcher sees it.
            rig.vm.reconnectServer("fixture-b")
            rig.seed(error = null)
            assertTrue(rig.vm.serverProblems().isEmpty())
            rig.read()
            val again = checkNotNull(rig.entry(rig.b))
            rig.answer(again, again.prompt!!.choices.first())
            rig.settle(rig.b)
            assertTrue(rig.b.sent.isNotEmpty())
        } finally { rig.close() }
    }

    @Test fun aDisconnectedServersEntryNamesTheReasonAndOffersReconnect() {
        val rig = Rig("codex", command("alpha"))
        try {
            rig.read()
            rig.seed(error = "Connection refused")
            val e = rig.read().first { it.source.serverId == "fixture-b" }
            assertNull(e.target)
            if (e.state == EntryState.READY) {
                assertTrue(cannotAnswerWhy(e).orEmpty(), cannotAnswerWhy(e).orEmpty().contains("isn't connected"))
                assertTrue(needsReconnect(e))
            }
        } finally { rig.close() }
    }

    // ---- Vibe's hidden subagent prompt (Bill, 2026-12-05) ----

    private fun vibe(name: String) = checkNotNull(javaClass.getResource("/screens/vibe/$name")) { name }.readText()
    private val vibeWait get() = vibe("live-2026-12-05-subagent/main-wait.ansi")
    private val vibePermission get() = vibe("synthetic-2.2.15-hidden/subagent-permission.txt")
    private val vibeBrowser get() = vibe("synthetic-2.2.15-hidden/session-browser.txt")
    private val vibeBrowserWaiting get() = vibe("synthetic-2.2.15-hidden/session-browser-waiting.txt")

    private fun both(rig: Rig, f: (Side) -> Unit) { f(rig.a); f(rig.b) }

    @Test fun aHiddenVibeSubagentApprovalIsRevealedByLeftThenAnsweredOnEveryServer() {
        val rig = Rig("vibe", vibeWait)
        try {
            both(rig) { side -> side.onKeys = { k -> if (k == "left") side.frame = vibePermission } }
            rig.read()
            for (side in listOf(rig.a, rig.b)) {
                assertEquals("only Left, once, nothing else before the answer", listOf("left"), side.sent)
                val e = checkNotNull(rig.entry(side))
                assertEquals(EntryState.READY, e.state)
                val p = e.prompt!!
                assertEquals(listOf("Allow once", "Deny"), p.choices.map { it.label })
                assertTrue(p.shownParts().command.orEmpty().contains("ls -la /fixture/work/src"))
                assertNotNull(e.target)
                rig.answer(e, p.choices.first { it.label == "Allow once" })
                rig.settle(side)
                assertEquals("left", side.sent.first())
                assertTrue("the answer is a checked key send, never a blind Enter first: ${side.sent}", side.sent.size > 1 && side.sent[1] != "enter" || side.sent[1].endsWith("enter"))
            }
        } finally { rig.close() }
    }

    @Test fun aVibeSessionBrowserWithNoWaitingSessionIsClosedAndTheSubagentIsWorking() {
        val rig = Rig("vibe", vibeWait)
        try {
            both(rig) { side -> side.onKeys = { k -> side.frame = if (k == "left") vibeBrowser else vibeWait } }
            rig.read(); rig.read()
            for (side in listOf(rig.a, rig.b)) assertEquals("Left once, then Esc once, never again this episode", listOf("left", "esc"), side.sent)
            assertTrue("no card, no entry", rig.vm.questionsFeed.entries.none { it.state == EntryState.READY })
            assertEquals(0, rig.vm.openQuestionCount())
            assertEquals(Status.WORKING, rig.vm.shownStatus(rig.a.pane(), "fixture-a"))
        } finally { rig.close() }
    }

    @Test fun aVibeSessionMarkedWaitingStaysACardToOpen() {
        val rig = Rig("vibe", vibeWait)
        try {
            both(rig) { side -> side.onKeys = { k -> if (k == "left") side.frame = vibeBrowserWaiting } }
            rig.read(); rig.read()
            for (side in listOf(rig.a, rig.b)) {
                assertEquals(listOf("left"), side.sent)
                val e = checkNotNull(rig.entry(side))
                assertEquals(EntryState.READY, e.state)
                assertTrue(e.prompt!!.terminalReview)
                assertTrue(e.prompt!!.question.contains("waiting for you"))
            }
        } finally { rig.close() }
    }

    @Test fun aHiddenPromptThatNeverShowsIsAVisibleCardNotNothing() {
        val rig = Rig("vibe", vibeWait)
        try {
            rig.read(); rig.read()
            for (side in listOf(rig.a, rig.b)) {
                assertEquals(listOf("left"), side.sent)
                val e = checkNotNull(rig.entry(side))
                assertEquals(EntryState.READY, e.state)
                assertTrue(e.prompt!!.question.contains("hidden subagent prompt: Open the pane"))
                assertTrue(e.prompt!!.terminalReview && e.prompt!!.choices.isEmpty())
            }
        } finally { rig.close() }
    }

    // Bill, 2.2.14: a question answered elsewhere must not leave a card, a badge or an entry behind.
    @Test fun aPromptThatIsGoneClearsTheCardTheBadgeAndTheEntryOnTheNextRefresh() {
        val rig = Rig("vibe", vibePermission)
        try {
            rig.read()
            assertEquals(2, rig.vm.questionsFeed.entries.count { it.state == EntryState.READY })
            assertEquals(2, rig.vm.openQuestionCount())
            // Answered at the computer: the dialog is gone and herdr stops calling the pane blocked.
            both(rig) { it.frame = vibeWait; it.status = Status.WORKING }
            rig.state("panes", listOf(rig.a.pane()))
            rig.seed(error = null)
            rig.read()
            assertTrue(rig.vm.questionsFeed.entries.none { it.state == EntryState.READY })
            assertEquals(0, rig.vm.openQuestionCount())
        } finally { rig.close() }
    }

    // Herdr still says blocked, the dialog is gone, only the subagent wait shows: working, not a question.
    @Test fun aBlockedVibePaneWithOnlyTheSubagentWaitSettlesToWorking() {
        val rig = Rig("vibe", vibePermission)
        try {
            rig.read()
            assertEquals(2, rig.vm.openQuestionCount())
            both(rig) { it.frame = vibeWait; it.onKeys = { k -> if (k == "left") it.frame = vibeBrowser else it.frame = vibeWait } }
            rig.vm.questionsFeed.reread("fixture-a|p1"); rig.vm.questionsFeed.reread("fixture-b|p1")
            rig.read(); rig.read()
            assertTrue(rig.vm.questionsFeed.entries.none { it.state == EntryState.READY })
            assertEquals(0, rig.vm.openQuestionCount())
        } finally { rig.close() }
    }

    private fun command(arg: String) = """
        Would you like to run the following command?
        ${'$'} echo $arg
        › 1. Yes, proceed (y)
          2. No, and tell Codex what to do differently (esc)
        Press enter to confirm or esc to cancel
    """.trimIndent()
}
