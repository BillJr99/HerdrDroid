package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.BangSim
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangCardStore
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.dismissBangCard
import com.billmongan.herdrdroid.questions.readBangCards
import com.billmongan.herdrdroid.questions.runBangCommand
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.bangStateText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.33: command cards through an app restart, a command that got stuck, an hour's wait and a session that gets its name
 * late. The computer, the chat and the agent's screen are simulated.
 */
@RunWith(RobolectricTestRunner::class)
class CardBreakRuns2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun freshPhone() {
        // The Android Keystore is not in Robolectric.
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        for (name in listOf("run-cards", "composer-drafts")) app.getSharedPreferences(name, 0).edit().clear().commit()
    }

    private val line = "─".repeat(60)
    private val idle = (1..10).joinToString("\n") { "earlier output $it" } + "\n\n$line\n❯ \n$line\n  ? for shortcuts"
    private fun chat(vararg commands: String): List<Item> =
        listOf(UserItem("u0", "go on"), TextItem("a1", commands.joinToString("\n\n") { "Please run this:\n\n```\n! $it\n```" }))

    private fun phone(block: Phone.() -> Unit) {
        val p = Phone(idle)
        try { p.block() } finally { p.vm.clearForTest(); shadowOf(Looper.getMainLooper()).idle() }
    }

    /** The app is closed while a command waits. Its card comes back beside its row, and a tap must not make a second one. */
    @Test fun aQueuedCommandIsNotRunTwiceAfterARestart() = phone {
        works()
        val card = cards(chat("make test")).single()
        assertEquals(BangState.QUEUED, run(card))
        restart()
        idles()
        run(cards(chat("make test")).single())
        passes()
        assertEquals("one run and no row left over; rows ${vm.queued.map { it.text to it.note }}", 1, writes().size + vm.queued.size)
    }

    /** What the card promised without a connection must hold when Android closes the app meanwhile. */
    @Test fun whatTheCardPromisedOfflineHoldsAfterARestart() = phone {
        val card = cards(chat("make test")).single()
        state("link", Link.OFFLINE)
        assertEquals(BangState.QUEUED, run(card))
        val promise = vm.bangRun(card).note.orEmpty()
        restart()
        cards(chat("make test"))
        passes()
        assertTrue("it said \"$promise\" and then nothing ran; row: ${vm.queued.map { it.note }}",
            writes().size == 1 || "If the app closes first" in promise)
    }

    /** One command whose delivery is unknown holds back the next one for good, so the next card has to say so. */
    @Test fun aCommandBehindAStuckOneSaysWhatItWaitsFor() = phone {
        val (first, second) = cards(chat("make a", "make b")).sortedBy { it.request.command }
        runExit = -2
        assertEquals(BangState.MAYBE, run(first))
        runExit = 0
        works()
        run(second)
        idles()
        passes()
        val now = vm.bangRun(second)
        val text = bangStateText(second, now)
        assertFalse("${now.state}: $text", now.state == BangState.QUEUED && text == "Queued. It runs as soon as ${second.agentName} can take it.")
    }

    /** The card's button is Run; it has no "Send immediately". */
    @Test fun afterAnHourTheCardNamesItsOwnButton() = phone {
        works()
        val card = cards(chat("make test")).single()
        assertEquals(BangState.QUEUED, run(card))
        state("queued", vm.queued.map { it.copy(askedAt = android.os.SystemClock.elapsedRealtime() - 61 * 60_000L) })
        idles()
        passes()
        val note = vm.bangRun(card).note.orEmpty()
        assertTrue(note, "over an hour" in note)
        assertFalse(note, "Send immediately" in note)
    }

    /** herdr can list a pane before it knows the agent's session. The answer given then counts once the session has its name. */
    @Test fun aDismissedCardStaysAwayWhenTheSessionGetsItsName() = phone {
        pane(pane.copy(sessionId = null))
        vm.dismissBangCard(cards(chat("make test")).single())
        assertTrue(cards(chat("make test")).isEmpty())
        pane(pane.copy(sessionId = "session-1"))
        assertEquals(emptyList<String>(), cards(chat("make test")).map { it.request.command })
    }

    /** The phone remembers 600 answers. A chat that is still open must not lose its own to other chats. */
    @Test fun anAnsweredCardStaysAwayHoweverManyCameSince() {
        val store = BangCardStore()
        val mine = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", sessionId = "session-1", terminalId = "terminal-1")
        fun read() = store.seen("s", mine, BangCommands.requests(chat("make test"), { store.settled("s", mine, it) }, { store.known("s", mine, it) }), 1)
        read()
        store.settle(store.cards.single())
        for (i in 1..320) {
            val other = mine.copy(id = "q$i", sessionId = "other-$i")
            store.seen("s", other, BangCommands.requests(chat("echo $i")), 2)
        }
        read()
        assertEquals(emptyList<String>(), store.cards.filter { it.paneId == "p1" }.map { it.request.command })
    }

    /** A session named late takes over the answers given without a name, once: the next session starts afresh. */
    @Test fun aNewSessionOnTheSameTerminalInheritsNoAnswers() = phone {
        pane(pane.copy(sessionId = null))
        vm.dismissBangCard(cards(chat("make test")).single())
        pane(pane.copy(sessionId = "session-1"))
        assertTrue(cards(chat("make test")).isEmpty())
        pane(pane.copy(sessionId = "session-2"))
        assertEquals(listOf("make test"), cards(chat("make test")).map { it.request.command })
    }

    /** The same line twice is asked for on purpose: two rows, and after a restart still two, never four. */
    @Test fun twoIdenticalCommandsAskedForBothStayTwoThroughARestart() = phone {
        works()
        val asked = chat("make test\n! make test")
        assertEquals(BangState.QUEUED, run(cards(asked).single()))
        assertEquals(2, vm.queued.size)
        restart()
        idles()
        run(cards(asked).single())
        passes()
        assertEquals("rows ${vm.queued.map { it.text to it.note }}", 2, writes().size + vm.queued.size)
        assertTrue(writes().isNotEmpty())
    }

    /** One phone and one computer with one Claude Code pane; [restart] closes the app and opens it again. */
    private class Phone(screen: String) : Herdr.Commands {
        private val server = Server(id = "bang", name = "Bang", host = "example.invalid", port = 1, user = "u", herdrPath = "herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override val connection = Any()
        private val sim = BangSim(screen)
        private val quiet = screen
        private var status = "idle"
        private val commands = mutableListOf<String>()
        private var chatLog = emptyList<Item>()
        /** The exit of the write that runs the command (-2: the answer never came back). */
        var runExit = 0
        var pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", scrollOffset = 0, sessionId = "session-1", terminalId = "terminal-1")
            private set
        lateinit var vm: AppViewModel
            private set

        init { open() }

        private fun open() {
            vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
            val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this).also { it.bangReadPauseMs = 0 }
            field("herdr").set(vm, client)
            vm.holdReconnectForTest()
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(pane))
            vm.screen = Screen.Agent(pane.id)
        }

        fun restart() {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
            open()
        }

        fun pane(p: Pane) { pane = p; state("panes", listOf(p)) }
        fun works() { status = "working"; sim.screen = "$quiet · esc to interrupt"; pane(pane.copy(status = Status.WORKING)) }
        fun idles() { status = "idle"; sim.screen = quiet; pane(pane.copy(status = Status.IDLE)) }

        /** The app reads the chat; the pane's cards after it. */
        fun cards(items: List<Item>): List<BangCard> {
            chatLog = items
            vm.readBangCards("bang", pane.copy(status = Status.IDLE), items)
            return vm.bangCards.cards
        }

        fun run(card: BangCard): BangState {
            vm.runBangCommand(card)
            repeat(50) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                if (vm.bangRun(card).state != BangState.SENDING) return vm.bangRun(card).state
                Thread.sleep(20)
            }
            error("still sending")
        }

        /** Connected, with several looks of the queue at the pane. */
        fun passes() = repeat(6) {
            state("link", Link.CONNECTED)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_200))
            repeat(20) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
        }

        fun writes() = commands.filter { "'pane' 'run'" in it }

        private val paneJson get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"$status",
            "agent_session":{"kind":"id","agent":"claude","value":"${pane.sessionId}"},"cwd":"/fixture","terminal_id":"terminal-1",
            "scroll":{"offset_from_bottom":0}}""".replace("\n", "")

        override suspend fun bulk(command: String) =
            ExecResult(0, """{"result":{"panes":[$paneJson]}}""" + "\n@@herdrdroid-tabs@@\n" + """{"result":{"tabs":[]}}""", "")

        // The duplicate check reads the same chat that supplied the cards, even after the phone restarts.
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("transcript" !in command) return ExecResult(3, "", "")
            val items = JSONArray(chatLog.map { item ->
                val entry = JSONObject().put("k", item.key)
                when (item) {
                    is UserItem -> entry.put("t", "user").put("text", item.text)
                    is TextItem -> entry.put("t", "text").put("text", item.text)
                    else -> error("Unexpected chat item: $item")
                }
            })
            return ExecResult(0, """{"ok":true,"items":$items}""", "")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            val out = when {
                "'pane' 'get'" in command -> """{"result":{"pane":$paneJson}}"""
                "'pane' 'read'" in command -> sim.screen
                "'pane' 'run'" in command || "'pane' 'send-keys'" in command || "'pane' 'send-text'" in command -> { sim.write(command); "" }
                else -> error("Unexpected command: $command")
            }
            return ExecResult(if ("'pane' 'run'" in command) runExit else 0, out, "")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) { (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value }
    }
}
