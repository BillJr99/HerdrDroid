package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.BACKGROUND_REFUSED_MARK
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.BackgroundStep
import com.billmongan.herdrdroid.herdr.Backgrounder
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.backgroundCheckPasses
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import java.time.Duration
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

/**
 * 2.3.5 (slice send-all): "Send all immediately" in the message box's ⋯ menu sends every queued
 * message of this chat, oldest first, through the single send-immediately path, with no second way to
 * send, no extra question. Red first: the view model has no send-all yet, so all of these fail.
 */
@RunWith(AndroidJUnit4::class)
class SendAllVm235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private companion object {
        fun res(path: String) = checkNotNull(SendAllVm235Test::class.java.getResource(path)).readText().replace("\r", "")
        val grokRunning = res("/screens/grok/live-2026-11-25-probe/grok-running.ansi")
        val grokMoved = res("/screens/grok/live-2026-11-25-probe/grok-after-ctrlb.ansi")
    }

    private fun fixture(agent: String, frame: String, test: Fixture.() -> Unit) {
        val f = Fixture(agent, frame)
        try { f.test() } finally {
            f.vm.viewModelScope.cancel()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private class Fixture(val agent: String, var frame: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        var terminal = "t1"
        var keyDelay = 0L
        val taken = mutableListOf<Long>()
        val keys = mutableListOf<String>()
        var afterCtrlB: String? = null
        var afterKey: (() -> Unit)? = null
        var beforeNthRead: ((Int) -> Unit)? = null
        var statusNow = Status.WORKING
        var reads = 0
        /** Once true, the computer's key write is uncertain (exit -2): the send may have gone. */
        var uncertainWrites = false

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("current", server)
            state("link", Link.CONNECTED)
            panes("p1")
            vm.screen = Screen.Agent("p1")
            vm.pushLimits = Backgrounder.Limits(maxPresses = 3, maxReads = 10, pollMs = 10)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        fun panes(vararg ids: String) {
            state("panes", ids.map {
                com.billmongan.herdrdroid.herdr.Pane(it, "tab", "w1", agent, statusNow, "", "/fixture", terminalId = terminal)
            })
        }

        fun status(s: Status) {
            statusNow = s
            frame = if (s == Status.NEEDS_YOU) res("/screens/grok/captured-2214-cross-harness/question.ansi") else grokRunning
            vm.recordPaneRead(frame, "p1")
            panes("p1")
        }

        fun pending(id: Long, text: String, paneId: String = "p1"): AppViewModel.PendingSend {
            val p = AppViewModel.PendingSend(id, paneId, text, System.currentTimeMillis() + id, 0, serverId = "fixture")
            state("pendingSends", vm.pendingSends + p)
            return p
        }

        /** The agent takes one queued message, as a Ctrl+B press does: it leaves the queue. */
        fun take(id: Long) {
            val row = vm.pendingSends.single { it.id == id }
            vm.transcriptPane = row.paneId
            state("transcriptState", TranscriptMode.ON)
            state("transcriptItems", vm.transcriptItems + com.billmongan.herdrdroid.transcript.UserItem("u$id", row.text))
            taken += id
            state("pendingSends", vm.pendingSends.filter { it.id != id })
        }

        /** The agent takes this chat's oldest queued message, as a Ctrl+B press does. */
        fun takeOldest(paneId: String = "p1") {
            vm.pendingSendsShown(paneId).minByOrNull { it.at }?.let { take(it.id) }
        }

        fun drain(ms: Long = 30, rounds: Int = 60) = repeat(rounds) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            Thread.sleep(2)
        }

        private fun ok(out: String) = ExecResult(0, out, "")

        private val statusWord get() = when (statusNow) {
            Status.IDLE -> "idle"
            Status.NEEDS_YOU -> "blocked"
            else -> "working"
        }

        private fun paneOn(t: String) =
            "{\"pane_id\":\"p1\",\"workspace_id\":\"w1\",\"tab_id\":\"tab\",\"agent\":\"$agent\",\"agent_status\":\"$statusWord\",\"cwd\":\"/fixture\",\"terminal_id\":\"$t\",\"scroll\":{\"offset_from_bottom\":0}}"

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (BACKGROUND_REFUSED_MARK in command) {
                val now = com.billmongan.herdrdroid.herdr.cardOccupantDigest(
                    org.json.JSONObject(paneOn(terminal)))
                val occupant = Regex("""'p1' '([0-9a-f]{64})' '-'""").find(command)?.groupValues?.get(1)
                if (now != occupant) return ExecResult(1, "OCCUPANT_REFUSED\n", "")
                val step = BackgroundStep.entries.single {
                    Regex("""'p1' '${it.check}'(?: (?:[0-9a-f]{64}|-)){0,2} && """).containsMatchIn(command)
                }
                if (!backgroundCheckPasses(step, frame)) return ExecResult(1, "BACKGROUND_REFUSED\n", "")
                keys += command.trimEnd().substringAfterLast("'send-keys' 'p1' ").split("' '")
                    .joinToString(" ") { it.trim('\'') }
                if (keyDelay > 0) kotlinx.coroutines.delay(keyDelay)
                if (uncertainWrites) return ExecResult(-2, OCCUPANT_PASSED_MARK, "")
                afterCtrlB?.let { frame = it }
                afterKey?.invoke()
                return ok(com.billmongan.herdrdroid.herdr.OCCUPANT_PASSED_MARK + "\n")
            }
            return when {
                command.endsWith("'pane' 'get' 'p1'") -> ok("{\"result\":{\"pane\":${paneOn(terminal)}}}")
                "@@herdrdroid-tabs@@" in command -> ok("{\"result\":{\"panes\":[${paneOn(terminal)}]}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}")
                command.endsWith("'pane' 'list'") -> ok("{\"result\":{\"panes\":[${paneOn(terminal)}]}}")
                command.contains("'pane' 'read' 'p1'") -> {
                    reads++
                    beforeNthRead?.invoke(reads)
                    ok(frame)
                }
                command.contains("'pane' 'send-keys' 'p1' ") -> error("unguarded key")
                else -> ok("")
            }
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            ok("{\"ok\":true,\"cur\":{\"off\":1},\"reset\":false,\"items\":[]}")

        override suspend fun bulk(command: String): ExecResult =
            ok("{\"result\":{\"panes\":[${paneOn(terminal)}]}\n@@herdrdroid-tabs@@ 0\n{\"result\":{\"tabs\":[]}}")

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }

    // -- The menu entry: "Send all immediately (N)" --------------------------------------------

    @Test fun menuHiddenWithNoQueuedMessages() = fixture("grok", grokRunning) {
        assertNull(vm.sendAllMenuEntry("p1"))
    }

    @Test fun menuHiddenWhenSendImmediatelyBlocked() = fixture("grok", grokRunning) {
        pending(1, "one")
        status(Status.NEEDS_YOU)
        assertNull("a question blocks the whole run", vm.sendAllMenuEntry("p1"))
    }

    @Test fun menuHiddenForAgentWithoutSendImmediately() = fixture("codex", grokRunning) {
        pending(1, "one")
        assertNull("codex has no send-immediately", vm.sendAllMenuEntry("p1"))
    }

    @Test fun menuShowsCount() = fixture("grok", grokRunning) {
        pending(1, "one")
        pending(2, "two")
        pending(3, "three")
        assertEquals("Send all immediately (3)", vm.sendAllMenuEntry("p1"))
    }

    // -- The run: oldest first, one after the other ---------------------------------------------

    @Test fun sendsFiveOldestFirstThenEnds() = fixture("grok", grokRunning) {
        pending(1, "first")
        pending(2, "second")
        pending(3, "third")
        pending(4, "fourth")
        pending(5, "fifth")
        state("pendingSends", vm.pendingSends.reversed())
        afterKey = {
            assertEquals(taken, vm.sendAllDone("p1"))
            take(vm.pushingSends.single())
        }
        vm.sendAllImmediately("p1")
        for (i in 0 until 400) {
            drain(10, 2)
            if (taken == listOf(1L, 2L, 3L, 4L, 5L) && vm.sendingAll["p1"] == null) break
        }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), taken)
        assertNull("the run ends when the queue is empty", vm.sendingAll["p1"])
        assertEquals("one press per message", 5, keys.size)
    }

    @Test fun questionAfterFirstWaitsThenResumes() = fixture("grok", grokRunning) {
        pending(1, "first")
        pending(2, "second")
        var delivered = 0
        afterKey = {
            takeOldest()
            delivered++
            if (delivered == 1) status(Status.NEEDS_YOU)
        }
        vm.sendAllImmediately("p1")
        for (i in 0 until 200) {
            drain(10, 2)
            if (vm.sendAllDone("p1") == listOf(1L)) break
        }
        assertEquals(listOf(1L), taken)
        assertEquals(listOf(1L), vm.sendAllDone("p1"))
        assertNotNull("still waiting on the question", vm.sendingAll["p1"])
        val keysWhileBlocked = keys.size
        drain(100, 15)
        val reason = vm.sendAllProgressText("p1").orEmpty()
        assertTrue(reason, reason.contains("question", ignoreCase = true))
        assertEquals("nothing sent while blocked", keysWhileBlocked, keys.size)
        status(Status.WORKING)
        afterKey = { takeOldest() }
        for (i in 0 until 400) {
            drain(10, 2)
            if (taken == listOf(1L, 2L) && vm.sendingAll["p1"] == null) break
        }
        assertEquals(listOf(1L, 2L), taken)
        assertNull(vm.sendingAll["p1"])
    }

    @Test fun unknownResultStopsAndSaysSo() = fixture("grok", grokRunning) {
        pending(1, "first")
        pending(2, "second")
        pending(3, "third")
        afterKey = { takeOldest(); uncertainWrites = true }
        vm.sendAllImmediately("p1")
        for (i in 0 until 100) {
            drain(10, 2)
            if (vm.sendingAll["p1"] == null) break
        }
        assertEquals(listOf(1L), taken)
        assertEquals(2, keys.size)
        assertEquals(listOf(2L, 3L), vm.pendingSendsShown("p1").map { it.id })
        assertNull("stopped, not waiting", vm.sendingAll["p1"])
        assertTrue("says the result is unknown", vm.notice.orEmpty().contains("unknown", ignoreCase = true))
    }

    @Test fun messageAddedMeanwhileIsSentToo() = fixture("grok", grokRunning) {
        pending(1, "first")
        pending(2, "second")
        afterKey = {
            takeOldest()
            if (taken.size == 1) pending(3, "meanwhile")
        }
        vm.sendAllImmediately("p1")
        for (i in 0 until 400) {
            drain(10, 2)
            if (taken == listOf(1L, 2L, 3L) && vm.sendingAll["p1"] == null) break
        }
        assertEquals(listOf(1L, 2L, 3L), taken)
        assertNull(vm.sendingAll["p1"])
    }

    @Test fun stopEndsTheRun() = fixture("grok", grokRunning) {
        pending(1, "first")
        pending(2, "second")
        afterKey = { take(1L); status(Status.NEEDS_YOU) }
        vm.sendAllImmediately("p1")
        for (i in 0 until 200) {
            drain(10, 2)
            if (vm.sendAllDone("p1") == listOf(1L)) break
        }
        assertEquals(listOf(1L), taken)
        vm.stopSendAll("p1")
        drain(rounds = 60)
        assertEquals(listOf(1L), taken)
        assertNull(vm.sendingAll["p1"])
        assertEquals("the first left, the second stays queued", listOf(2L), vm.pendingSendsShown("p1").map { it.id })
    }

    // -- Guards ---------------------------------------------------------------------------------

    private fun Fixture.pauseAfterOne() {
        pending(1, "first")
        pending(2, "second")
        afterKey = { takeOldest(); status(Status.NEEDS_YOU) }
        vm.sendAllImmediately("p1")
        drain(100, 25)
        assertEquals(listOf(1L), vm.sendAllDone("p1"))
        assertEquals(1, keys.size)
        afterKey = { takeOldest() }
    }

    private fun Fixture.checkStopped() {
        drain(100, 35)
        assertEquals("no press on another target", 1, keys.size)
        assertNull(vm.sendingAll["p1"])
    }

    @Test fun samePaneIdOnAnotherServerNeverInheritsTheRun() = fixture("grok", grokRunning) {
        pauseAfterOne()
        state("current", server.copy(id = "other"))
        state("pendingSends", vm.pendingSends + vm.pendingSends.single().copy(id = 3L, serverId = "other"))
        status(Status.WORKING)
        checkStopped()
        state("current", server)
        checkStopped()
    }

    @Test fun samePaneIdInAnotherViewModelHasNoRun() = fixture("grok", grokRunning) {
        pauseAfterOne()
        fixture("grok", grokRunning) {
            assertNull(vm.sendingAll["p1"])
        }
    }

    @Test fun replacementOccupantEndsTheRun() = fixture("grok", grokRunning) {
        pauseAfterOne()
        terminal = "replacement"
        status(Status.WORKING)
        checkStopped()
    }

    @Test fun newConnectionEndsTheRun() = fixture("grok", grokRunning) {
        pauseAfterOne()
        connection = Any()
        status(Status.WORKING)
        checkStopped()
    }

    @Test fun temporaryLinkLossHoldsTheNextPressUntilConnected() = fixture("grok", grokRunning) {
        pauseAfterOne()
        state("link", Link.OFFLINE)
        status(Status.WORKING)
        drain(100, 25)
        assertEquals(1, keys.size)
        val reason = vm.sendAllProgressText("p1").orEmpty()
        assertTrue(reason, Regex("connect|link|offline", RegexOption.IGNORE_CASE).containsMatchIn(reason))
        state("link", Link.CONNECTED)
        drain(100, 35)
        assertEquals(listOf(1L, 2L), taken)
        assertNull(vm.sendingAll["p1"])
    }

    @Test fun losingThePaneEndsTheRun() = fixture("grok", grokRunning) {
        pauseAfterOne()
        panes()
        checkStopped()
    }

    private fun Fixture.unknownAfterOnePress() {
        for (second in 1..160) {
            drain(1_000, 1)
            if (vm.sendingAll["p1"] == null) break
        }
        assertEquals(1, keys.size)
        assertNull(vm.sendingAll["p1"])
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("unknown", ignoreCase = true))
    }

    @Test fun agedOutWithoutLogIsNotADelivery() = fixture("grok", grokRunning) {
        val row = pending(1, "first")
        afterKey = {
            state("pendingSends", listOf(row.copy(at = row.at - 16 * 60_000L)))
            statusNow = Status.IDLE
            panes("p1")
            frame = "Done."
        }
        vm.sendAllImmediately("p1")
        unknownAfterOnePress()
        assertEquals(1L, vm.pendingSends.single().id)
    }

    @Test fun latePushCallbackDoesNotStartAnotherPush() = fixture("grok", grokRunning) {
        pending(1, "first")
        keyDelay = 65_000L
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        drain(1_000, 75)
        assertEquals(listOf(1L), taken)
        assertEquals(1, keys.size)
        assertNull(vm.sendingAll["p1"])
    }

    @Test fun idleWithoutConfirmationNeverPushesTwice() = fixture("grok", grokRunning) {
        pending(1, "first")
        afterKey = {
            statusNow = Status.IDLE
            panes("p1")
            frame = "Done."
        }
        vm.sendAllImmediately("p1")
        drain(100, 20)
        status(Status.WORKING)
        unknownAfterOnePress()
    }

    private val one = "/screens/claude/captured-2.1.346-queued/one-queued.ansi"
    private val first = "queued one: then summarize it in one line"
    private val longText = (1..10).joinToString("\n") { "Line $it " + "check this ".repeat(8).trim() }

    @Test fun terminalQueueAppearsWithoutAPhoneSendAndLeavesWhenTaken() = fixture("claude", res(one)) {
        frame = frame.replace(first, longText.replace("\n", "\n  "))
        vm.recordPaneRead(frame, "p1")
        val parsed = com.billmongan.herdrdroid.herdr.claudeQueuedMessages(frame).single()
        assertTrue(com.billmongan.herdrdroid.herdr.claudeQueuedIs(parsed, longText))
        assertEquals(1, vm.pendingFor("p1").size)
        val row = vm.pendingSendsShown("p1").single()
        assertTrue(com.billmongan.herdrdroid.herdr.claudeQueuedIs(row.text, longText))
        vm.recordPaneRead(res("/screens/claude/captured-2.1.346-queued/one-cleared.ansi"), "p1")
        assertTrue(vm.pendingFor("p1").isEmpty())
        assertTrue(vm.pendingSends.isEmpty())
    }

    @Test fun relayedQueueSendsOnceWithTheConfirmedKey() = fixture("claude", res(one)) {
        val relay = com.billmongan.herdrdroid.herdr.RelayText.framed("Helper", longText)
        frame = frame.replace(first, relay.replace(" ⏎ ", "\n  ⏎ "))
        vm.recordPaneRead(frame, "p1")
        val row = vm.pendingSendsShown("p1").single()
        assertTrue(com.billmongan.herdrdroid.herdr.claudeQueuedIs(row.text, relay))
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertNotNull(vm.claudeSendNowAsk)
        afterCtrlB = res("/screens/claude/captured-2.1.346-queued/one-cleared.ansi")
        vm.confirmClaudeSendNow("p1")
        vm.confirmClaudeSendNow("p1")
        drain()
        assertEquals(1, keys.size)
    }

    @Test fun bothQueuedMessagesKeepTheirOrderAndDoNotDuplicatePhoneRows() =
        fixture("claude", res("/screens/claude/captured-2.1.346-queued/q-two-queued.ansi")) {
            vm.recordPaneRead(frame, "p1")
            pending(5, first)
            assertEquals(listOf(first, "queued two: and give it a title"), vm.pendingFor("p1").map { it.first })
        }

    @Test fun aDifferentQueueAtTheTapCannotBeSent() = fixture("claude", res(one)) {
        vm.recordPaneRead(frame, "p1")
        val row = vm.pendingSendsShown("p1").single()
        frame = frame.replace(first, "another message")
        vm.sendPendingImmediately(row.text, row.at)
        drain()
        assertNull(vm.claudeSendNowAsk)
        assertTrue(keys.isEmpty())
    }

    @Test fun otherAgentsIgnoreClaudeRows() = fixture("grok", res(one)) {
        vm.recordPaneRead(frame, "p1")
        assertTrue(vm.pendingFor("p1").isEmpty())
    }

    private val runningQueue = "/screens/claude/captured-2.1.334-queued/queued-behind-foreground-task.ansi"

    private fun Fixture.forceQueue() {
        vm.recordPaneRead(frame, "p1")
        vm.askClaudeSendNow("p1")
        assertNotNull(vm.claudeSendNowAsk)
        vm.confirmClaudeSendNow("p1")
        drain(100, 80)
    }

    @Test fun moveTaskFirstThenUseTheNamedKeyEvenIfHintRemains() = fixture("claude", res(runningQueue)) {
        forceQueue()
        assertEquals(listOf("ctrl+b", "ctrl+enter"), keys)
    }

    @Test fun unreadableScreenAfterMovingNeverRestartsTheMove() = fixture("claude", res(runningQueue)) {
        afterKey = {
            frame = ""
            val unreadable = reads + 1
            beforeNthRead = { n -> if (n > unreadable) frame = res(runningQueue) }
        }
        forceQueue()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun takenWhileMovingNeedsNoFurtherKey() = fixture("claude", res(runningQueue)) {
        afterKey = { frame = res("/screens/claude/captured-2.1.334-queued/after-ctrl-enter.ansi") }
        forceQueue()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun questionAfterBackgroundStopsSendNow() = fixture("claude", res(runningQueue)) {
        afterKey = { status(Status.NEEDS_YOU) }
        forceQueue()
        assertEquals(listOf("ctrl+b"), keys)
    }

    @Test fun claudeRefusalStopsImmediately() = fixture("claude", res("/screens/claude/captured-2.1.346-queued/one-queued.ansi")) {
        vm.recordPaneRead(frame, "p1")
        pending(1, "queued one: then summarize it in one line")
        assertNotNull(vm.sendAllMenuEntry("p1"))
        frame = frame.replace("ctrl+x ctrl+s to send now", "ctrl+q to send now")
        vm.sendAllImmediately("p1")
        drain(100, 35)
        assertTrue(reads > 0)
        assertTrue(keys.isEmpty())
        assertNull(vm.sendingAll["p1"])
        val row = vm.pendingSends.single()
        assertEquals(1L, row.id)
        assertTrue("a refusal is visible", !row.said.isNullOrBlank() || !vm.notice.isNullOrBlank())
    }

    @Test fun quotaHoldStopsTheRun() = fixture("grok", grokRunning) {
        val key = checkNotNull(com.billmongan.herdrdroid.herdr.QuotaProfiles.key("grok"))
        val reading = com.billmongan.herdrdroid.herdr.QuotaReading(
            System.currentTimeMillis(),
            listOf(com.billmongan.herdrdroid.herdr.QuotaItem("weekly", 100.0, null)))
        state("quotas", mapOf(key to reading))
        pending(1, "first")
        pending(2, "second")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        for (i in 0 until 200) {
            drain(10, 2)
            if (vm.sendingAll["p1"] == null) break
        }
        assertTrue(keys.isEmpty())
        assertEquals(emptyList<Long>(), taken)
        assertNull(vm.sendingAll["p1"])
        assertEquals("nothing sent on a quota hold", 2, vm.pendingSendsShown("p1").size)
    }

    @Test fun twoChatsRunAlone() = fixture("grok", grokRunning) {
        pending(1, "one-a", "p1")
        pending(2, "one-b", "p1")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        for (i in 0 until 400) {
            drain(10, 2)
            if (taken == listOf(1L, 2L) && vm.sendingAll["p1"] == null) break
        }
        assertEquals(listOf(1L, 2L), taken)
        assertNull(vm.sendingAll["p1"])
        assertNull("no run leaks into another chat", vm.sendingAll["p2"])
    }

    @Test fun diag01_menuEntryShown() = fixture("grok", grokRunning) {
        pending(1, "one")
        assertEquals("Send all immediately (1)", vm.sendAllMenuEntry("p1"))
    }

    @Test fun diag02_runRegisters() = fixture("grok", grokRunning) {
        pending(1, "one")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        assertTrue("the run registered", vm.sendingAll.containsKey("p1"))
    }

    @Test fun diag03_pressFires() = fixture("grok", grokRunning) {
        pending(1, "one")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        for (i in 0 until 100) {
            drain(10, 2)
            if (keys.isNotEmpty()) break
        }
        assertTrue("a Ctrl+B press went out, keys=$keys", keys.isNotEmpty())
    }

    @Test fun diag04_takeRemovesWithoutCoroutines() = fixture("grok", grokRunning) {
        pending(1, "one")
        pending(2, "two")
        takeOldest()
        assertEquals(listOf(2L), vm.pendingSendsShown("p1").map { it.id })
    }

    @Test fun diag05_singleDeliveryMarksDone() = fixture("grok", grokRunning) {
        pending(1, "one")
        afterKey = { takeOldest() }
        vm.sendAllImmediately("p1")
        for (i in 0 until 200) {
            drain(10, 2)
            if (taken == listOf(1L) && vm.sendingAll["p1"] == null) break
        }
        assertEquals(listOf(1L), taken)
        assertNull(vm.sendingAll["p1"])
    }
}
