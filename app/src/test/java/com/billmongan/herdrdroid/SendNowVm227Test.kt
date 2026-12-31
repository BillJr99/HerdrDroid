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
import com.billmongan.herdrdroid.herdr.SendNowFixtures
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.inputLineOf
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** 2.2.7: Send now on a queued message: Ctrl+B first where Claude shows its hint, else Force Send or stay queued. */
@RunWith(AndroidJUnit4::class)
class SendNowVm227Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private companion object {
        fun res(path: String) = checkNotNull(SendNowVm227Test::class.java.getResource(path)).readText().replace("\r", "")
        val working = res("/screens/claude/derived-2.1.330-shells/working-3-shells.ansi")
        val withHint = SendNowFixtures.withHint(working)
        val codexBusy = res("/screens/codex/live-2026-11-26-busy/empty.ansi")
        val codexDraft = res("/screens/codex/live-2026-11-26-busy/draft.ansi")
    }

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try { f.test() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    internal class Fixture(var agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        /** Every write, in order: "keys:ctrl+b", "prompt:<text>", "text:<text>", "keys:enter". */
        val writes = mutableListOf<String>()
        /** The screen after Ctrl+B (null: unchanged). */
        var afterCtrlB: String? = null
        var failSends = false
        var breakSocket = false
        var afterCut: () -> Unit = {}
        var cutUpload = false
        var uploadAttempts = 0
        val reports = java.util.concurrent.CopyOnWriteArrayList<String>()
        var acceptReports = false
        var cutBeforeWrite = false
        var cutAfterWrite = false
        private fun replaceLink(): Nothing {
            connection = Any()
            afterCut()
            if (breakSocket) throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("interrupted"))
            throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
        }
        override suspend fun beforeAdmit(command: String, expectedConnection: Any?) {
            if (cutBeforeWrite && "'pane' 'run' 'p1'" in command) {
                cutBeforeWrite = false
                replaceLink()
            }
        }

        var dropAtCtrlB = false
        var statusNow = Status.WORKING
        var terminal = "t1"
        var foregroundCwd: String? = null
        var reportedSession: String? = null
        /**
         * 2.2.8 (Codex's re-review 2): the terminal the computer reports for `pane get` and for the
         * occupant check, when it differs from the app's list (null: the same as [terminal]).
         */
        var remoteTerminal: String? = null
        /** The terminal only the occupant check on the computer sees (null: as `pane get`). */
        var checkTerminal: String? = null
        /** 2.2.8: the exit of an agent prompt write (it is still recorded): a write that fails after it began. */
        var promptExit = 0
        /** Occupant checks the computer ran, and how many refused. */
        var occupantChecks = 0
        var occupantRefused = 0
        /** 2.2.8: runs as a screen read is answered (once), for a change while the send reads the pane. */
        var duringRead: (() -> Unit)? = null
        var duringCodexCheck: (() -> Unit)? = null
        /** 2.2.20: an agent prompt waits here before it is typed, so a test can tap while the message is being sent. */
        @Volatile var promptGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        @Volatile var prompting = false

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            status(Status.WORKING)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            vm.backgroundCheckMs = 10
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun status(s: Status) {
            statusNow = s
            state("panes", listOf(Pane("p1", "tab", "w1", agent, s, "", "/fixture", terminalId = terminal, sessionId = reportedSession, scrollOffset = 0)))
        }

        /** The chat's latest read of the pane, as the screen Send now first decides from. */
        fun shown() {
            state("paneText", frame)
            state("paneTextPane", "p1")
        }

        fun queue(text: String): AppViewModel.QueuedPrompt {
            vm.enqueue("p1", text)
            return vm.queued.single { it.text == text }
        }

        fun drain(ms: Long = 50) = repeat(20) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            Thread.sleep(2)
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
                if (done()) return
                Thread.sleep(2)
            } while (System.nanoTime() < deadline)
            fail("did not finish; writes=$writes queued=${vm.queued}")
        }

        /** 2.2.20: how often the app read the pane list. */
        @Volatile var lists = 0
        override suspend fun bulk(command: String): ExecResult = ok("""{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin()).also { lists++ }

        /** 2.2.20: Terminal view's own status reads carry stdin; this computer has no launcher for them. */
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if (acceptReports && com.billmongan.herdrdroid.herdr.UPLOAD_MARKER in command) {
                check(expectedConnection === connection)
                reports.add(input.decodeToString())
                return ok("${com.billmongan.herdrdroid.herdr.UPLOAD_MARKER}\n/inbox/checked.txt\n${input.size}\nnosum")
            }
            if (cutUpload && com.billmongan.herdrdroid.herdr.UPLOAD_MARKER in command) {
                if (++uploadAttempts == 1) replaceLink()
                check(expectedConnection === connection)
                return ok("${com.billmongan.herdrdroid.herdr.UPLOAD_MARKER}\n/inbox/checked.txt\n${input.size}\nnosum")
            }
            return ExecResult(3, """{"ok":false,"phase":"probe","why":"no launcher"}""", "")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            val prompt = "'agent' 'prompt' 'p1'" in command
            if (prompt && cutBeforeWrite) {
                cutBeforeWrite = false
                replaceLink()
            }
            if (cutAfterWrite && (prompt || "'pane' 'run' 'p1'" in command)) {
                cutAfterWrite = false
                kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace]?.started = true
                immediate(command, timeoutSeconds, expectedConnection)
                replaceLink()
            }
            if (prompt) { prompting = true; promptGate?.await() }
            // 2.2.8: the occupant check before a bound write, run as the computer would, then each write it guards.
            Regex("""(?s)'p1' '([0-9a-f]{64})' '-'.*\) && (.*)$""").find(command)?.takeIf { "herdrdroid-check" in command }?.let { m ->
                occupantChecks++
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(paneOn(checkTerminal ?: remoteTerminal ?: terminal)))
                if (now != m.groupValues[1]) { occupantRefused++; return ExecResult(com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.OCCUPANT_REFUSED_MARK + "\n", "") }
                var out = ""
                var last = ok("")
                for (part in m.groupValues[2].split(" && ")) {
                    if (part.startsWith("echo ")) { out += part.removePrefix("echo ") + "\n"; continue }
                    last = direct(part); if (last.exit != 0) break
                }
                return last.copy(out = out + last.out)
            }
            if (com.billmongan.herdrdroid.herdr.CARD_PASSED_MARK in command && "'pane' 'run' 'p1'" in command) {
                duringCodexCheck?.invoke()
                val exact = com.billmongan.herdrdroid.herdr.codexSteeringGuard(frame)
                val who = com.billmongan.herdrdroid.herdr.cardOccupantDigest(
                    org.json.JSONObject(paneOn(checkTerminal ?: remoteTerminal ?: terminal)),
                )
                if ("'$who' '$exact'" !in command) return ExecResult(
                    com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT,
                    com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "",
                )
                writes += "submit:" + command.substringAfter("'pane' 'run' 'p1' ").removeSurrounding("'")
                return ExecResult(promptExit, com.billmongan.herdrdroid.herdr.CARD_PASSED_MARK + "\n", "")
            }
            return direct(command)
        }

        private fun direct(command: String): ExecResult = when {
            command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":${paneOn(remoteTerminal ?: terminal)}}}""")
            command.contains("'pane' 'read' 'p1'") -> { duringRead?.also { duringRead = null }?.invoke(); ok(frame) }
            command.contains("'agent' 'prompt' 'p1' ") -> {
                if (failSends) ExecResult(1, "", "fixture refused") else {
                    writes += "prompt:" + command.substringAfter("'p1' ").removeSurrounding("'")
                    if (promptExit != 0) ExecResult(promptExit, "", "fixture write lost") else ok("")
                }
            }
            command.contains("'pane' 'run' 'p1' ") -> {
                if (failSends) ExecResult(1, "", """{"error":{"code":"pane_not_found","message":"pane p1 not found"}}""") else {
                    writes += "submit:" + command.substringAfter("'pane' 'run' 'p1' ").removeSurrounding("'")
                    ok("")
                }
            }
            command.contains("'pane' 'send-text' 'p1' ") -> {
                if (failSends) ExecResult(1, "", "fixture refused") else {
                    writes += "text:" + command.substringAfter("'p1' ").removeSurrounding("'")
                    ok("")
                }
            }
            command.contains("'pane' 'send-keys' 'p1' ") -> {
                val keys = command.substringAfter("'p1' ").replace("'", "")
                writes += "keys:$keys"
                if (keys == "ctrl+b" && dropAtCtrlB) throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("reset at ctrl+b"))
                if (keys == "ctrl+b") afterCtrlB?.let { frame = it }
                ok("")
            }
            else -> ok("")
        }

        private val pane get() = paneOn(terminal)
        private fun paneOn(t: String): String {
            val status = when (statusNow) {
                Status.IDLE -> "idle"
                Status.DONE -> "done"
                Status.WORKING -> "working"
                else -> "blocked"
            }
            val pane = org.json.JSONObject("""{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"$status","cwd":"/fixture","terminal_id":"$t","scroll":{"offset_from_bottom":0}}""")
            foregroundCwd?.let { pane.put("foreground_cwd", it) }
            reportedSession?.let {
                pane.put("agent_session", org.json.JSONObject().put("kind", "id").put("agent", agent).put("value", it))
            }
            return pane.toString()
        }
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    @Test fun replacedLinkRechecksTheMessageAndTheAnswer() {
        for (answer in listOf(false, true)) fixture("claude", working.replace("esc to interrupt", "")) {
            status(Status.IDLE)
            shown()
            val target = checkNotNull(vm.pane("p1"))
            var checks = 0
            val bound = if (answer) AppViewModel.BoundSend(target, "Review", atScreen = { _, _ -> checks++; "Review" }) else null
            cutBeforeWrite = true
            vm.sendMessage(target, "Review", bound = bound)
            drainUntil { vm.error != null || writes.isNotEmpty() }
            assertNull(vm.error)
            drain()
            assertEquals(listOf("prompt:Review"), writes)
            assertTrue(occupantChecks > 0)
            if (answer) assertEquals(2, checks)
        }
    }

    @Test fun replacedLinkRechecksTheSteer() = fixture("codex", codexBusy) {
        cutBeforeWrite = true
        vm.sendQueuedNow(queue("Review"))
        vm.confirmSendNow()
        drainUntil { vm.queued.isEmpty() }
        assertNull(vm.error)
        assertEquals(listOf("submit:Review"), writes)
    }

    @Test fun lostReplyDoesNotRetypeAMessageOrAnswer() {
        for (answer in listOf(false, true)) fixture("claude", working.replace("esc to interrupt", "")) {
            status(Status.IDLE)
            shown()
            val target = checkNotNull(vm.pane("p1"))
            val bound = if (answer) AppViewModel.BoundSend(target, "Review", atScreen = { _, _ -> "Review" }) else null
            cutAfterWrite = true
            vm.sendMessage(target, "Review", bound = bound)
            drainUntil { writes.isNotEmpty() }
            drain(200)
            assertNull(vm.error)
            assertEquals(listOf("prompt:Review"), writes)
        }
    }

    @Test fun aBreakReadingTheComposerNeverTypesIntoAReplacementPane() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        duringRead = {
            remoteTerminal = "replacement"
            connection = Any()
            throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
        }
        vm.sendMessage(checkNotNull(vm.pane("p1")), "Review")
        drainUntil { vm.composerDraft("p1") == "Review" }
        assertTrue(writes.isEmpty())
    }

    @Test fun aBreakBeforeSubmissionRechecksTheOriginalRecipient() {
        for (answer in listOf(false, true)) fixture("claude", working.replace("esc to interrupt", "")) {
            status(Status.IDLE)
            shown()
            val target = checkNotNull(vm.pane("p1"))
            val bound = if (answer) AppViewModel.BoundSend(target, "Review", atScreen = { _, _ -> "Review" }) else null
            breakSocket = true
            cutBeforeWrite = true
            vm.sendMessage(target, "Review", bound = bound)
            drainUntil { writes.isNotEmpty() }
            drain()
            assertNull(vm.error)
            assertNull(vm.notice)
            assertEquals(listOf("prompt:Review"), writes)
        }
    }

    @Test fun aFreshLinkNeverSendsToAReplacementOccupant() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        cutBeforeWrite = true
        afterCut = { remoteTerminal = "replacement" }
        vm.sendMessage(checkNotNull(vm.pane("p1")), "Review")
        drainUntil { vm.composerDraft("p1") == "Review" }
        assertTrue(writes.isEmpty())
    }

    @Test fun aBrokenSteerGoesOnlyOnceOnEitherSideOfSubmission() {
        for (before in listOf(true, false)) fixture("codex", codexBusy) {
            breakSocket = true
            cutBeforeWrite = before
            cutAfterWrite = !before
            vm.sendQueuedNow(queue("Review"))
            vm.confirmSendNow()
            drainUntil { vm.queued.isEmpty() || vm.queued.single().mayHaveSent }
            vm.queuePass()
            drain()
            assertNull(vm.error)
            assertNull(vm.notice)
            assertEquals(listOf("submit:Review"), writes)
            if (!before) assertTrue(vm.queued.single().mayHaveSent)
        }
    }

    @Test fun anInterruptedUploadGivesTheChatOnlyTheVerifiedFile() = fixture("claude", working) {
        cutUpload = true
        var path: String? = null
        val client = checkNotNull(vm.herdr)
        vm.viewModelScope.launch {
            path = vm.uploadForSend(client, vm.current?.id, "sample.txt", byteArrayOf(1, 2, 3)).path
        }
        drainUntil { path != null }
        assertEquals(2, uploadAttempts)
        assertEquals("/inbox/checked.txt", path)
        assertNull(vm.error)
    }

    @Test fun reconnectInBackgroundWaitsForForegroundOrWatching() = fixture("claude", working) {
        vm.foreground = false
        state("link", Link.OFFLINE)
        queue("After reconnect")
        drain(200)
        frame = working.replace("esc to interrupt", "")
        status(Status.IDLE)
        state("link", Link.CONNECTED)
        drain(200)
        assertEquals(0, lists)
        assertTrue(writes.isEmpty())
        vm.foreground = true
        // There is no Activity frame in this fixture to publish the foreground change to snapshotFlow.
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        drainUntil { vm.queued.isEmpty() && writes.isNotEmpty() }
        assertEquals(listOf("prompt:After reconnect"), writes)
    }

    @Test fun resumeWithoutWatchingDrainsTwoRowsAcrossTurns() = fixture("claude", working) {
        vm.foreground = false
        queue("First")
        queue("Second")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertEquals(0, lists)
        assertTrue(writes.isEmpty())
        vm.foreground = true
        // There is no Activity frame in this fixture to publish the foreground change to snapshotFlow.
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        frame = working.replace("esc to interrupt", "")
        status(Status.IDLE)
        drainUntil { writes.isNotEmpty() }
        assertEquals(listOf("prompt:First"), writes)
        status(Status.WORKING)
        frame = working
        drain(200)
        assertEquals(listOf("prompt:First"), writes)
        frame = working.replace("esc to interrupt", "")
        status(Status.DONE)
        drainUntil { vm.queued.isEmpty() && writes.size >= 2 }
        drain(200)
        assertEquals(listOf("prompt:First", "prompt:Second"), writes)
    }

    @Test fun immediateBusyCodexRechecksWithoutCachedProof() = fixture("codex", codexBusy) {
        val first = queue("First")
        val second = queue("Second")
        vm.sendQueuedNow(second)
        assertNull(vm.sendNowConfirm)
        vm.sendQueuedNow(first)
        assertNotNull(vm.sendNowConfirm)
        vm.confirmSendNow()
        vm.confirmSendNow()
        drainUntil { vm.queued.size == 1 }
        assertEquals(listOf("submit:First"), writes)
        assertEquals(second.id, vm.queued.single().id)
    }

    @Test fun immediateBusyCodexRefusesLiveDraftWithoutCachedProof() = fixture("codex", codexDraft) {
        vm.sendQueuedNow(queue("First"))
        assertNotNull(vm.sendNowConfirm)
        vm.confirmSendNow()
        drainUntil { vm.queued.single().tries > 0 }
        assertTrue(writes.isEmpty())
        assertFalse(vm.queued.single().mayHaveSent)
    }

    @Test fun regularQueuePassChecksBusyCodexWithoutATapAndKeepsOrder() = fixture("codex", codexDraft) {
        vm.screen = Screen.Agent("other")
        queue("First")
        queue("Second")
        vm.queuePass()
        drainUntil { vm.queued.none { it.sending } }
        assertTrue(writes.isEmpty())
        assertFalse(vm.queued.first().needsTap)
        frame = codexBusy
        vm.queuePass()
        drainUntil { vm.queued.size == 1 }
        assertEquals("Second", vm.queued.single().text)
        assertEquals(listOf("submit:First"), writes)
    }

    @Test fun periodicPassLeavesCommandsAndMultilineChatWaiting() = fixture("codex", codexBusy) {
        vm.enqueue("p1", "status", command = true)
        vm.queuePass()
        drain()
        assertTrue(writes.isEmpty())
        vm.cancelQueued(vm.queued.single())
        queue("First line\nSecond line")
        vm.queuePass()
        drain()
        assertTrue(writes.isEmpty())
        assertEquals("First line\nSecond line", vm.queued.single().text)
    }

    @Test fun periodicPassCannotReplayAnUnconfirmedBusySend() = fixture("codex", codexBusy) {
        promptExit = 1
        queue("Only once")
        vm.queuePass()
        drainUntil { vm.queued.singleOrNull()?.mayHaveSent == true }
        vm.queuePass()
        drain()
        assertEquals(listOf("submit:Only once"), writes)
    }

    @Test fun sendWhenReadyWaitsForAProvenComposerAndSubmitsOnlyOnce() = fixture("codex", codexDraft) {
        val row = queue("Use this example.")
        vm.sendWhenReady(row)
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        assertTrue(vm.queued.single().steerWhenReady)
        assertTrue(writes.isEmpty())
        frame = codexBusy
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        drainUntil { vm.queued.isEmpty() }
        assertNull(vm.sendNowConfirm)
        assertEquals(listOf("submit:Use this example."), writes)
    }

    @Test fun longOrMultilineMessagesWaitForIdleWithoutRepeatedAttempts() = fixture("codex", codexBusy) {
        vm.sendWhenReady(queue("First line\nSecond line"))
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        val row = vm.queued.single()
        assertFalse(row.steerWhenReady)
        assertTrue(row.note.orEmpty().contains("idle"))
        assertTrue(writes.isEmpty())
    }

    @Test fun uncertainInterjectionStopsAutomaticDelivery() = fixture("codex", codexBusy) {
        vm.sendWhenReady(queue("Only once"))
        promptExit = 1
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        drainUntil { vm.queued.singleOrNull()?.mayHaveSent == true }
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        vm.sendWhenReady(vm.queued.single())
        assertNotNull(vm.resendConfirm)
        assertEquals(listOf("submit:Only once"), writes)
    }

    @Test fun sendWhenReadyNeverOvertakesOrFollowsAnotherSession() = fixture("codex", codexBusy) {
        val first = queue("First")
        vm.sendWhenReady(queue("Second"))
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        drain()
        assertTrue(writes.isEmpty())
        vm.cancelQueued(first)
        terminal = "other"
        status(Status.WORKING)
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        drainUntil { vm.queued.isEmpty() }
        assertTrue(writes.isEmpty())
        assertTrue(vm.composerDraft("p1").contains("Second"))
    }

    @Test fun codexRealReadKeepsPlainScreenAndVerifiedBusySendMenu() = fixture("codex", codexBusy) {
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        assertEquals("p1", vm.paneTextPane)
        assertFalse(vm.paneText.contains('\u001b'))
        assertTrue(vm.paneText.contains("Working"))
        assertTrue(vm.queuedSendAvailable(vm.pane("p1"), Status.WORKING, vm.paneText))
        vm.sendQueuedNow(queue("Switch to the small example."))
        assertNotNull(vm.sendNowConfirm)
        assertTrue(writes.isEmpty())
    }

    @Test fun codexBusySendProofExpiresOnReplacementOrUnprovenRead() = fixture("codex", codexBusy) {
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        assertTrue(vm.queuedSendAvailable(vm.pane("p1"), Status.WORKING, vm.paneText))
        terminal = "replacement"
        status(Status.WORKING)
        assertFalse(vm.queuedSendAvailable(vm.pane("p1"), Status.WORKING, vm.paneText))

        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        assertTrue(vm.queuedSendAvailable(vm.pane("p1"), Status.WORKING, vm.paneText))
        frame = codexDraft
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        assertFalse(vm.queuedSendAvailable(vm.pane("p1"), Status.WORKING, vm.paneText))
        assertTrue(writes.isEmpty())
    }

    @Test fun codexTickBetweenAppReadAndHostCheckStillSendsOnce() = fixture("codex", codexBusy) {
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        vm.sendQueuedNow(queue("Switch to the small example."))
        duringCodexCheck = { frame = frame.replace("0s", "1s") }
        vm.confirmSendNow()
        drainUntil { vm.queued.isEmpty() }
        assertEquals(listOf("submit:Switch to the small example."), writes)
    }

    @Test fun codexBusySendConfirmsAndUsesOneNativeSubmit() = fixture("codex", codexBusy) {
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        vm.sendQueuedNow(queue("Switch to the small example."))
        assertTrue(writes.isEmpty())
        assertNotNull(vm.sendNowConfirm)
        vm.confirmSendNow()
        drainUntil { vm.queued.isEmpty() }
        assertEquals(listOf("submit:Switch to the small example."), writes)
    }

    @Test fun codexDraftAppearingAtTheHostCheckLeavesTheQueueUntouched() = fixture("codex", codexBusy) {
        kotlinx.coroutines.runBlocking { vm.readPane("p1") }
        vm.sendQueuedNow(queue("Switch to the small example."))
        assertNotNull(vm.sendNowConfirm)
        duringCodexCheck = { frame = codexDraft }
        vm.confirmSendNow()
        drainUntil { vm.queued.single().tries > 0 }
        assertTrue(writes.isEmpty())
        assertFalse(vm.queued.single().mayHaveSent)
        assertFalse("it goes by itself once the draft is gone", vm.queued.single().needsTap)
    }

    /**
     * 2.2.8 (Codex's review 1): a message sent while a question card is open waits, bound to the pane's
     * occupant. Once the question is answered it goes, once, to that occupant.
     */
    @Test fun aMessageQueuedBehindACardGoesOnceAfterTheCard() = fixture("claude",
        checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd()) {
        // 2.2.14: a real dialog on screen holds it (herdr's blocked status alone, with the empty composer
        // back and no dialog, no longer does: see ComposerUnblock2214Test).
        status(Status.NEEDS_YOU)
        shown()
        vm.enqueue("p1", "after the question", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        repeat(2) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4)); Thread.sleep(5) }
        assertTrue("held while the question is open", writes.isEmpty())
        frame = working.replace("esc to interrupt", "")
        shown()
        status(Status.IDLE)
        drainUntil { writes.isNotEmpty() }
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4)); Thread.sleep(5) }
        assertEquals("delivered once", listOf("prompt:after the question"), writes)
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun staleComposerTapDoesNotQueueForAReplacementOccupant() = fixture("claude", working) {
        val displayed = vm.pane("p1")
        val serverId = vm.current?.id
        terminal = "replacement"
        status(Status.NEEDS_YOU)
        assertFalse(vm.enqueue("p1", "for the first session", behindQuestion = true,
            displayedPane = displayed, displayedServer = serverId))
        assertFalse(vm.enqueue("p1", "unattributed", behindQuestion = true))
        assertTrue(vm.queued.isEmpty())
        assertTrue(writes.isEmpty())
    }

    /** The same, with another session in the pane by then: nothing goes to it, and the text is back in the box. */
    @Test fun aMessageQueuedBehindACardNeverGoesToAReplacement() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.NEEDS_YOU)
        shown()
        vm.enqueue("p1", "for the first session only", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        assertNotNull(vm.queued.single().occupant)
        terminal = "replacement"
        status(Status.IDLE)
        var noted = false
        repeat(12) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); Thread.sleep(5)
            if (vm.sendNoticeFor("p1") == QUEUED_OCCUPANT_CHANGED) noted = true
        }
        assertTrue("nothing sent to the replacement", writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertEquals("for the first session only", vm.composerDraft("p1"))
        assertTrue("the note says so", noted)
        // Send now on a row bound to the old occupant sends nothing either.
        terminal = "t1"
        status(Status.NEEDS_YOU)
        vm.setComposerDraft("p1", "")
        vm.enqueue("p1", "second", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        terminal = "other"
        status(Status.IDLE)
        vm.sendQueuedNow(vm.queued.single())
        drain()
        assertTrue(writes.isEmpty())
        assertEquals("second", vm.composerDraft("p1"))
        // A message queued with no question open is not bound (as before 2.2.8).
        vm.enqueue("p1", "unbound")
        assertNull(vm.queued.single { it.text == "unbound" }.occupant)
    }

    /**
     * 2.2.8 (Codex's re-review): the occupant is checked again at the write itself. Another session takes
     * the pane while the send reads its screen: nothing is typed, and the text is back in the box.
     */
    @Test fun aBoundMessageIsCheckedAgainRightBeforeTheWrite() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        vm.enqueue("p1", "only for the first session", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        duringRead = { terminal = "replacement"; status(Status.IDLE) }
        vm.sendQueuedImmediately(vm.queued.single())
        var noted = false
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(2)
            if (vm.sendNoticeFor("p1") == QUEUED_OCCUPANT_CHANGED) noted = true
        }
        assertTrue("nothing typed to the replacement", writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertTrue(vm.pendingSends.isEmpty())
        assertEquals("only for the first session", vm.composerDraft("p1"))
        assertTrue(noted)
    }

    /**
     * 2.2.8 (Codex's re-review 2): the computer's occupant changes while the app's pane list stays as it
     * was. The send reads the occupant on its own connection: nothing is typed, the text is back in the box.
     */
    @Test fun aRemoteOccupantChangeTheListHasNotSeenStopsABoundSend() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        vm.enqueue("p1", "only for the first session", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        remoteTerminal = "replacement"
        vm.sendQueuedImmediately(vm.queued.single())
        var noted = false
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(2)
            if (vm.sendNoticeFor("p1") == QUEUED_OCCUPANT_CHANGED) noted = true
        }
        assertEquals("the app's list never saw it", "t1", vm.pane("p1")?.terminalId)
        assertTrue("nothing typed to the replacement", writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertTrue(vm.pendingSends.isEmpty())
        assertEquals("only for the first session", vm.composerDraft("p1"))
        assertTrue(noted)
    }

    /** The same change, seen only by the check on the computer in the write's own command: refused there. */
    @Test fun theComputerRefusesABoundWriteToAnotherOccupant() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        vm.enqueue("p1", "only for the first session", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        checkTerminal = "replacement"
        vm.sendQueuedImmediately(vm.queued.single())
        var noted = false
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(2)
            if (vm.sendNoticeFor("p1") == QUEUED_OCCUPANT_CHANGED) noted = true
        }
        assertEquals(1, occupantRefused)
        assertTrue("nothing typed to the replacement", writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertTrue(vm.pendingSends.isEmpty())
        assertEquals("only for the first session", vm.composerDraft("p1"))
        assertTrue(noted)
    }

    private fun Fixture.refreshAfterMove(nextAgent: String) {
        val before = lists
        foregroundCwd = "/fixture/job-dir"
        agent = nextAgent
        val refresh = vm.viewModelScope.launch { vm.refreshPanes(allowBackground = true) }
        drainUntil { refresh.isCompleted }
        assertFalse(refresh.isCancelled)
        assertTrue(lists > before)
        val fresh = checkNotNull(vm.pane("p1"))
        assertEquals("/fixture/job-dir", fresh.cwd)
        assertEquals(nextAgent, fresh.agent)
        assertEquals(reportedSession, fresh.sessionId)
    }

    @Test fun sameAgentGetsBoundMessageAfterFolderChange() = fixture("claude", working.replace("esc to interrupt", "")) {
        reportedSession = "session-a"
        status(Status.IDLE)
        shown()
        val original = checkNotNull(vm.pane("p1"))
        assertTrue(vm.enqueue("p1", "after move", behindQuestion = true, displayedPane = original, displayedServer = vm.current?.id))
        val row = vm.queued.single()
        refreshAfterMove("claude")
        val fresh = checkNotNull(vm.pane("p1"))
        assertEquals(original.terminalId, fresh.terminalId)
        assertEquals("session-a", original.sessionId)
        assertEquals(original.sessionId, fresh.sessionId)
        vm.sendQueuedNow(row)
        drainUntil { vm.queued.isEmpty() }
        assertEquals(listOf("prompt:after move"), writes)
        assertEquals(1, occupantChecks)
        assertEquals(0, occupantRefused)
    }

    @Test fun anotherFolderChangeAfterRefreshStopsTheBoundWrite() = fixture("claude", working.replace("esc to interrupt", "")) {
        reportedSession = "session-a"
        status(Status.IDLE)
        shown()
        assertTrue(vm.enqueue("p1", "check again", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id))
        val row = vm.queued.single()
        refreshAfterMove("claude")
        foregroundCwd = "/fixture/another-job"
        vm.sendQueuedNow(row)
        drainUntil { vm.composerDraft("p1") == "check again" }
        assertTrue(writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun changedAgentAfterFolderMoveGetsNothing() = fixture("claude", working.replace("esc to interrupt", "")) {
        reportedSession = "session-a"
        status(Status.IDLE)
        shown()
        assertTrue(vm.enqueue("p1", "stay with claude", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id))
        val row = vm.queued.single()
        refreshAfterMove("codex")
        vm.sendQueuedNow(row)
        drainUntil { vm.composerDraft("p1") == "stay with claude" }
        assertTrue(vm.queued.isEmpty())
        assertTrue(writes.isEmpty())
    }

    private fun checkFolderChangeRefused(before: String?, after: String?) =
        fixture("claude", working.replace("esc to interrupt", "")) {
            reportedSession = before
            status(Status.IDLE)
            shown()
            val original = checkNotNull(vm.pane("p1"))
            assertEquals(before, original.sessionId)
            assertTrue(vm.enqueue("p1", "keep private", behindQuestion = true, displayedPane = original, displayedServer = vm.current?.id))
            val row = vm.queued.single()
            reportedSession = after
            refreshAfterMove("claude")
            assertEquals(original.terminalId, vm.pane("p1")?.terminalId)
            vm.sendQueuedNow(row)
            drainUntil { vm.queued.isEmpty() }
            assertTrue(writes.isEmpty())
            assertEquals("keep private", vm.composerDraft("p1"))
        }

    @Test fun folderChangeWithoutSessionReturnsDraft() = checkFolderChangeRefused(null, null)

    @Test fun folderChangeWithReplacementSessionReturnsDraft() = checkFolderChangeRefused("session-a", "session-b")

    /** With the occupant unchanged, the bound write goes once, behind the check on the computer. */
    @Test fun aBoundWriteGoesBehindTheComputersCheck() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        vm.enqueue("p1", "for this session", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        vm.sendQueuedImmediately(vm.queued.single())
        drainUntil { writes.isNotEmpty() }
        assertEquals(listOf("prompt:for this session"), writes)
        assertEquals(1, occupantChecks)
        assertEquals(0, occupantRefused)
    }

    /**
     * 2.2.8 (Codex's re-review 3): the write itself fails with 5 after the check passed. That is not a
     * refusal: the message may have gone in, so it is kept as maybe sent and never put back as unsent.
     */
    @Test fun aWriteThatFailsAfterTheCheckIsMaybeSentNotRestored() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        promptExit = com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT
        // Send now: the queued row stays, marked as maybe sent.
        vm.enqueue("p1", "maybe it went", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        vm.sendQueuedNow(vm.queued.single())
        drainUntil { vm.queued.singleOrNull()?.mayHaveSent == true }
        assertEquals(listOf("prompt:maybe it went"), writes)
        assertTrue(vm.queued.single().note.orEmpty().startsWith("It may have reached the agent"))
        assertEquals("not put back as unsent", "", vm.composerDraft("p1"))
        assertTrue(vm.sendNoticeFor("p1") != QUEUED_OCCUPANT_CHANGED)
        // Both routes retain the original queued row until confirmed, with no second pending copy.
        vm.cancelQueued(vm.queued.single())
        writes.clear()
        vm.enqueue("p1", "maybe again", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        vm.sendQueuedImmediately(vm.queued.single())
        drainUntil { vm.queued.singleOrNull()?.mayHaveSent == true }
        val retained = vm.queued.single()
        assertEquals("maybe again", retained.text)
        assertTrue(retained.stuck)
        assertTrue(retained.note.orEmpty().startsWith("It may have reached the agent"))
        assertTrue(vm.pendingSends.isEmpty())
        assertEquals("", vm.composerDraft("p1"))
        vm.queuePass()
        vm.sendQueuedImmediately(retained)
        assertNotNull(vm.resendConfirm)
        assertEquals(listOf("prompt:maybe again"), writes)
    }

    /** The check's own refusal (its line, then 5) is still told apart: nothing typed, back in the box. */
    @Test fun theChecksRefusalIsStillToldApart() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        checkTerminal = "replacement"
        vm.enqueue("p1", "not for the replacement", behindQuestion = true, displayedPane = vm.pane("p1"), displayedServer = vm.current?.id)
        vm.sendQueuedNow(vm.queued.single())
        drainUntil { vm.composerDraft("p1") == "not for the replacement" }
        assertTrue(writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun theFixtureScreensAreCleanWorkingClaudeScreens() {
        for (s in listOf(working, withHint)) {
            assertNull(detectPrompt(s, false, "claude"))
            assertEquals("", inputLineOf(s, "claude"))
        }
    }

    /** 2.2.13: Send now never presses Ctrl+B for Claude, hint or not; it asks the Force Send question. */
    @Test fun claudeWithTheBackgroundHintGetsNoCtrlBFromSendNow() = fixture("claude", withHint) {
        shown()
        val q = queue("look at the logs")
        vm.sendQueuedNow(q)
        drain(400)
        assertEquals(q.id, vm.sendNowConfirm?.id)
        assertTrue("no key and no text", writes.isEmpty())
    }

    @Test fun claudeWithoutTheHintAsksForceSendFirst() = fixture("claude", working) {
        shown()
        val q = queue("next step")
        vm.sendQueuedNow(q)
        drain()
        assertEquals(q.id, vm.sendNowConfirm?.id)
        assertTrue("nothing typed before Send anyway", writes.isEmpty())
        vm.cancelSendNow()
        drain()
        assertNull(vm.sendNowConfirm)
        assertEquals(1, vm.queued.size)
        assertTrue(writes.isEmpty())

        vm.sendQueuedNow(vm.queued.single())
        drain()
        vm.confirmSendNow()
        drainUntil { vm.queued.isEmpty() }
        assertEquals(listOf("prompt:next step"), writes)
    }

    @Test fun anAgentThatTakesNoInputWhileWorkingKeepsItQueuedAndSaysWhy() = fixture("pi", "• Working (12s • esc to interrupt)\n\n› ") {
        shown()
        val q = queue("when you can")
        vm.sendQueuedNow(q)
        drain()
        assertTrue(writes.isEmpty())
        assertNull(vm.sendNowConfirm)
        val left = vm.queued.single()
        assertTrue(left.note.orEmpty(), left.note.orEmpty().contains("stays queued"))
        assertFalse(left.sending)
    }

    @Test fun aDeliveredSendLeavesTheQueueAndAFailedOneStaysMarked() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        failSends = true
        val q = queue("first try")
        vm.sendQueuedNow(q)
        drainUntil { vm.queued.single().tries > 0 }
        val kept = vm.queued.single()
        assertFalse(kept.sending)
        assertFalse("nothing reached the computer", kept.mayHaveSent)
        assertTrue(writes.isEmpty())
        assertTrue("no second row for the same message", vm.removableSendsFor("p1").isEmpty())

        failSends = false
        vm.sendQueuedNow(kept)
        drainUntil { vm.queued.isEmpty() }
        assertEquals(listOf("prompt:first try"), writes)
    }

    /** A draft typed at the computer, in plain text (the fixture's own "❯" row is grey, which reads as a placeholder). */
    private fun drafted(screen: String) = com.billmongan.herdrdroid.herdr.stripAnsi(screen).lines()
        .joinToString("\n") { if (it.trimStart().startsWith("❯")) "❯ half typed" else it }

    @Test fun aDraftOrAQuestionStopsSendNow() = fixture("claude", drafted(withHint)) {
        assertEquals("half typed", inputLineOf(frame, "claude"))
        shown()
        val q = queue("not over a draft")
        vm.sendQueuedNow(q)
        drain()
        assertTrue("no Ctrl+B and no text over a draft", writes.isEmpty())
    }

    /** Pre-review L1: a row whose attempt was dropped without a word is free again after a while. */
    @Test fun aStuckSendingRowIsFreeAgain() {
        val stuck = AppViewModel.QueuedPrompt(1L, "s", "p1", "x", sending = true, sendingSince = 1_000L)
        assertTrue(stuck.inFlight(now = 1_000L + 60_000L))
        assertFalse(stuck.inFlight(now = 1_000L + AppViewModel.QueuedPrompt.SENDING_STALE_MS))
    }

    /** Pre-review L3: a row that may have gone in asks before it is sent again. */
    @Test fun aRowThatMayHaveGoneInAsksFirst() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        shown()
        val q = queue("maybe sent")
        state("queued", vm.queued.map { it.copy(mayHaveSent = true) })
        vm.sendQueuedNow(vm.queued.single())
        drain()
        assertEquals(q.id, vm.resendConfirm?.id)
        assertTrue(writes.isEmpty())
        vm.cancelResend()
        vm.sendQueuedImmediately(vm.queued.single())
        drain()
        assertTrue(writes.isEmpty())
        vm.confirmResend()
        drainUntil { vm.queued.isEmpty() }
        assertEquals(listOf("prompt:maybe sent"), writes)
    }

    @Test fun unconfirmedPendingResendNeedsConfirmationAndUsesSameRecipient() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        val original = checkNotNull(vm.pane("p1"))
        val row = AppViewModel.PendingSend(1, "p1", "maybe delivered", System.currentTimeMillis(), 0,
            undelivered = true, serverId = "fixture", recipient = original)
        state("pendingSends", listOf(row))
        vm.setComposerDraft("p1", "different draft")

        vm.askPendingResend(row.id)
        assertEquals(row, vm.pendingResend)
        assertTrue(writes.isEmpty())
        vm.cancelResend()
        vm.confirmResend()
        assertTrue(writes.isEmpty())
        assertEquals(listOf(row), vm.pendingSends)

        vm.askPendingResend(row.id)
        terminal = "replacement"
        status(Status.IDLE)
        vm.confirmResend()
        assertTrue(writes.isEmpty())
        // 2.2.20: the row says why it did not go.
        assertEquals(listOf(row), vm.pendingSends.map { it.copy(said = null) })
        assertTrue(vm.pendingSends.single().said.orEmpty().startsWith("Not sent"))

        terminal = "t1"
        status(Status.IDLE)
        vm.askPendingResend(row.id)
        vm.confirmResend()
        vm.confirmResend()
        drainUntil { writes.isNotEmpty() }
        assertEquals(listOf("prompt:maybe delivered"), writes)
        assertTrue(occupantChecks > 0)
        assertEquals("different draft", vm.composerDraft("p1"))
    }

    @Test fun aRefusedResendKeepsTheOriginalRowAndDoesNotQueue() = fixture("claude", working.replace("esc to interrupt", "")) {
        status(Status.IDLE)
        val row = AppViewModel.PendingSend(1, "p1", "maybe delivered", System.currentTimeMillis(), 0,
            undelivered = true, serverId = "fixture", recipient = vm.pane("p1"))
        state("pendingSends", listOf(row))
        vm.askPendingResend(row.id)
        checkTerminal = "replacement on the host"
        vm.confirmResend()
        drainUntil { vm.pendingSends.singleOrNull()?.held != null }
        assertEquals(row.id, vm.pendingSends.single().id)
        assertTrue(vm.pendingSends.single().canResend)
        assertEquals(0, vm.queuedCount)
        assertTrue(writes.isEmpty())
        assertEquals(1, occupantRefused)
    }

    @Test fun eachResendConfirmationReplacesThePreviousKind() = fixture("claude", working) {
        val pending = AppViewModel.PendingSend(1, "p1", "pending", 0L, 0, undelivered = true,
            serverId = "fixture", recipient = vm.pane("p1"))
        state("pendingSends", listOf(pending))
        val queued = queue("queued").copy(mayHaveSent = true)
        state("queued", listOf(queued))

        vm.askPendingResend(pending.id)
        vm.sendQueuedImmediately(queued)
        assertNull(vm.pendingResend)
        assertEquals(queued, vm.resendConfirm)

        vm.askPendingResend(pending.id)
        assertEquals(pending, vm.pendingResend)
        assertNull(vm.resendConfirm)

        vm.sendQueuedNow(queued)
        assertNull(vm.pendingResend)
        assertEquals(queued, vm.resendConfirm)
        assertTrue(writes.isEmpty())
    }

    @Test fun reconnectPendingCannotBeResent() = fixture("claude", withHint) {
        val row = AppViewModel.PendingSend(1, "p1", "waiting", 0L, 0, undelivered = true,
            awaitingLink = true, serverId = "fixture", recipient = vm.pane("p1"))
        state("pendingSends", listOf(row))
        vm.askPendingResend(row.id)
        assertNull(vm.pendingResend)
        assertEquals(listOf(row), vm.pendingSends)
        assertTrue(writes.isEmpty())
    }

    /** 2.2.18 (card hd2218-remove-queued): Remove on a "Queued: sends when ready" row deletes it, so it never goes. */
    @Test fun removedQueuedRowIsNeverSentWhenThePaneGoesIdle() = fixture("claude", working) {
        val q = queue("remove me before idle")
        vm.cancelQueued(q)
        assertTrue(vm.queued.isEmpty())
        frame = working.replace("esc to interrupt", "")
        shown()
        status(Status.IDLE)
        repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4)); Thread.sleep(5) }
        assertEquals("nothing sent", emptyList<String>(), writes)
    }

    /** 2.2.20: in front the queue reads the list every 3 s while a row can go by itself, and not at all for rows that need a tap. */
    @Test fun rowsThatNeedATapAreNotPolledFor() = fixture("claude", working) {
        queue("waits for a tap")
        repeat(4) { drain(200) }
        assertTrue("it looks while the row can go", lists > 0)
        state("queued", vm.queued.map { it.copy(needsTap = true, note = "Not sent.") })
        drain(200)
        val before = lists
        repeat(10) { drain(200) }
        assertEquals(before, lists)
        // A tap with no link makes it go by itself again, and the queue looks again.
        state("link", Link.OFFLINE)
        vm.sendQueuedNow(vm.queued.single())
        state("link", Link.CONNECTED)
        repeat(4) { drain(200) }
        assertTrue(lists > before)
    }
}
