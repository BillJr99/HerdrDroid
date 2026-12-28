package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.ChatTarget
import com.billmongan.herdrdroid.SearchRow
import com.billmongan.herdrdroid.TARGET_LIFE_MS
import com.billmongan.herdrdroid.openFound
import com.billmongan.herdrdroid.searchAllChats
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.SearchedServer
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.FoundMessage
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PastSearched
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.transcript.UserItem
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.1: "Search chats" over three made-up servers: the open one and a watched one run the app's own program on a real
 * log, the third can't be reached and is searched in the phone's copy.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1400dp")
class SearchAll231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun server(id: String) = Server(id = id, name = id, host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val here = server("here")
    private val there = server("there")
    private val away = server("away")
    private val made = mutableListOf<AppViewModel>()

    @Before fun plain() { DraftSeal.seal = { it }; DraftSeal.open = { it }; app.getSharedPreferences("chat-search", 0).edit().clear().commit() }
    @After fun close() { rule.runOnUiThread { made.forEach { it.clearForTest() } } }

    /** Runs the app's own programs, the search and the session reader, in a real shell with [home] as the server's home. */
    private class Shell(private val home: File, private val holdSearch: Boolean, private val asks: MutableList<JSONObject>? = null) : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("__find__" in command) {
                val arg = JSONObject(String(java.util.Base64.getDecoder().decode(
                    command.substringAfter("__find__ '").substringBeforeLast("'").replace("'\"'\"'", "'")), Charsets.UTF_8))
                asks?.add(arg)
                if (holdSearch) kotlinx.coroutines.awaitCancellation()
            }
            // Off the main thread, as HerdrSsh.execInputNow is, so a slow search never freezes the screen.
            return withContext(Dispatchers.IO) {
                val p = ProcessBuilder("sh", "-c", command).apply { environment()["HOME"] = home.path }.start()
                p.outputStream.use { it.write(input) }
                val out = p.inputStream.readBytes().decodeToString()
                val rc = p.waitFor()
                ExecResult(rc, out, "")
            }
        }
    }

    private fun client(s: Server, message: String, holdSearch: Boolean = false, asks: MutableList<JSONObject>? = null,
                       older: Pair<String, String>? = null): Herdr {
        val home = tmp.newFolder(s.id)
        val log = File(home, ".claude/projects/-w-a").apply { mkdirs() }
        File(log, "s.jsonl").writeText(JSONObject().put("type", "user").put("timestamp", "2026-01-02T03:04:05Z")
            .put("message", JSONObject().put("role", "user").put("content", message)).toString() + "\n")
        if (older != null) {
            val (title, text) = older
            val old = File(log, "old.jsonl")
            old.writeText(JSONObject().put("type", "custom-title").put("customTitle", title).toString() + "\n" +
                JSONObject().put("type", "user").put("timestamp", "2025-11-03T04:05:06Z")
                    .put("message", JSONObject().put("role", "user").put("content", text)).toString() + "\n")
            old.setLastModified(System.currentTimeMillis() - 86_400_000L)
        }
        return Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, Shell(home, holdSearch, asks))
    }

    private fun pane(id: String) = Pane(id, "tab", "w1", "claude", Status.IDLE, "", "/w/a", tabLabel = "agent-$id")

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field("$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun vm(holdSearch: Boolean = false, asks: MutableList<JSONObject>? = null, older: Pair<String, String>? = null): AppViewModel {
        val store = ChatStore(tmp.newFolder("kept"), { it }, { it })
        store.save(away.id, "p3", CachedChat(listOf(UserItem("c7", "the lantern, kept")), "", false, null, agent = "claude"))
        val a = client(here, "a lantern here", holdSearch, asks, older)
        val b = client(there, "no match there but a Lantern", holdSearch, asks)
        return rule.runOnUiThread {
            AppViewModel(app).also { v ->
                made += v
                v.holdReconnectForTest()
                v.noticeLoopAllowed = false
                v.chatStoreForTest = store
                field("herdr").set(v, a)
                state(v, "current", here)
                state(v, "link", Link.CONNECTED)
                state(v, "servers", listOf(away, here, there))
                state(v, "panes", listOf(pane("p1")))
                state(v, "serverPanes", mapOf(away.id to listOf(pane("p3"))))
                val fleet = Fleet(v.viewModelScope, { Credentials(null, null) }, { null }, { })
                fleet.seedForTest(there, b.ssh, b, FleetState(there, listOf(pane("p2")), null, 1L))
                field("fleet").set(v, fleet)
                v.screen = Screen.SearchAll
            }
        }
    }

    private fun waitForText(text: String) = rule.waitUntil(30_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun everyServerIsSearchedAndOneThatCannotBeIsNamed() {
        val v = vm()
        rule.setContent { SearchAllScreen(v) }
        rule.onNodeWithTag("search-all-box").performTextInput("lantern")
        rule.runOnIdle { assertNull("nothing is searched before the keyboard's search key", v.chatSearch.asked) }
        rule.onNodeWithTag("search-all-box").performImeAction()
        waitForText("here: 1 found")
        waitForText("there: 1 found")
        waitForText("away: not connected")
        waitForText("From this phone's copy: 1 found")
        rule.onNodeWithTag("search-all-list").performScrollToNode(hasText("the lantern, kept", substring = true))
        rule.onNodeWithTag("search-all-list").performScrollToNode(hasText("a lantern here", substring = true))
        rule.onAllNodesWithTag("search-hit").onFirst().performClick()
        rule.runOnIdle {
            val t = v.chatSearch.target!!
            assertEquals("lantern", t.query)
        }
        // The words are still there for another start of the app.
        assertEquals("lantern", rule.runOnIdle { AppViewModel(app).also { made += it }.chatSearch.query })
    }

    @Test fun loadedMessageIsFirstEvenWhenOtherServersHaveNoResultsYet() {
        val v = vm(holdSearch = true)
        rule.setContent { SearchAllScreen(v) }
        rule.runOnIdle {
            v.screen = Screen.Agent("p1")
            v.transcriptPane = "p1"
            state(v, "transcriptItems", listOf(UserItem("local", "a lantern on screen")))
            v.screen = Screen.SearchAll
            v.chatSearch.query = "lantern"
            v.searchAllChats()
        }
        waitForText("This chat")
        waitForText("there: searching")
        rule.runOnIdle { assertEquals("local", v.chatSearch.local.single().hit.key) }
        rule.onAllNodesWithTag("search-hit").onFirst().performClick()
        rule.runOnIdle {
            assertEquals(Screen.Agent("p1"), v.screen)
            assertEquals("local", v.chatSearch.target?.key)
            val first = v.chatSearch.job
            v.screen = Screen.SearchAll
            assertEquals("local", v.chatSearch.local.single().hit.key)
            org.junit.Assert.assertNotSame(first, v.chatSearch.job)
            v.screen = Screen.Home
            v.chatSearch.query = "different"
            v.screen = Screen.SearchAll
            assertNull(v.chatSearch.openPane)
            assertNull(v.chatSearch.asked)
            assertEquals("different", v.chatSearch.query)
            assertEquals(0, v.chatSearch.local.size)
            assertEquals(0, v.chatSearch.found.size)
        }
    }

    @Test fun oldSearchExpiresAtTenMinutes() {
        val v = vm()
        rule.runOnUiThread {
            val state = v.chatSearch
            state.query = "lantern"
            state.asked = "lantern"
            state.searchedAt = 200L
            assertEquals(true, state.beginVisit(null, 600_199L))
            assertEquals(false, state.beginVisit(null, 600_200L))
            assertNull(state.asked)
        }
    }

    @Test fun openHermesPaneIsSearchedWithoutWaitingForTheServer() {
        val v = vm(holdSearch = true)
        rule.setContent { SearchAllScreen(v) }
        rule.runOnIdle {
            state(v, "panes", listOf(pane("p1").copy(agent = "hermes")))
            v.screen = Screen.Agent("p1")
            v.transcriptPane = "p1"
            state(v, "transcriptItems", listOf(UserItem("hermes-hit", "a lantern on screen")))
            v.screen = Screen.SearchAll
            v.chatSearch.query = "lantern"
            v.searchAllChats()
        }
        waitForText("This chat")
        rule.runOnIdle { assertEquals("hermes-hit", v.chatSearch.local.single().hit.key) }
    }

    @Test fun twoCharactersSearchNothing() {
        val v = vm()
        rule.setContent { SearchAllScreen(v) }
        rule.onNodeWithTag("search-all-box").performTextInput("la")
        rule.onNodeWithTag("search-all-box").performImeAction()
        rule.runOnIdle { assertNull(v.chatSearch.asked) }
    }

    private fun row(server: String, pane: String) = SearchRow(server, server, pane, "agent", FoundMessage(pane, "c5", null, true, "lantern"), false)

    @Test fun aResultWhoseChatWasNotShownDoesNotJumpLater() {
        val v = vm()
        rule.runOnUiThread {
            v.chatSearch.query = "lantern"
            v.searchAllChats()
            // A server that can't be signed in to: nothing is kept for a later opening.
            v.openFound(row(away.id, "p3"))
            assertNull(v.chatSearch.target)
            // Opened, then something else or the same chat again by hand.
            v.openFound(row(here.id, "p1"))
            assertEquals("c5", v.chatSearch.target?.key)
            v.openPane("p1", "drawer")
            assertNull(v.chatSearch.target)
        }
    }

    @Test fun leavingTheChatOrWaitingTooLongGivesTheMessageUp() {
        val v = vm()
        var shown by mutableStateOf(true)
        var find = ""
        rule.setContent { if (shown) GoToFound(v, "p1", emptyList(), true, find = { find = it }) { } }
        rule.runOnIdle { v.chatSearch.target = ChatTarget(here.id, "p1", "c5", "lantern") }
        rule.runOnIdle { shown = false }
        rule.runOnIdle { assertNull(v.chatSearch.target); shown = true; find = "" }
        rule.runOnIdle { v.chatSearch.target = ChatTarget(here.id, "p1", "c5", "lantern", SystemClock.elapsedRealtime() - TARGET_LIFE_MS - 1) }
        rule.runOnIdle { assertNull(v.chatSearch.target); assertEquals("", find) }
    }

    @Test fun theChatGoesToTheMessageAndSaysWhenItIsNotThere() {
        val v = vm()
        var matches by mutableStateOf(emptyList<Pair<Int, String>>())
        var find = ""
        var went = ""
        rule.setContent { GoToFound(v, "p1", matches, true, find = { find = it }) { went = it } }
        rule.runOnIdle { v.chatSearch.target = ChatTarget(here.id, "p1", "c5", "lantern") }
        rule.runOnIdle { assertEquals("lantern", find) }
        rule.runOnIdle { matches = listOf(1 to "c2", 4 to "c5") }
        rule.mainClock.advanceTimeBy(1_000)
        rule.runOnIdle { assertEquals("c5", went); assertNull(v.chatSearch.target) }

        went = ""
        rule.runOnIdle { v.chatSearch.target = ChatTarget(here.id, "p1", "c9", "lantern") }
        // The wait has to have started before the clock is moved past it.
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(6_000)
        rule.runOnIdle { assertEquals("nothing is marked as found", "", went) }
        rule.runOnIdle { assertNull("the message is given up", v.chatSearch.target) }
        rule.runOnIdle { assertEquals("and the chat says so", FOUND_NOT_HERE, v.notice) }
    }

    @Test fun earlierSessionsAreAskedForSecondAndOpenReadOnlyAtTheMessage() {
        val asks = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val v = vm(asks = asks, older = "Old lantern chat" to "the lantern, older")
        rule.setContent { SearchAllScreen(v) }
        rule.onNodeWithTag("search-all-box").performTextInput("lantern")
        rule.onNodeWithTag("search-all-box").performImeAction()
        waitForText("Earlier session · Old lantern chat")
        rule.runOnIdle {
            val mine = asks.filter { it.getString("q") == "lantern" }
            assertTrue("today's request first, then past", mine.size >= 4 && mine[0].optBoolean("past", false) == false &&
                mine.any { it.optBoolean("past") })
            val rows = v.chatSearch.found[here.id]!!.rows
            assertTrue("today's hits stay first", rows.none { it.past } || rows.indexOfFirst { it.past } > rows.indexOfLast { !it.past })
        }
        rule.onNode(hasTestTag("search-hit") and hasText("Earlier session · Old lantern chat", substring = true)).performClick()
        rule.runOnIdle {
            val history = v.screen as? Screen.History
            assertEquals("p1", history?.paneId)
            assertEquals("Old lantern chat", history?.session?.title)
            assertEquals("lantern", v.chatSearch.target?.query)
            assertEquals(history?.session?.ref, v.chatSearch.target?.session?.ref)
        }
        // The key of the hit is the key the read-only history reader gives that message.
        val target = rule.runOnIdle { v.chatSearch.target!! }
        val history = rule.runOnIdle { v.screen as Screen.History }
        val read = kotlinx.coroutines.runBlocking { v.readPastSession("p1", history.session!!).getOrThrow() }
        assertTrue("the found message is in the read-only session", read.items.any { it.optString("k") == target.key })
    }

    @Test fun aSecondPassThatFailsKeepsTodaysResults() {
        val asks = object : ArrayList<JSONObject>() {
            override fun add(element: JSONObject): Boolean {
                if (element.optBoolean("past")) throw java.io.IOException("the line was cut")
                return super.add(element)
            }
        }
        val v = vm(asks = asks)
        rule.setContent { SearchAllScreen(v) }
        rule.onNodeWithTag("search-all-box").performTextInput("lantern")
        rule.onNodeWithTag("search-all-box").performImeAction()
        rule.waitUntil(30_000) { rule.runOnIdle { v.chatSearch.found[here.id]?.done == true } }
        rule.runOnIdle {
            val r = v.chatSearch.found[here.id]!!
            assertNull("not a failed server", r.problem)
            assertEquals("today's result stays", 1, r.rows.size)
            assertNull(r.past)
        }
    }

    @Test fun searchingEarlierSessionsIsSaidWhileTheSecondPassRuns() {
        val v = vm()
        rule.runOnUiThread {
            v.chatSearch.asked = "lantern"
            v.chatSearch.found = mapOf(here.id to SearchedServer(here.label, done = false, pastRunning = true))
        }
        rule.setContent { SearchAllScreen(v) }
        waitForText("here: Searching earlier sessions")
    }

    @Test fun cutAndAntigravityNotesAreShown() {
        val v = vm()
        rule.runOnUiThread {
            v.chatSearch.asked = "lantern"
            v.chatSearch.found = mapOf(here.id to SearchedServer(here.label, done = true,
                past = PastSearched(2, 5, 2, "time", true)))
        }
        rule.setContent { SearchAllScreen(v) }
        waitForText("Stopped after 2 sessions. Older ones were not searched.")
        waitForText("Earlier sessions of Antigravity can't be listed.")
    }

    @Test fun anOlderAnswerWithoutPastFieldsStillWorksAsToday() {
        val v = vm()
        rule.runOnUiThread {
            v.chatSearch.asked = "lantern"
            v.chatSearch.found = mapOf(here.id to SearchedServer(here.label, done = true,
                rows = listOf(row(here.id, "p1"))))
        }
        rule.setContent { SearchAllScreen(v) }
        waitForText("lantern")
        rule.runOnIdle { assertNull(v.chatSearch.found[here.id]!!.past) }
        rule.onAllNodesWithTag("search-hit").onFirst().performClick()
        rule.runOnIdle { assertEquals("c5", v.chatSearch.target?.key); assertNull(v.chatSearch.target?.session) }
    }
}
