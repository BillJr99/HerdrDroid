package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.PaneScreen
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.notify.WatchService
import com.billmongan.herdrdroid.transcript.ChatStore
import java.io.File
import java.time.Duration
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** 2.2.33: what is kept on the phone, what may be shown of it, and what goes on behind. All over [SlowHerdr], a SIMULATION. */
@RunWith(AndroidJUnit4::class)
class FastSwitch2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val question = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-single/screen.ansi")).readText()
    private val dir = File(app.cacheDir, "chats-2233").apply { deleteRecursively() }
    private val far = SlowHerdr(40)
    private var vm = model()
    private var service: org.robolectric.android.controller.ServiceController<WatchService>? = null

    @After fun close() {
        vm.clearForTest(); idle()
        service?.destroy()
        WatchService.running = false
        far.close()
    }

    private fun store() = ChatStore(dir, { b: ByteArray -> b.reversedArray() }, { b: ByteArray -> b.reversedArray() })
    private fun model() = AppViewModel(app).apply { chatStoreForTest = store() }
    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun until(what: String, step: Long = 10, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!done()) { assertTrue("timed out: $what\n${state()}", System.nanoTime() < end); idle(step); Thread.sleep(5) }
    }
    // Behind, a stream whose link dropped starts again at the next look, a minute later: those waits take 50 ms a step.
    /** What the app and the made-up computer were doing, for a test that waited in vain. */
    private fun state() = "screen ${vm.screen}, link ${vm.link}, connecting ${vm.connecting}, error ${vm.error}, panes ${vm.panes.size}, " +
        "held ${vm.paneReader.screens.known(far.server.id).size}, stream ${vm.paneReader.connection != null}, " +
        "retry in ${vm.paneReader.retryAt - android.os.SystemClock.elapsedRealtime()} ms, refused ${vm.paneReader.refused != null}\n" +
        far.commands.takeLast(15).joinToString("\n") { it.takeLast(120) } + "\n" + DiagLog.text().lines().takeLast(40).joinToString("\n")
    private fun open(v: AppViewModel = vm) {
        v.connect(far.server, "fixture", remember = false, openAgent = true)
        until("the first pane") { v.screen is Screen.Agent && v.paneReader.screens.known(far.server.id).size == 10 }
    }
    /** The app goes away, its process ends, and it starts again with what the phone kept. */
    private fun restart(change: () -> Unit = {}) {
        vm.onBackground()
        until("the file") { store().loadScreens(far.server.id) != null }
        vm.clearForTest(); idle()
        change()
        vm = model().apply { pendingOpen = com.billmongan.herdrdroid.herdr.PendingPane(far.server.id, "w1:p5") } // as a start does, from the last agent
    }

    @Test fun switchesDeferTheWriteAndKeepBothSeenMarkers() {
        open()
        vm.prefs.seenPanes = "{}"
        vm.openPane("w1:p4")
        vm.openPane("w1:p5")
        assertEquals("{}", vm.prefs.seenPanes)
        until("both seen markers") {
            val seen = org.json.JSONObject(vm.prefs.seenPanes).optJSONObject("seen")
            seen?.has("${far.server.id}|w1:p4") == true && seen.has("${far.server.id}|w1:p5")
        }
    }

    @Test fun theChatOpensBeforeTheFirstQuotaReply() {
        val opened = java.util.concurrent.atomic.AtomicReference<Boolean>()
        far.onQuota = { opened.compareAndSet(null, vm.screen is Screen.Agent) }
        vm.connect(far.server.copy(paneQuotaCommand = "fixture-pane-quota"), "fixture", remember = false, openAgent = true)
        until("quota request") { opened.get() != null }
        assertEquals(true, opened.get())
    }

    /** 2.3.5: Robolectric has no key store, as some phones: the sign-in itself goes on, and the password is kept nowhere. */
    @Test fun aPasswordThatCannotBeSavedStillSignsIn() {
        assertTrue("this phone can't encrypt", runCatching { com.billmongan.herdrdroid.store.PasswordVault.encrypt("made-up-4711") }.isFailure)
        vm.connect(far.server, "made-up-4711", remember = true, openAgent = true)
        until("the first pane") { vm.current != null && vm.screen is Screen.Agent }
        assertNull(vm.error)
        assertNull(vm.current!!.passwordCipher)
        assertTrue(vm.servers.none { it.passwordCipher != null })
        assertTrue("in the log", "made-up-4711" !in DiagLog.text())
    }

    /** 2.3.5: a save that waits for the phone's key store holds the kept files. The app stood still at the next chat, for good when it never answered. */
    @Test fun aKeyStoreThatDoesNotAnswerDoesNotHoldTheApp() {
        val asked = com.billmongan.herdrdroid.transcript.QuestionItem("q1", listOf(com.billmongan.herdrdroid.transcript.QPart(question = "Shall I plant the beans?")))
        store().saveQuestions(far.server.id, "w1:p4", listOf(asked))
        val waits = java.util.concurrent.CountDownLatch(1)
        val answers = java.util.concurrent.CountDownLatch(1)
        val slow = ChatStore(dir, { b: ByteArray -> waits.countDown(); answers.await(15, java.util.concurrent.TimeUnit.SECONDS); b.reversedArray() }, { b: ByteArray -> b.reversedArray() })
        open()
        vm.chatStoreForTest = slow
        val save = kotlin.concurrent.thread { slow.saveScreens("another", "{}") }
        assertTrue(waits.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val from = System.nanoTime()
        vm.openPane("w1:p4")
        vm.openPane("w1:p6")
        vm.openPane("w1:p4")
        idle()
        val ms = (System.nanoTime() - from) / 1_000_000
        assertTrue("three chats took $ms ms", ms < 8_000)
        assertEquals("w1:p4", (vm.screen as Screen.Agent).paneId)
        assertEquals("not read, so not empty either", null, vm.loadedQuestions(far.server.id, "w1:p4"))
        answers.countDown()
        until("the kept question") { vm.questionsFor("w1:p4").any { it.key == "q1" } }
        save.join()
    }

    @Test fun aStartShowsTheLastPaneBeforeTheServerAnswers() {
        open()
        restart()
        vm.connect(far.server, "fixture", remember = false, openAgent = true)
        until("the glance") { vm.glance != null }
        assertNull("no server is open yet", vm.current)
        val g = vm.glance!!
        assertEquals("w1:p5", g.pane.id)
        assertEquals("its status is not known, so none is claimed", Status.UNKNOWN, g.pane.status)
        assertTrue(g.rows, "Output of pane 5" in g.rows)
        assertNull(g.question)
        until("the live pane takes over") { vm.current != null && vm.glance == null }
        until("the pane opens") { (vm.screen as? Screen.Agent)?.paneId == "w1:p5" }
    }

    @Test fun withNoPaneNamedNoneIsGuessed() {
        open()
        restart()
        vm.pendingOpen = null
        vm.connect(far.server, "fixture", remember = false, openAgent = true)
        until("open") { assertNull("the app may open another one", vm.glance); vm.screen is Screen.Agent }
    }

    @Test fun lockedNothingKeptIsShownOrHeld() { // SIMULATION: the app's lock engages.
        open()
        restart()
        vm.connect(far.server, "fixture", remember = false, openAgent = true)
        until("the glance") { vm.glance != null }
        vm.refreshAppLock(needsUnlock = true)
        assertNull(vm.glance)
        assertNull(vm.paneReader.kept.glance)
        assertTrue(vm.paneReader.screens.known(far.server.id).isEmpty())
        vm.showKept(far.server.id, "Fixture", "w1:p5")
        repeat(20) { idle(10); Thread.sleep(5) }
        assertNull(vm.paneReader.kept.glance)
        assertTrue(vm.paneReader.screens.known(far.server.id).isEmpty())
    }

    @Test fun aQuestionKeptIsToldAsPastAndGoesWhenTheAgentWentOn() { // SIMULATION: the card changed since it was kept.
        far.change { far.pane("w1:p5").let { it.status = "blocked"; it.screen = question } }
        open()
        restart { far.change { far.pane("w1:p5").let { it.status = "working"; it.screen = "● Going on." } } }
        vm.connect(far.server, "fixture", remember = false, openAgent = true)
        until("the glance") { vm.glance != null }
        assertNotNull(vm.glance!!.question)
        assertNull("nothing to answer", vm.instantCard("w1:p5"))
        until("the pane opens") { (vm.screen as? Screen.Agent)?.paneId == "w1:p5" }
        repeat(100) { assertNull("the old card is never offered", vm.instantCard("w1:p5")); idle(10); Thread.sleep(2) }
        assertEquals(Status.WORKING, vm.pane("w1:p5")!!.status)
    }

    @Test fun anotherAgentInThePaneNeverShowsTheKeptRowsOrCard() { // SIMULATION: the pane was reused.
        far.change { far.pane("w1:p5").let { it.status = "blocked"; it.screen = question } }
        open()
        restart {
            far.panes.replaceAll { if (it.id == "w1:p5") SlowHerdr.Pane("w1:p5", "t99", "blocked", "● New here", listOf("Someone else's words")) else it }
        }
        vm.connect(far.server, "fixture", remember = false, openAgent = true)
        until("the list") { vm.pane("w1:p5")?.terminalId == "t99" }
        assertNull(vm.instantCard("w1:p5"))
        val rows = vm.cachedPaneRows("w1:p5")
        assertTrue("$rows", rows == null || "New here" in rows)
    }

    @Test fun aQuestionComesWithTheStreamInTheOpenPaneAndInAnother() {
        open()
        vm.openPane("w1:p3")
        for (id in listOf("w1:p3", "w1:p7")) {
            val lists = far.commands.count { "'pane' 'list'" in it }
            far.change { far.pane(id).let { it.status = "blocked"; it.screen = question } }
            until("$id's card") { vm.instantCard(id) != null }
            assertEquals(Status.NEEDS_YOU, vm.pane(id)!!.status)
            assertTrue("it did not wait for a list read", far.commands.count { "'pane' 'list'" in it } <= lists + 1)
            far.change { far.pane(id).let { it.status = "working"; it.screen = "● Thanks." } }
            until("it goes") { vm.instantCard(id) == null && vm.pane(id)!!.status == Status.WORKING }
        }
    }

    @Test fun aCardFromTheStreamIsOnlyAnsweredAfterALiveRead() { // SIMULATION: the screen changed after the card was drawn.
        open()
        vm.openPane("w1:p3")
        far.change { far.pane("w1:p3").let { it.status = "blocked"; it.screen = question } }
        until("the card") { vm.instantCard("w1:p3") != null }
        val card = vm.instantCard("w1:p3")!!
        // The screen turns without a word from the stream: only a live read can tell.
        far.pane("w1:p3").screen = "● Something else entirely"
        vm.giveCardAnswer("w1:p3", card.pane, card.prompt, AnswerAct.Pick(card.prompt.choices.first()), card.prompt.choices.first().label)
        repeat(300) { idle(20); Thread.sleep(2) }
        assertTrue(far.commands.none { "send-keys" in it || "send-text" in it || "'agent' 'send'" in it })
    }

    @Test fun aListReadThatBeganEarlierDoesNotTakeTheStatusBack() {
        open()
        val p = vm.pane("w1:p2")!!
        val s = vm.paneReader.screens.get(far.server.id, p)!!
        vm.paneReader.noteTurn(far.server.id, s.copy(status = "blocked", at = 1_000))
        assertEquals(Status.NEEDS_YOU, vm.paneReader.newest(far.server.id, listOf(p), begun = 900).single().status)
        assertEquals(p.status, vm.paneReader.newest(far.server.id, listOf(p), begun = 1_100).single().status)
        assertEquals("another program there", p.status, vm.paneReader.newest(far.server.id, listOf(p.copy(terminalId = "t99")), begun = 900).single().status)
    }

    @Test fun behindOnAKeptLinkTheScreensStayCurrentUntilTheAppLocks() = keptLink(4_000, 1)

    @Test fun aSlowKeptLinkReturnsAtTheSlowerForegroundPace() = keptLink(4_001, 3)

    private fun keptLink(readyAfterMs: Long, pace: Int) {
        vm.changeKeepConnected(true)
        open()
        service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
        far.commands.clear()
        vm.paneReader.worked(0)
        vm.onBackground()
        until("the slow stream", step = 50) { far.commands.any { "__panes__ 1800 30 " in it } && vm.paneReader.live(android.os.SystemClock.elapsedRealtime()) }
        far.change { far.pane("w1:p7").let { it.status = "blocked"; it.screen = question } }
        until("the question is kept ready", step = 50) {
            vm.instantCard("w1:p7") != null
        }
        assertEquals(Status.NEEDS_YOU, vm.pane("w1:p7")!!.status)
        assertTrue("nothing is sent to an agent: ${far.commands}", far.commands.none { "send" in it })
        val again = far.commands.count { "__panes__" in it }
        // SSH uses real time while the simulated phone advances 50 ms per poll.
        vm.paneReader.worked(readyAfterMs)
        vm.onForeground()
        until("the foreground stream") { vm.refreshForTest(); far.commands.count { "__panes__" in it } > again }
        val command = far.commands.last { "__panes__" in it }
        assertTrue(command, "__panes__ 240 $pace " in command)
        vm.paneReader.worked(0)
        vm.onBackground()
        until("behind again", step = 50) { vm.paneReader.behind && vm.paneReader.connection != null }
        until("its stream reached the computer", step = 50) { "__panes__ 1800 30 " in far.commands.last { "__panes__" in it } }
        vm.refreshAppLock(needsUnlock = true)
        assertNull(vm.paneReader.connection)
        far.commands.clear()
        repeat(10) { idle(60_000); Thread.sleep(5) }
        assertTrue("${far.commands}", far.commands.none { "__panes__" in it })
        assertTrue(vm.paneReader.screens.known(far.server.id).isEmpty())
    }
    private fun AppViewModel.refreshForTest() { ensurePaneReader(herdr?.connectionIdentity) }

    @Test fun switchedOffNothingIsReadBehind() {
        vm.changeKeepConnected(false)
        open()
        vm.onBackground(); idle(500); Thread.sleep(200)
        far.commands.clear()
        repeat(5) { idle(60_000); Thread.sleep(5) }
        assertTrue("${far.commands}", far.commands.none { "__panes__" in it })
    }

    @Test fun aDroppedLinkBehindComesBackWithOnlyWhatChanged() { // SIMULATION of a dropped link.
        vm.changeKeepConnected(true)
        open()
        service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
        vm.onBackground()
        until("the slow stream", step = 50) { vm.paneReader.behind && vm.paneReader.live(android.os.SystemClock.elapsedRealtime()) }
        far.commands.clear()
        far.drop()
        // A slow handshake can triple the background pace. Check the resumed stream itself.
        until("signed in again and streaming", step = 100) { far.commands.any { "__panes__ " in it } }
        val resumed = far.commands.first { "__panes__ " in it }
        assertTrue(resumed, "__panes__ 1800 30 " in resumed || "__panes__ 1800 90 " in resumed)
        assertTrue("it names the screens it holds", "\"w1:p10\":\"" in resumed)
    }

    @Test fun removingTheServerOrClearingTheCacheLeavesNoCopy() {
        open()
        vm.openPane("w1:p3")
        vm.keepScreens(now = true)
        until("the file") { store().loadScreens(far.server.id) != null }
        assertTrue(store().cacheBytes() > 0)
        val clearing = vm.viewModelScope.launch { vm.clearKept() }
        until("cleared") { clearing.isCompleted }
        assertNull(store().loadScreens(far.server.id))
        assertNull(vm.cachedPaneRows("w1:p7"))
        vm.ensurePaneReader(vm.herdr?.connectionIdentity)
        until("the live screens are read again") { vm.paneReader.screens.known(far.server.id).size == 10 }
        vm.keepScreens(now = true)
        until("the file again") { store().loadScreens(far.server.id) != null }
        vm.deleteServer(far.server)
        until("gone with its server") { store().loadScreens(far.server.id) == null }
        vm.keepScreens(now = true); idle(200); Thread.sleep(50)
        assertNull(store().loadScreens(far.server.id))
    }

    @Test fun aKeptFileRoundsTripAndADamagedOrFutureOneIsHarmless() {
        val p = com.billmongan.herdrdroid.herdr.Pane("w1:p1", "tab", "w1", "claude", Status.NEEDS_YOU, "T", "/x", tabLabel = "L", terminalId = "t1", sessionId = "s1")
        val s = PaneScreen("w1:p1", "t1", "s1", "blocked", "d", listOf("a", "b"), listOf("a", "b"), listOf("b"), 5_000, "claude")
        val json = KeptScreens.encode(listOf(p), listOf(s), wall = 1_000_000, elapsed = 9_000)
        val back = KeptScreens.decode(json, wall = 1_060_000, elapsed = 100)!!
        assertEquals(p.copy(status = Status.UNKNOWN), back.panes.single())
        assertEquals("64 s old on another run's clock", s.copy(at = 100 - 64_000L, kept = true), back.screens.single())
        assertEquals("the phone's clock was set back", 100L, KeptScreens.decode(json, wall = 1_000, elapsed = 100)!!.screens.single().at)
        assertNull(KeptScreens.decode("{}", 0, 0)); assertNull(KeptScreens.decode("nonsense", 0, 0))
        val big = List(3) { n -> s.copy(pane = "p$n", rows = listOf("x".repeat(900_000)), wire = listOf("x".repeat(900_000))) }
        assertEquals("the size limit", 2, KeptScreens.decode(KeptScreens.encode(emptyList(), big, 1, 1), 1, 1)!!.screens.size)
    }

    @Test fun theSameScreenIsParsedOnce() {
        com.billmongan.herdrdroid.herdr.PromptMemo.clear()
        var parses = 0
        repeat(3) { com.billmongan.herdrdroid.herdr.PromptMemo.of("screen", true, "claude", null) { parses++; null } }
        com.billmongan.herdrdroid.herdr.PromptMemo.of("screen", false, "claude", null) { parses++; null }
        assertEquals(2, parses)
    }

    // From the first code review.

    @Test fun aKeptScreenNeverPassesForALiveOne() { // SIMULATION: the phone's clock was set back an hour, or the app restarted within seconds.
        open()
        val sid = far.server.id
        val live = vm.paneReader.screens.get(sid, "w1:p7")!!
        assertFalse("the stream vouches for it", vm.heldRowsAreOld("w1:p7"))
        val elapsed = android.os.SystemClock.elapsedRealtime()
        for (savedAt in listOf(3_600_000L, -2_000L)) {
            val file = KeptScreens.encode(vm.panes, listOf(live.copy(at = elapsed)), wall = 10_000_000 + savedAt, elapsed = elapsed)
            val kept = KeptScreens.decode(file, wall = 10_000_000, elapsed = elapsed)!!.screens.single()
            vm.paneReader.screens.drop(sid, "w1:p7")
            vm.paneReader.screens.putBack(sid, kept)
            assertTrue("clock moved by $savedAt", vm.heldRowsAreOld("w1:p7"))
            assertNull(vm.heldScreen("w1:p7"))
            assertNotNull("still there to look at", vm.cachedPaneRows("w1:p7"))
        }
        vm.paneReader.stop()
        untilStreamed("w1:p7")
    }

    /**
     * Waits until the stream vouches for [pane] again, looking at it as the open screen does every few seconds. With no
     * screen here, a stream that did not get going would otherwise never be started again.
     */
    private fun untilStreamed(pane: String) = until("the stream says it is unchanged", step = 50) {
        vm.ensurePaneReader(vm.herdr?.connectionIdentity)
        !vm.heldRowsAreOld(pane)
    }

    @Test fun aStreamThatFailsOnceIsStartedAgain() { // SIMULATION: the computer ends the new stream at once, one time.
        open()
        val sid = far.server.id
        val kept = vm.paneReader.screens.get(sid, "w1:p7")!!.copy(kept = true)
        vm.paneReader.screens.drop(sid, "w1:p7")
        vm.paneReader.screens.putBack(sid, kept)
        vm.paneReader.stop()
        far.failStreams.set(1)
        vm.ensurePaneReader(vm.herdr?.connectionIdentity)
        assertTrue(vm.heldRowsAreOld("w1:p7"))
        untilStreamed("w1:p7")
    }

    @Test fun lockedWhileTheStreamBehindIsStartingItNeverRuns() { // SIMULATION: the lock engages in the round trip before the command goes.
        vm.changeKeepConnected(true)
        open()
        service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
        vm.onBackground()
        far.commands.clear()
        until("it was asked for") { vm.paneReader.behind && vm.paneReader.connection != null }
        Thread.sleep(10) // its channel is being opened: 40 ms a round trip
        vm.refreshAppLock(needsUnlock = true)
        repeat(40) { idle(10); Thread.sleep(10) }
        assertTrue("${far.commands}", far.commands.none { "__panes__ 1800" in it })
        assertTrue(vm.paneReader.screens.known(far.server.id).isEmpty())
    }

    /** The kept files open only when [gate] does; [reads] counts the screens' file. */
    private fun slowStore(gate: java.util.concurrent.CountDownLatch, reads: java.util.concurrent.atomic.AtomicInteger) =
        ChatStore(dir, { b: ByteArray, _: ByteArray? -> b.reversedArray() }, { b: ByteArray, of: ByteArray? ->
            if ("|screens|" in String(of ?: ByteArray(0))) reads.incrementAndGet()
            gate.await(); b.reversedArray()
        })

    /** Begins to load what was kept, does [then] while the first file is being read, and lets it finish. */
    private fun whileLoading(then: () -> Unit) {
        open()
        vm.openPane("w1:p5"); idle(500); Thread.sleep(200)
        restart()
        val gate = java.util.concurrent.CountDownLatch(1); val reads = java.util.concurrent.atomic.AtomicInteger()
        vm.chatStoreForTest = slowStore(gate, reads)
        vm.showKept(far.server.id, "Fixture", "w1:p5")
        until("it is reading") { reads.get() == 1 }
        then()
        gate.countDown()
        repeat(40) { idle(10); Thread.sleep(5) }
    }

    @Test fun lockedAndUnlockedDuringTheLoadNothingComesBack() {
        whileLoading { vm.refreshAppLock(needsUnlock = true); vm.unlocked() }
        assertFalse(vm.locked)
        assertNull(vm.paneReader.kept.glance)
        assertTrue(vm.paneReader.screens.known(far.server.id).isEmpty())
    }

    @Test fun clearedDuringTheLoadNothingComesBack() {
        whileLoading { vm.viewModelScope.launch { vm.clearKept() }; idle() }
        assertNull(vm.paneReader.kept.glance)
        assertTrue(vm.paneReader.screens.known(far.server.id).isEmpty())
        assertNull(store().loadScreens(far.server.id))
    }

    @Test fun anotherServerOpenedDuringTheLoadShowsNothingOfTheFirst() {
        whileLoading { vm.showKept("another", "Another", null) }
        assertNull(vm.paneReader.kept.glance)
    }

    @Test fun reconnectingWithTheScreensInMemoryReadsNoFile() {
        open()
        vm.keepScreens(now = true)
        until("the file") { store().loadScreens(far.server.id) != null }
        val reads = java.util.concurrent.atomic.AtomicInteger()
        vm.chatStoreForTest = slowStore(java.util.concurrent.CountDownLatch(0), reads)
        vm.showKept(far.server.id, "Fixture", null)
        repeat(20) { idle(10); Thread.sleep(5) }
        assertEquals(0, reads.get())
    }

    @Test fun aKeptQuestionIsNeverAnsweredInPlaceOfTheOneAskedNow() { // SIMULATION: another question was asked while the app was closed.
        far.change { far.pane("w1:p5").let { it.status = "blocked"; it.screen = question } }
        open()
        restart { far.change { far.pane("w1:p5").screen = question.replace("Which color should the sample use?", "Which size should the sample use?") } }
        vm.connect(far.server, "fixture", remember = false, openAgent = true)
        until("a card") { vm.instantCard("w1:p5") != null }
        val card = vm.instantCard("w1:p5")!!
        assertTrue("the kept one is first: ${card.prompt.question}", "color" in card.prompt.question)
        vm.giveCardAnswer("w1:p5", card.pane, card.prompt, AnswerAct.Pick(card.prompt.choices.first()), card.prompt.choices.first().label)
        until("today's question") { "Which size" in vm.cachedPaneRows("w1:p5").orEmpty() }
        repeat(200) { idle(20); Thread.sleep(2) }
        assertTrue("${far.commands}", far.commands.none { "send-keys" in it || "send-text" in it || "'agent' 'send'" in it })
    }

    @Test fun anotherPanesReadDoesNotHideAQuestionTheStreamJustSaw() {
        open()
        vm.openPane("w1:p3")
        far.change { far.pane("w1:p3").let { it.status = "blocked"; it.screen = question } }
        until("the card") { vm.instantCard("w1:p3") != null }
        vm.paneReader.openRead["${far.server.id}|w1:p7"] = android.os.SystemClock.elapsedRealtime() + 600_000
        assertNotNull(vm.instantCard("w1:p3"))
    }
}
