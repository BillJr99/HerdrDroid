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
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QUESTION_CONTINUES_ABOVE_NOTE
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.withNeedsYouCard
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.ui.ServerStatusKind
import com.billmongan.herdrdroid.ui.hasChatDraft
import com.billmongan.herdrdroid.ui.serverStatusKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * H1 regression test (2.2.16 ADD3+ADD4 fix-r1):
 * A clipped Claude Ask dialog showing a guttered continuation without '?', focused "❯ 1. Alpha",
 * "2. Beta", "3. Type something.", divider, "4. Chat about this", and the normal Ask footer (with
 * no tab header and no "↑ N more lines") must both start scrollback recovery when history exists
 * and answer via checked keys in Chat when matching the live viewport.
 */
@RunWith(AndroidJUnit4::class)
class Add34FixR1Vm2216Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    internal class Fixture(private val agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        private val herdrClient = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        val sent = mutableListOf<String>()
        var recentResult: ExecResult? = null
        var recentCapture: ((Int) -> String)? = null
        var afterSend: String? = null
        var afterKeys: ((String) -> String?)? = null
        var beforeCheck: (() -> Unit)? = null
        var beforeDraftCheck: (() -> Unit)? = null
        var cardChecksRefused = 0
        var pythonChecks = 0
        var shellChecks = 0
        var terminal = "t1"
        var liveScrollOffset = 0
        private var statusNow = Status.NEEDS_YOU

        init {
            field("herdr").set(vm, herdrClient)
            state("servers", listOf(server))
            state("current", server)
            state("link", Link.CONNECTED)
            status(Status.NEEDS_YOU)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun getServer(): Server = server
        fun getSsh(): HerdrSsh = ssh
        fun setVmState(name: String, value: Any?) = state(name, value)
        fun setVmField(name: String, value: Any?) { field(name).set(vm, value) }

        fun status(s: Status) {
            statusNow = s
            state("panes", listOf(Pane("p1", "tab", "w1", agent, s, "", "/fixture", terminalId = terminal, scrollOffset = liveScrollOffset)))
        }

        fun readSelectedPane() = runBlocking { vm.readPane("p1") }

        fun drainWithTime(done: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            fail("Answer handler did not finish")
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}""".trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (expectedConnection != null) assertEquals(connection, expectedConnection)
            if (command == "'/fixture/herdr' 'plugin' 'list' '--json'") {
                return ExecResult(0, """{"result":{"plugins":[]}}""", "")
            }
            if ("def same_edge" in command) {
                beforeDraftCheck?.also { beforeDraftCheck = null }?.invoke()
                val occupant = Regex("""'p1' '([0-9a-f]{64})' '-'""").find(command)!!.groupValues[1]
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                val args = Regex("""'([^']*)' '([^']*)' '([^']*)' '(\d+)' '(\d+)' '(\d+)' && echo""").find(command)!!.groupValues.drop(1)
                val region = args[3].toInt()..args[4].toInt()
                val rows = frame.split('\n')
                val same = now == occupant && liveScrollOffset == 0 && rows.size == args[5].toInt() && region.last < rows.size &&
                    com.billmongan.herdrdroid.herdr.draftRegionArgs(frame, region) == args
                if (!same) return ExecResult(
                    com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT,
                    com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK,
                    "",
                )
                val send = command.substringAfter(" && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ")
                val result = immediate(send, timeoutSeconds, expectedConnection)
                return result.copy(out = com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n" + result.out)
            }
            if ("hashlib.sha256(screen)" in command) {
                beforeDraftCheck?.also { beforeDraftCheck = null }?.invoke()
                val occupant = Regex("""'p1' '([0-9a-f]{64})' '-'""").find(command)!!.groupValues[1]
                val digest = Regex("""'p1' '([0-9a-f]{64})'(?: bottom)?(?: idle)? && echo""").find(command)!!.groupValues[1]
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                val visible = com.billmongan.herdrdroid.herdr.sha256Hex(frame.toByteArray())
                if (now != occupant || visible != digest) return ExecResult(
                    com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT,
                    com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK,
                    "",
                )
                val send = command.substringAfter(" && echo ${com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK} && ")
                val result = immediate(send, timeoutSeconds, expectedConnection)
                return result.copy(out = com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n" + result.out)
            }
            Regex("""(?s)'p1' '([0-9a-f]{64})' '((?:r:[0-9]+:[0-9]+:)?[0-9a-f]{64})'.*\) && (.*)$""").find(command)
                ?.takeIf { "herdrdroid-check" in command }
                ?.let { m ->
                    val python = "def identity():" in command
                    if (python) pythonChecks++ else shellChecks++
                    beforeCheck?.invoke()
                    val occupantNow = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(pane))
                    if (occupantNow != m.groupValues[1] ||
                        !com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(frame, m.groupValues[2], agent) ||
                        liveScrollOffset != 0
                    ) {
                        cardChecksRefused++
                        return ExecResult(
                            com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT,
                            com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n",
                            "",
                        )
                    }
                    var last = ok("")
                    var echoed = ""
                    for (part in m.groupValues[3].split(" && ")) {
                        if (part.startsWith("echo ")) {
                            echoed += part.removePrefix("echo ") + "\n"
                            continue
                        }
                        last = immediate(part, timeoutSeconds, expectedConnection)
                        if (last.exit != 0) break
                    }
                    return last.copy(out = echoed + last.out)
                }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$pane}}""")
                command.contains("'pane' 'read' 'p1' '--source' 'recent'") ->
                    recentResult ?: ok(
                        recentCapture?.let { cap ->
                            val limit = checkNotNull(Regex("""'--lines' '(\d+)'""").find(command)).groupValues[1].toInt()
                            cap(limit)
                        } ?: frame,
                    )
                command.contains("'pane' 'read' 'p1' '--source' 'visible'") -> ok(frame)
                command.contains("def occupant():") && command.endsWith("'/fixture/herdr' 'p1' '$agent'") -> ok("")
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    val keys = command.substringAfter("'p1' ").replace("'", "")
                    sent += keys
                    (afterKeys?.invoke(keys) ?: afterSend)?.let { frame = it }
                    ok("")
                }
                else -> ok("")
            }
        }

        private val pane get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"${
            when (statusNow) {
                Status.IDLE -> "idle"
                Status.DONE -> "done"
                Status.WORKING -> "working"
                else -> "blocked"
            }
        }","cwd":"/fixture","terminal_id":"$terminal","scroll":{"offset_from_bottom":$liveScrollOffset}}"""

        var askTail: (() -> String)? = null
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("askOnly" !in command) return super.input(command, input, expectedConnection)
            return ok(checkNotNull(askTail).invoke())
        }

        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    private companion object {
        val clippedGutteredWithoutQuestionMark = """
            │ Continued guidance for the deployment rollout.
            │ Choose which stage to promote first.
            ❯ 1. Alpha
                 First stage description
              2. Beta
                 Second stage description
              3. Type something.
            ────────────────────────────────────────────────────
              4. Chat about this

            Enter to select · ↑/↓ to navigate · Esc to cancel
        """.trimIndent()

        val fullScrollbackAboveClipped = """
            ────────────────────────────────────────────────────
            ☐ Deploy

            Which deployment stage should proceed?
            │ Rollout checklist details before options:
        """.trimIndent() + "\n" + clippedGutteredWithoutQuestionMark

        fun vibeDraftFixture(): String =
            "\u001B[0m" + checkNotNull(Add34FixR1Vm2216Test::class.java.getResource("/fixtures/vibe-stuck-draft.ansi"))
                .readText().replace("\r", "")

        val emptyVibeComposer = """
            \u001B[0m${"─".repeat(48)}
            > 
            ${"─".repeat(48)}
            usage ▓▓░░░░░░░░ · ~0% · /fixture
        """.trimIndent().replace("\\u001B", "\u001B")

        fun vibeScreenWithDraft(text: String): String = listOf(
            "\u001B[0m${"─".repeat(48)}",
            "> $text",
            "─".repeat(48),
            "usage ██░░░░░░░░ · ~0% · /fixture",
        ).joinToString("\n")
    }

    @Test
    fun clippedGutteredAskWithoutQuestionMarkReadsRecoversAndAnswersOnlyForMatchingViewport() {
        // Part A1: no scrollback header available -> card renders in Chat with QUESTION_CONTINUES_ABOVE_NOTE
        // and delivers "down enter" for Beta when the live viewport matches.
        fixture("claude", clippedGutteredWithoutQuestionMark) {
            recentResult = ExecResult(0, clippedGutteredWithoutQuestionMark, "")
            readSelectedPane()
            readSelectedPane()
            val card: Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertFalse("must stay answerable in Chat, not Terminal review", card.terminalReview)
            assertTrue(card.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
            assertEquals(listOf("Alpha", "Beta", "Type something.", "Chat about this"), card.choices.map { it.label })

            afterSend = "● Answered Claude's questions:\n  ⎿  · Deploy → Beta\n\n──────────\n❯ \n──────────"
            var delivered = false
            vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("delivered flag must be true: ${vm.notice}", delivered)
            assertEquals(listOf("down enter"), sent)
        }

        // Part A2: mismatched live viewport during computer check refuses and sends nothing.
        fixture("claude", clippedGutteredWithoutQuestionMark) {
            recentResult = ExecResult(0, clippedGutteredWithoutQuestionMark, "")
            readSelectedPane()
            readSelectedPane()
            val card: Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            beforeCheck = { frame = frame.replace("Alpha", "Gamma") }
            vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(1, cardChecksRefused)
            assertTrue("mismatched viewport must not receive keys: $sent", sent.isEmpty())
        }

        // Part B: scrollback contains the dialog header -> scrollback recovery triggers automatically and answers.
        fixture("claude", clippedGutteredWithoutQuestionMark) {
            recentCapture = { fullScrollbackAboveClipped }
            readSelectedPane()
            readSelectedPane()
            val card: Prompt = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertTrue("scrollback header must be recovered into question text", card.question.contains("Which deployment stage should proceed?"))
            assertEquals(listOf("Deploy"), card.shownParts().tabs.map { it.title })
            assertFalse(card.terminalReview)
            afterSend = "● Answered Claude's questions:\n  ⎿  · Deploy → Beta\n\n──────────\n❯ \n──────────"
            var delivered = false
            vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("recovered card answer must deliver: ${vm.notice}", delivered)
            assertEquals(listOf("down enter"), sent)
        }
    }

    @Test
    fun m4GenuineUnparseableQuestionOverVerifiedDraftRevealsFallbackAndClearsDraftStatus() = fixture("vibe", vibeDraftFixture()) {
        recentResult = ExecResult(0, frame, "")
        readSelectedPane()
        val verifiedDraft = checkNotNull(vm.paneDraft)
        assertFalse(verifiedDraft.heldByQuestion)

        val unparseableBlockedDialog = """
            Unhandled modal confirmation for release pipeline
            Esc to cancel · Enter to confirm
        """.trimIndent()
        status(Status.NEEDS_YOU)
        frame = unparseableBlockedDialog
        recentResult = ExecResult(0, unparseableBlockedDialog, "")
        readSelectedPane()

        val cached = vm.paneDraft
        assertTrue("retained draft must be marked display-only", cached == null || cached.heldByQuestion)
        assertFalse("blocked dialog must clear pane from stuck draft set", "p1" in vm.paneDrafts)
        val p = checkNotNull(vm.pane("p1"))
        val parsedCard = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Vibe", vm.paneText)
        val shown = checkNotNull(
            withNeedsYouCard(vm.shownStatus(p), parsedCard, suppressed = false, agent = "Vibe", visibleScreen = vm.paneText, agentId = "vibe"),
        )
        assertTrue("unread fallback must be shown instead of suppressed", shown.unreadQuestion)
        assertTrue(shown.terminalReview)
    }

    @Test
    fun m5StuckVibeDraftUnderRawBlockedStatusClearsAndSendsThroughViewModelAndRefusesRealDialog() {
        fixture("vibe", vibeDraftFixture()) {
            status(Status.NEEDS_YOU)
            recentResult = ExecResult(0, frame, "")
            readSelectedPane()
            val shown = checkNotNull(vm.paneDraft)
            assertTrue("clearable draft under raw NEEDS_YOU", shown.clearable)
            assertTrue("actionable draft under raw NEEDS_YOU", shown.actionable)
            assertEquals(null, shown.sendNote)

            afterKeys = { emptyVibeComposer }
            vm.clearPaneDraft(shown)
            drainWithTime { vm.paneDraftBusy("p1") == null }
            assertTrue("clear must send backspace keys on stuck draft under raw NEEDS_YOU: $sent", sent.any { "backspace" in it })
        }

        fixture("vibe", vibeDraftFixture()) {
            status(Status.NEEDS_YOU)
            recentResult = ExecResult(0, frame, "")
            readSelectedPane()
            val shown = checkNotNull(vm.paneDraft)

            afterSend = emptyVibeComposer
            vm.sendPaneDraft(shown)
            drainWithTime { vm.paneDraftBusy("p1") == null }
            assertEquals(listOf("enter"), sent)
        }

        // If a genuine dialog covers the screen right before the action check runs, refuse with 0 keys.
        fixture("vibe", vibeDraftFixture()) {
            status(Status.NEEDS_YOU)
            recentResult = ExecResult(0, frame, "")
            readSelectedPane()
            val shown = checkNotNull(vm.paneDraft)
            frame = "Allow command execution?\n❯ 1. Yes\n  2. No\nEnter to select · Esc to cancel"
            vm.sendPaneDraft(shown)
            drainWithTime { vm.paneDraftBusy("p1") == null }
            assertTrue("real dialog before action must send 0 keys: $sent", sent.isEmpty())
        }
    }

    @Test
    fun m7WatchedPeerServerDiscoversClearsStuckDraftsAndPrefersHotPinkOverStaleBlocked() = fixture("claude", clippedGutteredWithoutQuestionMark) {
        val peerServer = Server(
            id = "peer",
            name = "PeerBox",
            host = "127.0.0.2",
            port = 22,
            user = "peer",
            herdrPath = "/peer/herdr",
            fingerprint = "SHA256:peer",
            useKey = true,
            keyKind = "keystore",
        )
        var peerStatus = Status.NEEDS_YOU
        var peerPreview = vibeDraftFixture()
        val peerCommands = object : Herdr.Commands {
            override var connection: Any? = Any()
            override suspend fun bulk(command: String): ExecResult = when {
                "@@herdrdroid@@peer-p1" in command -> ExecResult(0, "@@herdrdroid@@peer-p1\n$peerPreview", "")
                "'pane' 'list'" in command -> ExecResult(
                    0,
                    """{"result":{"panes":[{"pane_id":"peer-p1","workspace_id":"w1","tab_id":"tab","agent":"vibe","agent_status":"${
                        if (peerStatus == Status.NEEDS_YOU) "blocked" else "idle"
                    }","cwd":"/fixture","terminal_id":"pt1","scroll":{"offset_from_bottom":0}}]}}
                    |@@herdrdroid-tabs@@
                    |{"result":{"tabs":[]}}""".trimMargin(),
                    "",
                )
                else -> ExecResult(0, "", "")
            }

            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
                ExecResult(0, "", "")
        }
        val peerSsh = HerdrSsh(peerServer.host, peerServer.port, peerServer.user, Credentials(null, null), null, { null })
        val peerHerdr = Herdr(peerSsh, peerServer.herdrPath, Backend.TUI, null, peerCommands)
        val fleet = com.billmongan.herdrdroid.fleet.Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        val clientsField = fleet.javaClass.getDeclaredField("clients").apply { isAccessible = true }
        clientsField.set(fleet, mutableMapOf("peer" to (peerSsh to peerHerdr)))

        setVmState("servers", listOf(getServer(), peerServer))
        setVmField("fleet", fleet)
        status(Status.IDLE)

        runBlocking { vm.checkServers() }
        assertTrue("peer stuck draft must be discovered", "peer-p1" in vm.serverPaneDrafts["peer"].orEmpty())
        assertEquals(AppViewModel.Health.UP, vm.serverHealth["peer"]?.health)
        assertEquals(ServerStatusKind.CHAT_DRAFT, serverStatusKind(vm.serverHealth["peer"]?.health, vm.hasChatDraft("peer")))

        // Next poll after draft is cleared removes peer-p1 from serverPaneDrafts and restores plain UP.
        peerStatus = Status.IDLE
        peerPreview = emptyVibeComposer
        runBlocking { vm.checkServers() }
        assertFalse("cleared peer draft must be removed", "peer-p1" in vm.serverPaneDrafts["peer"].orEmpty())
        assertEquals(ServerStatusKind.UP, serverStatusKind(vm.serverHealth["peer"]?.health, vm.hasChatDraft("peer")))
    }

    @Test
    fun m2MatchingPendingMultiSelectLogStaysAnswerableThroughViewModelWhenHistoryUnavailable() {
        val clippedCheckbox = """
            │ Choose which deployment targets to enable now.
              1. [ ] Alpha
              2. [x] Beta
            ❯ Next
            ────────────────────────────────────────────────────
              3. Chat about this

            Enter to select · ↑/↓ to navigate · Esc to cancel
        """.trimIndent()
        val multiSelectJson = """{"questions":[{"question":"Deploy rollout plan? Choose which deployment targets to enable now.","header":"Targets","multiSelect":true,"options":[{"label":"Alpha","description":"Primary node"},{"label":"Beta","description":"Canary node"}]}]}"""
        fixture("claude", clippedCheckbox) {
            recentResult = ExecResult(0, clippedCheckbox, "")
            setVmField("transcriptPane", "p1")
            setVmState(
                "transcriptItems",
                listOf(ToolItem("t1", "c1", "AskUserQuestion", "AskUserQuestion", "other", multiSelectJson, null, null, null, ToolState.RUNNING)),
            )
            readSelectedPane()
            readSelectedPane()
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertFalse("matching pending multi-select log must remain answerable when history is unavailable", card.terminalReview)
            assertTrue(card.multi)
            assertEquals("Next", card.claudeCheckboxAction?.label)
            assertTrue(card.question.contains("Deploy rollout plan?"))

            sent.clear()
            afterSend = "● Answered Claude's questions:\n\n──────────\n❯ \n──────────"
            var delivered = false
            vm.answerChoice("p1", card, checkNotNull(card.claudeCheckboxAction), target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("checkbox action answer must deliver: ${vm.notice}", delivered)
            assertEquals(listOf("enter"), sent)
        }
    }

    @Test
    fun m5StuckVibeDraftUnderRawBlockedStatusClearsAcrossBatchesAndRejectsNonVibeNeedsYou() {
        val longDraft = "alpha beta gamma delta 25"
        var remaining = longDraft
        fixture("vibe", vibeScreenWithDraft(longDraft)) {
            status(Status.NEEDS_YOU)
            recentResult = ExecResult(0, frame, "")
            readSelectedPane()
            val shown = checkNotNull(vm.paneDraft)
            assertTrue("clearable multi-batch Vibe draft under raw NEEDS_YOU", shown.clearable)
            assertTrue("actionable multi-batch Vibe draft under raw NEEDS_YOU", shown.actionable)

            afterKeys = { keys ->
                val erased = keys.split(" ").count { it == "backspace" }
                remaining = remaining.dropLast(erased.coerceAtMost(remaining.length))
                if (remaining.isEmpty()) emptyVibeComposer else vibeScreenWithDraft(remaining)
            }
            vm.clearPaneDraft(shown)
            drainWithTime { vm.paneDraftBusy("p1") == null }
            assertEquals(2, sent.size)
            assertEquals(listOf(8, 17), sent.map { it.split(" ").size })
            assertEquals("", remaining)
            assertFalse("must confirm full clear instead of UNCERTAIN: ${vm.notice}", vm.notice.orEmpty().contains("couldn't confirm"))
        }

        // Non-Vibe draft under raw NEEDS_YOU must never offer actionable Send/Clear controls.
        val hermesDraft = "  ┊ review done\n" + "─".repeat(48) + "\n❯ check hermes status\n" + "─".repeat(48) + "\n ☤ gpt-6.1-sol · 295K/500K"
        fixture("hermes", hermesDraft) {
            status(Status.NEEDS_YOU)
            recentResult = ExecResult(0, frame, "")
            readSelectedPane()
            val shown = vm.paneDraft
            assertTrue(
                "non-Vibe draft under raw NEEDS_YOU must not enable Send or Clear: $shown",
                shown == null || (!shown.actionable && !shown.clearable && shown.sendNote != null),
            )
        }
    }

    @Test
    fun m7FailedPeerPreviewDoesNotSuppressFreshNeedsYouWithStaleDraftProof() = fixture("claude", clippedGutteredWithoutQuestionMark) {
        val peerServer = Server(
            id = "peer",
            name = "PeerBox",
            host = "127.0.0.2",
            port = 22,
            user = "peer",
            herdrPath = "/peer/herdr",
            fingerprint = "SHA256:peer",
            useKey = true,
            keyKind = "keystore",
        )
        var failPreviews = false
        val peerCommands = object : Herdr.Commands {
            override var connection: Any? = Any()
            override suspend fun bulk(command: String): ExecResult = when {
                "@@herdrdroid@@peer-p1" in command ->
                    if (failPreviews) throw RuntimeException("preview timeout")
                    else ExecResult(0, "@@herdrdroid@@peer-p1\n${vibeDraftFixture()}", "")
                "'pane' 'list'" in command -> ExecResult(
                    0,
                    """{"result":{"panes":[{"pane_id":"peer-p1","workspace_id":"w1","tab_id":"tab","agent":"vibe","agent_status":"blocked","cwd":"/fixture","terminal_id":"pt1","scroll":{"offset_from_bottom":0}}]}}
                    |@@herdrdroid-tabs@@
                    |{"result":{"tabs":[]}}""".trimMargin(),
                    "",
                )
                else -> ExecResult(0, "", "")
            }

            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
                ExecResult(0, "", "")
        }
        val peerSsh = HerdrSsh(peerServer.host, peerServer.port, peerServer.user, Credentials(null, null), null, { null })
        val peerHerdr = Herdr(peerSsh, peerServer.herdrPath, Backend.TUI, null, peerCommands)
        val fleet = com.billmongan.herdrdroid.fleet.Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        val clientsField = fleet.javaClass.getDeclaredField("clients").apply { isAccessible = true }
        clientsField.set(fleet, mutableMapOf("peer" to (peerSsh to peerHerdr)))

        setVmState("servers", listOf(getServer(), peerServer))
        setVmField("fleet", fleet)
        status(Status.IDLE)

        runBlocking { vm.checkServers() }
        assertTrue("peer-p1" in vm.serverPaneDrafts["peer"].orEmpty())
        assertEquals(ServerStatusKind.CHAT_DRAFT, serverStatusKind(vm.serverHealth["peer"]?.health, vm.hasChatDraft("peer")))

        // Poll 2: pane list still reports NEEDS_YOU, but preview read fails -> must NOT keep pink/UP using stale proof.
        failPreviews = true
        runBlocking { vm.checkServers() }
        assertFalse("failed preview must clear stale draft proof", "peer-p1" in vm.serverPaneDrafts["peer"].orEmpty())
        assertEquals(AppViewModel.Health.NEEDS_YOU, vm.serverHealth["peer"]?.health)
        assertEquals(ServerStatusKind.NEEDS_YOU, serverStatusKind(vm.serverHealth["peer"]?.health, vm.hasChatDraft("peer")))
    }

    @Test
    fun m2StalePendingMultiSelectLogWithReusedLabelsKeepsLiveTailInsteadOfStaleTitle() {
        val clippedCheckbox = """
            │ Choose which deployment targets to enable now.
              1. [ ] Alpha
              2. [x] Beta
            ❯ Next
            ────────────────────────────────────────────────────
              3. Chat about this

            Enter to select · ↑/↓ to navigate · Esc to cancel
        """.trimIndent()
        val staleMultiSelectJson = """{"questions":[{"question":"Earlier stale rollout? Pick which legacy environments to keep offline.","header":"Legacy","multiSelect":true,"options":[{"label":"Alpha","description":"Stale primary"},{"label":"Beta","description":"Stale canary"}]}]}"""
        fixture("claude", clippedCheckbox) {
            recentResult = ExecResult(0, clippedCheckbox, "")
            setVmField("transcriptPane", "p1")
            setVmState(
                "transcriptItems",
                listOf(ToolItem("t1", "c1", "AskUserQuestion", "AskUserQuestion", "other", staleMultiSelectJson, null, null, null, ToolState.RUNNING)),
            )
            readSelectedPane()
            readSelectedPane()
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertFalse("live checkbox options must stay answerable", card.terminalReview)
            assertTrue(card.multi)
            assertEquals("Next", card.claudeCheckboxAction?.label)
            assertFalse("stale logged title must not appear on live card", card.question.contains("Earlier stale rollout"))
            assertTrue(card.question.contains("Choose which deployment targets to enable now."))
            assertTrue(card.shownParts().blocks.any { it.text == QUESTION_CONTINUES_ABOVE_NOTE })
            assertEquals(null, card.choices[0].description)

            sent.clear()
            afterSend = "● Answered Claude's questions:\n\n──────────\n❯ \n──────────"
            var delivered = false
            vm.answerChoice("p1", card, checkNotNull(card.claudeCheckboxAction), target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("live checkbox card answer must deliver: ${vm.notice}", delivered)
            assertEquals(listOf("enter"), sent)
        }
    }

    @Test
    fun r4CompleteLiveLabelsNeverShowStaleLoggedExpansions() {
        val clippedSingle = """
            │ Which backup policy should run on the staging node?
            ❯ 1. Keep
              2. Delete
              3. Type something.
            ────────────────────────────────────────────────────────────
              4. Chat about this
            Enter to select · ↑/↓ to navigate · Esc to cancel
        """.trimIndent()
        val staleSingleJson = """{"questions":[{"question":"Backup cleanup? Which backup policy should run on the staging node?","header":"Backup","multiSelect":false,"options":[{"label":"Keep the old backup","description":"Retain prior snapshot"},{"label":"Delete the old backup","description":"Remove prior snapshot"}]}]}"""
        fixture("claude", clippedSingle) {
            recentResult = ExecResult(0, clippedSingle, "")
            setVmField("transcriptPane", "p1")
            setVmState(
                "transcriptItems",
                listOf(ToolItem("t1", "c1", "AskUserQuestion", "AskUserQuestion", "other", staleSingleJson, null, null, null, ToolState.RUNNING)),
            )
            readSelectedPane()
            readSelectedPane()
            val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude"))
            assertFalse("live tail options must stay answerable", card.terminalReview)
            assertEquals(listOf("Keep", "Delete", "Type something.", "Chat about this"), card.choices.map { it.label })
            assertFalse("stale logged title must never appear", card.question.contains("Backup cleanup?"))
            assertEquals(null, card.choices[0].description)

            sent.clear()
            afterSend = "● Answered Claude's questions:\n\n──────────\n❯ \n──────────"
            var delivered = false
            vm.answerChoice("p1", card, card.choices[1], target = vm.paneTextTarget, onDelivered = { delivered = true })
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("live option answer must deliver: ${vm.notice}", delivered)
            assertEquals(listOf("down enter"), sent)
        }
    }
}
