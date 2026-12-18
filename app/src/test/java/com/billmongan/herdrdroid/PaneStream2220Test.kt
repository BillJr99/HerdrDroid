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

    private val lines = listOf(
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
        repeat(3) { f.refresh() }
        assertEquals(1, f.streams.size)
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
            fun pane(id: String, status: String, t: String) =
                """{"pane_id":"$id","workspace_id":"w1","tab_id":"tab","agent":"codex","agent_status":"$status","cwd":"/fixture","terminal_id":"$t","scroll":{"offset_from_bottom":0}}"""
            return if ("'pane' 'list'" !in command) ExecResult(1, "", "fixture") else ExecResult(0,
                """{"result":{"panes":[${pane("a", "working", "t1")},${pane("b", "idle", terminalB)}]}}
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
