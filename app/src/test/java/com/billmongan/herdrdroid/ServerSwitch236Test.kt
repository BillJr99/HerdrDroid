package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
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
                    val cmdStart = farB.commands.size
                    val acceptStart = farB.accepts.get()
                    val t0 = System.nanoTime()
                    fun ms() = (System.nanoTime() - t0) / 1_000_000L
                    fun cmds() = farB.commands.size - cmdStart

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
                        if (usableMs >= 0 && !freshLaunched && openedPane != null) {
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
                    val allCmds = farB.commands.subList(cmdStart, farB.commands.size).map(::commandTag)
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
                val warmPane = measureSwitch("warm (paneId)", "w1:p5", "w1:p5")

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
                assertTrue("warm switch usable chat should take at most 1 command (check before inventory)\n$table", (warmPane["usableCmds"] as Int) <= 1)
                @Suppress("UNCHECKED_CAST")
                assertFalse("warm switch must not re-fetch cached agentVersions\n$table", "agent-versions" in (warmPane["allCmds"] as List<String>))

                assertEquals("warm switch with paneId=null must show kept screen at 0 RTT\n$table", 0, warmNull["keptCmds"])
                assertEquals("warm switch with paneId=null must return to B's last pane\n$table", "w1:p5", warmNull["openedPane"])

                assertTrue("expired switch must open a new SSH connection\n$table", (expiredPane["accepts"] as Int) >= 1)
                assertEquals("expired switch must show kept screen at 0 RTT\n$table", 0, expiredPane["keptCmds"])
                assertEquals("expired switch must not drop glance before opening agent\n$table", false, expiredPane["glanceGap"])
                @Suppress("UNCHECKED_CAST")
                assertFalse("expired switch must skip detectBackend using remembered backend\n$table", "detect" in (expiredPane["allCmds"] as List<String>))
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

    @Test fun rememberedBackendSkipsDetectionAndFallsBackWhenWrong() {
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

            // Second connect: remembered backend skips detectBackend even on a fresh SSH link.
            vm.connect(autoServer, "fixture", remember = false, openAgent = true)
            until("second connect") { vm.current?.id == autoServer.id && !vm.connecting }
            assertTrue("second connect opened fresh SSH link", far.accepts.get() > accepts1)
            assertEquals("remembered backend skips detectBackend", 0, far.commands.count { "@@detect" in it })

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

                // Going to background without Watching retires parked links (no extra background battery).
                vm.switchTo(serverA.id, "w1:p1")
                until("A open again") { vm.current?.id == serverA.id && !vm.connecting }
                service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
                vm.onBackground()
                idle(100); Thread.sleep(50); idle(100)
                val bAcceptsBeforeReturn = farB.accepts.get()
                vm.onForeground()
                until("A foreground") { vm.link == Link.CONNECTED }
                vm.switchTo(serverB.id, "w1:p5")
                until("B reconnected after background retire") { vm.current?.id == serverB.id && !vm.connecting }
                assertTrue("parked link was retired on background without Watching", farB.accepts.get() > bAcceptsBeforeReturn)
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
