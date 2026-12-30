package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.WatchService
import com.billmongan.herdrdroid.questions.AskItem
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.transcript.ChatStore
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.6: switching between servers shows the last kept state at once (0 round trips),
 * verifies the link behind it before accepting any send/answer/approval, opens the
 * wanted pane before inventory completes, keeps per-server metadata, remembers the
 * detected backend (with fallback), and respects Keep connected for parked links.
 */
@RunWith(AndroidJUnit4::class)
class ServerSwitch236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val dir = File(app.cacheDir, "chats-switch-236").apply { deleteRecursively() }
    private val seal = DraftSeal.seal
    private val open = DraftSeal.open
    private val vms = mutableListOf<AppViewModel>()
    private var service: org.robolectric.android.controller.ServiceController<WatchService>? = null

    @Before fun setUp() {
        DraftSeal.seal = { it.reversedArray() }
        DraftSeal.open = { it.reversedArray() }
    }

    @After fun tearDown() {
        vms.forEach { it.clearForTest() }
        vms.clear()
        idle()
        service?.destroy()
        service = null
        WatchService.running = false
        DraftSeal.seal = seal
        DraftSeal.open = open
        dir.deleteRecursively()
    }

    private fun store() = ChatStore(dir, { b: ByteArray -> b.reversedArray() }, { b: ByteArray -> b.reversedArray() })
    private fun model(withStore: Boolean = true) = AppViewModel(app).apply {
        if (withStore) chatStoreForTest = store()
        openPassword = { "fixture" }
        vms += this
    }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun aColdWebSocketProbeRetriesOnlyLinkFailures() {
        val vm = model(false)
        val relay = com.billmongan.herdrdroid.store.Server(name = "test", host = "localhost", port = 22,
            user = "fixture", herdrPath = "herdr", wsUrl = "wss://example.invalid/")
        var attempts = 0
        var result: String? = null
        vm.viewModelScope.launch {
            result = vm.withWakeRetry(relay, vm.connectRun) {
                if (++attempts < 3) throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("waking"))
                "ready"
            }
        }
        idle()
        assertEquals(1, attempts)
        idle(2_000)
        assertEquals(2, attempts)
        idle(4_000)
        assertEquals("ready", result)
        val changed = com.billmongan.herdrdroid.ssh.HostKeyChanged("expected", "unexpected")
        var rejected: Throwable? = null
        vm.viewModelScope.launch {
            rejected = runCatching { vm.withWakeRetry(relay, vm.connectRun) { throw changed } }.exceptionOrNull()
        }
        idle()
        assertSame(changed, rejected)
    }

    private fun until(what: String, limitMs: Long = 25_000, step: Long = 10, done: () -> Boolean) {
        val end = System.nanoTime() + limitMs * 1_000_000L
        while (!done()) {
            assertTrue("timed out: $what\n${DiagLog.text().lines().takeLast(30).joinToString("\n")}", System.nanoTime() < end)
            idle(step)
            Thread.sleep(5)
        }
    }

    private fun setupMetadataAnswers(far: SlowHerdr, claudeVer: String, ctxPct: Int, ctxPane: String = "tab-w1:p5") {
        far.extraAnswer = { cmd ->
            when {
                "@@ver" in cmd -> 0 to "@@ver claude $claudeVer\n"
                "context-use.json" in cmd -> {
                    val nowSec = System.currentTimeMillis() / 1000
                    0 to """{"generated_at":$nowSec,"panes":[{"pane":"$ctxPane","pct":$ctxPct,"window":200000,"used":${ctxPct * 2000}}]}"""
                }
                else -> null
            }
        }
    }

    private fun commandTag(cmd: String): String = when {
        "@@detect" in cmd -> "detect"
        "'--version'" in cmd || cmd.endsWith("--version") -> "check"
        "'pane' 'list'" in cmd -> "pane-list"
        "@@herdrdroid@@" in cmd -> "previews"
        "@@ver" in cmd -> "agent-versions"
        "context-use.json" in cmd -> "context-use"
        "__panes__" in cmd -> "pane-stream"
        "__follow__" in cmd -> "transcript-follow"
        "transcript.py" in cmd -> "transcript"
        "'pane' 'read'" in cmd -> "pane-read"
        "'agent' 'wait'" in cmd || " agent wait " in cmd -> "agent-wait"
        cmd == "true" -> "true"
        else -> cmd.take(32)
    }

    // SlowHerdr marks even panes working. The previous connection's prefetchChats can still
    // deliver its first read (p2) on the parked session while the switch opens p5.
    private val paneField = Regex(""""pane":"(w\d+:p\w+)"""")

    private fun switchTag(command: String, opening: String): String? {
        // The previous visit can still be checking installed plugins or waiting for a status change
        // on the same parked session. Neither command opens a pane or verifies the switch.
        if (command == "'/fixture/herdr' 'plugin' 'list' '--json'") return null
        if (command.startsWith("bash -c 'exec 3<&0; pids=; reader=; ") &&
            " agent wait " in command && "@@chg " in command) return null
        val tag = commandTag(command)
        if (tag != "transcript") return tag
        val pane = paneField.findAll(command).singleOrNull()?.groupValues?.get(1)
        return tag.takeUnless { pane != null && pane != opening }
    }

    @Test fun switchTraceDistinguishesBackgroundPollsFromOpeningReads() {
        val pane = "w1:p5"
        val plugins = "'/fixture/herdr' 'plugin' 'list' '--json'"
        assertNull(switchTag(plugins, pane))
        assertNull(switchTag("bash -c 'exec 3<&0; pids=; reader=; ( herdr agent wait w1:p5 && echo @@chg w1:p5 )'", pane))
        assertNotNull(switchTag("$plugins; other", pane))
        assertEquals("agent-wait", switchTag("herdr agent wait w1:p5", pane))
        assertEquals("detect", switchTag("echo @@detect", pane))
        assertEquals("pane-list", switchTag("herdr 'pane' 'list'", pane))
        assertEquals("pane-read", switchTag("herdr 'pane' 'read' w1:p5", pane))
    }

    @Test fun onlyAnIdentifiedOtherPanesTranscriptIsExcluded() {
        val other = """transcript.py 'claude' '/fixture' '{"pane":"w1:p2"}'"""
        assertNull(switchTag(other, "w1:p5"))
        assertEquals("transcript", switchTag(other, "w1:p2"))
        assertEquals("transcript", switchTag("transcript.py '{}'", "w1:p5"))
        assertEquals("transcript", switchTag(other + other.replace("p2", "p5"), "w1:p5"))
        assertEquals("transcript-follow", switchTag("__follow__ $other", "w1:p5"))
        assertEquals("check", switchTag("herdr --version", "w1:p5"))
    }

    private fun showsKept(vm: AppViewModel, serverId: String, paneId: String): Boolean {
        val g = vm.glance
        if (g != null && g.server == serverId && g.pane.id == paneId && (g.chat != null || g.rows.isNotBlank())) return true
        return vm.current?.id == serverId && (vm.screen as? Screen.Agent)?.paneId == paneId &&
            ((vm.transcriptPane == paneId && vm.transcriptItems.isNotEmpty()) || vm.cachedPaneRows(paneId) != null)
    }

    private fun usableChat(vm: AppViewModel, serverId: String, paneId: String): Boolean =
        vm.current?.id == serverId && vm.link == Link.CONNECTED && vm.herdr != null &&
            (vm.screen as? Screen.Agent)?.paneId == paneId &&
            ((vm.transcriptPane == paneId && vm.transcriptItems.isNotEmpty()) || vm.cachedPaneRows(paneId) != null)

    private fun freshChat(vm: AppViewModel, serverId: String, paneId: String): Boolean =
        vm.current?.id == serverId && vm.link == Link.CONNECTED &&
            (vm.screen as? Screen.Agent)?.paneId == paneId &&
            vm.transcriptPane == paneId && vm.transcriptItems.isNotEmpty() && !vm.transcriptSaved

    /**
     * Step 1 measurement and red-first latency assertions at fixed 120 ms RTT per round trip.
     * Prints a complete measurement table before asserting the target invariants.
     */
    @Test fun measureServerSwitchLatency() {
        val rtt = 120L
        SlowHerdr(rtt).use { farA ->
            SlowHerdr(rtt).use { farB ->
                setupMetadataAnswers(farA, "2.1.100", 25, "tab-w1:p1")
                setupMetadataAnswers(farB, "2.1.200", 55, "tab-w1:p5")
                val trace = java.util.concurrent.CopyOnWriteArrayList<Pair<Any, String>>()
                farB.onCommand = { session, command -> trace.add(session to command) }
                val serverA = farA.server.copy(id = "srv-a", name = "Alpha", passwordCipher = "x", backend = null)
                val serverB = farB.server.copy(id = "srv-b", name = "Beta", passwordCipher = "x", backend = null)
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                // Warm up B first: visit w1:p5, load its transcript and stream screens, save kept state.
                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B connected") { vm.current?.id == serverB.id && vm.panes.size == 10 && vm.paneReader.screens.known(serverB.id).size == 10 }
                vm.openPane("w1:p5")
                vm.viewModelScope.launch { vm.readTranscript("w1:p5") }
                until("B chat & versions") { vm.transcriptPane == "w1:p5" && vm.transcriptItems.isNotEmpty() && !vm.transcriptSaved && vm.agentVersions["claude"] == "2.1.200" }
                vm.keepScreens(now = true)
                until("B screens saved") { store().loadScreens(serverB.id) != null }

                // Switch to A and open w1:p1; B's link stays parked in ServerLinks (warm).
                vm.switchTo(serverA.id, "w1:p1")
                until("A connected") { vm.current?.id == serverA.id && (vm.screen as? Screen.Agent)?.paneId == "w1:p1" && vm.panes.size == 10 }
                until("A settled") { !vm.connecting }

                val report = StringBuilder("\nSWITCH_MEASURE_START (rtt=${rtt}ms)\n")
                report.append("| Case | Opened | Tap->Kept cmds | Tap->Kept ms | Tap->Usable cmds | Tap->Usable ms | Tap->Fresh cmds | Tap->Fresh ms | Glance gap | Commands |\n")
                report.append("|---|---|---|---|---|---|---|---|---|---|\n")

                fun measureSwitch(label: String, paneId: String?, expectedKeptPane: String): Map<String, Any> {
                    // A retired session can finish a background read while the next one signs in.
                    val cmdStart = trace.size
                    fun switchCommands(): List<String> {
                        val observed = trace.drop(cmdStart)
                        val session = observed.firstOrNull { commandTag(it.second) == "check" }?.first ?: return emptyList()
                        // Two list pollers run beside the switch and may fall anywhere in it; they are not part of it.
                        return observed.filter { it.first === session }
                            .mapNotNull { switchTag(it.second, paneId ?: expectedKeptPane) }
                            .filterNot { it == "previews" || it.startsWith("sh -c 'for q in") }
                    }
                    val acceptStart = farB.accepts.get()
                    val t0 = System.nanoTime()
                    fun ms() = (System.nanoTime() - t0) / 1_000_000L
                    fun cmds() = switchCommands().size

                    vm.switchTo(serverB.id, paneId)
                    val syncKept = showsKept(vm, serverB.id, expectedKeptPane)
                    var keptMs = if (syncKept) 0L else -1L
                    var keptCmds = if (syncKept) 0 else -1
                    var glanceGap = false
                    var sawKept = syncKept
                    var usableMs = -1L
                    var usableCmds = -1
                    var openedPane: String? = null
                    var freshLaunched = false

                    val end = System.nanoTime() + 25_000_000_000L
                    while (System.nanoTime() < end) {
                        val activePane = (vm.screen as? Screen.Agent)?.paneId
                        val nowKept = showsKept(vm, serverB.id, expectedKeptPane)
                        if (!sawKept && nowKept) {
                            sawKept = true
                            keptMs = ms()
                            keptCmds = cmds()
                        } else if (sawKept && !nowKept && usableMs < 0) {
                            glanceGap = true
                        }
                        if (usableMs < 0 && activePane == expectedKeptPane && usableChat(vm, serverB.id, expectedKeptPane)) {
                            usableMs = ms()
                            usableCmds = cmds()
                            openedPane = activePane
                        }
                        // This read is the test's own: it goes after the app's check, or on a slow run it is counted as the app's first command.
                        if (usableMs >= 0 && !freshLaunched && openedPane != null && switchCommands().isNotEmpty()) {
                            freshLaunched = true
                            val p = openedPane
                            vm.viewModelScope.launch { vm.readTranscript(p) }
                        }
                        if (freshLaunched && openedPane != null && freshChat(vm, serverB.id, openedPane)) break
                        idle(10)
                        Thread.sleep(2)
                    }
                    assertTrue("switch timed out ($label), screen=${vm.screen}, current=${vm.current?.id}", openedPane != null && freshChat(vm, serverB.id, openedPane))
                    val freshMs = ms()
                    val freshCmds = cmds()
                    // Allow any parallel post-connect commands to land briefly for accurate breakdown.
                    val settled = System.nanoTime() + 400_000_000L
                    while (System.nanoTime() < settled) { idle(10); Thread.sleep(2) }
                    val allCmds = switchCommands()
                    assertEquals("first command on the switching session ($label): $allCmds; ${trace.drop(cmdStart).take(2).map { it.second.takeLast(300) }}", "check", allCmds.firstOrNull())
                    val newAccepts = farB.accepts.get() - acceptStart
                    val row = "| $label | $openedPane | $keptCmds | $keptMs | $usableCmds | $usableMs | $freshCmds | $freshMs | $glanceGap | accepts=$newAccepts ${allCmds.joinToString(",")} |"
                    println("SWITCH_ROW: $row")
                    report.append("$row\n")
                    return mapOf(
                        "syncKept" to syncKept,
                        "openedPane" to (openedPane ?: ""),
                        "keptCmds" to keptCmds,
                        "keptMs" to keptMs,
                        "usableCmds" to usableCmds,
                        "usableMs" to usableMs,
                        "freshCmds" to freshCmds,
                        "freshMs" to freshMs,
                        "glanceGap" to glanceGap,
                        "allCmds" to allCmds,
                        "accepts" to newAccepts,
                    )
                }

                // Case 1: Warm link, explicit paneId.
                val beforeWarm = trace.size
                val warmPane = measureSwitch("warm (paneId)", "w1:p5", "w1:p5")

                // Opening the kept chat can beat its inventory. Let that inventory's coordinator
                // request reach B before parking it again. This is outside both measured switches.
                val sync = com.billmongan.herdrdroid.herdr.shq(com.billmongan.herdrdroid.cogload.coordinatorScript)
                until("B received the warm visit's coordinator sync") {
                    trace.drop(beforeWarm).any { it.second.endsWith(sync) }
                }

                // Return to A.
                vm.switchTo(serverA.id, "w1:p1")
                until("back on A") { vm.current?.id == serverA.id && !vm.connecting }

                // Case 2: Warm link, paneId = null (machine menu switch).
                val warmNull = measureSwitch("warm (paneId=null)", null, "w1:p5")

                // Return to A and expire B's parked link (simulate 5-minute park expiry).
                vm.switchTo(serverA.id, "w1:p1")
                until("back on A before expire") { vm.current?.id == serverA.id && !vm.connecting }
                vm.serverLinks.reload(listOf(serverA))
                Thread.sleep(50)
                idle(50)

                // Case 3: Expired link, explicit paneId.
                val expiredPane = measureSwitch("expired (paneId)", "w1:p5", "w1:p5")

                report.append("SWITCH_MEASURE_END\n")
                val table = report.toString()
                println(table)

                // Red-first assertions:
                assertEquals("warm switch must show kept screen synchronously (0 RTT)\n$table", 0, warmPane["keptCmds"])
                assertEquals("warm switch must not drop glance before opening agent\n$table", false, warmPane["glanceGap"])
                assertTrue("warm switch usable chat should take exactly 1 command (check before inventory)\n$table", warmPane["usableCmds"] == 1)
                @Suppress("UNCHECKED_CAST")
                assertFalse("warm switch must not re-fetch cached agentVersions\n$table", "agent-versions" in (warmPane["allCmds"] as List<String>))

                assertEquals("warm switch with paneId=null must show kept screen at 0 RTT\n$table", 0, warmNull["keptCmds"])
                assertEquals("warm switch with paneId=null must return to B's last pane\n$table", "w1:p5", warmNull["openedPane"])

                // Expired link: detectBackend must NOT run before usableChat (may verify behind the opened chat for Automatic).
                assertTrue("expired switch must open a new SSH connection\n$table", (expiredPane["accepts"] as Int) >= 1)
                assertEquals("expired switch must show kept screen at 0 RTT\n$table", 0, expiredPane["keptCmds"])
                assertEquals("expired switch must not drop glance before opening agent\n$table", false, expiredPane["glanceGap"])
                assertTrue("expired switch usable chat should take exactly 1 command (check before inventory, no blocking detect)\n$table", expiredPane["usableCmds"] == 1)
            }
        }
    }

    @Test fun keptScreenNeverAcceptsSendAnswerOrApprovalBeforeLinkChecked() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                val serverA = farA.server.copy(id = "safe-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "safe-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B open") { vm.current?.id == serverB.id && vm.panes.size == 10 && vm.paneReader.screens.known(serverB.id).size == 10 }
                val paneOnB = vm.pane("w1:p5")!!
                vm.openPane("w1:p5")
                vm.viewModelScope.launch { vm.readTranscript("w1:p5") }
                until("B chat cached") { vm.transcriptPane == "w1:p5" && vm.transcriptItems.isNotEmpty() }
                vm.keepScreens(now = true)
                until("B saved") { store().loadScreens(serverB.id) != null }

                vm.switchTo(serverA.id, "w1:p1")
                until("A open") { vm.current?.id == serverA.id && !vm.connecting }

                // Gate B's link check so B stays in kept-screen connecting state while we tap fast.
                val checkEntered = CountDownLatch(1)
                val releaseCheck = CountDownLatch(1)
                farB.extraAnswer = { cmd ->
                    if ("'--version'" in cmd || cmd.endsWith("--version")) {
                        checkEntered.countDown()
                        releaseCheck.await(10, TimeUnit.SECONDS)
                        0 to "herdr 0\n"
                    } else null
                }
                farA.commands.clear()
                farB.commands.clear()

                // Check that kept screen also shows synchronously even when chatStore is unavailable (memory-only).
                val savedStore = vm.chatStoreForTest
                vm.chatStoreForTest = null
                try {
                    vm.switchTo(serverB.id, "w1:p5")
                    // Kept screen must be visible immediately with zero network round trips.
                    assertNotNull("kept glance must show immediately even without chatStore", vm.glance)
                } finally {
                    vm.chatStoreForTest = savedStore
                }
                assertEquals(serverB.id, vm.glance!!.server)
                assertNull("current must remain null until link check finishes", vm.current)
                assertFalse("serverLive(B) must be false while link is unchecked", vm.serverLive(serverB.id))

                // Fast taps right after switch (before coroutine even starts AND while check is in flight):
                vm.sendMessage(paneOnB, "do-not-deliver-1")
                vm.sendKeys("w1:p5", "Enter")
                vm.answer("w1:p5", "1", true)
                val now = System.currentTimeMillis()
                val askRow = AskRow(
                    serverB.id, serverB.label,
                    AskItem(
                        id = "Q-1", digest = "d1", created = now, expires = now + 60_000L,
                        pane = "w1:p5", tab = "tab-w1:p5", agent = "claude", host = "fixture", cwd = "/fixture",
                        command = "echo test", cut = false, summary = "Approve test", reason = "test", undo = Undo.NO,
                    ),
                    skew = 0L,
                )
                assertNotNull("approval must be refused while link is unchecked", vm.waiting.refusal(askRow, true))

                assertTrue("check reached B", checkEntered.await(5, TimeUnit.SECONDS))
                // Tap fast again while check is blocked in flight.
                vm.sendMessage(paneOnB, "do-not-deliver-2")
                vm.sendKeys("w1:p5", "y")
                vm.answer("w1:p5", "2", true)
                assertFalse("serverLive(B) still false during check", vm.serverLive(serverB.id))
                assertNotNull("approval still refused during check", vm.waiting.refusal(askRow, true))

                releaseCheck.countDown()
                until("B live") { vm.current?.id == serverB.id && vm.link == Link.CONNECTED && !vm.connecting }
                idle(200)
                Thread.sleep(50)
                idle(200)

                val sendPattern = listOf("send-keys", "send-text", "'agent' 'send'", "do-not-deliver", "ask-queue")
                assertTrue("nothing sent to A: ${farA.commands}", farA.commands.none { c -> sendPattern.any { it in c } })
                assertTrue("nothing sent to B before check: ${farB.commands}", farB.commands.none { c -> sendPattern.any { it in c } })
            }
        }
    }

    @Test fun perServerAgentVersionsEffortsAndContextSurviveSwitch() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                setupMetadataAnswers(farA, "2.1.111", 30, "tab-w1:p1")
                setupMetadataAnswers(farB, "2.1.222", 70, "tab-w1:p5")
                val serverA = farA.server.copy(id = "meta-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "meta-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                vm.connect(serverA, "fixture", remember = false, openAgent = true)
                until("A versions") { vm.current?.id == serverA.id && vm.agentVersions["claude"] == "2.1.111" }
                vm.refreshContextIfNeeded()
                until("A context") { vm.contextUse["tab-w1:p1"]?.percent == 30.0 }
                vm.efforts = mapOf("w1:p1" to "high")

                vm.switchTo(serverB.id, "w1:p5")
                until("B versions") { vm.current?.id == serverB.id && vm.agentVersions["claude"] == "2.1.222" }
                vm.refreshContextIfNeeded()
                until("B context") { vm.contextUse["tab-w1:p5"]?.percent == 70.0 }
                vm.efforts = mapOf("w1:p5" to "medium")

                // Switch back to A: metadata must restore immediately without re-fetching.
                val verA = farA.commands.count { "@@ver" in it }
                val ctxA = farA.commands.count { "context-use.json" in it }
                vm.switchTo(serverA.id, "w1:p1")
                until("back to A") { vm.current?.id == serverA.id && !vm.connecting }
                assertEquals("2.1.111", vm.agentVersions["claude"])
                assertEquals("high", vm.efforts["w1:p1"])
                assertEquals(30.0, vm.contextUse["tab-w1:p1"]?.percent ?: -1.0, 0.01)
                vm.refreshContextIfNeeded()
                idle(200); Thread.sleep(50); idle(200)
                assertEquals("no redundant agentVersions on A", verA, farA.commands.count { "@@ver" in it })
                assertEquals("no redundant contextUse on A", ctxA, farA.commands.count { "context-use.json" in it })

                // Switch back to B: B's own metadata restores too.
                val verB = farB.commands.count { "@@ver" in it }
                vm.switchTo(serverB.id, "w1:p5")
                until("back to B") { vm.current?.id == serverB.id && !vm.connecting }
                assertEquals("2.1.222", vm.agentVersions["claude"])
                assertEquals("medium", vm.efforts["w1:p5"])
                assertEquals(70.0, vm.contextUse["tab-w1:p5"]?.percent ?: -1.0, 0.01)
                idle(200); Thread.sleep(50); idle(200)
                assertEquals("no redundant agentVersions on B", verB, farB.commands.count { "@@ver" in it })

                // Deleting B forgets its cached metadata.
                vm.deleteServer(serverB)
                assertFalse(serverB.id in vm.servers.map { it.id })
            }
        }
    }

    @Test fun lateRepliesFromOldServerNeverLandInNewServersView() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                val verGate = CountDownLatch(1)
                val verEntered = CountDownLatch(1)
                farA.extraAnswer = { cmd ->
                    when {
                        "@@ver" in cmd -> {
                            verEntered.countDown()
                            verGate.await(10, TimeUnit.SECONDS)
                            0 to "@@ver claude 9.9.9\n"
                        }
                        "context-use.json" in cmd -> {
                            verGate.await(10, TimeUnit.SECONDS)
                            val nowSec = System.currentTimeMillis() / 1000
                            0 to """{"generated_at":$nowSec,"panes":[{"pane":"tab-w1:p1","pct":99,"window":200000,"used":198000}]}"""
                        }
                        else -> null
                    }
                }
                setupMetadataAnswers(farB, "2.1.222", 40, "tab-w1:p5")
                val serverA = farA.server.copy(id = "late-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "late-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                vm.connect(serverA, "fixture", remember = false, openAgent = true)
                until("A open") { vm.current?.id == serverA.id && vm.panes.size == 10 }
                vm.refreshContextIfNeeded()
                assertTrue(verEntered.await(5, TimeUnit.SECONDS))

                vm.switchTo(serverB.id, "w1:p5")
                until("B open") { vm.current?.id == serverB.id && vm.agentVersions["claude"] == "2.1.222" && !vm.connecting }
                vm.refreshContextIfNeeded()
                until("B context") { vm.contextUse["tab-w1:p5"]?.percent == 40.0 }

                // Release A's late replies and ensure they never overwrite B's state.
                verGate.countDown()
                repeat(20) { idle(20); Thread.sleep(5) }
                assertEquals(serverB.id, vm.current?.id)
                assertEquals("2.1.222", vm.agentVersions["claude"])
                assertNull("A context must not land on B", vm.contextUse["tab-w1:p1"])
                assertEquals(40.0, vm.contextUse["tab-w1:p5"]?.percent ?: -1.0, 0.01)
            }
        }
    }

    @Test fun rememberedBackendChecksRunningServiceAndFallsBackWhenWrong() {
        SlowHerdr(10).use { far ->
            val autoServer = far.server.copy(id = "auto-srv", name = "Auto", backend = null, passwordCipher = "x")
            val vm = model(withStore = true)
            vm.changeWatchOthers(false)
            vm.saveServer(autoServer)

            // First connect: Automatic runs detectBackend once.
            vm.connect(autoServer, "fixture", remember = false, openAgent = true)
            until("first connect") { vm.current?.id == autoServer.id && !vm.connecting }
            assertEquals("first connect runs detectBackend", 1, far.commands.count { "@@detect" in it })

            // Disconnect and retire the parked link so next connect opens a brand new SSH connection.
            vm.disconnect()
            vm.serverLinks.reload(emptyList())
            Thread.sleep(50); idle(50)
            far.commands.clear()
            val accepts1 = far.accepts.get()

            // Second connect: a fresh link checks the running service behind the opened chat.
            vm.connect(autoServer, "fixture", remember = false, openAgent = true)
            until("second connect") { vm.current?.id == autoServer.id && !vm.connecting }
            assertTrue("second connect opened fresh SSH link", far.accepts.get() > accepts1)
            until("background detection") { far.commands.any { "@@detect" in it } }
            assertEquals("one background check", 1, far.commands.count { "@@detect" in it })

            // Now simulate wrong remembered backend: fail the remembered TUI --version once,
            // then report core running in @@detect and answer hc --version.
            vm.disconnect()
            vm.serverLinks.reload(emptyList())
            Thread.sleep(50); idle(50)
            far.commands.clear()
            val accepts2 = far.accepts.get()
            far.extraAnswer = { cmd ->
                when {
                    "--version" in cmd && "/fixture/herdr" in cmd -> 127 to ""
                    "@@detect" in cmd -> 0 to "@@detect 0 0 1 1 /fixture/hc\n"
                    "/fixture/hc" in cmd && "--version" in cmd -> 0 to "hc 0\n"
                    "/fixture/hc" in cmd && "'ls'" in cmd -> 0 to """{"terminals":[]}"""
                    else -> null
                }
            }

            vm.connect(autoServer, "fixture", remember = false, openAgent = false)
            until("fallback connect") { vm.current?.id == autoServer.id && !vm.connecting }
            assertEquals("wrong guess fell back to detectBackend", 1, far.commands.count { "@@detect" in it })
            assertEquals(com.billmongan.herdrdroid.herdr.Backend.CORE, vm.activeBackend)
        }
    }

    @Test fun keepConnectedKeepsParkedLinksLongerWithoutExtraBackgroundPolling() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                val serverA = farA.server.copy(id = "park-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "park-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                // Pause the 60s server-list health check loop so only ServerLinks's own park timer governs expiry.
                AppViewModel::class.java.getDeclaredField("backgroundChecks").apply { isAccessible = true }
                    .let { (it.get(vm) as? kotlinx.coroutines.Job)?.cancel() }

                // Keep connected OFF: parked link expires after 5 minutes.
                vm.changeKeepConnected(false)
                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B open off") { vm.current?.id == serverB.id && !vm.connecting }
                val bAcceptsOff = farB.accepts.get()
                vm.switchTo(serverA.id, "w1:p1")
                until("A open off") { vm.current?.id == serverA.id && !vm.connecting }
                idle(6 * 60_000L)
                Thread.sleep(50); idle(50)
                vm.switchTo(serverB.id, "w1:p5")
                until("B reconnected after 5 min with keepConnected off") { vm.current?.id == serverB.id && !vm.connecting }
                assertTrue("keepConnected=false retires parked link after 5 min", farB.accepts.get() > bAcceptsOff)

                // Keep connected ON: parked non-WS link survives past 5 minutes in foreground.
                vm.changeKeepConnected(true)
                val bAccepts = farB.accepts.get()

                vm.switchTo(serverA.id, "w1:p1")
                until("A open") { vm.current?.id == serverA.id && !vm.connecting }
                // Advance 10 minutes (past the old 5-minute timeout, under the 30-minute extended park).
                idle(10 * 60_000L)
                Thread.sleep(50); idle(50)

                vm.switchTo(serverB.id, "w1:p5")
                until("B reused") { vm.current?.id == serverB.id && !vm.connecting }
                assertEquals("Keep connected kept B's link warm past 5 minutes", bAccepts, farB.accepts.get())

                // M2: going to background without Watching shortens parked links to 5 minutes from last use.
                // A link parked 6 minutes ago in foreground retires at once on background.
                vm.switchTo(serverA.id, "w1:p1")
                until("A open again") { vm.current?.id == serverA.id && !vm.connecting }
                idle(6 * 60_000L)
                service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
                vm.onBackground()
                idle(100); Thread.sleep(50); idle(100)
                val bAcceptsBeforeReturn = farB.accepts.get()
                vm.onForeground()
                until("A foreground") { vm.link == Link.CONNECTED }
                vm.switchTo(serverB.id, "w1:p5")
                until("B reconnected after background retire") { vm.current?.id == serverB.id && !vm.connecting }
                assertTrue("parked link older than 5 min was retired on background without Watching", farB.accepts.get() > bAcceptsBeforeReturn)
            }
        }
    }

    /** H1: remembered TUI still installed (--version exits 0 for both), only core runs -> ends on CORE. */
    @Test fun h1RememberedTuiStillInstalledSwitchesToCoreWhenOnlyCoreRuns() {
        SlowHerdr(10).use { far ->
            val autoServer = far.server.copy(id = "h1-auto", name = "AutoH1", backend = null, passwordCipher = "x")
            val vm = model(withStore = true)
            vm.changeWatchOthers(false)
            vm.saveServer(autoServer)

            // First connect: TUI runs, remembered as TUI.
            vm.connect(autoServer, "fixture", remember = false, openAgent = true)
            until("first connect TUI") { vm.current?.id == autoServer.id && vm.activeBackend == Backend.TUI && !vm.connecting }

            // Expire link; now BOTH herdr and hc answer --version 0, but only core is running!
            vm.disconnect()
            vm.serverLinks.reload(emptyList())
            Thread.sleep(50); idle(50)
            far.commands.clear()
            far.extraAnswer = { cmd ->
                when {
                    "--version" in cmd && "/fixture/herdr" in cmd -> 0 to "herdr 0\n"
                    "--version" in cmd && "/fixture/hc" in cmd -> 0 to "hc 0\n"
                    "@@detect" in cmd -> 0 to "@@detect 1 0 1 1 /fixture/hc\n"
                    "/fixture/hc" in cmd && "'ls'" in cmd -> 0 to """{"terminals":[]}"""
                    else -> null
                }
            }

            vm.connect(autoServer, "fixture", remember = false, openAgent = false)
            until("switched behind to CORE") { vm.current?.id == autoServer.id && vm.activeBackend == Backend.CORE && !vm.connecting }
            assertEquals("ended on CORE", Backend.CORE, vm.activeBackend)
            assertTrue("background detect ran", far.commands.any { "@@detect" in it })
        }
    }

    /**
     * H2: message sent right after early-open switch waits for fresh inventory:
     * (a) same occupant -> sent once; (b) other occupant -> 0 writes, text kept; (c) inventory fails -> 0 writes, text kept.
     */
    @Test fun h2EarlyMessageWaitsAndChecksOccupant() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                val serverA = farA.server.copy(id = "h2m-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "h2m-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B warm") { vm.current?.id == serverB.id && vm.panes.size == 10 && !vm.connecting }
                vm.openPane("w1:p5")
                val keptPane = vm.pane("w1:p5")!!
                val writeCmd: (String) -> Boolean = { c -> "'agent' 'prompt'" in c || "'pane' 'run'" in c || "'pane' 'send-text'" in c }

                fun prepareBlockedSwitch(failInventory: Boolean, swapOccupant: Boolean, once: Boolean = false): Pair<CountDownLatch, CountDownLatch> {
                    vm.switchTo(serverA.id, "w1:p1")
                    until("on A") { vm.current?.id == serverA.id && !vm.connecting }
                    val listEntered = CountDownLatch(1)
                    val releaseList = CountDownLatch(1)
                    val first = java.util.concurrent.atomic.AtomicBoolean(true)
                    farB.extraAnswer = { cmd ->
                        when {
                            "'pane' 'list'" in cmd -> {
                                listEntered.countDown()
                                releaseList.await(10, TimeUnit.SECONDS)
                                if (failInventory && (!once || first.getAndSet(false))) 1 to "" else null
                            }
                            writeCmd(cmd) -> 0 to ""
                            else -> null
                        }
                    }
                    if (swapOccupant) {
                        farB.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t99", "idle", "● Other agent", listOf("Other")) else it }
                    } else {
                        farB.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t5", "idle", "● Output of pane 5\n\n  Row two of pane 5", listOf("Pane 5")) else it }
                    }
                    farB.commands.clear()
                    vm.switchTo(serverB.id, "w1:p5")
                    until("early opened B") { vm.current?.id == serverB.id && (vm.screen as? Screen.Agent)?.paneId == "w1:p5" && !vm.panesComplete }
                    assertTrue("inventory started", listEntered.await(5, TimeUnit.SECONDS))
                    return listEntered to releaseList
                }

                // (a) Same occupant -> waits without refusal, then sent once.
                val (_, relA) = prepareBlockedSwitch(failInventory = false, swapOccupant = false)
                vm.sendMessage(keptPane, "hello-same")
                idle(100); Thread.sleep(30); idle(100)
                assertEquals("0 writes while waiting on inventory", 0, farB.commands.count(writeCmd))
                assertNull("no refusal while waiting", vm.sendNoticeFor("w1:p5"))
                relA.countDown()
                until("sent once") { farB.commands.count { writeCmd(it) && "hello-same" in it } == 1 }
                assertEquals(1, farB.commands.count { writeCmd(it) && "hello-same" in it })

                val (_, retry) = prepareBlockedSwitch(failInventory = true, swapOccupant = false, once = true)
                vm.sendMessage(keptPane, "hello-retry")
                retry.countDown()
                until("first read retried or refused") {
                    farB.commands.any { writeCmd(it) && "hello-retry" in it } || vm.sendNoticeFor("w1:p5") != null
                }
                assertNull(vm.sendNoticeFor("w1:p5"))
                assertEquals(1, farB.commands.count { writeCmd(it) && "hello-retry" in it })

                // A list that is never complete (herdr-core's, or one odd row) still says who is in the pane: sent, then and later.
                farB.oddRow = true
                val (_, relOdd) = prepareBlockedSwitch(failInventory = false, swapOccupant = false)
                vm.sendMessage(keptPane, "hello-partial")
                relOdd.countDown()
                until("sent on a partial list") { farB.commands.count { writeCmd(it) && "hello-partial" in it } == 1 }
                assertNull("the wait is over", vm.switchCache.inventory)
                farB.oddRow = false

                // (b) Other occupant -> 0 writes, text kept in composer box, note explains why.
                val (_, relB) = prepareBlockedSwitch(failInventory = false, swapOccupant = true)
                vm.setComposerDraft("w1:p5", "")
                vm.sendMessage(keptPane, "hello-other")
                idle(50); Thread.sleep(20); idle(50)
                assertEquals(0, farB.commands.count(writeCmd))
                relB.countDown()
                until("inventory finished with other occupant") { vm.panesComplete && vm.pane("w1:p5")?.terminalId == "t99" }
                until("refusal notice shown") { vm.sendNoticeFor("w1:p5") != null }
                assertEquals("0 writes when occupant changed", 0, farB.commands.count(writeCmd))
                assertEquals("text kept in box", "hello-other", vm.composerDraft("w1:p5"))
                assertTrue("note says another agent: ${vm.sendNoticeFor("w1:p5")}", "another agent" in vm.sendNoticeFor("w1:p5").orEmpty().lowercase())

                // Restore t5 for (c) so keptPane matches before switch.
                farB.extraAnswer = null
                farB.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t5", "idle", "● Output of pane 5", listOf("Pane 5")) else it }
                vm.viewModelScope.launch { vm.refreshPanes() }
                until("restored t5") { vm.pane("w1:p5")?.terminalId == "t5" }

                // (b2) A message queued behind the wait, from Chat and from Terminal, goes only to the agent it was written for.
                val (_, relQueued) = prepareBlockedSwitch(failInventory = false, swapOccupant = true)
                vm.setComposerDraft("w1:p5", "")
                assertTrue(vm.enqueue("w1:p5", "queued-chat", displayedPane = keptPane, displayedServer = serverB.id))
                assertTrue(vm.enqueue("w1:p5", "queued-terminal"))
                relQueued.countDown()
                until("other occupant listed") { vm.panesComplete && vm.pane("w1:p5")?.terminalId == "t99" }
                until("both rows back in the box") { vm.queuePass(); vm.queued.none { it.paneId == "w1:p5" } }
                assertEquals("0 writes to the new occupant", 0, farB.commands.count(writeCmd))
                assertTrue("queued-chat" in vm.composerDraft("w1:p5") && "queued-terminal" in vm.composerDraft("w1:p5"))
                farB.extraAnswer = null
                farB.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t5", "idle", "● Output of pane 5", listOf("Pane 5")) else it }
                vm.viewModelScope.launch { vm.refreshPanes() }
                until("t5 is back") { vm.pane("w1:p5")?.terminalId == "t5" }

                // (c) Inventory fails -> 0 writes, text kept in box.
                val (_, relC) = prepareBlockedSwitch(failInventory = true, swapOccupant = false)
                vm.setComposerDraft("w1:p5", "")
                vm.dismissSendNotice("w1:p5")
                vm.sendMessage(keptPane, "hello-fail")
                idle(50); Thread.sleep(20); idle(50)
                assertNull("no refusal before inventory fails", vm.sendNoticeFor("w1:p5"))
                relC.countDown()
                until("refusal notice on failed inventory") {
                    "Couldn't verify" in vm.sendNoticeFor("w1:p5").orEmpty()
                }
                idle(100); Thread.sleep(30); idle(100)
                assertEquals("0 writes when inventory fails", 0, farB.commands.count(writeCmd))
                assertEquals("text kept in box on failure", "hello-fail", vm.composerDraft("w1:p5"))
            }
        }
    }

    /**
     * H2: card answer, key and attachment right after early-open switch wait for fresh inventory
     * and allow same occupant while blocking other occupant and failed inventory with 0 writes.
     */
    @Test fun h2EarlyCardAnswerKeyAndAttachmentWaitAndCheckOccupant() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                val serverA = farA.server.copy(id = "h2x-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "h2x-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                val payload = "hello".toByteArray()
                val uri = android.net.Uri.parse("content://com.billmongan.herdrdroid.test/sample.txt")
                org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStream(uri, java.io.ByteArrayInputStream(payload))

                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B warm") { vm.current?.id == serverB.id && vm.panes.size == 10 && !vm.connecting }
                vm.openPane("w1:p5")

                val keyCmd: (String) -> Boolean = { "'pane' 'send-keys'" in it }
                val uploadCmd: (String) -> Boolean = { ".herdrdroid/inbox" in it }
                val cardWriteCmd: (String) -> Boolean = { "'pane' 'send-keys'" in it || "'pane' 'send-text'" in it }
                val dummyPrompt = Prompt("Proceed?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)))

                fun prepareBlockedSwitch(failInventory: Boolean, swapOccupant: Boolean): CountDownLatch {
                    vm.switchTo(serverA.id, "w1:p1")
                    until("on A") { vm.current?.id == serverA.id && !vm.connecting }
                    val listEntered = CountDownLatch(1)
                    val releaseList = CountDownLatch(1)
                    farB.extraAnswer = { cmd ->
                        when {
                            "'pane' 'list'" in cmd -> {
                                listEntered.countDown()
                                releaseList.await(10, TimeUnit.SECONDS)
                                if (failInventory) 1 to "" else null
                            }
                            keyCmd(cmd) || "'pane' 'send-text'" in cmd -> 0 to ""
                            uploadCmd(cmd) -> 0 to "ok\n/fixture/inbox/sample.txt\n"
                            else -> null
                        }
                    }
                    if (swapOccupant) {
                        farB.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t99", "idle", "● Other agent", listOf("Other")) else it }
                    } else {
                        farB.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t5", "idle", "● Output of pane 5", listOf("Pane 5")) else it }
                    }
                    farB.commands.clear()
                    vm.attachedPath?.let(vm::attachedPathTaken)
                    vm.switchTo(serverB.id, "w1:p5")
                    until("early opened B") { vm.current?.id == serverB.id && (vm.screen as? Screen.Agent)?.paneId == "w1:p5" && !vm.panesComplete }
                    assertTrue("inventory started", listEntered.await(5, TimeUnit.SECONDS))
                    return releaseList
                }

                // (a) Same occupant -> key sent once, attachment uploaded once, card answer passes early gate.
                val relA = prepareBlockedSwitch(failInventory = false, swapOccupant = false)
                vm.sendKeys("w1:p5", "Enter")
                vm.attach(uri, "w1:p5")
                var cardFeedbackA: String? = null
                vm.answerChoice("w1:p5", dummyPrompt, dummyPrompt.choices.first(), feedback = { cardFeedbackA = it })
                idle(100); Thread.sleep(30); idle(100)
                assertEquals("0 key writes while waiting", 0, farB.commands.count(keyCmd))
                assertEquals("0 uploads while waiting", 0, farB.commands.count(uploadCmd))
                relA.countDown()
                until("key sent and attachment uploaded") {
                    farB.commands.count(keyCmd) == 1 && vm.attachedPath?.paneId == "w1:p5"
                }
                assertEquals(1, farB.commands.count(keyCmd))
                assertEquals(1, farB.commands.count(uploadCmd))
                // Card answer was not blocked by early-occupant refusal (it proceeded to live screen check).
                until("card check settled") { cardFeedbackA != null }
                assertFalse("card not refused as other occupant: $cardFeedbackA", "another agent" in cardFeedbackA.orEmpty().lowercase())

                // (b) Other occupant -> 0 key writes, 0 card writes, 0 uploads.
                org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStream(uri, java.io.ByteArrayInputStream(payload))
                val relB = prepareBlockedSwitch(failInventory = false, swapOccupant = true)
                vm.sendKeys("w1:p5", "Enter")
                vm.attach(uri, "w1:p5")
                var cardFeedbackB: String? = null
                vm.answerChoice("w1:p5", dummyPrompt, dummyPrompt.choices.first(), feedback = { cardFeedbackB = it })
                idle(50); Thread.sleep(20); idle(50)
                relB.countDown()
                until("other occupant settled") { vm.panesComplete && cardFeedbackB != null && !vm.uploading }
                idle(100); Thread.sleep(30); idle(100)
                assertEquals("0 key/card writes on other occupant", 0, farB.commands.count(cardWriteCmd))
                assertEquals("0 uploads on other occupant", 0, farB.commands.count(uploadCmd))
                assertNull("no attached path on other occupant", vm.attachedPath)
                assertTrue("card refused on other occupant: $cardFeedbackB", "another agent" in cardFeedbackB.orEmpty().lowercase())

                // Restore t5 for (c).
                farB.extraAnswer = null
                farB.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t5", "idle", "● Output of pane 5", listOf("Pane 5")) else it }
                vm.viewModelScope.launch { vm.refreshPanes() }
                until("restored t5") { vm.pane("w1:p5")?.terminalId == "t5" }

                // (c) Inventory fails -> 0 key writes, 0 card writes, 0 uploads.
                org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStream(uri, java.io.ByteArrayInputStream(payload))
                val relC = prepareBlockedSwitch(failInventory = true, swapOccupant = false)
                vm.sendKeys("w1:p5", "Enter")
                vm.attach(uri, "w1:p5")
                var cardFeedbackC: String? = null
                vm.answerChoice("w1:p5", dummyPrompt, dummyPrompt.choices.first(), feedback = { cardFeedbackC = it })
                idle(50); Thread.sleep(20); idle(50)
                relC.countDown()
                until("failed inventory settled") { cardFeedbackC != null && !vm.uploading }
                idle(100); Thread.sleep(30); idle(100)
                assertEquals("0 key/card writes on failed inventory", 0, farB.commands.count(cardWriteCmd))
                assertEquals("0 uploads on failed inventory", 0, farB.commands.count(uploadCmd))
                assertNull("no attached path on failed inventory", vm.attachedPath)
                assertNotNull("card refused on failed inventory", cardFeedbackC)
            }
        }
    }

    /** M1: agentVersions shows kept value right away and refreshes behind once per new connection. */
    @Test fun m1AgentVersionsShowsKeptAndRefreshesOncePerConnection() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                setupMetadataAnswers(farA, "2.1.100", 20, "tab-w1:p1")
                setupMetadataAnswers(farB, "2.1.200", 50, "tab-w1:p5")
                val serverA = farA.server.copy(id = "m1-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "m1-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B initial version") { vm.current?.id == serverB.id && vm.agentVersions["claude"] == "2.1.200" && !vm.connecting }

                vm.switchTo(serverA.id, "w1:p1")
                until("A open") { vm.current?.id == serverA.id && !vm.connecting }

                // Server B upgrades claude to 2.1.300; link expires -> new connection must show 2.1.200 at once, then refresh to 2.1.300.
                vm.serverLinks.reload(listOf(serverA))
                val verEntered = CountDownLatch(1)
                val releaseVer = CountDownLatch(1)
                farB.extraAnswer = { cmd ->
                    if ("@@ver" in cmd) {
                        verEntered.countDown()
                        releaseVer.await(10, TimeUnit.SECONDS)
                        0 to "@@ver claude 2.1.300\n"
                    } else null
                }

                vm.switchTo(serverB.id, "w1:p5")
                until("B open with kept version") { vm.current?.id == serverB.id && !vm.connecting }
                assertEquals("kept version shown right away", "2.1.200", vm.agentVersions["claude"])
                assertTrue("fresh version read started on new connection", verEntered.await(5, TimeUnit.SECONDS))
                releaseVer.countDown()
                until("updated to new version") { vm.agentVersions["claude"] == "2.1.300" }
            }
        }
    }

    /** M2: onBackground without Watching shortens parked links to 5 min from last use (keeps a quick glance warm). */
    @Test fun m2BackgroundShortensParkedLinkToFiveMinutesFromLastUse() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                val serverA = farA.server.copy(id = "m2-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "m2-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)
                AppViewModel::class.java.getDeclaredField("backgroundChecks").apply { isAccessible = true }
                    .let { (it.get(vm) as? kotlinx.coroutines.Job)?.cancel() }

                vm.changeKeepConnected(true)
                vm.changeWatching(false)
                service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)

                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B open") { vm.current?.id == serverB.id && !vm.connecting }
                val acceptsAfterOpen = farB.accepts.get()

                // Switch to A (parks B at t=0), wait 1 min, glance away to another app for 1 min (total 2 min < 5 min).
                vm.switchTo(serverA.id, "w1:p1")
                until("A open") { vm.current?.id == serverA.id && !vm.connecting }
                idle(60_000L)
                vm.onBackground()
                idle(60_000L)
                vm.onForeground()
                until("A back in foreground") { vm.link == Link.CONNECTED }
                vm.switchTo(serverB.id, "w1:p5")
                until("B warm after quick glance") { vm.current?.id == serverB.id && !vm.connecting }
                assertEquals("quick glance kept parked link warm within 5 min", acceptsAfterOpen, farB.accepts.get())

                // Switch to A (parks B), wait 2 min, go to background for 4 more min (total 6 min > 5 min from last use).
                vm.switchTo(serverA.id, "w1:p1")
                until("A open 2") { vm.current?.id == serverA.id && !vm.connecting }
                idle(2 * 60_000L)
                vm.onBackground()
                idle(4 * 60_000L)
                Thread.sleep(50); idle(50)
                vm.onForeground()
                until("A back 2") { vm.link == Link.CONNECTED }
                vm.switchTo(serverB.id, "w1:p5")
                until("B reconnected after 5 min total") { vm.current?.id == serverB.id && !vm.connecting }
                assertTrue("parked link retired at 5 min from last use across background", farB.accepts.get() > acceptsAfterOpen)

                // Lock retires parked link at once even within 5 min.
                val acceptsBeforeLock = farB.accepts.get()
                vm.switchTo(serverA.id, "w1:p1")
                until("A open 3") { vm.current?.id == serverA.id && !vm.connecting }
                vm.refreshAppLock(needsUnlock = true)
                vm.unlocked()
                vm.switchTo(serverB.id, "w1:p5")
                until("B reconnected after lock") { vm.current?.id == serverB.id && !vm.connecting }
                assertTrue("lock retired parked link at once", farB.accepts.get() > acceptsBeforeLock)
            }
        }
    }

    @Test fun failedSwitchRestoresOldServerAndScreenAndUnchangedEdgeCases() {
        SlowHerdr(10).use { farA ->
            SlowHerdr(10).use { farB ->
                val serverA = farA.server.copy(id = "fail-a", name = "Alpha", passwordCipher = "x")
                val serverB = farB.server.copy(id = "fail-b", name = "Beta", passwordCipher = "x")
                val vm = model(withStore = true)
                vm.changeWatchOthers(false)
                vm.saveServer(serverA)
                vm.saveServer(serverB)

                // Visit B first so B has kept state on disk/memory, then move to A.
                vm.connect(serverB, "fixture", remember = false, openAgent = true)
                until("B open") { vm.current?.id == serverB.id && vm.paneReader.screens.known(serverB.id).size == 10 }
                vm.openPane("w1:p5")
                vm.keepScreens(now = true)
                until("B saved") { store().loadScreens(serverB.id) != null }

                vm.switchTo(serverA.id, "w1:p3")
                until("A on p3") { vm.current?.id == serverA.id && (vm.screen as? Screen.Agent)?.paneId == "w1:p3" && !vm.connecting }

                // Stop B so switch to B fails (dead server).
                farB.close()
                idle(5 * 60_000L + 1_000L)
                vm.switchTo(serverB.id, "w1:p5")
                until("restored A on p3") {
                    vm.current?.id == serverA.id && (vm.screen as? Screen.Agent)?.paneId == "w1:p3" && !vm.connecting &&
                        vm.error?.startsWith("Beta didn't answer") == true
                }
                assertNull("glance cleared after failed switch", vm.glance)

                // Changed host key on B fails the switch and restores A without sending anything to B.
                SlowHerdr(10).use { rogue ->
                    val movedB = serverB.copy(port = rogue.server.port) // keeps old fingerprint, points at new host key
                    vm.saveServer(movedB)
                    vm.serverLinks.reload(emptyList())
                    vm.switchTo(movedB.id, "w1:p5")
                    until("host key changed restored A") {
                        vm.current?.id == serverA.id && !vm.connecting &&
                            vm.error?.contains("Beta didn't answer") == true
                    }
                    assertTrue("nothing sent to rogue server", rogue.commands.isEmpty())
                }

                // Password server without saved password opens server list and keeps A open.
                val pwServer = serverB.copy(id = "pw-only", name = "PasswordOnly", passwordCipher = null, useKey = false)
                vm.saveServer(pwServer)
                vm.switchServer(pwServer)
                assertEquals("open server stays on password prompt", serverA.id, vm.current?.id)
                assertEquals(Screen.Servers, vm.screen)
                assertEquals(pwServer.id, vm.needPasswordFor?.id)

                // Locked app shows no kept state.
                vm.refreshAppLock(needsUnlock = true)
                assertTrue(vm.locked)
                assertNull(vm.glance)
                vm.showKept(serverB.id, serverB.label, "w1:p5")
                idle(100); Thread.sleep(20); idle(100)
                assertNull(vm.glance)
            }
        }
    }
}
