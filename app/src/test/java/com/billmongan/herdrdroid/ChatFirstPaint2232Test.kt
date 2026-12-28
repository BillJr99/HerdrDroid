package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneNews
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.transcript.LiveSession
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.ui.AgentScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 2.2.32: a pane with a chat view draws its chat first: the kept copy at once, or "Loading the chat",
 * never the terminal while its log is still being read. Neutral fixture text only.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ChatFirstPaint2232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "paint", name = "T", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val harnesses = listOf("claude", "codex", "pi", "omp", "grok", "opencode", "hermes", "copilot", "vibe", "kiro", "muse", "agy", "freehand", "junie")
    private val dir = java.nio.file.Files.createTempDirectory("hd-paint").toFile()
    private val store = ChatStore(dir, { it }, { it })
    private lateinit var vm: AppViewModel
    private val computer = Computer()

    @After fun close() {
        if (::vm.isInitialized) rule.runOnUiThread { vm.clearForTest() }
        dir.deleteRecursively()
    }

    /** Screen reads answer at once; the chat log answers each read with [log], once it is completed. */
    private class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        @Volatile var log = CompletableDeferred<String>()
        override suspend fun bulk(command: String) = ExecResult(1, "", "fixture")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
            if ("'pane' 'read'" in command) ExecResult(0, "raw terminal row", "") else ExecResult(1, "", "fixture")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = ExecResult(0, log.await(), "")
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun pane(id: String, agent: String = "codex", session: String? = null) =
        Pane(id, "tab", "w1", agent, Status.IDLE, "", "/fixture", terminalId = "t-$id", scrollOffset = 0, sessionId = session)

    private fun start(panes: List<Pane>) = rule.runOnUiThread {
        vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, computer))
        state("current", server)
        state("link", Link.CONNECTED)
        vm.holdReconnectForTest()
        vm.chatStoreForTest = store
        state("panes", panes)
        panes.forEach { vm.paneReader.screens.take("paint", PaneNews.Screen(it.id, "t-${it.id}", "", "idle", "d", 0, 0, listOf("raw terminal row"), 1, null, false, agent = it.agent!!), 1) }
    }

    private fun keep(id: String, agent: String = "codex", text: String = "kept reply $id", session: String? = null) =
        assertTrue(store.save("paint", id, CachedChat(listOf(TextItem("k-$id", text)), """{"off":1}""", false, null, agent = agent,
            times = mapOf("k-$id" to 1L), session = session, terminal = "t-$id", host = hostDigest(server))))

    private fun answer(vararg texts: String) = """{"ok":true,"cur":{"off":2},"reset":false,"items":[${texts.joinToString { """{"k":"$it","t":"text","text":"$it"}""" }}]}"""
    private val noLog = """{"ok":false,"why":"no log"}"""

    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
    private fun tick(ms: Long) { rule.mainClock.advanceTimeBy(ms); Thread.sleep(5); rule.waitForIdle() }

    /** The screen settles (two equal reads), so "Updating" is about the chat alone. */
    private fun settle(id: String) { rule.runOnUiThread { runBlocking { repeat(2) { vm.readPane(id) } } }; rule.waitForIdle() }

    private var shown by mutableStateOf("")
    private fun open(id: String) {
        rule.runOnUiThread { vm.openPane(id); shown = id }
        rule.waitForIdle()
    }
    private fun content() = rule.setContent {
        if (shown.isNotEmpty()) androidx.compose.runtime.key(shown) { AgentScreen(vm, shown, readScreen = {}) }
    }

    /** The kept chat is removed, off the main thread. */
    private fun gone(id: String) {
        val end = System.currentTimeMillis() + 5_000
        while (store.load("paint", id) != null && System.currentTimeMillis() < end) Thread.sleep(20)
        assertNull(store.load("paint", id))
    }

    @Test fun everyHarnessWithNothingKeptShowsTheChatLoadingAndNoTerminal() {
        start(harnesses.map { pane("p-$it", it) })
        content()
        for (agent in harnesses) {
            open("p-$agent")
            tick(200)
            assertEquals("$agent draws the terminal first", 0, count("raw terminal row"))
            assertEquals("$agent shows no loading state", 1, count("Loading the chat"))
        }
    }

    @Test fun everyHarnessWithAKeptChatDrawsItAtOnce() {
        start(harnesses.map { pane("p-$it", it) })
        harnesses.forEach { keep("p-$it", it) }
        content()
        for (agent in harnesses) {
            open("p-$agent")
            assertEquals("$agent", 1, count("kept reply p-$agent"))
            assertEquals("$agent", 0, count("raw terminal row"))
        }
    }

    /** Time to the first chat frame over a log that takes 1500 ms, and whether the terminal was drawn before it. */
    @Test fun firstChatFrameOverASlowConnection() {
        start(listOf(pane("p1"), pane("p2")))
        keep("p1")
        content()
        for (id in listOf("p1", "p2")) {
            computer.log = CompletableDeferred()
            val want = if (id == "p1") "kept reply p1" else "live reply"
            open(id)
            var ms = 0L
            var terminal = false
            while (count(want) == 0 && ms < 6_000) {
                terminal = terminal || count("raw terminal row") > 0
                if (ms == 1_500L) computer.log.complete(answer("live reply"))
                tick(50); ms += 50
            }
            println("first chat frame ${if (id == "p1") "with a kept chat" else "with nothing kept"}: $ms ms; terminal drawn before it: $terminal")
            assertFalse("$id drew the terminal first", terminal)
            if (id == "p1") assertEquals(0L, ms) else assertTrue("$ms", ms in 1_500L..3_500L)
        }
    }

    @Test fun aKeptChatIsMarkedUpdatingUntilTheFirstLiveRead() {
        start(listOf(pane("p1")))
        keep("p1")
        content()
        open("p1")
        settle("p1")
        tick(2_000)
        assertEquals(1, count("Updating"))
        computer.log.complete(answer("live reply"))
        repeat(60) { tick(100) }
        assertEquals(1, count("live reply"))
        assertEquals(1, count("kept reply p1"))
        assertEquals(0, count("Updating"))
    }

    /** Paid review, chat 4: a kept chat whose log is gone must not look live for ever. */
    @Test fun aKeptChatWhoseLogIsGoneGivesWayToTheScreenView() {
        start(listOf(pane("p1")))
        keep("p1")
        computer.log.complete(noLog)
        content()
        open("p1")
        settle("p1")
        assertEquals("it draws first", 1, count("kept reply p1"))
        repeat(80) { tick(100) }
        assertEquals(0, count("kept reply p1"))
        assertEquals(0, count("Updating"))
        assertEquals(1, count("raw terminal row"))
        assertNotNull("the copy on the phone stays", store.load("paint", "p1"))
    }

    /** Paid review, chat 5: a read that hangs is waited for in seconds, not for its whole time limit. */
    @Test fun aHungLogReadShowsTheScreenViewAfterAShortWait() {
        start(listOf(pane("p1")))
        content()
        open("p1")
        settle("p1")
        passTime(5)
        assertEquals("the terminal does not flash first", 0, count("raw terminal row"))
        assertEquals(1, count("Loading the chat"))
        passTime(10)
        assertEquals(0, count("Loading the chat"))
        assertEquals(1, count("raw terminal row"))
        // The read lands after all: the chat takes its place.
        computer.log.complete(answer("live reply"))
        repeat(60) { tick(100) }
        assertEquals(1, count("live reply"))
    }

    private fun passTime(seconds: Long) {
        rule.runOnUiThread { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds)) }
        tick(100)
    }

    @Test fun terminalPickedForAPaneIsKeptForThatPaneOnly() {
        start(listOf(pane("p1"), pane("p2")))
        keep("p1"); keep("p2")
        content()
        open("p1")
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        open("p2")
        assertEquals("another pane opens in chat", 1, count("kept reply p2"))
        // The app starts again: the pick is on the phone.
        rule.runOnUiThread { shown = ""; vm.clearForTest() }
        rule.waitForIdle()
        start(listOf(pane("p1"), pane("p2")))
        open("p1")
        tick(200)
        assertEquals(0, count("kept reply p1"))
        assertEquals(1, count("raw terminal row"))
    }

    @Test fun anotherSessionsKeptChatIsNotShown() {
        start(listOf(pane("p1", session = "session-b")))
        keep("p1", session = "session-a")
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
        gone("p1")
    }

    private fun listed(vararg panes: Pane) = rule.runOnUiThread { state("panes", panes.toList()) }

    /** Review M1, path A: the pane list names a new session before the log is read again. */
    @Test fun aKeptChatIsStampedWithTheSessionItWasReadFrom() {
        start(listOf(pane("p1", session = "a"), pane("p2")))
        computer.log.complete(answer("reply of a"))
        rule.runOnUiThread { vm.openPane("p1"); runBlocking { assertTrue(vm.readTranscript("p1")) } }
        listed(pane("p1", session = "b"), pane("p2"))
        rule.runOnUiThread { vm.openPane("p2") }
        val end = System.currentTimeMillis() + 5_000
        while (store.load("paint", "p1") == null && System.currentTimeMillis() < end) Thread.sleep(20)
        assertEquals("a", store.load("paint", "p1")!!.session)
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** Review M1, path B: a copy with no session name (kept before 2.2.32). */
    @Test fun aKeptChatWithNoSessionNameIsNotShownForANamedSession() {
        start(listOf(pane("p1", session = "b")))
        keep("p1")
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    @Test fun anUnconfirmedKeptChatGoesWhenHerdrNamesASession() {
        start(listOf(pane("p1")))
        keep("p1")
        computer.log.complete(noLog)
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(1, vm.transcriptItems.size)
        listed(pane("p1", session = "b"))
        rule.runOnUiThread { vm.resetTranscript("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** Review M2. */
    @Test fun aDeletedServersOpenChatIsNotSavedAgain() {
        start(listOf(pane("p1")))
        computer.log.complete(answer("live reply"))
        rule.runOnUiThread { vm.openPane("p1"); runBlocking { assertTrue(vm.readTranscript("p1")) } }
        rule.runOnUiThread { vm.deleteServer(server); vm.onBackground() }
        Thread.sleep(500)
        assertNull(store.load("paint", "p1"))
    }

    /** Reads [id]'s log once, the answer naming [live] the terminal's session, then leaves for p2. */
    private fun readThenLeave(id: String, live: String) {
        computer.log.complete(answer("live reply").dropLast(1) + ""","live":$live}""")
        rule.runOnUiThread { vm.openPane(id); runBlocking { assertTrue(vm.readTranscript(id)) } }
        rule.runOnUiThread { vm.openPane("p2") }
        computer.log = CompletableDeferred()
    }

    /** Delta review M1: "herdr is behind" was said of herdr's session a, not of the one it names later. */
    @Test fun anOldReportThatHerdrIsBehindDoesNotPassItsChatForALaterSession() {
        start(listOf(pane("p1", session = "a"), pane("p2")))
        readThenLeave("p1", """{"sid":"b","how":"codex-open","herdr_stale":true,"herdr":"a"}""")
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals("still behind the same session: the terminal's chat", 1, vm.transcriptItems.size)
        rule.runOnUiThread { vm.openPane("p2") }
        listed(pane("p1", session = "c"), pane("p2"))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** Second delta review: another terminal resumed into herdr's session is not the one the report was about. */
    @Test fun anOldReportThatHerdrIsBehindDoesNotPassItsChatForAnotherTerminal() {
        start(listOf(pane("p1", session = "a"), pane("p2")))
        readThenLeave("p1", """{"sid":"b","how":"codex-open","herdr_stale":true,"herdr":"a"}""")
        listed(pane("p1", session = "a").copy(terminalId = "t-new"), pane("p2"))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** Review of 30f77db: the place read in the kept copy stays when the log answers with more. */
    @Test fun aKeptChatScrolledUpStaysThereWhenTheLogAnswers() {
        start(listOf(pane("p1")))
        assertTrue(store.save("paint", "p1", CachedChat((1..80).map { TextItem("k$it", "message $it") }, """{"off":1}""", false, null,
            agent = "codex", times = (1..80).associate { "k$it" to it.toLong() }, terminal = "t-p1", host = hostDigest(server))))
        content()
        open("p1")
        rule.onRoot().performTouchInput { swipeDown(startY = centerY, endY = centerY + 300f) }
        rule.waitForIdle()
        val chat = vm.viewPlaces.of("paint", "p1", vm.pane("p1")).chat
        val at = rule.runOnIdle { assertTrue("scrolled up", chat.canScrollForward); chat.firstVisibleItemIndex to chat.firstVisibleItemScrollOffset }
        computer.log.complete(answer("live reply"))
        repeat(60) { tick(100) }
        assertEquals("the log answered", 81, vm.transcriptItems.size)
        rule.runOnIdle { assertEquals(at, chat.firstVisibleItemIndex to chat.firstVisibleItemScrollOffset) }
    }

    /** A pane list arrives: [now] replaces [was] for the pane on screen. */
    private fun refresh(was: Pane, now: Pane) = rule.runOnUiThread {
        state("panes", listOf(now))
        AppViewModel::class.java.declaredMethods.single { it.name == "maintainChats" }.apply { isAccessible = true }
            .invoke(vm, mapOf(was.id to was), listOf(now))
    }

    /** Opens p1 as [p] and reads its chat, then every later log read finds no log. */
    private fun readThenLoseTheLog(p: Pane) {
        start(listOf(p))
        computer.log = CompletableDeferred(answer("reply of a"))
        rule.runOnUiThread { vm.openPane(p.id); runBlocking { assertTrue(vm.readTranscript(p.id)) } }
        computer.log = CompletableDeferred(noLog)
    }

    private fun readTwice(id: String) = rule.runOnUiThread { runBlocking { repeat(2) { vm.readTranscript(id) } } }

    /** Third delta review: the pane stays on screen while its occupant is replaced. */
    @Test fun anOpenPanesChatGoesWhenItsOccupantIsReplaced() {
        val a = pane("p1", session = "a")
        for (c in listOf(a.copy(agent = "claude", terminalId = "t-c", sessionId = "c"), a.copy(terminalId = "t-c"),
            a.copy(agent = "claude"), a.copy(sessionId = "c"))) {
            readThenLoseTheLog(a)
            refresh(a, c)
            readTwice("p1")
            assertEquals("$c", emptyList<Any>(), vm.transcriptItems)
            assertTrue("$c: the terminal is available", vm.screenViewReady("p1"))
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun anOpenPanesChatStaysForTheSameOccupantWhoseLogCannotBeFound() {
        val a = pane("p1", session = "a")
        readThenLoseTheLog(a)
        refresh(a, a.copy(status = Status.WORKING))
        readTwice("p1")
        assertEquals(1, vm.transcriptItems.size)
        // One list without the terminal and session, then the whole one again.
        val bare = a.copy(terminalId = null, sessionId = null, agent = null)
        refresh(a, bare)
        refresh(bare, a)
        assertEquals(1, vm.transcriptItems.size)
        // The missing list does not hide a replacement that follows it.
        refresh(a, bare)
        refresh(bare, a.copy(terminalId = "t-c", sessionId = "c"))
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** One ok read of p1 whose report puts the terminal in [sid] with herdr behind at [herdr]. */
    private fun readBehind(sid: String, herdr: String, vararg texts: String) {
        computer.log = CompletableDeferred(answer(*texts).dropLast(1) +
            ""","live":{"sid":"$sid","how":"codex-open","herdr_stale":true,"herdr":"$herdr"}}""")
        rule.runOnUiThread { runBlocking { assertTrue(vm.readTranscript("p1")) } }
    }

    /** Fourth delta review: the terminal's own report confirms the shown chat while herdr is behind. */
    @Test fun aChatTheTerminalConfirmsStaysWhileHerdrIsBehind() {
        val a = pane("p1", session = "a")
        start(listOf(a))
        rule.runOnUiThread { vm.openPane("p1") }
        readBehind("b", "a", "reply of b")
        refresh(a, a)
        // herdr names another session, still not the terminal's.
        val c = a.copy(sessionId = "c")
        listed(c)
        readBehind("b", "c")
        refresh(a, c)
        assertEquals(1, vm.transcriptItems.size)
    }

    /** hd236 B4: herdr still names the session the pane was in before a restart. The old log's last
     *  sentence is history, not a question. */
    @Test fun theOldSessionsLastSentenceIsNotAQuestionWhenHerdrIsBehind() {
        start(listOf(pane("p1", "pi", session = "a")))
        state("liveSessions", mapOf("paint|p1" to LiveSession("b", null, null, "pi-live", true, "a")))
        computer.log.complete(answer("Shall I wait?"))
        content()
        open("p1")
        settle("p1")
        repeat(60) { tick(100) }
        assertTrue(vm.prose.open().none { it.question.question == "Shall I wait?" })
    }

    /** Fourth delta review: a read that changes nothing does not make the old chat the new session's. */
    @Test fun anEmptyReadDoesNotStampTheShownChatWithANewSession() {
        val a = pane("p1", session = "a")
        start(listOf(a))
        computer.log.complete(answer("reply of a"))
        rule.runOnUiThread { vm.openPane("p1"); runBlocking { assertTrue(vm.readTranscript("p1")) } }
        refresh(a, a)
        readBehind("c", "a")
        assertEquals(1, vm.transcriptItems.size)
        refresh(a, a.copy(sessionId = "c"))
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** Reads p1's chat in an unnamed session, leaves for p2 and waits for the copy on the phone. */
    private fun readAndLeaveUnnamed() {
        start(listOf(pane("p1"), pane("p2")))
        computer.log.complete(answer("reply of a"))
        rule.runOnUiThread { vm.openPane("p1"); runBlocking { assertTrue(vm.readTranscript("p1")) } }
        rule.runOnUiThread { vm.openPane("p2") }
        val end = System.currentTimeMillis() + 5_000
        while (store.load("paint", "p1") == null && System.currentTimeMillis() < end) Thread.sleep(20)
        computer.log = CompletableDeferred()
    }

    private fun reopened(): Int {
        rule.runOnUiThread { vm.openPane("p2"); vm.openPane("p1") }
        return vm.transcriptItems.size
    }

    /** Release audit M1: with no session named, another terminal in the pane is another agent. */
    @Test fun aKeptChatOfAReplacedTerminalIsNotShownWhileHerdrNamesNoSession() {
        readAndLeaveUnnamed()
        assertEquals("nothing changed: the quick open", 1, reopened())
        // The app starts again, nothing changed.
        rule.runOnUiThread { vm.openPane("p2"); vm.clearForTest() }
        start(listOf(pane("p1"), pane("p2")))
        assertEquals("nothing changed after a restart", 1, reopened())
        rule.runOnUiThread { vm.openPane("p2") }
        listed(pane("p1").copy(terminalId = "t-new"), pane("p2"))
        assertEquals(0, reopened())
    }

    @Test fun aKeptChatOfAnotherComputerIsNotShown() {
        readAndLeaveUnnamed()
        rule.runOnUiThread { vm.saveServer(server.copy(host = "127.0.0.2")) }
        assertEquals(0, reopened())
    }

    @Test fun theOpenChatIsNotShownAfterItsServerIsPointedElsewhere() {
        start(listOf(pane("p1")))
        computer.log.complete(answer("reply of a"))
        rule.runOnUiThread { vm.openPane("p1"); runBlocking { assertTrue(vm.readTranscript("p1")) } }
        rule.runOnUiThread { vm.saveServer(server.copy(host = "127.0.0.2")); vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** A copy from a version that kept no terminal cannot be shown to be this agent's. */
    @Test fun aKeptChatWithNoTerminalIsNotShownWhileHerdrNamesNoSession() {
        start(listOf(pane("p1")))
        assertTrue(store.save("paint", "p1", CachedChat(listOf(TextItem("k", "old")), """{"off":1}""", false, null, agent = "codex", times = mapOf("k" to 1L))))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** Release audit L1: going to the background does not make an unconfirmed copy newer. */
    @Test fun goingToTheBackgroundDoesNotRenewAnUnconfirmedKeptChat() {
        start(listOf(pane("p1")))
        keep("p1")
        val file = dir.listFiles()!!.single()
        val day = System.currentTimeMillis() / 1000 * 1000 - 24L * 60 * 60 * 1000
        assertTrue(file.setLastModified(day))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(1, vm.transcriptItems.size)
        rule.runOnUiThread { vm.onBackground() }
        Thread.sleep(500)
        assertEquals(day, file.lastModified())
    }

    /** Release audit L2: a late question write leaves nothing for a deleted server. */
    @Test fun aDeletedServersQuestionsAreNotWrittenAgain() {
        start(listOf(pane("p1")))
        val q = com.billmongan.herdrdroid.transcript.QuestionItem("q1", listOf(com.billmongan.herdrdroid.transcript.QPart(question = "Go on?", options = listOf("Yes", "No"))))
        rule.runOnUiThread { vm.deleteServer(server); vm.putQuestions("paint", "p1", listOf(q)) }
        Thread.sleep(500)
        assertFalse(store.hasQuestions("paint", "p1"))
    }

    /** Delta review M2: the reader knew the session before herdr named it. */
    @Test fun aChatReadBeforeHerdrNamedItsSessionIsKeptForThatSessionOnly() {
        start(listOf(pane("p1"), pane("p2")))
        readThenLeave("p1", """{"sid":"b","how":"codex-open","herdr_stale":false}""")
        listed(pane("p1", session = "b"), pane("p2"))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(1, vm.transcriptItems.size)
        rule.runOnUiThread { vm.openPane("p2") }
        listed(pane("p1", session = "c"), pane("p2"))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(emptyList<Any>(), vm.transcriptItems)
    }

    /** Review L1: leaving a copy no read confirmed does not make it newer. */
    @Test fun leavingAnUnconfirmedKeptChatDoesNotRenewItsAge() {
        start(listOf(pane("p1"), pane("p2")))
        keep("p1")
        val file = dir.listFiles()!!.single()
        val day = System.currentTimeMillis() / 1000 * 1000 - 24L * 60 * 60 * 1000
        assertTrue(file.setLastModified(day))
        rule.runOnUiThread { vm.openPane("p1"); vm.openPane("p2") }
        Thread.sleep(500)
        assertEquals(day, file.lastModified())
    }

    /** Review L1: the age limit holds for a file under the 1.4.0 name too. */
    @Test fun anOldNamedKeptChatNotSavedForAMonthIsRemoved() {
        fun part(s: String) = s + "-" + Integer.toHexString(s.hashCode())
        val old = java.io.File(dir, part("paint") + "__" + part("p1") + ".chat")
        old.writeText(com.billmongan.herdrdroid.transcript.ChatCodec.encode(CachedChat(listOf(TextItem("k", "old")), "c", false, null)))
        old.setLastModified(System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000)
        assertNull(store.load("paint", "p1"))
        assertFalse(old.exists())
    }

    @Test fun aPaneOpenedBeforeItIsListedShowsItsKeptChatOnceItIs() {
        start(emptyList())
        keep("p1")
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals("nothing to check the copy against yet", emptyList<Any>(), vm.transcriptItems)
        rule.runOnUiThread { state("panes", listOf(pane("p1"))); vm.resetTranscript("p1") }
        assertEquals(1, vm.transcriptItems.size)
    }

    @Test fun nothingIsAskedOrApprovedFromAKeptChat() {
        start(listOf(pane("p1", "claude")))
        assertTrue(store.save("paint", "p1", CachedChat(listOf(ToolItem("k", "call-1", "Bash", "ls", "command", "{}", null, null, null, com.billmongan.herdrdroid.transcript.ToolState.RUNNING)), """{"off":1}""", false, null,
            agent = "claude", times = mapOf("k" to 1L), terminal = "t-p1", host = hostDigest(server))))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(1, vm.transcriptItems.size)
        assertNull(vm.runningCall("paint", "p1"))
    }

    @Test fun aClosedPanesKeptChatGoes() {
        start(listOf(pane("p1"), pane("p2")))
        keep("p1")
        rule.runOnUiThread {
            vm.openPane("p1")
            vm.openPane("p2")
        }
        val maintain = AppViewModel::class.java.declaredMethods.single { it.name == "maintainChats" }.apply { isAccessible = true }
        rule.runOnUiThread { vm.pickTerminal("p1", true); maintain.invoke(vm, emptyMap<String, Pane>(), listOf(pane("p2"))) }
        gone("p1")
        assertFalse(vm.terminalPicked("p1"))
    }

    @Test fun aSlowLogIsWaitedForNotReplacedByTheTerminal() {
        start(listOf(pane("p1")))
        rule.runOnUiThread { vm.openPane("p1") }
        content()
        rule.runOnUiThread { shown = "p1" }
        tick(200)
        // Well past eight settled screen reads, with the log read still running.
        rule.runOnUiThread { runBlocking { repeat(14) { vm.readPane("p1") } } }
        assertFalse(vm.screenViewReady("p1"))
    }

    @Test fun aReadThatCouldNotBeTriedIsNotTheReaderFailing() = runBlocking {
        start(listOf(pane("p1")))
        rule.runOnUiThread { vm.openPane("p1"); state("link", Link.RECONNECTING) }
        repeat(com.billmongan.herdrdroid.herdr.TRANSCRIPT_READER_FAILURES + 1) { assertFalse(vm.readTranscript("p1")) }
        assertFalse(vm.screenViewReady("p1"))
    }

    @Test fun aLogFoundOneReadLateNeverShowsTheScreenView() = runBlocking {
        start(listOf(pane("p1", "opencode")))
        rule.runOnUiThread { vm.openPane("p1") }
        computer.log.complete(noLog)
        assertFalse(vm.readTranscript("p1"))
        assertFalse("one answer is not yet a confirmed missing log", vm.screenViewReady("p1"))
        assertFalse(vm.readTranscript("p1"))
        assertTrue("said twice: the screen view stands in", vm.screenViewReady("p1"))
    }

    @Test fun aKeptChatNotSavedForAMonthIsRemoved() {
        keep("old"); keep("new")
        dir.listFiles()!!.single { it.name.contains("old") }.setLastModified(System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000)
        assertNull(store.load("paint", "old"))
        assertNotNull(store.load("paint", "new"))
    }
}
