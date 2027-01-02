package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.BACKGROUND_REFUSED_EXIT
import com.billmongan.herdrdroid.herdr.BACKGROUND_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.BackgroundStep
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Backgrounder
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.ContextReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.backgroundCheckPasses
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.8 (Muse's review): the view model's Ctrl+B paths, through a fake computer that runs the occupant
 * check and the screen check ([com.billmongan.herdrdroid.herdr.BACKGROUND_CHECK], as
 * [backgroundCheckPasses]) on its own screen at the moment of the key. No key goes when the screen,
 * the occupant, the server or the link changes at any step, and never a blind Ctrl+B.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundVm228Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private companion object {
        fun res(path: String) = checkNotNull(BackgroundVm228Test::class.java.getResource(path)).readText().replace("\r", "")
        val fg = res("/screens/claude/live-2026-11-25-probe/claude-fg1.ansi")
        val moved = res("/screens/claude/live-2026-11-25-probe/claude-after-ctrlb.ansi")
        val dialog = fg.trimEnd() + "\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n\n Esc to cancel · Tab to amend"
        val grokRunning = res("/screens/grok/live-2026-11-25-probe/grok-running.ansi")
        val grokMoved = res("/screens/grok/live-2026-11-25-probe/grok-after-ctrlb.ansi")
        val agyRunning = res("/screens/agy/live-2026-11-25-probe/agy-running.ansi")
        val agyConfirm = res("/screens/agy/live-2026-11-25-probe/agy-after-ctrlb.ansi")
        val agyIdle = res("/screens/agy/live-2026-11-25-probe/agy-after-ctrlb2.ansi")
    }

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try { f.test() } finally {
            com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture(val agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        /** Every key the computer typed. */
        val keys = mutableListOf<String>()
        /** The screen after Ctrl+B (null: unchanged). */
        var afterCtrlB: String? = null
        /** Runs when the computer's own check reads the screen, before it decides (once). */
        var atCheck: (() -> Unit)? = null
        var atClear: (() -> Unit)? = null
        /** 2.2.18: runs after each Backspace write, as the agent redraws its box. */
        var afterClear: (() -> Unit)? = null
        /** 2.2.33: runs once text was typed into the box, as the agent redraws it. */
        var afterType: (() -> Unit)? = null
        var terminal = "t1"
        /** The terminal the computer reports (null: [terminal]). */
        var remoteTerminal: String? = null
        var remoteScroll = 0
        /** 2.2.15: what the computer reports beyond the app's list: the job's folder, the agent session, another agent. */
        var remoteCwd: String? = null
        var remoteSession: String? = null
        var remoteAgent: String? = null
        /** 2.2.15: `pane get` reads that fail before one answers. */
        var failedGets = 0
        /** 2.2.15 integration: the pane is gone from the computer (its `pane get` fails, its list is empty). */
        var paneGone = false
        var checks = 0
        var backgroundFailure: ExecResult? = null
        var reads = 0
        var pushReads = 0
        val prompts = mutableListOf<String>()
        /** Runs once a message was typed, as the agent redraws its screen. */
        var afterPrompt: (() -> Unit)? = null
        /** The computer refuses the message write (nothing is typed). */
        var promptFails = false
        /** The computer has the message write, but its answer waits for this. */
        var writeReply: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var afterRead: (() -> Unit)? = null
        var afterKey: (() -> Unit)? = null
        var beforeNthRead: ((Int) -> Unit)? = null
        var statusNow = Status.WORKING
        /** Runs once, after the first `pane get` the computer answers (the app binding the occupant). */
        var afterFirstGet: (() -> Unit)? = null

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            status(Status.WORKING)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            vm.pushLimits = Backgrounder.Limits(maxPresses = 3, maxReads = 10, pollMs = 10)
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun parkForSwitch() {
            val open = vm.serverLinks.acquire(server) { ssh }
            field("openLink").set(vm, open)
            field("ssh").set(vm, ssh)
            AppViewModel::class.java.getDeclaredMethod("park").apply { isAccessible = true }.invoke(vm)
            vm.reloadServers()
            val check = vm.serverLinks.acquire(server) { error("The health check must reuse the parked link") }
            assertTrue("The old SSH remains available to its watcher", check.ssh === ssh && !ssh.isClosed)
            check.release(park = false)
            assertTrue(ssh.isClosed)
        }

        fun refreshWorkScreen() {
            val read = vm.viewModelScope.launch { vm.refreshWorkScreen("p1") }
            drain()
            assertTrue(read.isCompleted)
        }

        fun status(s: Status) {
            statusNow = s
            state("panes", listOf(com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", agent, s, "", "/fixture", terminalId = terminal)))
        }

        fun replaceServer() = state("current", server.copy(id = "other-fixture"))

        fun startPending() {
            val row = pending("finish the sample")
            vm.sendPendingImmediately(row.text, row.at)
        }

        fun startBackground(push: Boolean) {
            if (push) startPending() else vm.backgroundForeground("p1")
        }

        fun draftCard(text: String) =
            AppViewModel.PaneDraftShown(checkNotNull(vm.cardTarget("p1")), text, actionable = true, clearable = true)

        fun drain(ms: Long = 30, rounds: Int = 60) = repeat(rounds) {
            // No composition runs here, so the view model's snapshotFlow hears of state changes only through this.
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            Thread.sleep(2)
        }

        /** The log reader's answer: nothing new, or (false) a failed read. */
        var logReads = true
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            ok(if (logReads) """{"ok":true,"cur":{"off":1},"reset":false,"items":[]}""" else """{"ok":false,"why":"no log"}""")

        override suspend fun bulk(command: String): ExecResult = ok("""{"result":{"panes":[${paneOn(terminal)}]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin())

        private fun paneListText(): String {
            val panes = if (paneGone) "" else paneOn(remoteTerminal ?: terminal)
            val tabs = if (paneGone) "[]" else """[{"tab_id":"tab","label":"tab"}]"""
            return """{"result":{"panes":[$panes]}}
            |@@herdrdroid-tabs@@ 0
            |{"result":{"tabs":$tabs}}
            """.trimMargin()
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            check(expectedConnection == null || expectedConnection === connection) { "write or read used a replaced connection" }
            fun exactViewportMatches(): Boolean {
                val digest = Regex("""'p1' '([0-9a-f]{64})'(?: bottom)? && echo""").find(command)!!.groupValues[1]
                return digest == com.billmongan.herdrdroid.herdr.sha256Hex(frame.toByteArray())
            }
            fun changed() = ExecResult(com.billmongan.herdrdroid.herdr.CARD_CHANGED_EXIT,
                com.billmongan.herdrdroid.herdr.CARD_REFUSED_MARK + "\n", "")
            if (BACKGROUND_REFUSED_MARK in command) {
                // The occupant check, then the screen check, then the key: as the computer would run them.
                checks++
                backgroundFailure?.let { return it }
                val occupant = Regex("""'p1' '([0-9a-f]{64})' '-'""").find(command)!!.groupValues[1]
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(org.json.JSONObject(paneOn(remoteTerminal ?: terminal)))
                if (now != occupant) return ExecResult(com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT, com.billmongan.herdrdroid.herdr.OCCUPANT_REFUSED_MARK + "\n", "")
                atCheck?.also { atCheck = null }?.invoke()
                val step = BackgroundStep.entries.single { Regex("""'p1' '${it.check}'(?: (?:[0-9a-f]{64}|-)){0,2} && """).containsMatchIn(command) }
                if (!backgroundCheckPasses(step, frame)) return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                // 2.2.13: Claude's check carries the running task's identity (Send now (interrupt): the queued messages) instead of the exact viewport.
                val task = Regex("""'p1' 'claude(?:-queued(?:-edit)?)?' ([0-9a-f]{64})(?: ([0-9a-f]{64}))? && """).find(command)
                if (task != null) {
                    fun refuse() = ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                    if (remoteScroll != 0) return refuse()
                    // The computer's own rules: exactly one running task (or the same queued messages), the one the app saw, and the input box row the app saw.
                    val identity = if (step == BackgroundStep.CLAUDE_QUEUED) com.billmongan.herdrdroid.herdr.claudeQueuedIdentity(frame)
                        else if (step == BackgroundStep.CLAUDE_QUEUED_EDIT) com.billmongan.herdrdroid.herdr.claudeEditableQueue(frame)?.singleOrNull()
                        else com.billmongan.herdrdroid.herdr.claudeRunningTasks(frame).singleOrNull()
                    if (identity == null || task.groupValues[1] != com.billmongan.herdrdroid.herdr.sha256Hex(identity.toByteArray())) return refuse()
                    val region = com.billmongan.herdrdroid.herdr.claudeComposerRegion(frame)
                    if (task.groupValues[2].isNotEmpty() && (region == null || task.groupValues[2] != com.billmongan.herdrdroid.herdr.sha256Hex(region.toByteArray()))) return refuse()
                    // ... and herdr's own status for the pane: only idle or working, as the app requires.
                    if (statusNow != Status.IDLE && statusNow != Status.WORKING) return refuse()
                } else if (remoteScroll != 0) return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                // 2.2.18: every key of the send, in order ("ctrl+x ctrl+s" for Claude Code 2.1.346's send-now).
                keys += command.trimEnd().substringAfterLast("'send-keys' 'p1' ").split("' '").joinToString(" ") { it.trim('\'') }
                afterCtrlB?.let { frame = it }
                afterKey?.invoke()
                return ok(com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n")
            }
            if ("hashlib.sha256(screen)" in command) {
                atClear?.also { atClear = null }?.invoke()
                if (!exactViewportMatches()) return changed()
                keys += "checked-clear"
                return ok("")
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") && paneGone -> ExecResult(1, "", "pane not found")
                "@@herdrdroid-tabs@@" in command -> ok(paneListText())
                command.endsWith("'pane' 'list'") -> ok("""{"result":{"panes":[${if (paneGone) "" else paneOn(remoteTerminal ?: terminal)}]}}""")
                command.endsWith("'pane' 'get' 'p1'") && failedGets > 0 -> { failedGets--; ExecResult(1, "", "timed out") }
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":${paneOn(remoteTerminal ?: terminal)}}}""").also { afterFirstGet?.also { afterFirstGet = null }?.invoke() }
                command.contains("'pane' 'read' 'p1'") -> {
                    reads++
                    if (vm.pushingSends.isNotEmpty()) pushReads++
                    beforeNthRead?.invoke(reads)
                    ok(frame).also { afterRead?.also { afterRead = null }?.invoke() }
                }
                command.contains("'agent' 'prompt' 'p1' ") -> { prompts += command; writeReply?.await(); if (promptFails) ExecResult(1, "", "refused") else ok("").also { afterPrompt?.invoke() } }
                // Refused on the second route too (typed with `pane run`), before anything is typed.
                promptFails && command.contains("'pane' 'run' 'p1' ") ->
                    ExecResult(1, "", """{"error":{"code":"pane_not_found","message":"pane p1 not found"}}""")
                command.contains("'pane' 'send-text' 'p1' ") -> { prompts += command; afterType?.invoke(); ok("") }
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    keys += Regex("""'pane' 'send-keys' 'p1' '([^']+)'""").find(command)?.groupValues?.get(1).orEmpty()
                    if ("'backspace'" in command) afterClear?.invoke()
                    ok("")
                }
                else -> ok("")
            }
        }

        private val statusWord get() = when (statusNow) {
            Status.IDLE -> "idle"
            Status.NEEDS_YOU -> "blocked"
            else -> "working"
        }
        private fun paneOn(t: String): String {
            val a = remoteAgent ?: agent
            val fg = remoteCwd?.let { ""","foreground_cwd":"$it"""" }.orEmpty()
            val session = remoteSession?.let { ""","agent_session":{"agent":"$a","kind":"id","source":"herdr:$a","value":"$it"}""" }.orEmpty()
            return """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$a","agent_status":"$statusWord","cwd":"/fixture"$fg,"terminal_id":"$t","scroll":{"offset_from_bottom":$remoteScroll}$session}"""
        }
        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

        /** What the waiting message's own row says (2.2.20), or "". */
        fun said(text: String) = vm.pendingSends.single { it.text == text }.said.orEmpty()

        /** The notice in p1's chat (2.2.20), or "". */
        fun inPane() = vm.sendNoticeFor("p1").orEmpty()

        /** A message in the agent's own queue, as the chat shows it greyed. */
        fun pending(text: String): AppViewModel.PendingSend {
            val p = AppViewModel.PendingSend(77L, "p1", text, System.currentTimeMillis(), 0, serverId = "fixture")
            state("pendingSends", listOf(p))
            return p
        }
    }

    @Test fun switchingServersKeepsParkedConnectionForItsWatcher() = fixture("claude", fg) {
        parkForSwitch()
    }

    @Test fun blankReadClearsOldWorkScreen() = fixture("claude", fg) {
        refreshWorkScreen()
        assertEquals(fg, vm.workScreens["p1"])
        frame = " "
        refreshWorkScreen()
        assertTrue(vm.workScreens.isEmpty())
    }

    @Test fun oldOccupantReadDoesNotReplaceCurrentWorkScreen() = fixture("claude", fg) {
        afterRead = {
            terminal = "replacement"
            status(Status.WORKING)
        }
        refreshWorkScreen()
        assertTrue(vm.workScreens.isEmpty())
    }

    @Test fun backgroundOnTheRunningPageGoesOnceThroughTheCheckedKey() = fixture("claude", fg) {
        afterCtrlB = moved
        vm.backgroundForeground("p1")
        drain()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun museBackgroundReportsSuccessOnlyForTheSameShell() {
        val foreground = res("/backgrounding/muse-1.4.24/foreground.txt").replace("<running-separator>", "\u2014")
        val background = res("/backgrounding/muse-1.4.24/background.txt")
        fixture("muse", foreground) {
            afterCtrlB = background
            vm.backgroundForeground("p1")
            drain()
            assertEquals(listOf("ctrl+b"), keys)
            assertEquals("Moved to the background.", vm.notice)
        }
        fixture("muse", foreground) {
            afterCtrlB = background.replace("Sleep twenty seconds foreground", "A different command")
            vm.backgroundForeground("p1")
            drain(ms = 75, rounds = 75)
            assertEquals(listOf("ctrl+b"), keys)
            assertTrue(vm.notice.orEmpty().contains("could not verify"))
        }
    }

    @Test fun terminalBackgroundRequiresAndUsesTheVerifiedFrame() = fixture("claude", fg) {
        vm.backgroundTerminalTask("p1", null)
        drain(rounds = 10)
        assertTrue(keys.isEmpty())

        val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
        drain(rounds = 10)
        assertTrue(read.isCompleted)
        val shown = checkNotNull(vm.terminalFrame("p1"))
        afterCtrlB = moved
        vm.backgroundTerminalTask("p1", shown)
        drain()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun cachedTerminalContextDoesNotOverrideNewerSnapshotWhenPaneTextIsBlank() =
        fixture("kiro", res("/screens/kiro/live-2026-11-22-menus/screen.ansi")) {
            val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(read.isCompleted)
            assertTrue(vm.paneText.isBlank())
            assertEquals(null, vm.paneReadProblem)
            val cached = checkNotNull(vm.terminalFrame("p1"))
            assertTrue(cached.capturedAt > 0L)
            val pane = checkNotNull(vm.pane("p1"))
            val now = cached.capturedAt + 10_000L
            assertEquals(3.0, vm.contextFor(pane, cached, now)!!.percent, 0.01)
            state("contextUse", mapOf("kiro" to ContextReading(45.0, cached.capturedAt + 5_000L, 1_000_000L)))
            assertEquals(45.0, vm.contextFor(pane, cached, now)!!.percent, 0.01)
            assertEquals(45.0, vm.contextFor(pane, cached.copy(capturedAt = 0L), now)!!.percent, 0.01)

            state("contextUse", mapOf("kiro" to ContextReading(45.0, cached.capturedAt - 5_000L, 1_000_000L)))
            assertEquals(3.0, vm.contextFor(pane, cached, now)!!.percent, 0.01)
            // 2.2.13 (codex REREVIEW2213T 2a4346ab BLOCK 1): a failed ordinary read no longer hides a good terminal frame.
            state("paneReadProblem", "Screen read failed")
            assertEquals(3.0, vm.contextFor(pane, cached, now)!!.percent, 0.01)
        }

    @Test fun retainedOrdinaryTextDoesNotHideANewerVerifiedTerminalFrame() =
        fixture("kiro", res("/screens/kiro/live-2026-11-22-menus/screen.ansi")) {
            val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(read.isCompleted)
            val cached = checkNotNull(vm.terminalFrame("p1"))
            val pane = checkNotNull(vm.pane("p1"))
            val gauge = Regex("""(·\s*[◔◕◑◐○●]\s*)3%""")
            // The ordinary read last saw 3% before the switch to Terminal view and is retained, non-blank, with no error.
            val before = cached.capturedAt - 60_000L
            fun set(name: String, type: Class<*>, value: Any?) =
                AppViewModel::class.java.getDeclaredMethod(name, type).apply { isAccessible = true }.invoke(vm, value)
            set("setPaneText", String::class.java, cached.text)
            set("setPaneTextPane", String::class.java, "p1")
            set("setPaneTextAt", Long::class.javaPrimitiveType!!, before)
            assertEquals(null, vm.paneReadProblem)
            // Terminal view keeps reading: a newer verified frame shows 45%, and there is no fresh snapshot.
            val newer = cached.copy(text = gauge.replace(cached.text, "$145%"), capturedAt = cached.capturedAt)
            assertTrue("fixture really changes the gauge", newer.text != cached.text)
            val now = cached.capturedAt + 10_000L
            assertEquals(45.0, vm.contextFor(pane, newer, now)!!.percent, 0.01)
            // The same ordinary text with no newer frame still reads 3%, and an ordinary footer ages out like the snapshot.
            assertEquals(3.0, vm.contextFor(pane, null, now)!!.percent, 0.01)
            assertEquals(null, vm.contextFor(pane, null, before + com.billmongan.herdrdroid.herdr.CONTEXT_STALE_MILLIS + 1L))
        }

    @Test fun terminalBackgroundRefusesWhenThePaintedFrameIsClearedBeforePress() = fixture("claude", fg) {
        val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
        drain(rounds = 10)
        assertTrue(read.isCompleted)
        val shown = checkNotNull(vm.terminalFrame("p1"))
        // 2.2.17: the terminal Ctrl+B route is the raw key route, which reads no screen before
        // the key, so the clear lands before the press, as it does when the user leaves Terminal
        // (DisposableEffect) before any key can be pressed. The verified-frame gate refuses.
        vm.clearTerminalFrame()
        vm.backgroundTerminalTask("p1", shown)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(0, checks)
    }

    @Test fun backgroundForAnAgentWhoseMoveCantBeSeenTypesNothing() {
        for (agent in listOf("opencode", "muse", "codex")) fixture(agent, fg) {
            vm.backgroundForeground("p1")
            drain(rounds = 10)
            assertTrue("$agent: no key", keys.isEmpty())
            assertEquals(0, checks)
        }
    }

    @Test fun aDialogThatOpensBeforeTheComputersCheckGetsNoKey() = fixture("claude", fg) {
        atCheck = { frame = dialog }
        vm.backgroundForeground("p1")
        drain()
        assertTrue(keys.isEmpty())
        assertTrue(checks >= 1)
    }

    @Test fun anOccupantChangeBeforeTheKeyGetsNoKey() = fixture("claude", fg) {
        // The computer's pane changes after the app bound the occupant, before the check. 2.2.15 integration: another
        // agent (a restarted terminal of the same Claude is the same occupant, rebound by withKeyRebind).
        afterFirstGet = { remoteAgent = "codex" }
        vm.backgroundForeground("p1")
        drain()
        assertTrue(keys.isEmpty())
        assertTrue(checks >= 1)
    }

    @Test fun backgroundWriteFailuresKeepTheirOutcomeWithoutAnotherKey() {
        val cases = listOf(
            Triple(1, com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK, "Ctrl+B may have reached"),
            Triple(com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT,
                // Final review round 2 (codex R1-5): the computer refused three times while every fresh read showed the
                // same Claude: no replacement claimed, the unread refusal with Try again.
                com.billmongan.herdrdroid.herdr.OCCUPANT_REFUSED_MARK, "couldn't be read"),
            Triple(4, "", "check on the computer failed"),
        )
        for (push in listOf(false)) for ((exit, marker, expected) in cases) fixture("claude", fg) {
            backgroundFailure = ExecResult(exit, marker + "\n", "")
            startBackground(push)
            drain()
            // 2.2.15: a refusal as another occupant is tried again (twice) while a fresh read shows the same agent.
            assertEquals(if (exit == com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT) 3 else 1, checks)
            assertTrue(keys.isEmpty())
            assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains(expected))
        }
    }

    @Test fun sendImmediatelyStopsAtADialogAndWhenTheLinkDrops() = fixture("claude", dialog) {
        val p = pending("wait for the answer")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue("never into a dialog", keys.isEmpty())
        frame = fg
        state("link", Link.OFFLINE)
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue("never without the link", keys.isEmpty())
    }

    @Test fun grokIsMovedThroughItsOwnCheck() = fixture("grok", grokRunning) {
        val p = pending("go on")
        afterCtrlB = grokMoved
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun agyConfirmsBeforeMovingThePendingMessage() = fixture("agy", agyRunning) {
        vm.pushLimits = Backgrounder.Limits(pollMs = 10)
        afterKey = {
            if (keys.size == 1) frame = agyConfirm
            else {
                frame = agyIdle
                status(Status.IDLE)
            }
        }
        startPending()
        drain()
        assertEquals(listOf("ctrl+b", "ctrl+b"), keys)
        assertTrue(said("finish the sample").isEmpty())
        assertTrue(vm.pushingSends.isEmpty())
    }

    @Test fun agyStopsAtSixPressesWhenTheRunningHintPersists() = fixture("agy", agyRunning) {
        vm.pushLimits = Backgrounder.Limits(pollMs = 10)
        startPending()
        drain()
        assertEquals(List(6) { "ctrl+b" }, keys)
        assertTrue(said("finish the sample").contains("hasn't taken the message yet"))
        assertTrue(vm.pushingSends.isEmpty())
    }

    @Test fun afterTheAppReadBothActionsStopOnLocalTargetReplacement() {
        val changes: List<Fixture.() -> Unit> = listOf(
            // 2.2.15 integration: another agent at the computer (the list alone is not the judge; the fresh reads are).
            { remoteAgent = "codex" },
            { connection = Any() },
            { replaceServer() },
            { status(Status.NEEDS_YOU) },
        )
        for (push in listOf(false)) for (change in changes) fixture("claude", fg) {
            afterRead = { change() }
            startBackground(push)
            drain()
            assertTrue("push=$push: the read seam ran", afterRead == null)
            assertEquals("push=$push", emptyList<String>(), keys)
            // Another agent is caught by the computer's own occupant check (one check, no retry for another agent).
            assertTrue("push=$push", checks <= 1)
        }
    }

    @Test fun atTheRemoteCheckBothActionsRefuseAChangedScreenOrOccupant() {
        for (push in listOf(false)) for (replacement in listOf(dialog, moved, null)) fixture("claude", fg) {
            if (replacement == null) afterRead = { remoteAgent = "codex" }
            else atCheck = { frame = replacement }
            startBackground(push)
            drain()
            assertTrue("push=$push: the check ran", checks > 0)
            assertEquals("push=$push", emptyList<String>(), keys)
        }
    }

    @Test fun betweenPressesBothActionsStopOnAQuestionOrTargetChange() {
        val changes: List<Fixture.() -> Unit> = listOf(
            { frame = dialog },
            { connection = Any() },
            { replaceServer() },
            { terminal = "replacement"; status(Status.WORKING) },
        )
        for (push in listOf(false)) for (change in changes) fixture("claude", fg) {
            afterKey = { change() }
            startBackground(push)
            drain()
            assertEquals("push=$push", listOf("ctrl+b"), keys)
        }
    }

    @Test fun unsupportedPanesDoNotUseThePendingMessageShortcut() {
        for (agent in listOf("opencode", "muse", "codex")) fixture(agent, fg) {
            startPending()
            drain(rounds = 10)
            assertEquals(agent, emptyList<String>(), keys)
            assertEquals(agent, 0, checks)
        }
    }

    private fun ompDraft() = res("/screens/omp/live-2026-11-25-probe/omp-draft.ansi")

    @Test fun clearRequiresTheShownDraftToMatchTheVerifiedInput() = fixture("omp", ompDraft()) {
        status(Status.IDLE)
        vm.clearPaneDraft(draftCard("some older draft"))
        drain()
        assertTrue(reads > 0)
        assertEquals(emptyList<String>(), keys)
    }

    @Test fun clearkeysRefuseReplacementAtTheHostCheck() = fixture("omp", ompDraft()) {
        status(Status.IDLE)
        atClear = { frame = frame.replace("alpha beta gamma", "another draft") }
        vm.clearPaneDraft(draftCard("alpha beta gamma"))
        drain()
        assertTrue(atClear == null)
        assertEquals(emptyList<String>(), keys)
    }

    @Test fun backgroundRefusesWhenTheViewportWasScrolledAfterTheHintRead() = fixture("claude", fg) {
        atCheck = { remoteScroll = 1 }
        vm.backgroundForeground("p1")
        drain()
        assertEquals(1, checks)
        assertTrue(keys.isEmpty())
    }

    @Test fun backgroundRefusesADifferentTaskUnderTheSameHint() = fixture("claude", fg) {
        atCheck = { frame = frame.replace("sleep", "sleeep") }
        vm.backgroundForeground("p1")
        drain()
        assertEquals(1, checks)
        assertEquals(emptyList<String>(), keys)
    }

    /** 2.2.13: the task's own output and timer change the screen between the read and the key; the task is the same. */
    @Test fun backgroundStillGoesWhenTheSameTasksOutputScrolled() = fixture("claude", fg) {
        afterCtrlB = moved
        atCheck = { frame = "Old output changed\n" + frame }
        vm.backgroundForeground("p1")
        drain()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun clearDoesNotTouchAReplacementDraftAfterTheViewportRead() = fixture("omp", ompDraft()) {
        status(Status.IDLE)
        afterRead = { frame = frame.replace("alpha beta gamma", "another draft") }
        vm.clearPaneDraft(draftCard("alpha beta gamma"))
        drain()
        assertEquals(emptyList<String>(), keys)
    }

    // -- 2.2.13: Claude's keys, best effort and honest (the user, 2026-11-30) ------------------------------------------

    private fun cap(n: String) = res("/screens/claude/captured-2.1.332-background/$n.txt")
    private val tickA get() = cap("foreground-tick-a")
    private val tickAfter get() = cap("after-ctrl-b")
    private val taskHint = "     (ctrl+b to run in background)"
    private val twoTasks get() = tickA.replace(taskHint, taskHint + "\n\n● Another task · 3s\n  ⎿  \$ sleep 99 (4s · 1 line)\n" + taskHint)
    private fun withDraft(screen: String, text: String) = screen.lines().toMutableList().also { rows ->
        val at = rows.indexOfLast { it.trimStart().startsWith("❯") }
        rows[at] = "❯ $text"
    }.joinToString("\n")

    @Test fun backgroundIsOfferedForExactlyOneTaskAndAnEmptyBox() = fixture("claude", tickA) {
        refreshWorkScreen()
        assertTrue(vm.claudeKeyOffer("p1") is com.billmongan.herdrdroid.herdr.ClaudeOffer.Ready)
        for ((why, screen) in listOf("dialog" to tickA.trimEnd() + "\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n\n Esc to cancel · Tab to amend",
            "draft" to withDraft(tickA, "fix the bug first"), "two tasks" to twoTasks, "no task" to tickAfter)) {
            frame = screen
            refreshWorkScreen()
            val offer = vm.claudeKeyOffer("p1")
            assertTrue("$why: not offered, said why", offer is com.billmongan.herdrdroid.herdr.ClaudeOffer.Refused)
            assertTrue(why, (offer as com.billmongan.herdrdroid.herdr.ClaudeOffer.Refused).why.isNotBlank())
        }
    }

    @Test fun mutedSuggestionCountsAsAnEmptyBox() = fixture("claude", tickA.lines().toMutableList().also { rows ->
        val at = rows.indexOfLast { it.trimStart().startsWith("❯") }
        rows[at] = "❯ \u001b[2mrun the tests\u001b[0m"
    }.joinToString("\n")) {
        refreshWorkScreen()
        assertTrue(vm.claudeKeyOffer("p1") is com.billmongan.herdrdroid.herdr.ClaudeOffer.Ready)
        vm.backgroundForeground("p1")
        drain()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun eachTapSendsOneKeyAndOnlyCtrlBSaysSo() {
        for (key in listOf("ctrl+b", "ctrl+enter")) fixture("claude", tickA) {
            vm.backgroundCheckMs = 10
            if (key == "ctrl+b") vm.backgroundForeground("p1") else vm.ctrlEnterForeground("p1")
            drain(ms = 30, rounds = 120)
            assertEquals(listOf(key), keys)
            if (key == "ctrl+b") assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Sent Ctrl+B; check the pane"))
            else assertEquals("", vm.notice.orEmpty())
            assertTrue(vm.backgroundingPanes.isEmpty())
        }
    }

    @Test fun aSecondTapWhileTheFirstRunsIsIgnored() = fixture("claude", tickA) {
        vm.backgroundCheckMs = 50
        vm.backgroundForeground("p1")
        vm.ctrlEnterForeground("p1")
        vm.backgroundForeground("p1")
        drain(ms = 30, rounds = 200)
        assertEquals(listOf("ctrl+b"), keys)
    }

    // -- 2.2.13: Send now (interrupt) when Background finds nothing but Claude holds queued messages --

    private val queuedWriting get() = res("/screens/claude/captured-2.1.334-queued/queued-while-writing.ansi")
    private val queuedTaken get() = res("/screens/claude/captured-2.1.334-queued/after-ctrl-enter.ansi")
    private val queuedRow = "queued: then summarize it in one line"

    @Test fun backgroundWithOnlyAQueueAsksAndSendsNoKey() = fixture("claude", queuedWriting) {
        vm.backgroundForeground("p1")
        drain()
        assertEquals(emptyList<String>(), keys)
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
        assertTrue(vm.claudeSendNowAsk!!.queue, vm.claudeSendNowAsk!!.queue.contains(queuedRow))
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("Send now (interrupt)"))
    }

    /**
     * The whole flow: Background raises the confirmation, Confirm sends one Ctrl+Enter. The first tap's follow-up
     * refreshWork goes over the fixture's unconnected SSH and marks the link down; the link is put back as a real
     * reconnect would, on the same connection.
     */
    @Test fun backgroundThenConfirmSendsOneCtrlEnter() = fixture("claude", queuedWriting) {
        vm.backgroundCheckMs = 10
        afterCtrlB = queuedTaken
        vm.backgroundForeground("p1")
        drain()
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
        state("link", Link.CONNECTED)
        vm.confirmClaudeSendNow("p1")
        drain(ms = 30, rounds = 120)
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+enter"), keys)
        assertEquals(null, vm.claudeSendNowAsk)
        assertFalse(inPane(), Regex("Sent|no longer shows|check the pane").containsMatchIn(inPane()))
    }

    @Test fun confirmedSendNowSendsOneCtrlEnterAndCancelSendsNone() {
        fixture("claude", queuedWriting) {
            vm.backgroundCheckMs = 10
            afterCtrlB = queuedTaken
            refreshWorkScreen()
            vm.askClaudeSendNow("p1")
            assertEquals("p1", vm.claudeSendNowAsk?.paneId)
            vm.confirmClaudeSendNow("p1")
            drain(ms = 30, rounds = 120)
            assertEquals(vm.notice.orEmpty(), listOf("ctrl+enter"), keys)
            assertEquals(null, vm.claudeSendNowAsk)
        }
        fixture("claude", queuedWriting) {
            refreshWorkScreen()
            vm.askClaudeSendNow("p1")
            vm.cancelClaudeSendNow()
            vm.confirmClaudeSendNow("p1")
            drain()
            assertEquals(emptyList<String>(), keys)
        }
    }

    // Review round 2: the turn ended and a different queue formed while the dialog was open.
    @Test fun aDifferentQueueBeforeConfirmGetsNoKey() = fixture("claude", queuedWriting) {
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        frame = frame.replace(queuedRow, "queued: something else entirely")
        vm.confirmClaudeSendNow("p1")
        drain()
        assertEquals(0, checks)
        assertEquals(emptyList<String>(), keys)
        assertTrue(inPane(), inPane().contains("changed since you were asked"))
    }

    @Test fun aReplacedOccupantBeforeConfirmGetsNoKey() = fixture("claude", queuedWriting) {
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        // Another agent in the same pane now (2.2.15 integration: a restarted terminal of the same Claude is the same
        // occupant, and the confirmation's queue identity still gates the key).
        remoteAgent = "codex"
        vm.confirmClaudeSendNow("p1")
        drain()
        assertEquals(0, checks)
        assertEquals(emptyList<String>(), keys)
    }

    @Test fun anotherServerBeforeConfirmGetsNoKey() = fixture("claude", queuedWriting) {
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        replaceServer()
        vm.confirmClaudeSendNow("p1")
        drain()
        assertEquals(0, checks)
        assertEquals(emptyList<String>(), keys)
    }

    @Test fun sendNowRefusedWhenTheQueueChangedBeforeTheComputersCheck() = fixture("claude", queuedWriting) {
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        atCheck = { frame = frame.replace(queuedRow, "queued: another") }
        vm.confirmClaudeSendNow("p1")
        drain()
        assertEquals(vm.notice.orEmpty(), 1, checks)
        assertEquals(emptyList<String>(), keys)
    }

    @Test fun redrawsAfterTheKeyNeverSendASecondKey() = fixture("claude", tickA) {
        vm.backgroundCheckMs = 10
        var n = 0
        beforeNthRead = { frame = if (n++ % 2 == 0) tickA else tickA.replace(taskHint, "") }
        vm.backgroundForeground("p1")
        drain(ms = 30, rounds = 200)
        assertEquals(1, keys.size)
    }

    @Test fun draftDialogOrSecondTaskArrivingBeforeTheComputersCheckGetsNoKey() {
        for (replacement in listOf(withDraft(tickA, "typed meanwhile"), twoTasks, tickA.trimEnd() + "\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n\n Esc to cancel · Tab to amend")) {
            for (key in listOf("background", "enter")) fixture("claude", tickA) {
                atCheck = { frame = replacement }
                if (key == "enter") vm.ctrlEnterForeground("p1") else vm.backgroundForeground("p1")
                drain()
                assertTrue(checks >= 1)
                assertTrue(keys.isEmpty())
                assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent"))
            }
        }
    }

    @Test fun aDraftOrADialogOrTwoTasksOnTheFreshReadGetsNoKeyAndNoCheck() {
        for (screen in listOf(withDraft(tickA, "a draft"), twoTasks, dialog, tickAfter)) fixture("claude", screen) {
            vm.backgroundForeground("p1")
            vm.ctrlEnterForeground("p1")
            drain()
            assertEquals(0, checks)
            assertTrue(keys.isEmpty())
            assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent"))
        }
    }

    @Test fun theResultIsNeutralAndAnIncreaseFromAKnownCountIsOnlyReported() {
        // One shell before, two after: the count is reported, still not called a move.
        fixture("claude", tickA) {
            vm.backgroundCheckMs = 10
            afterCtrlB = tickAfter
            vm.backgroundForeground("p1")
            drain(ms = 30, rounds = 120)
            assertEquals("Sent Ctrl+B; check the pane. Claude now shows 2 background tasks (it showed 1).", vm.notice)
        }
        // The count is the same: no change seen.
        fixture("claude", tickA) {
            vm.backgroundCheckMs = 10
            afterCtrlB = tickA.replace(taskHint, "")
            vm.backgroundForeground("p1")
            drain(ms = 30, rounds = 120)
            assertEquals("Sent Ctrl+B; check the pane. No change seen yet.", vm.notice)
        }
        // No count before the key (the footer shows none): an increase is not a move.
        fixture("claude", fg) {
            vm.backgroundCheckMs = 10
            afterCtrlB = moved
            vm.backgroundForeground("p1")
            drain(ms = 30, rounds = 120)
            assertEquals("Sent Ctrl+B; check the pane. No change seen yet.", vm.notice)
        }
        // No count after the key: nothing is claimed.
        fixture("claude", tickA) {
            vm.backgroundCheckMs = 10
            afterCtrlB = tickAfter.lines().filterNot { it.contains("shell") }.joinToString("\n")
            vm.backgroundForeground("p1")
            drain(ms = 30, rounds = 120)
            assertEquals("Sent Ctrl+B; check the pane. No change seen yet.", vm.notice)
        }
    }

    @Test fun theNeutralTextRules() {
        assertEquals("No change seen yet.", com.billmongan.herdrdroid.herdr.claudeKeyAfterText(null, 3))
        assertEquals("No change seen yet.", com.billmongan.herdrdroid.herdr.claudeKeyAfterText(2, null))
        assertEquals("No change seen yet.", com.billmongan.herdrdroid.herdr.claudeKeyAfterText(2, 2))
        assertEquals("No change seen yet.", com.billmongan.herdrdroid.herdr.claudeKeyAfterText(2, 1))
        assertEquals("Claude now shows 3 background tasks (it showed 1).", com.billmongan.herdrdroid.herdr.claudeKeyAfterText(1, 3))
    }

    // Codex review 2 (REVIEW2213BG2): the computer repeats every refusal condition the app used.
    @Test fun aMultilineDraftUnderAnEmptyFirstRowGetsNoKey() {
        for (key in listOf("background", "enter")) fixture("claude", tickA) {
            atCheck = {
                frame = tickA.lines().toMutableList().also { rows -> rows.add(rows.indexOfLast { it.trimStart().startsWith("❯") } + 1, "  a plan typed on row two") }.joinToString("\n")
            }
            if (key == "enter") vm.ctrlEnterForeground("p1") else vm.backgroundForeground("p1")
            drain()
            assertTrue(checks >= 1)
            assertTrue(keys.isEmpty())
            assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent"))
        }
    }

    @Test fun aSuggestionAcceptedIntoADraftWithTheSameCharactersGetsNoKey() {
        val mutedFrame = tickA.lines().toMutableList().also { rows ->
            rows[rows.indexOfLast { it.trimStart().startsWith("❯") }] = "❯ \u001b[2mrun the tests\u001b[0m"
        }.joinToString("\n")
        fixture("claude", mutedFrame) {
            atCheck = { frame = mutedFrame.replace("\u001b[2mrun the tests\u001b[0m", "run the tests") }
            vm.backgroundForeground("p1")
            drain()
            assertTrue(checks >= 1)
            assertTrue(keys.isEmpty())
        }
    }

    @Test fun aStatusOnlyChangeToBlockedGetsNoKey() {
        for (key in listOf("background", "enter")) fixture("claude", tickA) {
            // Same task, same box, no dialog phrase: only herdr's status for the pane moves to blocked.
            atCheck = { status(Status.NEEDS_YOU) }
            if (key == "enter") vm.ctrlEnterForeground("p1") else vm.backgroundForeground("p1")
            drain()
            assertTrue(checks >= 1)
            assertTrue(keys.isEmpty())
            assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not sent"))
        }
    }

    // The generic press-limit loop is Grok's and Agy's now (Claude's queue tests went with 2.2.13): the limits still hold.
    private val grokHintless get() = grokMoved

    @Test fun grokPendingMessageStopsAtSixPresses() = fixture("grok", grokRunning) {
        vm.pushLimits = Backgrounder.Limits(pollMs = 10)
        beforeNthRead = { n -> frame = if (n % 2 == 1) grokRunning else grokHintless }
        startPending()
        drain()
        assertEquals(List(6) { "ctrl+b" }, keys)
        assertTrue(vm.pushingSends.isEmpty())
    }

    @Test fun grokPendingMessageStopsAfterSixtyReadsWithNoHint() = fixture("grok", grokHintless) {
        vm.pushLimits = Backgrounder.Limits(pollMs = 1)
        startPending()
        drain()
        assertEquals(60, pushReads)
        assertEquals(emptyList<String>(), keys)
        assertTrue(vm.pushingSends.isEmpty())
    }

    @Test fun sendNowWaitsForConsentBeforeMovingAClaudeTask() = fixture("claude", tickA) {
        vm.backgroundCheckMs = 10
        state("paneText", tickA)
        state("paneTextPane", "p1")
        vm.enqueue("p1", "finish the sample")
        vm.sendQueuedNow(vm.queued.single())
        drain()
        assertTrue("no key from Send now", keys.isEmpty())
        assertEquals(0, checks)
        assertEquals(emptyList<String>(), prompts)
        // Send immediately on a greyed message does not press Ctrl+B for Claude either.
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertTrue(vm.sendImmediatelyBlock("p1") != null)
    }

    // 2.2.17: with Claude's queued messages on screen, Send immediately is on and asks to
    // confirm Claude's own Ctrl+Enter, instead of staying disabled behind backgroundSupport.
    @Test fun sendImmediatelyOnAClaudeQueueAsksSendNow() = fixture("claude", queuedWriting) {
        refreshWorkScreen()
        assertEquals(null, vm.sendImmediatelyBlock("p1"))
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
    }

    @Test fun sendImmediatelyStaysOffForClaudeWhenNothingIsOfferedOrOffline() {
        fixture("claude", queuedTaken) {
            refreshWorkScreen()
            assertTrue(vm.sendImmediatelyBlock("p1") != null)
        }
        fixture("claude", queuedWriting) {
            refreshWorkScreen()
            state("link", Link.OFFLINE)
            assertEquals("Not connected.", vm.sendImmediatelyBlock("p1"))
        }
        val behindTask = res("/screens/claude/captured-2.1.334-queued/queued-behind-foreground-task.ansi")
        fixture("claude", behindTask) {
            refreshWorkScreen()
            // 2.2.18 (the user: "Yes, send it now"): a running task no longer keeps it off.
            assertNull(vm.sendImmediatelyBlock("p1"))
        }
    }

    // -- 2.2.33: "Claude's input box has text in it" when it has none -----------------------------------------------

    /** [screen] with [text] typed in Claude's box (its last prompt row). */
    private fun typedInBox(screen: String, text: String): String {
        val rows = screen.split("\n").toMutableList()
        val at = rows.indexOfLast { com.billmongan.herdrdroid.herdr.stripAnsi(it).trimStart().startsWith("\u276F") }
        rows[at] = "\u276F\u00A0$text"
        return rows.joinToString("\n")
    }

    // Text another tool typed and sent a moment ago: the box is empty again, and Send now must go.
    @Test fun aBoxThatWasJustTypedInAndIsEmptyAgainDoesNotHoldSendNow() = fixture("claude", queuedWriting) {
        vm.backgroundCheckMs = 10
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
        vm.noteInputLineForPaneRead("p1", queuedWriting)
        vm.noteInputLineForPaneRead("p1", typedInBox(queuedWriting, "a line another tool typed"))
        afterCtrlB = queuedTaken
        vm.confirmClaudeSendNow("p1")
        drain(ms = 30, rounds = 120)
        assertEquals(inPane(), listOf("ctrl+enter"), keys)
    }

    @Test fun textSeenOnAnEarlierReadDoesNotGreyOutSendImmediately() =
        fixture("claude", typedInBox(queuedWriting, "half a line")) {
            refreshWorkScreen()
            assertNull(vm.sendImmediatelyBlock("p1"))
        }

    // The app's own send still being typed or echoed: gone on the next read.
    @Test fun textThatLeavesTheBoxWithinTwoSecondsDoesNotHoldSendImmediately() =
        fixture("claude", typedInBox(queuedWriting, "the message still arriving")) {
            afterRead = { frame = queuedWriting }
            val p = pending("pick this up")
            vm.sendPendingImmediately(p.text, p.at)
            drain(ms = 30, rounds = 120)
            assertEquals(inPane() + said(p.text), "p1", vm.claudeSendNowAsk?.paneId)
        }

    @Test fun realTypedTextIsShownWithSendAnywayAndSentAroundIt() {
        val draft = "a note typed at the computer"
        // No Android keystore under Robolectric: the draft is saved unsealed, as in the other draft tests.
        val seal = DraftSeal.seal
        val unseal = DraftSeal.open
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        try { fixture("claude", typedInBox(queuedWriting, draft)) {
            vm.backgroundCheckMs = 10
            val p = pending("pick this up")
            vm.sendPendingImmediately(p.text, p.at)
            drain(ms = 30, rounds = 120)
            val ask = checkNotNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask) { said(p.text) + inPane() }
            assertEquals(listOf(draft), ask.readings)
            assertEquals("Send anyway", ask.confirmLabel)
            assertEquals(emptyList<String>(), keys)
            afterClear = { frame = queuedWriting }
            afterCtrlB = queuedTaken
            afterType = { frame = typedInBox(queuedTaken, draft) }
            com.billmongan.herdrdroid.herdr.SendAnyway.confirm(ask)
            drain(ms = 50, rounds = 200)
            assertEquals("${said(p.text)} | ${inPane()} | $keys", 1, keys.count { it == "ctrl+enter" })
            assertTrue(keys.indexOf("backspace") in 0 until keys.indexOf("ctrl+enter"))
            assertTrue("the draft is typed back", prompts.single().contains(draft))
        } } finally { DraftSeal.seal = seal; DraftSeal.open = unseal }
    }

    // -- 2.2.13 review round 2 (codex): a row's Background moves only the command that row named --

    private val gitFg get() = res("/screens/claude/captured-2.1.334-foreground/git-foreground.ansi")
    private val gitCmd = "git -c core.pager=cat log --oneline -1 2>&1; ./check.sh"

    @Test fun aRowBoundToCommandAGetsNoKeyWhenBReplacesIt() = fixture("claude", gitFg) {
        refreshWorkScreen()
        val (occupant, task) = checkNotNull(vm.commandTarget("p1", gitCmd))
        // A finished and B started in the foreground before the post-confirmation read.
        frame = frame.replace(gitCmd, "git -c core.pager=cat log --oneline -5 2>&1; ./other.sh")
        vm.backgroundCommand("p1", occupant, task)
        drain()
        assertEquals(emptyList<String>(), keys)
        assertEquals(0, checks)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("different command"))
    }

    @Test fun aRowBoundToCommandASendsOneCtrlBWhileAStillRuns() = fixture("claude", gitFg) {
        vm.backgroundCheckMs = 10
        refreshWorkScreen()
        val (occupant, task) = checkNotNull(vm.commandTarget("p1", gitCmd))
        vm.backgroundCommand("p1", occupant, task)
        drain(ms = 30, rounds = 120)
        assertEquals(listOf("ctrl+b"), keys)
    }

    private val wrappedFg get() = res("/screens/claude/captured-2.1.334-foreground/wrapped-foreground.ansi")

    @Test fun aWrappedRowCannotSendWhenOnlyItsFirstCommandRowChanges() = fixture("claude", wrappedFg) {
        refreshWorkScreen()
        val command = com.billmongan.herdrdroid.herdr.claudeForegroundCommands(wrappedFg).single()
        val (occupant, task) = checkNotNull(vm.commandTarget("p1", command))
        frame = frame.replace("⎿  $ git -c core.pager=cat log --oneline -1", "⎿  $ git -c core.pager=cat log --oneline -2")
        vm.backgroundCommand("p1", occupant, task)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(0, checks)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("different command"))
    }

    // -- 2.2.15 (the user, 2026-12-04: "Clicking background says not sent the pane changed ... that is a made up blocker") --

    @Test fun backgroundGoesWhenTheSameClaudeReportsAnotherFolderOrSession() {
        // The app's list knows the pane without herdr's foreground folder or session; the fresh read has both
        // (a foreground job's own directory, and the session Claude reported). Before, that was "the pane changed".
        val moves: List<Fixture.() -> Unit> = listOf(
            { remoteCwd = "/fixture/job-dir" },
            { remoteSession = "5f0c2b8e-0d7a-4c55-9a51-3c1d0e2f4a6b" },
            { remoteCwd = "/fixture/job-dir"; remoteSession = "5f0c2b8e-0d7a-4c55-9a51-3c1d0e2f4a6b" },
        )
        for ((i, move) in moves.withIndex()) fixture("claude", fg) {
            vm.backgroundCheckMs = 10
            afterCtrlB = moved
            move()
            vm.backgroundForeground("p1")
            drain()
            assertEquals("case $i: ${vm.notice}", listOf("ctrl+b"), keys)
            assertEquals("case $i", 1, checks)
        }
    }

    @Test fun theComputersOccupantRefusalForTheSameAgentIsTriedAgainWithAFreshRead() = fixture("claude", fg) {
        vm.backgroundCheckMs = 10
        afterCtrlB = moved
        // After the app bound the pane, the same Claude's foreground folder moves: the computer's digest refuses once.
        afterFirstGet = { remoteCwd = "/fixture/job-dir" }
        vm.backgroundForeground("p1")
        drain()
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
        assertEquals(2, checks)
    }

    @Test fun aReadThatFailsIsReadAgainInsteadOfCallingThePaneChanged() = fixture("claude", fg) {
        vm.backgroundCheckMs = 10
        afterCtrlB = moved
        failedGets = 2
        vm.backgroundForeground("p1")
        drain()
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
    }

    @Test fun readsThatKeepFailingSaySoAndSendNothing() = fixture("claude", fg) {
        failedGets = 99
        vm.backgroundForeground("p1")
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(0, checks)
        assertEquals(com.billmongan.herdrdroid.herdr.KEY_UNREAD, vm.notice)
    }

    @Test fun aRowShownBeforeTheSessionMovedStillSendsItsKey() = fixture("claude", gitFg) {
        vm.backgroundCheckMs = 10
        refreshWorkScreen()
        val (occupant, task) = checkNotNull(vm.commandTarget("p1", gitCmd))
        // The list now carries the session Claude reported after the row was drawn (same agent, same terminal).
        state("panes", listOf(occupant.copy(sessionId = "5f0c2b8e-0d7a-4c55-9a51-3c1d0e2f4a6b", cwd = "/fixture/job-dir")))
        remoteSession = "5f0c2b8e-0d7a-4c55-9a51-3c1d0e2f4a6b"
        remoteCwd = "/fixture/job-dir"
        vm.backgroundCommand("p1", occupant, task)
        drain(ms = 30, rounds = 120)
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
    }

    // The negative: a genuinely different agent in the pane is still found, and gets no key.
    @Test fun anotherAgentInThePaneGetsNoKey() = fixture("claude", fg) {
        remoteAgent = "codex"
        vm.backgroundForeground("p1")
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(0, checks)
        assertEquals(com.billmongan.herdrdroid.herdr.KEY_OTHER_AGENT, vm.notice)
        // Seen on two reads: the dialog shows both readings and offers Show terminal only (never a blind key).
        val ask = checkNotNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask)
        assertTrue(ask.readings.toString(), ask.readings.count { "codex" in it } == 2)
        assertEquals(null, ask.onConfirm)
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
    }

    @Test fun anotherAgentArrivingBeforeTheComputersCheckGetsNoKeyAndNoRetry() = fixture("claude", fg) {
        afterFirstGet = { remoteAgent = "codex" }
        vm.backgroundForeground("p1")
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(1, checks)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("pane occupant changed"))
    }

    /**
     * Final review of 2.2.15 (codex finding 5): the same Claude restarted after the app bound it (the computer refuses the
     * digest), then the fresh reads fail or show a scrolled pane. Background says that, never that it was replaced.
     */
    @Test fun aRebindThatCannotReadSaysSoNotReplaced() {
        val cases: List<Pair<(Fixture) -> Unit, String>> = listOf(
            { f: Fixture -> f.remoteCwd = "/fixture/job-dir"; f.failedGets = 99 } to "couldn't be read",
            { f: Fixture -> f.remoteCwd = "/fixture/job-dir"; f.remoteScroll = 4 } to "scrolled back",
        )
        for ((change, expected) in cases) fixture("claude", fg) {
            afterFirstGet = { change(this) }
            vm.backgroundForeground("p1")
            drain(ms = 30, rounds = 120)
            assertTrue(keys.isEmpty())
            assertEquals(1, checks)
            val notice = vm.notice.orEmpty()
            assertFalse(notice, notice.contains("occupant changed") || notice.contains("replacement"))
            assertTrue(notice, notice.contains(expected))
        }
    }

    @Test fun aRowShownBeforeAnotherAgentTookThePaneGetsNoKey() = fixture("claude", gitFg) {
        refreshWorkScreen()
        val (occupant, task) = checkNotNull(vm.commandTarget("p1", gitCmd))
        state("panes", listOf(occupant.copy(agent = "codex")))
        remoteAgent = "codex"
        vm.backgroundCommand("p1", occupant, task)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(0, checks)
        assertEquals(com.billmongan.herdrdroid.herdr.KEY_OTHER_AGENT, vm.notice)
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
    }

    // -- 2.2.15 integration (to-do d): accurate refusals, no made-up "another agent" or "couldn't be read" --

    /** The app's list lagged (another agent there, or no row at all) but the computer shows the same Claude: the key goes. */
    @Test fun aStaleListIsNotTheJudgeTheFreshReadIs() = fixture("claude", gitFg) {
        vm.backgroundCheckMs = 10
        refreshWorkScreen()
        val (occupant, task) = checkNotNull(vm.commandTarget("p1", gitCmd))
        state("panes", emptyList<com.billmongan.herdrdroid.herdr.Pane>())
        vm.backgroundCommand("p1", occupant, task)
        drain(ms = 30, rounds = 120)
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
    }

    @Test fun aPaneMissingFromTheListSaysItIsGoneNotAnotherAgent() = fixture("claude", gitFg) {
        refreshWorkScreen()
        val (occupant, task) = checkNotNull(vm.commandTarget("p1", gitCmd))
        state("panes", emptyList<com.billmongan.herdrdroid.herdr.Pane>())
        paneGone = true
        vm.backgroundCommand("p1", occupant, task)
        drain(ms = 30, rounds = 120)
        assertTrue(keys.isEmpty())
        assertEquals(0, checks)
        assertEquals(com.billmongan.herdrdroid.herdr.PANE_NOT_LISTED, vm.notice)
        assertEquals(null, com.billmongan.herdrdroid.herdr.SendAnyway.ask)
    }

    @Test fun aScrolledClaudePaneSaysScrolledWithShowTerminal() = fixture("claude", fg) {
        remoteScroll = 4
        vm.backgroundForeground("p1")
        drain(ms = 30, rounds = 120)
        assertTrue(keys.isEmpty())
        assertEquals(com.billmongan.herdrdroid.herdr.KEY_SCROLLED, vm.notice)
        val ask = checkNotNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask)
        assertTrue(ask.title, "scrolled back" in ask.title)
        assertEquals(null, ask.onConfirm)
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
    }

    @Test fun aScrolledGrokPaneInTheBackgroundFlowSaysScrolledNotUnreadable() = fixture("grok", grokRunning) {
        remoteScroll = 4
        vm.backgroundForeground("p1")
        drain(ms = 30, rounds = 120)
        assertTrue(keys.isEmpty())
        val said = vm.notice.orEmpty()
        assertTrue(said, "scrolled back" in said)
        assertTrue(said, "couldn't be read" !in said)
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
    }

    @Test fun readsThatKeepFailingOfferTryAgain() = fixture("claude", fg) {
        failedGets = 99
        vm.backgroundForeground("p1")
        drain(ms = 30, rounds = 120)
        assertTrue(keys.isEmpty())
        val ask = checkNotNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask)
        assertEquals("Try again", ask.confirmLabel)
        assertTrue(ask.onConfirm != null)
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
    }

    private val readyBehindTask get() = res("/screens/claude/captured-2.1.334-queued/queued-behind-foreground-task.ansi")

    // -- 2.2.18 (hd2218-sendnow-greyed, the user: "Yes, send it now"): these two pinned the old QueuedOnly-only rule --

    @Test fun readyOfferEnablesSendImmediatelyForClaude() = fixture("claude", readyBehindTask) {
        refreshWorkScreen()
        assertNull(vm.sendImmediatelyBlock("p1"))
    }

    @Test fun readyOfferMovesTaskAndStopsWhenTaken() = fixture("claude", readyBehindTask) {
        vm.backgroundCheckMs = 10
        afterCtrlB = queuedTaken
        refreshWorkScreen()
        startPending()
        drain(rounds = 10)
        assertEquals(emptyList<String>(), keys)
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
        vm.confirmClaudeSendNow("p1")
        drain(ms = 30, rounds = 120)
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
    }

    // Claude Code 2.1.346 names its send-now key on the queued row: Ctrl+X then Ctrl+S, never Ctrl+Enter.
    private val queued346 get() = res("/screens/claude/captured-2.1.346-queued/one-queued.ansi")
    private val taken346 get() = res("/screens/claude/captured-2.1.346-queued/one-cleared.ansi")

    @Test fun sendNowOnClaude2346SendsTheKeyItsScreenNames() = fixture("claude", queued346) {
        vm.backgroundCheckMs = 10
        afterCtrlB = taken346
        refreshWorkScreen()
        assertNull(vm.sendImmediatelyBlock("p1"))
        startPending()
        drain(rounds = 10)
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
        vm.confirmClaudeSendNow("p1")
        drain(ms = 30, rounds = 120)
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+x ctrl+s"), keys)
    }

    // With a foreground command Claude can take the queue as soon as the command moves.
    private fun cap355(n: String) = res("/screens/claude/captured-2.1.355-send-now/$n.ansi")

    @Test fun sendNowGoesWithAHelpersMessageInTheQueue() {
        for (name in listOf("helpers-two-queued", "many-helpers-two-queued", "helper-message-under-queue", "helper-message-over-queue", "vim-insert", "footer-cut-45-columns"))
            fixture("claude", cap355(name)) {
                vm.backgroundCheckMs = 10
                afterCtrlB = cap355("helpers-after-ctrl-enter")
                val p = pending("reply only")
                vm.sendPendingImmediately(p.text, p.at)
                drain()
                assertEquals("$name: ${inPane()}", "p1", vm.claudeSendNowAsk?.paneId)
                vm.confirmClaudeSendNow("p1")
                drain(ms = 30, rounds = 120)
                val move = com.billmongan.herdrdroid.herdr.backgroundStep("claude", cap355(name)) == BackgroundStep.CLAUDE
                assertEquals("$name: ${inPane()}", listOf(if (move) "ctrl+b" else "ctrl+enter"), keys)
                assertFalse(inPane(), Regex("Sent|no longer shows|check the pane").containsMatchIn(inPane()))
            }
    }

    // Keep the receipt tests on the send-now key, with no eligible command.
    private val helpersWithoutCommand get() = cap355("helpers-two-queued").lines()
        .filterNot { "ctrl+b to run in background" in it }.joinToString("\n")

    /** Confirms Send now on two queued messages; the screen turns to [after] once the key went. */
    private fun Fixture.confirmSendNow(after: String?) {
        vm.backgroundCheckMs = 10
        afterCtrlB = after
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        vm.confirmClaudeSendNow("p1")
    }

    @Test fun aQueueStillHeldAfterTheKeyIsSaidWithNoSecondKey() = fixture("claude", helpersWithoutCommand) {
        confirmSendNow(after = null)
        drain(ms = 30, rounds = 120) // the note lasts five seconds
        assertEquals(inPane(), listOf("ctrl+enter"), keys)
        assertTrue(inPane(), inPane().contains("Claude still holds 2 queued messages"))
    }

    // A helper asks for permission right after the key: its dialog replaces the input box and hides the queue.
    @Test fun aDialogAfterTheKeyIsNotReadAsDelivered() = fixture("claude", helpersWithoutCommand) {
        confirmSendNow(after = res("/screens/claude/captured-2.1.332-approval-with-helper/screen.ansi"))
        drain(ms = 30, rounds = 120) // the note lasts five seconds
        assertEquals(inPane(), listOf("ctrl+enter"), keys)
        assertFalse(inPane(), inPane().contains("no longer shows"))
        assertTrue(inPane(), inPane().contains("could not confirm"))
    }

    @Test fun theQueueIsReadOnAfterTheDialogCloses() = fixture("claude", helpersWithoutCommand) {
        var after = 0
        beforeNthRead = { if (keys.isNotEmpty() && ++after == 4) frame = cap355("helpers-after-ctrl-enter") }
        confirmSendNow(after = res("/screens/claude/captured-2.1.332-approval-with-helper/screen.ansi"))
        drain(ms = 30, rounds = 120) // the note lasts five seconds
        assertEquals(inPane(), listOf("ctrl+enter"), keys)
        assertTrue("read $after times: ${inPane()}", after >= 4)
        assertFalse(inPane(), Regex("Sent|no longer shows|check the pane").containsMatchIn(inPane()))
    }

    @Test fun anUnknownSendNowKeyHidesTheItem() = fixture("claude", queued346.replace("ctrl+x ctrl+s to send now", "ctrl+q to send now")) {
        refreshWorkScreen()
        assertTrue(vm.sendImmediatelyHidden("p1"))
        assertTrue(checkNotNull(vm.sendImmediatelyBlock("p1")).contains("ctrl+q"))
    }

    // Cause 1: Chat never refreshed the Running under page's screen, so the item stayed greyed there.
    @Test fun chatsOwnReadEnablesSendImmediatelyWithNoWorkScreen() = fixture("claude", queuedWriting) {
        assertTrue(vm.workScreens.isEmpty())
        state("paneText", queuedWriting)
        state("paneTextPane", "p1")
        assertNull(vm.sendImmediatelyBlock("p1"))
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
    }

    @Test fun offReasonIsClaudesOwnNotTheBackgroundButtons() = fixture("claude", queuedTaken) {
        refreshWorkScreen()
        val reason = checkNotNull(vm.sendImmediatelyBlock("p1"))
        assertFalse(reason, reason.contains("Background button"))
    }

    // -- 2.2.18 (card hd2218-remove-queued): Remove on a message in Claude's own queue ----------------------------

    private fun rq(n: String) = res("/screens/claude/captured-2.1.346-remove-queued/$n.ansi")
    private val rqMsg = "queued one: then summarize it in one line"

    /** Tap Remove, confirm, and let Up then the Backspaces redraw the box as the 2.1.346 captures show. */
    private fun Fixture.removeAndConfirm() {
        vm.backgroundCheckMs = 10
        afterKey = { frame = rq("one-after-up") }
        var clears = 0
        afterClear = { clears++; frame = if (clears == 1) rq("one-bs8") else rq("one-cleared") }
        val p = pending(rqMsg)
        vm.removePendingInAgent(p.text, p.at)
        drain()
        assertEquals("no key before the confirmation", emptyList<String>(), keys)
        assertEquals(rqMsg, vm.claudeRemoveAsk?.text)
        state("link", Link.CONNECTED)
        vm.confirmClaudeRemove("p1")
        drain(ms = 30, rounds = 200)
    }

    @Test fun removeAsksThenSendsUpAndClearsOnlyThatMessage() = fixture("claude", rq("one-queued")) {
        removeAndConfirm()
        assertEquals(vm.notice.orEmpty(), listOf("up", "backspace", "backspace"), keys)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("never received it"))
        assertTrue("the greyed message left the chat", vm.pendingSends.none { it.id == 77L })
        assertNull(vm.claudeRemoveAsk)
    }

    @Test fun cancelSendsNothing() = fixture("claude", rq("one-queued")) {
        val p = pending(rqMsg)
        vm.removePendingInAgent(p.text, p.at)
        drain()
        assertNotNull(vm.claudeRemoveAsk)
        vm.cancelClaudeRemove()
        drain()
        assertEquals(emptyList<String>(), keys)
        assertEquals(1, vm.pendingSends.size)
    }

    @Test fun twoQueuedMessagesAreRefusedBeforeAnyKey() = fixture("claude", rq("q-two-queued")) {
        val p = pending("queued two: and give it a title")
        vm.removePendingInAgent(p.text, p.at)
        drain()
        assertNull(vm.claudeRemoveAsk)
        assertEquals(emptyList<String>(), keys)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().startsWith("Not removed"))
    }

    @Test fun aQueueThatChangedAfterTheConfirmationGetsNoKey() = fixture("claude", rq("one-queued")) {
        val p = pending(rqMsg)
        vm.removePendingInAgent(p.text, p.at)
        drain()
        frame = frame.replace(rqMsg, "queued one: something else")
        state("link", Link.CONNECTED)
        vm.confirmClaudeRemove("p1")
        drain()
        assertEquals(emptyList<String>(), keys)
        assertEquals(1, vm.pendingSends.size)
    }

    @Test fun upThatDoesNotShowTheMessageAloneClearsNothing() = fixture("claude", rq("one-queued")) {
        vm.backgroundCheckMs = 10
        afterKey = { frame = rq("q-after-up") }
        val p = pending(rqMsg)
        vm.removePendingInAgent(p.text, p.at)
        drain()
        state("link", Link.CONNECTED)
        vm.confirmClaudeRemove("p1")
        drain(ms = 30, rounds = 120)
        assertEquals(listOf("up"), keys)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("check the pane"))
        assertEquals(1, vm.pendingSends.size)
    }

    @Test fun anOccupantSwappedDuringThePollGetsNoBackspace() = fixture("claude", rq("one-queued")) {
        vm.backgroundCheckMs = 10
        afterKey = { frame = rq("one-after-up"); state("panes", listOf(com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "codex", Status.WORKING, "", "/fixture", terminalId = terminal))) }
        afterClear = { frame = rq("one-bs8") }
        val p = pending(rqMsg)
        vm.removePendingInAgent(p.text, p.at)
        drain()
        state("link", Link.CONNECTED)
        vm.confirmClaudeRemove("p1")
        drain(ms = 30, rounds = 200)
        assertEquals(vm.notice.orEmpty(), listOf("up"), keys)
        assertEquals(1, vm.pendingSends.size)
    }

    /** Up went, then [change] runs as the box redraws: no Backspace goes out and the user is pointed at the original pane. */
    private fun Fixture.removeThenChange(change: Fixture.() -> Unit) {
        vm.backgroundCheckMs = 10
        afterKey = { frame = rq("one-after-up"); change() }
        afterClear = { frame = rq("one-bs8") }
        val p = pending(rqMsg)
        vm.removePendingInAgent(p.text, p.at)
        drain()
        state("link", Link.CONNECTED)
        vm.confirmClaudeRemove("p1")
        drain(ms = 30, rounds = 120) // under the 5 s notice timeout
        assertEquals(vm.notice.orEmpty(), listOf("up"), keys)
        assertEquals(1, vm.pendingSends.size)
        // The box is not known to belong to the original agent, so the notice must not claim the message is in it.
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("original pane") && !vm.notice.orEmpty().contains("is in "))
    }

    @Test fun aServerSwitchDuringThePollGetsNoBackspace() = fixture("claude", rq("one-queued")) {
        removeThenChange { replaceServer() }
    }

    @Test fun aConnectionReplacedDuringThePollGetsNoBackspace() = fixture("claude", rq("one-queued")) {
        removeThenChange { connection = Any() }
    }

    @Test fun anAgentChangedDuringThePollGetsNoBackspace() = fixture("claude", rq("one-queued")) {
        removeThenChange { state("panes", listOf(com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "codex", Status.WORKING, "", "/fixture", terminalId = terminal))) }
    }

    @Test fun otherAgentsShowRemoveOffWithTheReason() = fixture("codex", rq("one-queued")) {
        assertTrue(vm.removePendingOff("p1").orEmpty().contains("no key"))
        val p = pending(rqMsg)
        vm.removePendingInAgent(p.text, p.at)
        drain()
        assertNull(vm.claudeRemoveAsk)
        assertEquals(emptyList<String>(), keys)
    }

    // -- 2.2.19 (the user, 2026-12-17: "Force send immediately is still greyed out please fix in 2.2.19") --
    // A greyed message (queued by a script on the computer or by the app into Claude's own queue) is judged by a read made at the
    // tap, never by an old or missing screen or a stale blocked status.

    @Test fun sendImmediatelyBeforeAnyScreenReadReadsFreshAndAsks() = fixture("claude", queuedWriting) {
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(vm.notice.orEmpty(), "p1", vm.claudeSendNowAsk?.paneId)
    }

    @Test fun sendImmediatelyOnAStaleScreenReadsFreshAndAsks() = fixture("claude", queuedTaken) {
        refreshWorkScreen()
        frame = queuedWriting
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(vm.notice.orEmpty(), "p1", vm.claudeSendNowAsk?.paneId)
    }

    @Test fun sendImmediatelyWithAStaleBlockedStatusReadsFreshAndAsks() = fixture("claude", queuedWriting) {
        status(Status.NEEDS_YOU)
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(vm.notice.orEmpty(), "p1", vm.claudeSendNowAsk?.paneId)
    }

    @Test fun sendImmediatelyWithAStateUnknownPaneReadsFreshAndAsks() = fixture("claude", queuedWriting) {
        status(Status.UNKNOWN)
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertEquals(vm.notice.orEmpty(), "p1", vm.claudeSendNowAsk?.paneId)
    }

    @Test fun sendImmediatelyWithARealQuestionSaysWhyAndSendsNothing() = fixture("claude", dialog) {
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertNull(vm.claudeSendNowAsk)
        assertTrue(said("pick this up"), said("pick this up").startsWith("Not sent"))
    }

    @Test fun sendImmediatelyWhileDisconnectedSaysWhy() = fixture("claude", queuedWriting) {
        state("link", Link.OFFLINE)
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertNull(vm.claudeSendNowAsk)
        assertTrue(said("pick this up"), said("pick this up").contains("Not connected"))
    }

    // -- 2.2.19 (the user, 2026-12-17: "Claude shows no queued message but it won't send my queued message when I do send
    // immediately fix in 2.2.19"): a greyed message that Claude's screen shows neither queued nor delivered is sent again.

    private val idleClaude get() = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt")).readText().trimEnd()

    @Test fun sendImmediatelyWithNoQueuedCopySendsItAgain() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(vm.notice.orEmpty(), 1, prompts.count { "pick this up" in it })
        assertEquals("", inPane())
        assertNull(vm.notice)
        val row = vm.pendingSends.single { it.text == "pick this up" }
        assertTrue("the resend has its own row, delivered and not held", row.id != p.id && !row.waiting && !row.undelivered)
    }

    @Test fun sendImmediatelyWithNoQueuedCopyWhileClaudeWorksSendsItAgain() = fixture("claude", queuedTaken) {
        log("something else")
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(vm.notice.orEmpty(), 1, prompts.count { "pick this up" in it })
        assertEquals("", inPane())
        assertNull(vm.notice)
        val row = vm.pendingSends.single { it.text == "pick this up" }
        assertTrue("the resend has its own row, delivered and not held", row.id != p.id && !row.waiting && !row.undelivered)
    }

    @Test fun aResendThatIsHeldKeepsAWaitingRowAndGoesOnceTheHoldClears() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up")
        // A question opens between the tap's own read and the resend's read.
        val question = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd()
        afterRead = { frame = question }
        vm.sendPendingImmediately(p.text, p.at)
        drain(rounds = 20)
        assertTrue(prompts.isEmpty())
        val held = vm.pendingSends.single { it.text == "pick this up" }
        assertTrue("held: ${held.held}", held.waiting)
        assertFalse(inPane(), inPane().contains("was sent again"))
        frame = idleClaude
        drain(ms = 100)
        assertEquals(1, prompts.count { "pick this up" in it })
        assertTrue(vm.pendingSends.none { it.text == "pick this up" && it.waiting })
    }

    private fun Fixture.log(vararg texts: String) {
        vm.transcriptPane = "p1"
        state("transcriptState", TranscriptMode.ON)
        state("transcriptItems", texts.mapIndexed { i, t -> com.billmongan.herdrdroid.transcript.UserItem("u$i", t) })
    }
    private fun Fixture.rows(text: String) = vm.pendingSends.filter { it.text == text }
    private fun showing(text: String) = idleClaude.replace("Say hello in one word.", text)

    /** The screen shows the text but the log does not yet say whose it is: never typed twice, and never dropped. */
    @Test fun sendImmediatelyForAMessageClaudeAlreadyShowsKeepsItWithoutSending() = fixture("claude", showing("pick this up")) {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("pick this up").map { it.id })
        assertTrue(said("pick this up"), said("pick this up").contains("stays here"))
    }

    /** M3: the copy on the screen may be an older "continue" or this one (the older scrolled off): kept, not sent, not dropped. */
    @Test fun anIdenticalMessageOnTheScreenIsNeitherSentNorDropped() = fixture("claude", showing("continue")) {
        status(Status.IDLE)
        log("continue")
        val p = pending("continue").copy(seenBefore = 1).also { state("pendingSends", listOf(it)) }
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("continue").map { it.id })
        assertTrue(said("continue"), said("continue").contains("stays here"))
    }

    /** M3: a log that was read and a screen without the text: Claude does not have it, so it goes. */
    @Test fun anOlderIdenticalMessageOnlyInTheLogDoesNotStopTheResend() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        log("continue")
        val p = pending("continue").copy(seenBefore = 1).also { state("pendingSends", listOf(it)) }
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertEquals(vm.notice.orEmpty(), 1, prompts.count { "continue" in it })
    }

    /** M3: when the log can't be read, whether Claude has the message is unknown: kept, not sent. */
    @Test fun aFailedLogReadKeepsTheMessageUnsent() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        log("something else")
        logReads = false
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        // 2.2.32: it reads for two minutes before it says so.
        var tries = 0
        while (said("pick this up").isEmpty() && tries++ < 100) drain(ms = 2_000, rounds = 1)
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("pick this up").map { it.id })
        assertTrue(said("pick this up"), said("pick this up").contains("log couldn't be read"))
    }

    /** M3: a screen whose only prompt row is the message (no input row drawn under it) still counts as showing it. */
    @Test fun aMessageOnTheOnlyPromptRowCounts() = fixture("claude", "❯ pick this up\n\n● Working") {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("pick this up").map { it.id })
    }

    /** M3: two copies on the screen, one in the log: not sent again, kept until the log has it. */
    @Test fun aSecondIdenticalCopyOnTheScreenIsThisMessage() =
        fixture("claude", idleClaude.replace("Say hello in one word.", "continue\n\n● Working\n\n❯ continue")) {
            status(Status.IDLE)
            log("continue")
            val p = pending("continue").copy(seenBefore = 1).also { state("pendingSends", listOf(it)) }
            vm.sendPendingImmediately(p.text, p.at)
            drain()
            assertTrue(prompts.isEmpty())
            assertEquals(listOf(p.id), rows("continue").map { it.id })
        }

    /** M3: only a short first row of a message with several lines is compared. */
    @Test fun aShortFirstLineOnTheScreenCountsAsTheMessage() = fixture("claude", showing("Fix it")) {
        log("something else")
        status(Status.IDLE)
        val p = pending("Fix it\nand run the sample again")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(prompts.isEmpty())
        assertEquals(1, rows(p.text).size)
    }

    /** M4: one resend at a time; it can be tapped again when Claude still has not shown the message a minute later. */
    @Test fun aSecondTapWhileTheResendIsUnderWaySendsNothing() = fixture("claude", queuedTaken) {
        log("something else")
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        val row = rows("pick this up").single()
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals(1, prompts.count { "pick this up" in it })
        assertTrue(said("pick this up"), said("pick this up").contains("was just sent"))
        assertNotNull(vm.resendUnderWay(row.text, row.at))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertNull(vm.resendUnderWay(row.text, row.at))
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals(2, prompts.count { "pick this up" in it })
    }

    /** M4: a resend the computer refused is not under way; the row stays and the next tap sends. */
    @Test fun aFailedResendCanBeTappedAgain() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        promptFails = true
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        val row = rows("pick this up").single()
        assertNull(vm.resendUnderWay(row.text, row.at))
        promptFails = false
        prompts.clear()
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals(vm.notice.orEmpty(), 1, prompts.count { "pick this up" in it })
    }

    /** M1: the app locks while the tap's read is on its way. */
    @Test fun aResendStopsWhenTheAppLocksDuringTheRead() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up")
        afterRead = { state("locked", true) }
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("pick this up").map { it.id })
    }

    /** M1: the same for Force send immediately on a held message, which reads first under a blocked status. */
    @Test fun aForceSendStopsWhenTheAppLocksDuringTheRead() = fixture("claude", idleClaude) {
        status(Status.NEEDS_YOU)
        val p = pending("held one").copy(waiting = true, held = "a question is open").also { state("pendingSends", listOf(it)) }
        afterRead = { state("locked", true) }
        vm.forceSendPending(p.id)
        drain()
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("held one").map { it.id })
    }

    /** M2: the pane held another agent when this message was typed. */
    @Test fun aResendStopsWhenThePaneHasAnotherAgentNow() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        val was = vm.panes.single().copy(agent = "codex")
        val p = pending("pick this up").copy(recipient = was).also { state("pendingSends", listOf(it)) }
        vm.sendPendingImmediately(p.text, p.at)
        // Long enough for the second read, short of the five seconds a notice stays up.
        drain(ms = 50)
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("pick this up").map { it.id })
        assertTrue(said("pick this up"), said("pick this up").contains("another agent"))
    }

    /** M2: the computer reports another agent that the app's list does not show yet. */
    @Test fun aResendStopsWhenTheComputerReportsAnotherAgent() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up").copy(recipient = vm.panes.single()).also { state("pendingSends", listOf(it)) }
        remoteAgent = "codex"
        vm.sendPendingImmediately(p.text, p.at)
        drain(ms = 100)
        assertTrue(prompts.isEmpty())
        assertEquals(listOf(p.id), rows("pick this up").map { it.id })
    }

    private fun Fixture.keptByTheLock(text: String) {
        assertTrue(prompts.toString(), prompts.isEmpty())
        val row = rows(text).single()
        assertTrue("kept, not sent, with the reason: $row", row.waiting && !row.undelivered && row.held.orEmpty().contains("locked"))
        // 2.2.32: after unlocking it goes by itself, once.
        beforeNthRead = null
        state("locked", false)
        drain(ms = 1_000)
        assertEquals(1, prompts.count { text in it })
    }

    /** M1: the lock lands in the send's own read, after the tap's read passed. */
    @Test fun aResendStopsWhenTheAppLocksDuringTheSecondRead() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up")
        beforeNthRead = { n -> if (n == 2) state("locked", true) }
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        keptByTheLock("pick this up")
    }

    /** M1: the lock lands in the last check before the write. */
    @Test fun aResendStopsWhenTheAppLocksJustBeforeTheWrite() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        val p = pending("pick this up")
        beforeNthRead = { n -> if (n == 2) afterFirstGet = { state("locked", true) } }
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        keptByTheLock("pick this up")
    }

    private fun Fixture.heldRow(text: String) =
        pending(text).copy(waiting = true, held = "typing", bound = null).also { state("pendingSends", listOf(it)) }

    /** M1: Force send on a held message with no binding of its own: the lock lands in the send's read. */
    @Test fun aForceSendWithNoBindingStopsWhenTheAppLocksDuringItsRead() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        val p = heldRow("held one")
        beforeNthRead = { state("locked", true) }
        vm.forceSendPending(p.id)
        drain()
        keptByTheLock("held one")
    }

    /** M1: the same when the tap reads the pane first: the lock lands in the second read. */
    @Test fun aForceSendThatReadsFirstStopsWhenTheAppLocksDuringTheSecondRead() = fixture("claude", idleClaude) {
        status(Status.NEEDS_YOU)
        val p = heldRow("held one")
        afterRead = { status(Status.IDLE) }
        beforeNthRead = { n -> if (n == 2) state("locked", true) }
        vm.forceSendPending(p.id)
        drain()
        keptByTheLock("held one")
    }

    /** M4: Claude goes idle with its log still behind: the row turns to Resend, but the copy just sent may be on its way. */
    @Test fun aResendMarkedUndeliveredIsNotSentAgainWithinTheMinute() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        log("something else")
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertEquals(1, prompts.count { "pick this up" in it })
        // Eleven seconds later, as the row sees it.
        state("pendingSends", vm.pendingSends.map { it.copy(at = it.at - 11_000) })
        val read = vm.viewModelScope.launch { vm.readTranscript("p1") }
        drain()
        assertTrue(read.isCompleted)
        val row = rows("pick this up").single()
        assertTrue("marked undelivered: $row", row.canResend)

        vm.askPendingResend(row.id)
        vm.confirmResend()
        drain()
        assertEquals(1, prompts.count { "pick this up" in it })
        assertTrue(said("pick this up"), said("pick this up").contains("was just sent"))
        vm.forceSendPending(row.id)
        drain()
        assertEquals(1, prompts.count { "pick this up" in it })
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        vm.askPendingResend(row.id)
        vm.confirmResend()
        drain()
        assertEquals(2, prompts.count { "pick this up" in it })
    }

    /** M4: the row turns undelivered while a second tap's read is on its way: still the copy just sent, so nothing goes twice. */
    @Test fun aTapWhoseReadOutlivesTheIdleCheckSendsNothing() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        log("something else")
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertEquals(1, prompts.count { "pick this up" in it })
        val row = rows("pick this up").single()
        assertFalse(row.removable)
        afterRead = { state("pendingSends", vm.pendingSends.map { it.copy(at = it.at - 11_000, undelivered = true) }) }
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals(1, prompts.count { "pick this up" in it })
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })
        assertTrue(said("pick this up"), said("pick this up").contains("was just sent"))

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        vm.askPendingResend(row.id)
        vm.confirmResend()
        drain()
        assertEquals(2, prompts.count { "pick this up" in it })
    }

    // -- 2.2.19 (hd2219-force-send-3): every copy that went to Claude counts, not only Send immediately's.

    private fun Fixture.copies(text: String) = prompts.count { text in it }

    /** A tap on the greyed [text] inside the minute types nothing and says why; after the minute it sends. */
    private fun Fixture.tapWaitsTheMinute(text: String) {
        log("something else")
        assertEquals("the first copy went", 1, copies(text))
        val row = rows(text).single()
        assertFalse("greyed: $row", row.removable)
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals("no second copy", 1, copies(text))
        assertEquals(listOf(row.id), rows(text).map { it.id })
        assertTrue(said(text), said(text).contains("was just sent"))
        assertNotNull(vm.resendUnderWay(row.text, row.at))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertNull(vm.resendUnderWay(row.text, row.at))
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals("after the minute", 2, copies(text))
    }

    @Test fun aTapJustAfterTheFirstSendSendsNoSecondCopy() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        vm.sendMessage(vm.panes.single(), "pick this up")
        drain()
        tapWaitsTheMinute("pick this up")
    }

    /** The tap comes before herdr has even answered the first write. */
    @Test fun aTapWhileTheFirstSendIsGoingOutSendsNoSecondCopy() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        vm.sendMessage(vm.panes.single(), "pick this up")
        val row = rows("pick this up").single()
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals(1, copies("pick this up"))
    }

    @Test fun aTapJustAfterResendSendsNoSecondCopy() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        val p = pending("pick this up").copy(undelivered = true, recipient = vm.panes.single()).also { state("pendingSends", listOf(it)) }
        vm.askPendingResend(p.id)
        vm.confirmResend()
        drain()
        tapWaitsTheMinute("pick this up")
    }

    @Test fun aTapJustAfterForceSendSendsNoSecondCopy() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        vm.forceSendPending(heldRow("pick this up").id)
        drain()
        tapWaitsTheMinute("pick this up")
    }

    @Test fun aTapJustAfterAHeldSendGoesSendsNoSecondCopy() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        frame = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd()
        vm.sendMessage(vm.panes.single(), "pick this up")
        drain(rounds = 20)
        assertTrue(rows("pick this up").single().waiting)
        frame = idleClaude
        drain(ms = 100)
        tapWaitsTheMinute("pick this up")
    }

    /** Claude goes idle with its log behind, so the first send's row turns to Resend inside the minute. */
    @Test fun aFirstSendMarkedUndeliveredIsNotSentAgainWithinTheMinute() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        log("something else")
        vm.sendMessage(vm.panes.single(), "pick this up")
        drain()
        state("pendingSends", vm.pendingSends.map { it.copy(at = it.at - 11_000) })
        vm.viewModelScope.launch { vm.readTranscript("p1") }
        drain()
        val row = rows("pick this up").single()
        assertTrue("marked undelivered: $row", row.canResend)
        vm.askPendingResend(row.id)
        vm.confirmResend()
        drain()
        assertEquals(1, copies("pick this up"))
        vm.forceSendPending(row.id)
        drain()
        assertEquals(1, copies("pick this up"))
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        vm.askPendingResend(row.id)
        vm.confirmResend()
        drain()
        assertEquals(2, copies("pick this up"))
    }

    /** The minute only stops typing the text again: a copy Claude shows as queued still goes with Claude's own key. */
    @Test fun aQueuedCopyStillGoesWithClaudesKeyInsideTheMinute() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        vm.backgroundCheckMs = 10
        vm.sendMessage(vm.panes.single(), "pick this up")
        drain()
        assertEquals(1, copies("pick this up"))
        status(Status.WORKING)
        frame = queuedWriting
        afterCtrlB = queuedTaken
        val row = rows("pick this up").single()
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals(vm.notice.orEmpty(), "p1", vm.claudeSendNowAsk?.paneId)
        assertNull("the menu does not say wait", vm.resendUnderWay(row.text, row.at))
        vm.confirmClaudeSendNow("p1")
        drain(ms = 30, rounds = 120)
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+enter"), keys)
        assertEquals(1, copies("pick this up"))
    }

    /** A send the computer refused is not a copy: the next tap sends at once. */
    @Test fun aFirstSendThatFailedCanBeTappedAtOnce() = fixture("claude", idleClaude) {
        log("something else")
        status(Status.IDLE)
        promptFails = true
        vm.sendMessage(vm.panes.single(), "pick this up")
        drain()
        promptFails = false
        prompts.clear()
        val row = rows("pick this up").single()
        if (row.canResend) vm.forceSendPending(row.id) else vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertEquals(vm.notice.orEmpty(), 1, copies("pick this up"))
    }

    // A write that starts later (a held message's retry, a replay after a reconnect) counts from its start.

    /** A message held by an open question, whose retry is now writing it: the computer has it, the answer is still out. */
    private fun Fixture.heldWriteOut(text: String, idle: String = idleClaude,
                                     question: String = res("/captures/claude-2214-composer/question.txt").trimEnd()): AppViewModel.PendingSend {
        status(Status.IDLE)
        frame = question
        vm.sendMessage(vm.panes.single(), text)
        drain(rounds = 20)
        val row = rows(text).single()
        assertTrue("held: $row", row.waiting)
        writeReply = kotlinx.coroutines.CompletableDeferred()
        frame = idle
        drain(ms = 100)
        assertEquals("the held copy is being written", 1, copies(text))
        return row
    }

    /** A message sent offline, whose replay after the reconnect is now being written. */
    private fun Fixture.replayOut(text: String): AppViewModel.PendingSend {
        log("something else")
        status(Status.IDLE)
        state("link", Link.OFFLINE)
        vm.sendMessage(vm.panes.single(), text)
        drain()
        assertEquals(0, copies(text))
        assertTrue(rows(text).single().awaitingLink)
        writeReply = kotlinx.coroutines.CompletableDeferred()
        state("link", Link.CONNECTED)
        vm.viewModelScope.launch { vm.flushQueue() }
        drain(ms = 100)     // it goes as a held message does: first check after two seconds
        assertEquals("the replay is being written", 1, copies(text))
        return rows(text).single()
    }

    /** The computer answers the write; whatever a tap put behind it in the pane's queue goes too. */
    private fun Fixture.answerTheWrite() {
        checkNotNull(writeReply).complete(Unit)
        drain(ms = 100)
    }

    @Test fun aForceSendWhileTheHeldMessageIsBeingWrittenSendsNoSecondCopy() = fixture("claude", idleClaude) {
        val row = heldWriteOut("pick this up")
        vm.forceSendPending(row.id)
        drain(rounds = 20)
        val said = rows("pick this up").single().said.orEmpty()
        assertTrue(said, said.contains("already on its way"))
        answerTheWrite()
        assertEquals(1, copies("pick this up"))
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })
    }

    /** The same for an agent other than Claude, and for Remove: the row stays and says why. */
    @Test fun tapsWhileAHeldMessageIsBeingWrittenToCodexSendNoSecondCopyAndRemoveNothing() = fixture("codex", idleCodex) {
        val row = heldWriteOut("pick this up", idleCodex, res("/screens/codex/captured-2214-cross-harness/question.ansi"))
        vm.forceSendPending(row.id)
        drain(rounds = 20)
        assertTrue(rows("pick this up").single().said.orEmpty().contains("already on its way"))
        assertFalse(vm.removeHeld(row.id))
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })
        answerTheWrite()
        assertEquals(1, copies("pick this up"))
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })
    }

    @Test fun removeWhileAHeldMessageIsBeingWrittenKeepsItsRow() = fixture("claude", idleClaude) {
        val row = heldWriteOut("pick this up")
        assertFalse(vm.removeHeld(row.id))
        assertTrue(rows("pick this up").single().said.orEmpty().contains("already on its way"))
        answerTheWrite()
        assertEquals(1, copies("pick this up"))
    }

    private val idleCodex get() = res("/screens/codex/captured-2214-cross-harness/ordinary.ansi")

    // -- 2.3.10 (hd2310-immediate): Send immediately on a working Codex with its verified composer ----------

    private val codexBusyEmpty get() = res("/screens/codex/live-2026-11-26-busy/empty.ansi")
    private val codexBusyDraft get() = res("/screens/codex/live-2026-11-26-busy/draft.ansi")

    /** The verified working composer takes the tap at once, the way the native queue's Send now does. */
    @Test fun aForceSendOnAWorkingCodexWithItsLiveComposerSendsItAtTheTap() = fixture("codex", codexBusyEmpty) {
        status(Status.WORKING)
        vm.forceSendPending(heldRow("steer this").id)
        drain(rounds = 40)
        assertEquals(1, copies("steer this"))
        assertTrue(rows("steer this").none { it.waiting })
    }

    /** A draft in the composer is not a proven steering box: the row waits with the reason and no copy goes. */
    @Test fun aForceSendOnAWorkingCodexWithADraftWaitsWithTheReason() = fixture("codex", codexBusyDraft) {
        status(Status.WORKING)
        vm.forceSendPending(heldRow("steer this").id)
        drain(rounds = 30)
        assertEquals(0, copies("steer this"))
        val row = rows("steer this").single()
        assertTrue("kept, not sent: $row", row.waiting && !row.undelivered)
        assertTrue(said("steer this"), said("steer this").contains("can't take a message while it works"))
    }

    /**
     * Pi delta F1 (hd2310-immediate): a held Codex message that steering would refuse or misread (a `$` skill,
     * a slash or shell command, a long attachment) is never typed into the running turn; it waits until Codex is idle.
     */
    @Test fun aForceSendOnAWorkingCodexRefusesANonSteerableMessageUntilItIsIdle() = fixture("codex", codexBusyEmpty) {
        status(Status.WORKING)
        vm.forceSendPending(heldRow("\$review this").id)
        drain(rounds = 30)
        assertEquals(0, copies("\$review this"))
        val row = rows("\$review this").single()
        assertTrue("kept, not sent: $row", row.waiting && !row.undelivered)
        assertTrue(said("\$review this"), said("\$review this").contains("idle"))
    }

    /**
     * Pi delta F2 (hd2310-immediate): the composer was verified empty at the tap, but a draft is typed before the
     * write's own read. Nothing goes over the draft and the held row keeps its text.
     */
    @Test fun aDraftAppearingByTheWriteKeepsTheHeldTextAndTypesNothing() = fixture("codex", codexBusyEmpty) {
        status(Status.WORKING)
        val id = heldRow("steer this").id
        beforeNthRead = { n -> if (n >= 2) frame = codexBusyDraft }
        vm.forceSendPending(id)
        // Short drain: the held retry re-arms after about two seconds and would send once the draft is gone.
        drain(rounds = 15)
        assertEquals(0, copies("steer this"))
        val row = rows("steer this").single()
        assertTrue("kept, not sent, with its text: $row", row.waiting && !row.undelivered && row.text == "steer this")
    }

    @Test fun heldForceTriesTheAdvertisedMoveButNeverTypesIntoABusyAgent() {
        val muse = res("/backgrounding/muse-1.4.24/foreground.txt").replace("<running-separator>", "\u2014")
        for ((agent, running) in listOf("grok" to grokRunning, "agy" to agyRunning, "muse" to muse)) {
            fixture(agent, running) {
                vm.pushLimits = Backgrounder.Limits(maxPresses = 2, maxReads = 7, pollMs = 10, immediate = true)
                afterKey = {
                    frame = when (agent) {
                        "grok" -> grokMoved
                        "agy" -> if (keys.size == 1) agyConfirm else agyIdle
                        else -> res("/backgrounding/muse-1.4.24/background.txt")
                    }
                }
                val row = heldRow("held until ready")
                vm.forceSendPending(row.id)
                drain()
                assertEquals(agent, List(if (agent == "agy") 2 else 1) { "ctrl+b" }, keys)
                assertTrue(agent, prompts.isEmpty())
                assertTrue(agent, said(row.text).contains("takes no input while it works"))
            }
        }
    }

    @Test fun heldForceStopsWhenTheAgentAsksAQuestionAfterTheMove() = fixture("grok", grokRunning) {
        afterKey = { status(Status.NEEDS_YOU) }
        vm.forceSendPending(heldRow("held until ready").id)
        drain()
        assertEquals(listOf("ctrl+b"), keys)
        assertTrue(prompts.isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
    }

    /** No other agent gains a forced mid-turn send: each keeps its own reason and waits. */
    @Test fun aForceSendOnAnotherWorkingAgentStillSaysWhy() {
        for (agent in listOf("grok", "pi", "omp")) fixture(agent, fg) {
            status(Status.WORKING)
            vm.forceSendPending(heldRow("steer this").id)
            drain(rounds = 10)
            assertEquals(0, copies("steer this"))
            assertTrue(said("steer this"), said("steer this").contains("takes no input while it works"))
        }
    }

    /** With a draft set aside, the row stays held after the write until the draft is back. */
    @Test fun aForceSendBeforeAHeldMessageIsMarkedSentSendsNoSecondCopy() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        val row = heldRow("pick this up")
        val write = vm.viewModelScope.launch { vm.deliverHeld(row, clearBashMode = false) }
        drain()
        assertTrue(write.isCompleted)
        assertEquals(1, copies("pick this up"))
        assertTrue(rows("pick this up").single().waiting)
        vm.forceSendPending(row.id)
        drain()
        assertEquals(1, copies("pick this up"))
    }

    @Test fun aTapWhileTheReplayIsBeingWrittenSendsNoSecondCopy() = fixture("claude", idleClaude) {
        log("something else")
        // 2.2.32: a message sent offline goes as a held one does, so its row stays held until the write is answered.
        val row = replayOut("pick this up")
        vm.forceSendPending(row.id)     // Send now, as a held row shows it
        drain(rounds = 20)
        val said = said("pick this up")
        assertTrue(said, said.contains("already on its way") || said.contains("was just sent"))
        answerTheWrite()
        assertEquals(1, copies("pick this up"))
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })
    }

    private fun replayMarkedUndelivered(tap: Fixture.(Long) -> Unit) = fixture("claude", idleClaude) {
        val row = replayOut("pick this up")
        state("pendingSends", vm.pendingSends.map { it.copy(undelivered = true) })
        tap(row.id)
        drain(rounds = 20)
        answerTheWrite()
        assertEquals(1, copies("pick this up"))
        assertEquals(listOf(row.id), rows("pick this up").map { it.id })
    }

    @Test fun aResendWhileTheReplayIsBeingWrittenSendsNoSecondCopy() =
        replayMarkedUndelivered { vm.askPendingResend(it); vm.confirmResend() }

    @Test fun aForceSendWhileTheReplayIsBeingWrittenSendsNoSecondCopy() =
        replayMarkedUndelivered { vm.forceSendPending(it) }

    /** A refused write is no copy: the next tap sends at once. */
    private fun Fixture.refusedThenTapped(row: AppViewModel.PendingSend) {
        promptFails = true
        answerTheWrite()
        promptFails = false
        prompts.clear()
        val now = rows("pick this up").single()
        assertEquals(row.id, now.id)
        if (now.canResend) vm.forceSendPending(now.id) else vm.sendPendingImmediately(now.text, now.at)
        drain()
        assertEquals(vm.notice.orEmpty(), 1, copies("pick this up"))
    }

    @Test fun aHeldWriteThatFailedCanBeTappedAtOnce() = fixture("claude", idleClaude) { refusedThenTapped(heldWriteOut("pick this up")) }

    @Test fun aReplayThatFailedCanBeTappedAtOnce() = fixture("claude", idleClaude) { refusedThenTapped(replayOut("pick this up")) }

    // A greyed message is drawn in Chat, from Claude's log, so leaving that chat or losing its log stops the tap.

    /** Claude works and may have this message in its log; the app's copy of the log is behind and the screen shows no copy. */
    private fun tapInterrupted(interrupt: Fixture.() -> Unit) = fixture("claude", idleClaude) {
        status(Status.WORKING)
        log("something else")
        val p = pending("pick this up").copy(at = System.currentTimeMillis() - 61_000, recipient = vm.panes.single())
            .also { state("pendingSends", listOf(it)) }
        interrupt()
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertEquals(vm.notice.orEmpty(), 0, copies("pick this up"))
        assertEquals(listOf(p.id), rows("pick this up").map { it.id })
        assertTrue(said("pick this up"), said("pick this up").contains("chat was closed"))
        saysNothingElsewhere()
    }

    @Test fun openingAnotherPaneDuringTheTapsScreenReadSendsNothing() = tapInterrupted { afterRead = { vm.openPane("p2") } }

    /** After the log was read: the last read, of the pane's agent, is still out. */
    @Test fun openingAnotherPaneDuringTheTapsLastReadSendsNothing() = tapInterrupted { afterFirstGet = { vm.openPane("p2") } }

    @Test fun losingTheLogDuringTheTapSendsNothing() =
        tapInterrupted { afterRead = { state("transcriptState", TranscriptMode.OFF) } }

    // -- 2.2.20: a refusal stays with the pane that holds the message, whichever pane is open when it arrives.

    /** Neither the banner of every pane nor p2 (its notice and its raw-key panel) got p1's refusal. */
    private fun Fixture.saysNothingElsewhere() {
        assertNull(vm.notice)
        assertNull(vm.sendNoticeFor("p2"))
        assertNull("p2's keys are not offered for p1's refusal", vm.rawAnswerArmed["fixture|p2"])
    }

    private val questionScreen get() = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd()

    /** Lets [seconds] pass with the state changes heard, in steps. */
    private fun Fixture.pass(seconds: Int) = drain(ms = 100, rounds = seconds * 10)

    /** Send now (interrupt) with nothing queued: a refusal with no message row, so a passing notice of p1. */
    private fun Fixture.refuseWithoutARow() {
        vm.askClaudeSendNow("p1")
        assertTrue(inPane(), inPane().startsWith("Not sent"))
    }

    @Test fun aForceSendRefusedAfterAnotherPaneOpenedSaysSoOnItsOwnRow() = fixture("claude", questionScreen) {
        status(Status.NEEDS_YOU)
        val p = heldRow("held one")
        afterRead = { vm.openPane("p2") }
        vm.forceSendPending(p.id)
        drain()
        assertEquals(Screen.Agent("p2"), vm.screen)
        assertTrue(prompts.isEmpty())
        assertTrue(said("held one"), said("held one").contains("answer it first"))
        assertEquals("p1's keys are offered for it", said("held one"), vm.rawAnswerArmed["fixture|p1"])
        saysNothingElsewhere()
    }

    @Test fun aForceSendLockedInItsOwnReadSaysSoOnItsOwnRow() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        val p = heldRow("held one")
        beforeNthRead = { vm.openPane("p2"); state("locked", true) }
        vm.forceSendPending(p.id)
        drain()
        assertTrue(prompts.isEmpty())
        assertTrue(rows("held one").single().let { it.waiting && it.held.orEmpty().contains("locked") })
        saysNothingElsewhere()
    }

    @Test fun aBoundMessageForAnEarlierOccupantSaysSoInItsOwnPane() = fixture("claude", idleClaude) {
        status(Status.IDLE)
        val was = vm.panes.single().copy(terminalId = "earlier")
        vm.openPane("p2")
        vm.refuseBound(AppViewModel.BoundSend(was, "for the earlier one"), "fixture")
        assertEquals(QUEUED_OCCUPANT_CHANGED, inPane())
        assertEquals("for the earlier one", vm.composerDraft("p1"))
        saysNothingElsewhere()
    }

    @Test fun grokNotTakingTheMessageSaysSoOnItsOwnRow() = fixture("grok", grokHintless) {
        vm.pushLimits = Backgrounder.Limits(pollMs = 1)
        afterRead = { vm.openPane("p2") }
        startPending()
        drain()
        assertTrue(keys.isEmpty())
        assertTrue(said("finish the sample"), said("finish the sample").contains("still in its queue"))
        saysNothingElsewhere()
    }

    @Test fun aConfirmedSendNowRefusedAfterAnotherPaneOpenedSaysSoInItsOwnPane() = fixture("claude", queuedWriting) {
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        frame = frame.replace(queuedRow, "queued: something else entirely")
        afterFirstGet = { vm.openPane("p2") }
        vm.confirmClaudeSendNow("p1")
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(Screen.Agent("p2"), vm.screen)
        assertTrue(inPane(), inPane().contains("changed since you were asked"))
        saysNothingElsewhere()
    }

    @Test fun aConfirmedSendNowWhoseAgentLeftSaysSoInItsOwnPane() = fixture("claude", queuedWriting) {
        refreshWorkScreen()
        vm.askClaudeSendNow("p1")
        remoteAgent = "codex"
        vm.confirmClaudeSendNow("p1")
        vm.openPane("p2")
        drain()
        assertTrue(keys.isEmpty())
        assertEquals(com.billmongan.herdrdroid.herdr.KEY_OTHER_AGENT, inPane())
        saysNothingElsewhere()
        com.billmongan.herdrdroid.herdr.SendAnyway.dismiss()
    }

    /** The server changed while the tap's read was out: the tap used to end without a word. */
    @Test fun aTapWhoseServerChangedSaysItWasNotSent() = fixture("claude", queuedWriting) {
        val p = pending("pick this up")
        afterRead = { replaceServer() }
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertTrue(keys.isEmpty())
        assertTrue(said("pick this up"), said("pick this up").startsWith("Not connected"))
        assertNull(vm.notice)
        assertTrue("the other server's p1 is not armed", vm.rawAnswerArmed.isEmpty())
    }

    @Test fun aNewTapClearsWhatTheLastOneSaid() = fixture("claude", queuedWriting) {
        state("link", Link.OFFLINE)
        val p = pending("pick this up")
        vm.sendPendingImmediately(p.text, p.at)
        assertTrue(said("pick this up"), said("pick this up").startsWith("Not connected"))
        state("link", Link.CONNECTED)
        vm.sendPendingImmediately(p.text, p.at)
        drain()
        assertEquals("p1", vm.claudeSendNowAsk?.paneId)
        assertEquals("", said("pick this up"))
    }

    private val lasting = "Not confirmed: the start of your message is in the input box. Clear it in Terminal."

    @Test fun aPassingRefusalGivesTheLastingWarningBack() = fixture("claude", idleClaude) {
        vm.noteSendProblem("fixture", "p1", lasting)
        refuseWithoutARow()
        assertTrue(inPane() != lasting)
        pass(6)
        assertEquals(lasting, inPane())
    }

    @Test fun closingAPassingRefusalLeavesTheLastingWarning() = fixture("claude", idleClaude) {
        vm.noteSendProblem("fixture", "p1", lasting)
        refuseWithoutARow()
        vm.closeSendNotice("p1")
        assertEquals(lasting, inPane())
        vm.closeSendNotice("p1")
        assertEquals("", inPane())
    }

    @Test fun aRefusedKeyUnderAPassingRefusalDoesNotTakeTheWarningsPlace() = fixture("claude", idleClaude) {
        vm.noteSendProblem("fixture", "p1", lasting)
        refuseWithoutARow()
        vm.noteInputRefusal("fixture", "p1", TERMINAL_INPUT_REFUSAL)
        pass(6)
        assertEquals(lasting, inPane())
    }

    @Test fun aKeyThatGoesThroughClearsItsRefusalUnderAPassingOne() = fixture("claude", idleClaude) {
        vm.noteInputRefusal("fixture", "p1", TERMINAL_INPUT_REFUSAL)
        refuseWithoutARow()
        vm.clearInputRefusal("p1")
        pass(6)
        assertEquals("", inPane())
    }

    @Test fun aRefusalWaitsUntilItsPaneIsShown() = fixture("claude", idleClaude) {
        vm.openPane("p2")
        refuseWithoutARow()
        pass(8)
        assertTrue("still unseen", inPane().startsWith("Not sent"))
        vm.openPane("p1")
        pass(3)
        assertTrue("shown for its five seconds", inPane().startsWith("Not sent"))
        pass(4)
        assertEquals("", inPane())
    }

    @Test fun anUnseenRefusalGoesWhenAnotherAgentTakesThePane() = fixture("claude", idleClaude) {
        vm.openPane("p2")
        refuseWithoutARow()
        drain(rounds = 5)
        state("panes", vm.panes.map { it.copy(agent = "codex") })
        drain(rounds = 5)
        assertEquals("", inPane())
    }

    @Test fun theSameRefusalTappedAgainKeepsItsOwnFiveSeconds() = fixture("claude", idleClaude) {
        refuseWithoutARow()
        pass(4)
        refuseWithoutARow()
        pass(3)
        assertTrue("the first one's timer does not take it down", inPane().startsWith("Not sent"))
        pass(3)
        assertEquals("", inPane())
    }

    // -- 2.2.32: a message sent into the running turn (the blue button's steer) -----------------------------------

    private val steerQueued = helpersWithoutCommand
    /** The same screen before the two messages were typed. */
    private val steerBefore = steerQueued.lines().let { rows ->
        val first = rows.indexOfFirst { "second test, one" in it }
        val last = rows.indexOfFirst { "Queued" in it && "to send now" in it }
        (rows.take(first) + rows.drop(last + 1)).joinToString("\n")
    }
    private val steerText = "second test, one: reply only BETA"

    private fun Fixture.steer(text: String = steerText) {
        vm.backgroundCheckMs = 10
        assertEquals(AppViewModel.ComposerRoute.SENT,
            vm.sendComposerText(checkNotNull(vm.pane("p1")), text, null, null, terminalView = false, steer = true))
        drain(ms = 30, rounds = 120)
    }

    @Test fun steeringClaudePressesItsSendNowKeyOnceWithNoQuestion() = fixture("claude", steerBefore) {
        afterPrompt = { frame = steerQueued }
        afterCtrlB = cap355("helpers-after-ctrl-enter")
        steer()
        assertEquals(1, prompts.size)
        assertEquals(inPane(), listOf("ctrl+enter"), keys)
        assertNull(vm.claudeSendNowAsk)
        assertEquals("no note when it worked", "", inPane())
    }

    @Test fun steeringClaudeWithNothingQueuedPressesNoKey() = fixture("claude", steerBefore) {
        steer()
        assertEquals(1, prompts.size)
        assertEquals(emptyList<String>(), keys)
        assertEquals("", inPane())
    }

    @Test fun steeringClaudeNeverPressesTheKeyForSomeoneElsesQueue() = fixture("claude", steerBefore) {
        afterPrompt = { frame = steerQueued }
        steer("a message Claude already took")
        assertEquals(1, prompts.size)
        assertEquals(emptyList<String>(), keys)
    }

    @Test fun steeringClaudePressesNoKeyWhenTheScreenChangesAndSaysWhereTheMessageIs() = fixture("claude", steerBefore) {
        afterPrompt = { frame = steerQueued }
        atCheck = { frame = steerQueued.replace("second test, one", "another message") }
        steer()
        assertEquals(1, prompts.size)
        assertEquals(emptyList<String>(), keys)
        assertTrue(vm.pendingSends.toString(), said(steerText).contains("Claude's own queue"))
    }

    /** Nobody asked for this key, so a pane that can't be checked raises no dialog about it. */
    @Test fun steeringClaudeWithAnUncheckedPaneAsksNothing() = fixture("claude", steerBefore) {
        afterPrompt = { frame = steerQueued; failedGets = 100 }
        steer()
        assertEquals(emptyList<String>(), keys)
        assertNull(com.billmongan.herdrdroid.herdr.SendAnyway.ask)
        assertTrue(vm.pendingSends.toString(), said(steerText).contains("Claude's own queue"))
    }

    @Test fun aSecondSteerPressesNoSecondKeyWhileTheFirstMessageIsStillHeld() = fixture("claude", steerBefore) {
        afterPrompt = { frame = steerQueued }
        steer()
        assertEquals(listOf("ctrl+enter"), keys)
        state("link", Link.CONNECTED)
        steer("second test, two: this is a much longer queued message that has to wrap over more than one row of the pane " +
            "because the owner writes long sentences on a phone, reply only GAMMA")
        assertEquals("the first key may still land: $keys", listOf("ctrl+enter"), keys)
        assertEquals(2, prompts.size)
    }
}
