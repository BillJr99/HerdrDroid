package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.20: every pane's text is read ahead by one command, and switching to a pane draws it with no call in between. */
@RunWith(AndroidJUnit4::class)
class PaneStream2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val compose = createComposeRule()

    private var lines = listOf(
        """{"p":"b","t":"t2","a":"","s":"idle","d":"d2","f":0,"k":0,"r":["old answer","hello from b"],"h":1}""",
        """{"p":"a","t":"t1","a":"","s":"working","d":"d1","f":0,"k":0,"r":["hello from a"],"h":1}""",
        """{"ready":2}""",
    )

    @Test fun switchingPanesShowsTheirTextWithoutACall() = withFixture { f ->
        f.refresh()
        val before = f.calls.size
        f.vm.openPane("b")
        assertEquals("hello from b", f.vm.prefetchedPaneText("b"))
        assertEquals("old answer\nhello from b", f.vm.cachedPaneRows("b"))
        assertNull("a kept screen is never something to answer", f.vm.paneTextTarget)
        f.vm.openPane("a")
        assertEquals("hello from a", f.vm.cachedPaneRows("a"))
        assertEquals(before, f.calls.size)
    }

    @Test fun oneStreamServesEveryPaneAndReplacesTheOnePaneReads() = withFixture { f ->
        repeat(5) { f.refresh() }
        assertEquals(1, f.streams.size)
        assertEquals("the one-pane read ahead is not used beside the stream", emptyList<String>(), f.onePaneReads)
    }

    @Test fun nothingIsReadInTheBackgroundAndTheNextStreamLeavesOutWhatThePhoneHolds() = withFixture { f ->
        f.refresh()
        f.vm.onBackground()
        assertFalse(f.vm.paneReader.job?.isActive == true)
        f.refresh()
        assertEquals(1, f.streams.size)
        f.vm.onForeground()
        f.refresh()
        assertEquals(2, f.streams.size)
        assertTrue(f.streams[1], "\"b\":\"d2\"" in f.streams[1])
    }

    @Test fun aStreamThatGoesSilentIsStartedAgainAndVouchesForNothing() = withFixture { f ->
        f.refresh()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(46))
        f.vm.openPane("b")
        assertNull(f.vm.prefetchedPaneText("b"))
        f.refresh()
        assertEquals(2, f.streams.size)
    }

    @Test fun rowsFromAnEarlierStreamAreShownAsOldAndVouchForNothing() = withFixture { f ->
        f.refresh()
        assertFalse(f.vm.heldRowsAreOld("b"))
        f.vm.onBackground()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofHours(2))
        lines = emptyList()
        f.vm.onForeground()
        f.refresh()
        assertEquals(2, f.streams.size)
        assertFalse("a stream that has said nothing", f.vm.paneReader.live(android.os.SystemClock.elapsedRealtime()))
        f.vm.openPane("b")
        assertNull(f.vm.prefetchedPaneText("b"))
        assertNotNull(f.vm.cachedPaneRows("b"))
        assertTrue(f.vm.heldRowsAreOld("b"))
    }

    @Test fun aPaneInAnotherStatusNowGetsNoPreview() = withFixture { f ->
        f.statusB = "blocked"
        f.refresh()
        f.vm.openPane("b")
        assertNull("its rows were read while it was idle", f.vm.prefetchedPaneText("b"))
    }

    @Test fun timesAreTheReadsOwn() {
        val r = PaneReader()
        r.started(1_000, Any(), 1)
        r.job = kotlinx.coroutines.Job()
        assertFalse(r.live(1_000))
        assertEquals("not when it arrived", 1_400L, r.heard(9_000, 400))
        assertTrue(r.live(9_000))
        val s = com.billmongan.herdrdroid.herdr.PaneScreen("p", "t", "", "idle", "d", listOf("a"), listOf("a"), listOf("a"), 1_400)
        assertEquals(1_400L, r.readAt(s, 9_000))
        r.heard(40_000, 38_000)
        assertEquals("looked at since, and unchanged", 34_000L, r.readAt(s, 40_000))
        assertEquals("rows of an earlier stream keep their own time", 900L, r.readAt(s.copy(at = 900), 40_000))
    }

    @Test fun openingAPaneAgainAndAgainConfirmsNothingAndCountsAsNoRead() = withFixture { f ->
        f.refresh()
        repeat(8) { f.vm.openPane("b"); f.vm.openPane("a") }
        assertFalse(f.vm.questionConfirm.seen("fixture|b"))
        assertFalse(f.vm.questionConfirm.seen("fixture|a"))
    }

    @Test fun theLiveScreenOfEveryPaneIsHandedOnOnceAndAgainWhenItsStatusTurns() = withFixture { f ->
        val got = mutableListOf<String>()
        f.vm.paneReader.onScreen = { server, pane, occupant, rows, readAt ->
            assertEquals(com.billmongan.herdrdroid.herdr.Occupant.of(pane), occupant)
            assertEquals(f.vm.paneReader.startedAt, readAt)
            got += "$server ${pane.id} ${pane.status} $rows"
        }
        repeat(3) { f.refresh() }
        assertEquals(listOf("fixture a WORKING hello from a", "fixture b IDLE hello from b"), got.sorted())
        f.statusB = "blocked"
        f.refresh()
        assertEquals("fixture b NEEDS_YOU hello from b", got.last())
        assertEquals(3, got.size)
    }

    /** The stream's screen of a pane nobody opened yet gives its question card, which confirms nothing. */
    @Test fun aQuestionTheStreamSawIsDrawnAsItsPaneOpens() {
        val rows = checkNotNull(javaClass.getResource("/reverify-2219/perm-before.visible.txt")).readText().trimEnd().lines()
        lines = listOf(org.json.JSONObject(mapOf("p" to "b", "t" to "t2", "a" to "", "s" to "blocked", "d" to "q", "f" to 0, "k" to 0,
            "r" to org.json.JSONArray(rows), "h" to rows.size)).toString(), """{"ready":1}""")
        withFixture { f ->
            f.statusB = "blocked"; f.agentB = "claude"
            f.refresh()
            f.vm.openPane("b")
            assertEquals("Yes", f.vm.instantCard("b")?.prompt?.choices?.first()?.label)
            assertNull("nothing to answer before the live read", f.vm.paneTextTarget)
            assertFalse(f.vm.questionConfirm.seen("fixture|b"))
            f.statusB = "working"
            f.refresh()
            assertNull("answered at the computer", f.vm.instantCard("b")?.takeIf { it.pane.status == com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU })
        }
    }

    @Test fun oneFailedStartIsTriedAgain() = withFixture { f ->
        f.exit = 3
        f.refresh()
        f.exit = null
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
        f.refresh()
        assertNotNull(f.vm.cachedPaneRows("b"))
    }

    @Test fun anAnsweredQuestionAboveTheNextOneIsNotShownForIt() = withFixture { f ->
        f.refresh()
        val text = "Should the nightly job delete the old build folders before it starts?"
        f.state("transcriptItems", listOf<Item>(ToolItem("k", "c", "ask_user", "ask_user", "other",
            """{"questions":[{"question":"$text","options":["Yes","No","Only on Sundays"]}]}""", null, null, null, ToolState.RUNNING)))
        f.vm.transcriptPane = "a"
        fun draws(digest: String, vararg rows: String) = f.vm.paneReader.screens.take("fixture", com.billmongan.herdrdroid.herdr.PaneNews.Screen(
            "a", "t1", "", "blocked", digest, 0, 0, rows.toList(), rows.size, null, false), android.os.SystemClock.elapsedRealtime())!!
        draws("q1", "Question 1, 10k", "", "  $text", "  › 1. Yes")
        assertNotNull(f.vm.wholeQuestionFor("fixture", "a", null))
        val next = draws("q2", "Another page, 12k", "  Should the release go out to everyone", "  today?", "  › 2. No")
        assertTrue("the old one is still kept above", next.rows.any { text in it })
        assertNull(f.vm.wholeQuestionFor("fixture", "a", null))
        assertNull("nor from a read that has older rows on top", f.vm.wholeQuestionFor("fixture", "a", next.rows.joinToString("\n")))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(5))
        draws("q1", "Question 1, 10k", "", "  $text", "  › 1. Yes")
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(5))
        assertNull("too old to prove it", f.vm.wholeQuestionFor("fixture", "a", null))
    }

    @Test fun aRefusedChannelIsAskedForAgainHoweverOften() = withFixture { f ->
        f.exit = -3
        repeat(4) {
            f.refresh()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
        }
        assertEquals(4, f.streams.size)
        assertTrue("panes are read one by one meanwhile", f.onePaneReads.isNotEmpty())
        f.exit = null
        f.refresh()
        assertNotNull(f.vm.cachedPaneRows("b"))
    }

    @Test fun aRemovedServersStreamStopsAndStaysStopped() = withFixture { f ->
        f.refresh()
        f.vm.deleteServer(f.server)
        assertFalse(f.vm.paneReader.job?.isActive == true)
        f.refresh()
        assertNull(f.vm.paneReader.screens.get("fixture", "b"))
    }

    @Test fun anotherProgramInThePaneNeverShowsTheOldRows() = withFixture { f ->
        f.refresh()
        f.terminalB = "t9"
        f.refresh()
        assertNull(f.vm.cachedPaneRows("b"))
        f.vm.openPane("b")
        assertNull(f.vm.prefetchedPaneText("b"))
    }

    @Test fun lockingOrRemovingTheServerForgetsTheRows() {
        withFixture { f ->
            f.refresh()
            f.vm.refreshAppLock(needsUnlock = true)
            assertNull(f.vm.paneReader.screens.get("fixture", "b"))
        }
        withFixture { f ->
            f.refresh()
            f.vm.deleteServer(f.server)
            assertNull(f.vm.paneReader.screens.get("fixture", "b"))
        }
    }

    @Test fun aComputerThatCannotRunTheStreamKeepsTheOldReads() = withFixture { f ->
        f.exit = 3
        repeat(5) {
            f.refresh()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
        }
        assertEquals("twice, then no more", 2, f.streams.size)
        assertTrue("the one-pane read ahead goes on", f.onePaneReads.isNotEmpty())
    }

    @Test fun theLoggedQuestionShowsOnlyWhileItIsOpenAndOnTheScreen() = withFixture { f ->
        val text = "Which of the two colours should the new start page use from now on?"
        val screen = "  $text\n  › 1. Blue  Calm, as the\n"
        fun call(name: String, state: ToolState) = ToolItem("k", "c", name, name, "other",
            """{"questions":[{"question":"$text","options":["Blue","Orange"]}]}""", null, null, null, state)
        fun whole(vararg items: Item, on: String = screen): List<String>? {
            f.state("transcriptItems", items.toList())
            return f.vm.wholeQuestionFor("fixture", "a", on)?.labels
        }
        f.vm.transcriptPane = "a"
        assertEquals(listOf("Blue", "Orange"), whole(call("ask_user", ToolState.RUNNING)))
        assertNull("answered", whole(call("ask_user", ToolState.OK)))
        assertNull("not on the screen", whole(call("ask_user", ToolState.RUNNING), on = "$ make\n1. Blue"))
        // Codex logs a result at once; the answer ends the question.
        val codex = call("request_user_input_async", ToolState.OK)
        assertEquals(listOf("Blue", "Orange"), whole(codex))
        assertNull(whole(codex, UserItem("u", "Blue")))
        assertNull("another pane", f.vm.wholeQuestionFor("fixture", "b", screen))
    }

    private fun withFixture(body: (Fixture) -> Unit) {
        val f = Fixture()
        try {
            compose.runOnUiThread { f.install(); body(f) }
        } finally {
            f.vm.clearForTest()
        }
    }

    private inner class Fixture : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        override val connection: Any = Any()
        val calls = mutableListOf<String>()
        /** Reads of a single pane on their own channel: the read ahead before 2.2.20. The batched status peeks are `bulk`. */
        val onePaneReads = mutableListOf<String>()
        val streams = mutableListOf<String>()
        var exit: Int? = null
        var terminalB = "t2"
        var statusB = "idle"
        var agentB = "codex"

        fun install() {
            val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
            field("herdr").set(vm, Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this))
            state("current", server)
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            vm.openPane("a")
        }

        fun refresh() = runBlocking { vm.refreshPanes() }

        override suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int {
            if ("__panes__" !in command) error("Unexpected follow")
            streams += command
            exit?.let { return it }
            lines.forEach { onLine(it) }
            awaitCancellation()
        }

        override suspend fun bulk(command: String): ExecResult {
            calls += command
            fun pane(id: String, status: String, t: String, agent: String = "codex") =
                """{"pane_id":"$id","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"$status","cwd":"/fixture","terminal_id":"$t","scroll":{"offset_from_bottom":0}}"""
            return if ("'pane' 'list'" !in command) ExecResult(1, "", "fixture") else ExecResult(0,
                """{"result":{"panes":[${pane("a", "working", "t1")},${pane("b", statusB, terminalB, agentB)}]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[]}}""".trimMargin(), "")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            calls += command
            if ("'pane' 'read'" in command) onePaneReads += command
            return ExecResult(1, "", "fixture")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }
    }
}
