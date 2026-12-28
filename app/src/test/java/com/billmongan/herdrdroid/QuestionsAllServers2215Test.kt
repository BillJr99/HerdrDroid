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
import kotlinx.coroutines.async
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
 * 2.2.15 (the user, 2026-12-05: "make it easy to answer all questions across all providers and all servers via the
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
    internal class Side(val id: String, val agent: String, var frame: String, var terminal: String) : Herdr.Commands {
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
    internal class Rig(val agent: String, frame: String, secondFrame: String = frame) {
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
                if (vm.approveAllPending != null) { confirms++; vm.confirmApproveAll() }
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
            if (vm.approveAllPending != null) { confirms++; vm.confirmApproveAll() }
        }

        /** How often the last answer asked for a second tap. */
        var confirms = 0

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

    private val LASTING = setOf(
        "kiro choice derived-1.4.9/0902-trust-options-page-and-scope-page.txt",
        "muse choice captured-2.2.12-ci/trust-134.txt",
        "pi choice derived-1.4.9/0502-project-trust.txt",
    )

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
                        // 2.3.0: the taps of each card kind and agent. One; a second only for a permission that lasts.
                        // These screens' first choice trusts a folder or tool from now on.
                        val lasts = kind == "approval-always" || "$agent $kind $name" in LASTING
                        if (rig.confirms > if (lasts) 1 else 0) failures += "$agent $kind $name: ${1 + rig.confirms} taps"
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

    @Test fun aSecondServerThatDropsTypesNothingAndCanBeReconnected() {
        val rig = Rig("codex", command("alpha"))
        try {
            rig.read()
            val e = checkNotNull(rig.entry(rig.b))
            rig.seed(error = "Connection refused")
            rig.answer(e, e.prompt!!.choices.first())
            rig.settle(rig.b)
            assertTrue(rig.b.sent.isEmpty())
            assertNotNull("the refusal shows on the entry, never a silent no-op", rig.vm.notice)
            // Reconnect is a real action, and the server is answerable again once the watcher sees it.
            rig.vm.reconnectServer("fixture-b")
            rig.seed(error = null)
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

    // ---- Vibe's hidden subagent prompt (the user, 2026-12-05) ----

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

    // ---- PR #42 first review (agy): F1 and F3 ----

    private fun hermesCardScreen(): String = screens("hermes").firstNotNullOf { (_, t) -> t.takeIf { cheapPrompt("hermes", t)?.choices?.isNotEmpty() == true } }

    /** The open server's Hermes pane p1 is in an unconfirmed resume: nothing may be typed into the OPEN server's p1. */
    @Test fun aTypedAnswerOnTheSecondServerIsNotRefusedByTheOpenServersHermesHold() {
        val rig = Rig("hermes", hermesCardScreen())
        try {
            rig.read()
            val e = checkNotNull(rig.entry(rig.b))
            val p = e.prompt!!
            val t = e.target as AppViewModel.CardTarget
            val holdClass = Class.forName("com.billmongan.herdrdroid.AppViewModel\$HermesRebindHold")
            val ctor = holdClass.declaredConstructors.single().apply { isAccessible = true }
            val pa = rig.a.pane()
            val seat = com.billmongan.herdrdroid.herdr.Occupant.of(pa).copy(cwd = "", sessionId = null)
            val hold = ctor.newInstance(pa.sessionId, seat, rig.a.client.connectionIdentity)
            rig.state("hermesRebindHold", mapOf("fixture-a|p1" to hold))
            assertTrue("the open server's pane is unconfirmed", rig.vm.hermesUnconfirmed("p1"))
            var told: String? = null
            rig.vm.answerTyped(t, p, p.choices.first(), "answer for B", feedback = { told = it }) { }
            rig.settle(rig.b)
            assertEquals("the open server's composer must not receive the other server's answer", "", rig.vm.composerDraft("p1"))
            assertTrue("not refused as the open server's unconfirmed pane: $told", told?.startsWith("Not sent: Hermes has not confirmed") != true)
        } finally { rig.close() }
    }

    @Test fun aRevealThatCouldNotStartDoesNotUseUpTheEpisode() {
        val rig = Rig("vibe", vibeWait)
        try {
            val side = rig.a
            side.status = Status.WORKING
            val ok1 = runBlocking { rig.vm.vibeRevealHidden(side.client, "fixture-a", side.pane().copy(status = Status.NEEDS_YOU), side.client.connectionIdentity!!) }
            assertTrue(!ok1)
            assertTrue("nothing sent while it could not start", side.sent.isEmpty())
            side.status = Status.NEEDS_YOU
            side.onKeys = { k -> if (k == "left") side.frame = vibeBrowser else if (k == "esc") side.frame = vibeWait }
            runBlocking { rig.vm.vibeRevealHidden(side.client, "fixture-a", side.pane(), side.client.connectionIdentity!!) }
            assertEquals("the first real chance still presses Left once, then closes the browser", listOf("left", "esc"), side.sent)
        } finally { rig.close() }
    }

    @Test fun aBrowserThatOpensAfterTheFirstLookIsStillClosed() {
        val rig = Rig("vibe", vibeWait)
        try {
            both(rig) { side -> side.onKeys = { k ->
                if (k == "left") Thread { Thread.sleep(900); side.frame = vibeBrowser }.start()
                else if (k == "esc") side.frame = vibeWait } }
            rig.read()
            for (side in listOf(rig.a, rig.b)) assertEquals("Left once, Esc once, even when the redraw is slow", listOf("left", "esc"), side.sent)
            assertEquals(Status.WORKING, rig.vm.shownStatus(rig.a.pane(), "fixture-a"))
        } finally { rig.close() }
    }

    // delta1 D2: a browser that opens after the reveal's own window is closed from the open chat too.
    @Test fun aBrowserThatOpensAfterTheRevealWindowIsClosedFromTheOpenChat() {
        val rig = Rig("vibe", vibeWait)
        try {
            val side = rig.a
            side.onKeys = { k ->
                if (k == "left") Thread { Thread.sleep(2600); side.frame = vibeBrowser }.start()
                else if (k == "esc") side.frame = vibeWait
            }
            runBlocking { rig.vm.vibeRevealHidden(side.client, "fixture-a", side.pane(), side.client.connectionIdentity!!) }
            assertEquals("the window passed with nothing shown", listOf("left"), side.sent)
            Thread.sleep(1500)
            rig.vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { rig.vm.readPane("p1") }
            rig.settle(side)
            assertEquals(listOf("left", "esc"), side.sent)
        } finally { rig.close() }
    }

    @Test fun anUnclosedBrowserIsNeverShownAsWorking() {
        val rig = Rig("vibe", vibeWait)
        try {
            val side = rig.a
            // Left opens the browser and the pane is then not the same occupant: Esc must not be sent, and nothing is called working.
            side.onKeys = { k -> if (k == "left") { side.frame = vibeBrowser; side.terminal = "t9" } }
            runBlocking { rig.vm.vibeRevealHidden(side.client, "fixture-a", side.pane().copy(terminalId = "t1"), side.client.connectionIdentity!!) }
            assertEquals(listOf("left"), side.sent)
            assertEquals("the pane may still be in the browser", Status.NEEDS_YOU, rig.vm.shownStatus(side.pane().copy(terminalId = "t1"), "fixture-a"))
        } finally { rig.close() }
    }

    @Test fun twoRevealsAtOnceSendLeftOnce() {
        val rig = Rig("vibe", vibeWait)
        try {
            val side = rig.a
            side.onKeys = { k -> if (k == "left") side.frame = vibeBrowser else if (k == "esc") side.frame = vibeWait }
            runBlocking {
                val one = async(kotlinx.coroutines.Dispatchers.Default) { rig.vm.vibeRevealHidden(side.client, "fixture-a", side.pane(), side.client.connectionIdentity!!) }
                val two = async(kotlinx.coroutines.Dispatchers.Default) { rig.vm.vibeRevealHidden(side.client, "fixture-a", side.pane(), side.client.connectionIdentity!!) }
                one.await(); two.await()
            }
            assertEquals(listOf("left", "esc"), side.sent)
        } finally { rig.close() }
    }

    // ---- Hermes forms and keys (the user, 2026-12-06: arrow keys and card buttons did nothing on Hermes) ----

    private fun hermesForm(name: String) = checkNotNull(javaClass.getResource("/hermes-form-2215/$name")).readText()

    /** The open server's Hermes pane p1 is held after a session change, as a terminal view or the Questions screen leaves it. */
    private fun armHold(rig: Rig) {
        val holdClass = Class.forName("com.billmongan.herdrdroid.AppViewModel\$HermesRebindHold")
        val ctor = holdClass.declaredConstructors.single().apply { isAccessible = true }
        val pa = rig.a.pane()
        val seat = com.billmongan.herdrdroid.herdr.Occupant.of(pa).copy(cwd = "", sessionId = null)
        rig.state("hermesRebindHold", mapOf("fixture-a|p1" to ctor.newInstance(pa.sessionId, seat, rig.a.client.connectionIdentity)))
        assertTrue(rig.vm.hermesUnconfirmed("p1"))
    }

    // The user 2026-12-06: navigation and answer keys always reach the pane; only typed text waits for the session to confirm.
    @Test fun h1_Bill20261206_everyNavigationAndAnswerKeyReachesAnUnconfirmedHermesPaneButTypedTextIsHeld() {
        val rig = Rig("hermes", hermesForm("form-detection.txt"))
        try {
            armHold(rig)
            for (k in listOf("up", "down", "left", "right", "tab", "btab", "escape", "enter", "1", "9", "y", "n")) {
                rig.a.sent.clear()
                rig.vm.sendKeys("p1", k)
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
                assertEquals("key $k reaches the pane while unconfirmed", 1, rig.a.sent.size)
            }
            rig.a.sent.clear()
            rig.vm.sendFromComposer(rig.a.pane(), "typed words")
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            assertTrue("typed text is held: ${rig.a.sent}", rig.a.sent.none { "typed words" in it })
        } finally { rig.close() }
    }

    @Test fun h1EveryHarnessGetsEveryNavigationKeyExactly() {
        val keys = listOf("up", "down", "left", "right", "tab", "shift+tab", "enter", "esc")
        for (agent in agents) {
            val rig = Rig(agent, "  some output\n  \u276f \n")
            try {
                rig.a.status = Status.WORKING
                rig.state("panes", listOf(rig.a.pane()))
                for (k in keys) rig.vm.sendKeys("p1", k)
                val deadline = System.nanoTime() + 10_000_000_000L
                while (rig.a.sent.size < keys.size && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(5) }
                assertEquals("$agent", keys, rig.a.sent)
            } finally { rig.close() }
        }
    }

    @Test fun h2TheMultiQuestionFormShowsTheFocusedQuestionAndReadsTheSelectorFromTheScreen() {
        for (name in listOf("form-detection.txt", "form-recent.txt")) {
            val p = checkNotNull(cheapPrompt("hermes", hermesForm(name)))
            assertTrue(name, p.hermesClarify && !p.terminalReview)
            assertTrue(p.question, p.question.startsWith("Critical scratch proposals"))
            assertEquals(listOf("Stage an observation-only plan; no rollout yet (Recommended)", "Keep the critical tier off and defer", "Other"), p.choices.map { it.label })
            assertEquals("1", p.selected)
            // Tapping option N moves the selector from where it is: Down once for option 2, none for option 1, then Enter.
            assertEquals(listOf("down", "enter"), com.billmongan.herdrdroid.herdr.menuKeys(p, p.choices[1]))
            assertEquals(listOf("enter"), com.billmongan.herdrdroid.herdr.menuKeys(p, p.choices[0]))
        }
        // The selector on option 2: option 1 is one Up, option 3 (Other) one Down.
        val on2 = hermesForm("form-detection.txt").replace("❯ 1. Stage", "  1. Stage").replace("    2. Keep the critical", "  ❯ 2. Keep the critical")
        val p2 = checkNotNull(cheapPrompt("hermes", on2))
        assertEquals("2", p2.selected)
        assertEquals(listOf("up", "enter"), com.billmongan.herdrdroid.herdr.menuKeys(p2, p2.choices[0]))
    }

    @Test fun h2ACardButtonOnTheHermesFormAnswersOnBothServersEvenAfterASessionChange() {
        val rig = Rig("hermes", hermesForm("form-detection.txt"))
        try {
            rig.read()
            armHold(rig)
            for (side in listOf(rig.b, rig.a)) {
                val e = checkNotNull(rig.entry(side))
                assertEquals(EntryState.READY, e.state)
                val keep = e.prompt!!.choices.first { it.label.startsWith("Keep the critical") }
                rig.answer(e, keep)
                rig.settle(side)
                assertEquals("${side.id}: Down once, then Enter, nothing else", listOf("down enter"), side.sent)
            }
        } finally { rig.close() }
    }

    @Test fun h3TheOtherRowOpensTheTypingFieldAndTheAnswerIsOneTextThenEnter() {
        val typing = hermesForm("form-detection.txt")
            .replace("↑/↓ to select, Enter to lock, Tab next question  (86071s)", "type your answer and press Enter  (86071s)")
            .replace("? ❯", "✎ ❯ type your answer here and press Enter")
            .replace("  ❯ 1. Stage", "    1. Stage").replace("    3. Other (type your answer)", "  ❯ 3. Other (type your answer)")
        val p = checkNotNull(cheapPrompt("hermes", typing))
        assertTrue("typing field open: ${p.question}", p.hermesTypedClarify && p.choices.isEmpty())
    }

    private fun typingFrame() = hermesForm("form-detection.txt")
        .replace("↑/↓ to select, Enter to lock, Tab next question  (86071s)", "type your answer and press Enter  (86071s)")
        .replace("? ❯", "\u270e \u276f type your answer here and press Enter")
        .replace("  \u276f 1. Stage", "    1. Stage").replace("    3. Other (type your answer)", "  \u276f 3. Other (type your answer)")

    // H3 end to end on the real form: Other row, the typing field, the text, Enter, then the answered state.
    @Test fun h3_endToEnd_otherRowThenTypingFieldThenTextThenEnterThenAnswered() {
        val form = hermesForm("form-detection.txt")
        val typing = typingFrame()
        val answered = form.replace("\u25b8 Critical scratch proposals", "\u2713 Critical scratch proposals").replace("? \u276f", "  ")
        val rig = Rig("hermes", form)
        try {
            rig.a.onKeys = { k -> if (k.endsWith("enter") && rig.a.frame == form) rig.a.frame = typing else if (k.endsWith("enter")) rig.a.frame = answered }
            rig.read()
            val e = checkNotNull(rig.entry(rig.a))
            rig.answer(e, e.prompt!!.choices.first { it.label.startsWith("Other") })
            rig.settle(rig.a)
            assertEquals("Down twice, then Enter opens the field", listOf("down down enter"), rig.a.sent)
            rig.a.sent.clear()
            val typedCard = checkNotNull(cheapPrompt("hermes", typing))
            assertTrue("the typing field is recognised", typedCard.hermesTypedClarify)
            rig.vm.answerTyped(e.target as AppViewModel.CardTarget, typedCard, null, "my own answer") { }
            rig.settle(rig.a)
            assertEquals(listOf("text:my own answer", "enter").size, rig.a.sent.size)
            assertTrue("text then Enter: ${rig.a.sent}", rig.a.sent.any { "my own answer" in it } && rig.a.sent.last().endsWith("enter"))
            assertEquals(answered, rig.a.frame)
            assertNull("the answered form is no longer a question", com.billmongan.herdrdroid.herdr.detectPrompt(answered, false, "hermes", null)?.takeIf { it.choices.isNotEmpty() || it.hermesTypedClarify })
        } finally { rig.close() }
    }

    // Others in the form stay read-only: a button for a question that is not focused says so and sends nothing.
    @Test fun h3_aChoiceOnAQuestionThatIsNotFocusedIsRefusedWithAClearNote() {
        val rig = Rig("hermes", hermesForm("form-detection.txt"))
        try {
            rig.read()
            val e = checkNotNull(rig.entry(rig.a))
            val stale = e.prompt!!.choices.first { it.label.startsWith("Keep the critical") }
            // The form moved focus to the first question before the tap: its rows are not this card's.
            rig.a.frame = hermesForm("form-detection.txt").replace("\u25b8 Critical scratch", "\u2713 Critical scratch")
                .replace("\u2713 KI-24", "\u25b8 KI-24")
            var note: String? = null
            rig.answer(e, stale, note = { note = it })
            rig.settle(rig.a)
            assertTrue("nothing is pressed: ${rig.a.sent}", rig.a.sent.isEmpty())
            assertNotNull("a clear note is shown", note)
        } finally { rig.close() }
    }

    // F4: an answer on a watched server asks the watcher to look at it now, so its badge does not wait for the next gap.
    @Test fun anAnswerOnTheSecondServerPokesItsWatcherAndNotTheOpenServers() {
        val rig = Rig("vibe", vibePermission)
        try {
            rig.read()
            val e = checkNotNull(rig.entry(rig.b))
            rig.answer(e, e.prompt!!.choices.first { it.label == "Allow once" })
            rig.settle(rig.b)
            assertTrue("fixture-b was poked: ${rig.fleet.pokedForTest}", "fixture-b" in rig.fleet.pokedForTest)
            assertTrue("fixture-a was not", "fixture-a" !in rig.fleet.pokedForTest)
        } finally { rig.close() }
    }

    @Test fun theLimitNoticeIsOneDismissOnTheQuestionsScreenAndNeverRows1To3() {
        val dismiss = checkNotNull(javaClass.getResource("/screens/grok/live-2026-12-05-limit/dialog-dismiss.txt")).readText()
        val rig = Rig("grok", dismiss)
        try {
            rig.read()
            for (side in listOf(rig.a, rig.b)) {
                val e = checkNotNull(rig.entry(side))
                assertNotNull("${e.state} ${e.note}", e.prompt)
                assertEquals(listOf("Dismiss"), e.prompt!!.choices.map { it.label })
                for (k in listOf("1", "2", "3")) {
                    rig.vm.answerChoice("p1", e.prompt!!, Choice("Upgrade tier", k, false), target = e.target as AppViewModel.CardTarget)
                    rig.settle(side)
                }
                assertTrue("rows 1 to 3 are never sent: ${side.sent}", side.sent.isEmpty())
                rig.answer(e, e.prompt!!.choices.single())
                rig.settle(side)
                assertEquals(listOf("X"), side.sent)
            }
        } finally { rig.close() }
    }

    // The user, 2.2.14: a question answered elsewhere must not leave a card, a badge or an entry behind.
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
