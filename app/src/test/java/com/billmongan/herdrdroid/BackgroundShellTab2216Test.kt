package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.BACKGROUND_CHECK
import com.billmongan.herdrdroid.herdr.BACKGROUND_REFUSED_EXIT
import com.billmongan.herdrdroid.herdr.BACKGROUND_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.BackgroundStep
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Backgrounder
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OCCUPANT_CHANGED_EXIT
import com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK
import com.billmongan.herdrdroid.herdr.OCCUPANT_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.PANE_NOT_LISTED
import com.billmongan.herdrdroid.herdr.PaneDispatch
import com.billmongan.herdrdroid.herdr.SendAnyway
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.backgroundCheckPasses
import com.billmongan.herdrdroid.herdr.cardOccupantDigest
import com.billmongan.herdrdroid.herdr.claudeComposerRegion
import com.billmongan.herdrdroid.herdr.claudeQueuedIdentity
import com.billmongan.herdrdroid.herdr.claudeRunningTasks
import com.billmongan.herdrdroid.herdr.claudeTaskForCommand
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * 2.2.16 Addendum 5: tapping "Background it" from the Shells tab or Terminal view must succeed when
 * a running shell's output, timer, cwd, or session changes between render and click, while still
 * refusing on a changed pane ID, closed tab, replaced agent, or open question/dialog, and without
 * weakening question-answer or terminal-key guards.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundShellTab2216Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private companion object {
        fun res(path: String) = checkNotNull(BackgroundShellTab2216Test::class.java.getResource(path)).readText().replace("\r", "")
        val claudeFg = res("/screens/claude/live-2026-11-25-probe/claude-fg1.ansi")
        val claudeMoved = res("/screens/claude/live-2026-11-25-probe/claude-after-ctrlb.ansi")
        val grokRunning = res("/screens/grok/live-2026-11-25-probe/grok-running.ansi")
        val grokMoved = res("/screens/grok/live-2026-11-25-probe/grok-after-ctrlb.ansi")
        val agyArm = res("/screens/agy/live-2026-11-25-probe/agy-running.ansi")
        val agyConfirm = res("/screens/agy/live-2026-11-25-probe/agy-after-ctrlb.ansi")
        val agyMoved = res("/screens/agy/live-2026-11-25-probe/agy-after-ctrlb2.ansi")
        val museFg = res("/backgrounding/muse-1.4.24/foreground.txt").replace("<running-separator>", "\u2014")
        val museMoved = res("/backgrounding/muse-1.4.24/background.txt")
        val gitFg = res("/screens/claude/captured-2.1.334-foreground/git-foreground.ansi")
        const val GIT_CMD = "git -c core.pager=cat log --oneline -1 2>&1; ./check.sh"
    }

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try { f.test() } finally {
            SendAnyway.dismiss()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private class Fixture(val agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()

        val keys = mutableListOf<String>()
        var afterCtrlB: String? = null
        var onCtrlB: (() -> Unit)? = null
        var atCheck: (() -> Unit)? = null
        var terminal = "t1"
        var remoteScroll = 0
        var remoteCwd = "/fixture"
        var remoteSession: String? = null
        var remoteTab = "tab"
        var remoteAgent: String? = null
        var paneGone = false
        var checks = 0
        var statusNow = Status.WORKING

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            status(Status.WORKING)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.screen = Screen.Agent("p1")
            vm.backgroundCheckMs = 10
            vm.pushLimits = Backgrounder.Limits(maxPresses = 3, maxReads = 10, pollMs = 10)
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun status(s: Status) {
            statusNow = s
            state("panes", listOf(com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", agent, s, "", "/fixture", terminalId = terminal)))
        }

        fun paneDispatch(): PaneDispatch = field("paneDispatch").get(vm) as PaneDispatch

        fun refreshWorkScreen() {
            val read = vm.viewModelScope.launch { vm.refreshWorkScreen("p1") }
            drain(rounds = 15)
            assertTrue(read.isCompleted)
        }

        fun drain(ms: Long = 30, rounds: Int = 80) = repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            Thread.sleep(2)
        }

        override suspend fun bulk(command: String): ExecResult = ok(
            """{"result":{"panes":[${paneOn()}]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}""".trimMargin(),
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            check(expectedConnection == null || expectedConnection === connection) { "unexpected connection" }
            if (BACKGROUND_REFUSED_MARK in command) {
                checks++
                val occupant = Regex("""'p1' '([0-9a-f]{64})' '-'""").find(command)!!.groupValues[1]
                val now = cardOccupantDigest(JSONObject(paneOn()))
                if (now != occupant) return ExecResult(OCCUPANT_CHANGED_EXIT, "$OCCUPANT_REFUSED_MARK\n", "")
                atCheck?.also { atCheck = null }?.invoke()
                val step = BackgroundStep.entries.single { Regex("""'p1' '${it.check}'(?: (?:[0-9a-f]{64}|-)){0,2} && """).containsMatchIn(command) }
                if (!backgroundCheckPasses(step, frame)) return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                val task = Regex("""'p1' 'claude(?:-queued)?' ([0-9a-f]{64})(?: ([0-9a-f]{64}))? && """).find(command)
                if (task != null) {
                    if (remoteScroll != 0 || (statusNow != Status.IDLE && statusNow != Status.WORKING))
                        return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                    val identity = if (step == BackgroundStep.CLAUDE_QUEUED) claudeQueuedIdentity(frame) else claudeRunningTasks(frame).singleOrNull()
                    if (identity == null || task.groupValues[1] != sha256Hex(identity.toByteArray())) return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                    val region = claudeComposerRegion(frame)
                    if (task.groupValues[2].isNotEmpty() && (region == null || task.groupValues[2] != sha256Hex(region.toByteArray()))) return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                }
                if (remoteScroll != 0) return ExecResult(BACKGROUND_REFUSED_EXIT, "$BACKGROUND_REFUSED_MARK\n", "")
                keys += command.trimEnd().substringAfterLast("'p1' '").trimEnd('\'')
                onCtrlB?.invoke() ?: afterCtrlB?.let { frame = it }
                return ok("$OCCUPANT_PASSED_MARK\n")
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") && paneGone -> ExecResult(1, "", "pane not found")
                command.endsWith("'pane' 'list'") -> ok("""{"result":{"panes":[${if (paneGone) "" else paneOn()}]}}""")
                command.endsWith("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":${paneOn()}}}""")
                command.contains("'pane' 'read' 'p1'") -> ok(frame)
                command.contains("'pane' 'send-keys' 'p1' ") -> { keys += Regex("""'pane' 'send-keys' 'p1' '([^']+)'""").find(command)?.groupValues?.get(1).orEmpty(); ok("") }
                else -> ok("")
            }
        }

        private val statusWord get() = when (statusNow) {
            Status.IDLE -> "idle"
            Status.NEEDS_YOU -> "blocked"
            else -> "working"
        }

        private fun paneOn(): String {
            val a = remoteAgent ?: agent
            val session = remoteSession?.let { ""","agent_session":{"agent":"$a","kind":"id","source":"herdr:$a","value":"$it"}""" }.orEmpty()
            return """{"pane_id":"p1","workspace_id":"w1","tab_id":"$remoteTab","agent":"$a","agent_status":"$statusWord","cwd":"/fixture","foreground_cwd":"$remoteCwd","terminal_id":"$terminal","scroll":{"offset_from_bottom":$remoteScroll}$session}"""
        }

        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    @Test fun grokShellTabBackgroundsEvenWhenScreenOutputTicksBetweenRenderAndCheck() = fixture("grok", grokRunning) {
        afterCtrlB = grokMoved
        atCheck = { frame = "Live shell output tick 123\n" + frame }
        vm.backgroundForeground("p1")
        drain()
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
        assertEquals("Moved to the background.", vm.notice)
        assertFalse(vm.notice.orEmpty().contains("view changed"))
    }

    @Test fun museShellTabBackgroundsEvenWhenElapsedTimerAndOutputChange() = fixture("muse", museFg) {
        afterCtrlB = museMoved
        atCheck = {
            frame = "New command output line\n" + frame.replace("running (1s", "running (14.2s")
        }
        vm.backgroundForeground("p1")
        drain()
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
        assertEquals("Moved to the background.", vm.notice)
    }

    @Test fun terminalBackgroundSucceedsWhenShellCwdSessionOrTabMovesAfterRender() {
        for ((agent, start, moved) in listOf(
            Triple("claude", claudeFg, claudeMoved),
            Triple("grok", grokRunning, grokMoved),
        )) fixture(agent, start) {
            val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(read.isCompleted)
            val renderedFrame = checkNotNull(vm.terminalFrame("p1"))
            // Shell cwd, session, tab, and live screen output all move before the click.
            remoteCwd = "/fixture/subdir"
            remoteSession = "new-session-id"
            remoteTab = "tab-2"
            state(
                "panes",
                listOf(
                    com.billmongan.herdrdroid.herdr.Pane(
                        "p1", remoteTab, "w1", agent, Status.WORKING, "", remoteCwd,
                        terminalId = terminal, sessionId = remoteSession,
                    ),
                ),
            )
            frame = "Tick output line\n" + start
            val secondRead = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(secondRead.isCompleted)
            afterCtrlB = moved
            vm.backgroundTerminalTask("p1", renderedFrame)
            drain()
            assertEquals("$agent: ${vm.notice}", listOf("ctrl+b"), keys)
            assertFalse(vm.notice.orEmpty().contains("view changed"))
        }
    }

    @Test fun claudeBackgroundReReadsFreshScreenAfterWaitingForPaneDispatchLane() = fixture("claude", claudeFg) {
        val release = checkNotNull(paneDispatch().tryAcquire("fixture" to "p1"))
        try {
            vm.backgroundForeground("p1")
            drain(rounds = 6)
            assertTrue("nothing sent while lane is busy", keys.isEmpty())
            // Screen ticks with extra output and an updated timer while waiting on the lane.
            frame = "Tick output while waiting\n" + claudeFg.replace("(4s)", "(19s)")
            afterCtrlB = claudeMoved
        } finally {
            release()
        }
        drain()
        assertEquals(vm.notice.orEmpty(), listOf("ctrl+b"), keys)
        assertEquals(1, checks)
    }

    @Test fun changedPaneIdOrClosedTabRefusesWithClearMessageAndSendsNothing() {
        fixture("claude", gitFg) {
            refreshWorkScreen()
            val (occupant, task) = checkNotNull(vm.commandTarget("p1", GIT_CMD))
            vm.backgroundCommand("p2", occupant, task)
            drain(rounds = 10)
            assertTrue(keys.isEmpty())
            assertEquals(0, checks)
            assertEquals(PANE_NOT_LISTED, vm.notice)
        }
        fixture("claude", claudeFg) {
            val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(read.isCompleted)
            val renderedFrame = checkNotNull(vm.terminalFrame("p1"))
            vm.backgroundTerminalTask("p2", renderedFrame)
            drain(rounds = 10)
            assertTrue(keys.isEmpty())
            assertEquals(0, checks)
            assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("Wait for a verified read"))
        }
        fixture("claude", claudeFg) {
            state("panes", emptyList<com.billmongan.herdrdroid.herdr.Pane>())
            paneGone = true
            vm.backgroundForeground("p1")
            drain(rounds = 10)
            assertTrue(keys.isEmpty())
            assertEquals(0, checks)
            assertEquals(PANE_NOT_LISTED, vm.notice)
        }
    }

    @Test fun terminalGuardForRegularKeysIsNotWeakenedWhenOccupantChanges() = fixture("claude", claudeFg) {
        val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
        drain(rounds = 10)
        assertTrue(read.isCompleted)
        val renderedFrame = checkNotNull(vm.terminalFrame("p1"))
        // Cwd changes before reading again: sendTerminalKeys still refuses on strict sameOccupant.
        remoteCwd = "/fixture/subdir"
        val secondRead = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
        drain(rounds = 10)
        assertTrue(secondRead.isCompleted)
        vm.sendTerminalKeys("p1", renderedFrame, "Down")
        drain(rounds = 10)
        assertTrue("regular terminal keys must still refuse on strict frame mismatch", keys.isEmpty())
    }

    @Test fun realHostBackgroundCheckWithDashArgAllowsLiveTicksAndRefusesScrolledOrBlocked() {
        val py = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() }.getOrNull()
        assumeTrue("python3 needed", py == 0)
        val dir = Files.createTempDirectory("bg-shell-check-2216").toFile()
        try {
            val screenFile = File(dir, "screen.txt")
            val stub = File(dir, "herdr")
            val statusFile = File(dir, "status.txt")
            val offsetFile = File(dir, "offset.txt")
            stub.writeText(
                """
                #!/bin/sh
                if [ "$2" = "read" ]; then
                  cat '${screenFile.absolutePath}'
                else
                  s=$(cat '${statusFile.absolutePath}')
                  o=$(cat '${offsetFile.absolutePath}')
                  printf '{"result":{"pane":{"agent_status":"%s","scroll":{"offset_from_bottom":%s}}}}\n' "${'$'}s" "${'$'}o"
                fi
                """.trimIndent() + "\n",
            )
            stub.setExecutable(true)

            fun run(step: BackgroundStep, screen: String, offset: Int = 0, status: String = "working"): Int {
                screenFile.writeText(screen)
                statusFile.writeText(status)
                offsetFile.writeText(offset.toString())
                val proc = ProcessBuilder("python3", "-c", BACKGROUND_CHECK, stub.path, "p1", step.check, "-")
                    .redirectErrorStream(true).start()
                assertTrue(proc.waitFor(10, TimeUnit.SECONDS))
                proc.inputStream.readBytes()
                return proc.exitValue()
            }

            assertEquals("grok live tick passes", 0, run(BackgroundStep.GROK, "Tick 99\n" + grokRunning))
            assertEquals("muse live tick passes", 0, run(BackgroundStep.MUSE, "New row\n" + museFg.replace("running (1s", "running (25.4s")))
            for (st in listOf("idle", "working", "done", "blocked", "unknown", "")) {
                assertEquals("grok status=$st passes", 0, run(BackgroundStep.GROK, grokRunning, status = st))
                assertEquals("muse status=$st passes", 0, run(BackgroundStep.MUSE, museFg, status = st))
                assertEquals("agy-arm status=$st passes", 0, run(BackgroundStep.AGY_ARM, agyArm, status = st))
                assertEquals("agy-confirm status=$st passes", 0, run(BackgroundStep.AGY_CONFIRM, agyConfirm, status = st))
            }
            assertEquals("grok scrolled back refuses", BACKGROUND_REFUSED_EXIT, run(BackgroundStep.GROK, grokRunning, offset = 2))
            assertEquals("grok dialog refuses", BACKGROUND_REFUSED_EXIT, run(BackgroundStep.GROK, grokRunning + "\n Esc to cancel"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun terminalBackgroundRefusesWhenTallScanEpochAdvancesAfterFrameWasPainted() = fixture("claude", claudeFg) {
        val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
        drain(rounds = 10)
        assertTrue(read.isCompleted)
        val renderedFrame = checkNotNull(vm.terminalFrame("p1"))
        val epochField = AppViewModel::class.java.getDeclaredField("tallScanEpoch").apply { isAccessible = true }
        epochField.setLong(vm, epochField.getLong(vm) + 1L)
        vm.backgroundTerminalTask("p1", renderedFrame)
        drain(rounds = 10)
        assertTrue("stale epoch frame must not send keys: $keys", keys.isEmpty())
        assertTrue(vm.notice.orEmpty().contains("Wait for a verified read"))
    }

    @Test fun nonClaudeBackgroundSupportsAllReportedStatusesThroughViewModel() {
        for (st in listOf(Status.IDLE, Status.WORKING, Status.DONE, Status.UNKNOWN)) {
            fixture("grok", grokRunning) {
                status(st)
                afterCtrlB = grokMoved
                vm.backgroundForeground("p1")
                drain()
                assertEquals("grok status=$st: ${vm.notice}", listOf("ctrl+b"), keys)
            }
            fixture("muse", museFg) {
                status(st)
                afterCtrlB = museMoved
                vm.backgroundForeground("p1")
                drain()
                assertEquals("muse status=$st: ${vm.notice}", listOf("ctrl+b"), keys)
            }
            fixture("agy", agyArm) {
                status(st)
                onCtrlB = { frame = if (keys.size == 1) agyConfirm else agyMoved }
                vm.backgroundForeground("p1")
                drain(ms = 40, rounds = 120)
                assertEquals("agy status=$st (${vm.notice})", listOf("ctrl+b", "ctrl+b"), keys)
            }
        }
    }

    @Test fun terminalBackgroundRefusesWhenDifferentAgentReplacesOccupantOrPaneRemovedFromLiveList() {
        // L1: different agent replaces occupant on the SAME pane id "p1" before click.
        fixture("claude", claudeFg) {
            val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(read.isCompleted)
            val renderedFrame = checkNotNull(vm.terminalFrame("p1"))
            remoteAgent = "grok"
            state(
                "panes",
                listOf(com.billmongan.herdrdroid.herdr.Pane("p1", "tab", "w1", "grok", Status.WORKING, "", "/fixture", terminalId = terminal)),
            )
            vm.backgroundTerminalTask("p1", renderedFrame)
            drain(rounds = 10)
            assertTrue("replaced agent must not receive keys: $keys", keys.isEmpty())
            assertTrue(vm.notice.orEmpty().contains("Wait for a verified read"))
        }

        // L2: matching frame id "p1" passed when "p1" closed (removed from panes), exercising CardTarget.isCurrent.
        fixture("claude", claudeFg) {
            val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
            drain(rounds = 10)
            assertTrue(read.isCompleted)
            val renderedFrame = checkNotNull(vm.terminalFrame("p1"))
            state("panes", emptyList<com.billmongan.herdrdroid.herdr.Pane>())
            vm.backgroundTerminalTask("p1", renderedFrame)
            drain(rounds = 10)
            assertTrue("closed tab must not receive keys: $keys", keys.isEmpty())
            assertTrue(vm.notice.orEmpty().contains("Wait for a verified read"))
        }
    }
}
