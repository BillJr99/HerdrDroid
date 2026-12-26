package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.BangSim
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.readBangCards
import com.billmongan.herdrdroid.questions.runBangCommand
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * hd235: one card is one run, and a waiting command never sits silent.
 *
 * The computer, the chat and the agent's screen are simulated. The log can hold the command already (typed at the
 * computer) while the card still shows it as its own row.
 */
@RunWith(RobolectricTestRunner::class)
class BangOnceHd235Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** The Android Keystore is not in Robolectric; the seals are inert here (as in the other command-card tests). */
    @org.junit.Before fun freshPhone() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        for (name in listOf("run-cards", "composer-drafts"))
            ApplicationProvider.getApplicationContext<Application>().getSharedPreferences(name, 0).edit().clear().commit()
    }

    private fun phone(block: Phone.() -> Unit) {
        val p = Phone()
        try { p.block() } finally { p.vm.clearForTest(); shadowOf(Looper.getMainLooper()).idle() }
    }

    @Test fun aCommandAlreadyInTheLogIsNotTypedAgain() = phone {
        val card = holdForLink()
        // Bill pastes it himself meanwhile; the log now has it.
        log = chat("make test") + UserItem("manual", "! make test")
        passes()
        val after = vm.bangRun(card)
        assertTrue("the row must be withdrawn, not typed again: $after",
            vm.queued.none { it.text.contains("make test") })
        assertTrue("writes ${writes().size}", writes().isEmpty())
    }

    @Test fun anOldRunBeforeTheRequestDoesNotBlockTheWaitingCommand() = phone {
        holdForLink()
        log = listOf(UserItem("old", "! make test")) + chat("make test")
        passes()
        assertTrue("the waiting row never reached the pane", writes().isNotEmpty())
    }

    @Test fun aManualRunSettlesTheWaitingCardOnTheNextRead() = phone {
        holdForLink()
        cards(chat("make test") + UserItem("manual", "! make test"))
        assertTrue(vm.queued.isEmpty())
        assertTrue(writes().isEmpty())
    }

    /** A row that waits for the link says what it waits for, and never sits silent. */
    @Test fun aQueuedRowThatWaitsSaysWhatItWaitsFor() = phone {
        val card = holdForLink()
        val note = vm.bangRun(card).note.orEmpty()
        assertTrue(note, "connected" in note)
        assertTrue(writes().isEmpty())
    }

    private fun Phone.failedCheck(): BangCard {
        // Count only the guarded read. Inventory refreshes also read transcripts on reconnect.
        field("readers").set(vm, emptySet<String>())
        val card = cards(chat("make test")).single()
        logAvailable = false
        vm.runBangCommand(card)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(if (logDelay > 0) 10_100L else 2_100L))
        assertTrue(writes().isEmpty())
        assertEquals(BangState.FAILED, vm.bangRun(card).state)
        assertEquals("The app couldn't read the chat to check whether this already ran. Tap Run to send it anyway.",
            vm.bangRun(card).note)
        return card
    }

    @Test fun onlyAnExplicitTapAfterThreeFailedReadsCanSendWithoutProof() = phone {
        val card = failedCheck()
        assertEquals(3, logReads)
        vm.runBangCommand(card)
        passes()
        assertEquals(1, writes().count { "'pane' 'run'" in it })
    }

    @Test fun aRecoveredLogPreventsADuplicateEvenAfterTheWarning() = phone {
        val card = failedCheck()
        logAvailable = true
        log = chat("make test") + UserItem("manual", "! make test")
        vm.runBangCommand(card)
        passes()
        assertTrue(vm.queued.isEmpty())
        assertTrue(writes().isEmpty())
    }

    @Test fun aStalledReadStopsAtTenSeconds() = phone {
        logDelay = 30_000L
        failedCheck()
        // Background reads can start during the wait. Only the guarded read should time out.
        assertEquals(listOf(10_000L), cancelledReadsMs)
    }

    @Test fun aSpecificHoldReasonSurvivesTheGenericTwoSecondHint() = phone {
        val card = holdForLink()
        val reason = "Waits until the input box is empty."
        vm.updateQueued(vm.queued.single().id) { it.copy(note = reason) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        state("link", Link.CONNECTED)
        assertEquals(reason, vm.bangRun(card).note)
    }

    @Test fun anIdlePaneReceivesOneCommandWithALargeChat() = phone {
        val fixture = checkNotNull(javaClass.getResource("/bg-tasks-2215/session.jsonl")).readText()
        log = List(128) { TextItem("prior-$it", fixture) } + chat("make test")
        val card = cards(chat("make test")).single()
        val start = System.nanoTime()
        vm.runBangCommand(card)
        repeat(40) {
            if (submittedAt == null) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
                Thread.sleep(5)
            }
        }
        val elapsed = (checkNotNull(submittedAt) - start) / 1_000_000
        println("Local command check and simulated pane submit: $elapsed ms for ${fixture.length * 128} characters")
        assertEquals(1, writes().count { "'pane' 'run'" in it })
    }

    /** A row held by a working turn says so on the card. */
    @Test fun aRowWaitingForTheTurnToEndSaysSo() = phone {
        val card = holdForLink()
        works()
        passes()
        val note = vm.bangRun(card).note.orEmpty()
        assertTrue(note, "turn" in note)
        assertTrue(writes().isEmpty())
    }

    /** A command already typed at the computer while its row waits never goes a second time. */
    @Test fun aBlockedRowWhoseCommandIsAlreadyThereIsWithdrawn() = phone {
        val card = holdForLink()
        log = chat("make test") + UserItem("manual", "! make test")
        passes()
        assertTrue("row left: ${vm.queued.map { it.text }}", vm.queued.none { it.text.contains("make test") })
    }

    /**
     * Tap Run while the link is down: the app keeps the row queued for the connection instead of typing anything, which
     * is the state the double-run check exists for. Then the link comes back and the card is read as it waits.
     */
    private fun Phone.holdForLink(): BangCard {
        val card = cards(chat("make test")).single()
        state("link", Link.OFFLINE)
        assertEquals(BangState.QUEUED, run(card))
        return card
    }

    private class Phone : Herdr.Commands {
        private val server = Server(id = "bang", name = "Bang", host = "example.invalid", port = 1, user = "u", herdrPath = "herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override val connection = Any()
        private val screen = (1..10).joinToString("\n") { "earlier output $it" } + "\n\n" + "─".repeat(60) + "\n❯ \n" + "─".repeat(60) + "\n  ? for shortcuts"
        private val sim = BangSim(screen)
        private var status = "idle"
        private val commands = mutableListOf<String>()
        var logReads = 0
        val cancelledReadsMs = mutableListOf<Long>()
        var logDelay = 0L
        var submittedAt: Long? = null
        var logAvailable = true
        var log: List<Item> = emptyList()
        var pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", scrollOffset = 0, sessionId = "session-1", terminalId = "terminal-1")
            private set
        lateinit var vm: AppViewModel
            private set

        private val app = ApplicationProvider.getApplicationContext<Application>()

        init { open() }

        private fun open() {
            vm = AppViewModel(app)
            val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this).also { it.bangReadPauseMs = 0 }
            field("herdr").set(vm, client)
            vm.holdReconnectForTest()
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(pane))
            vm.screen = Screen.Agent(pane.id)
        }

        fun pane(p: Pane) { pane = p; state("panes", listOf(p)) }
        fun works() {
            status = "working"
            sim.screen = screen + " · esc to interrupt"
            pane(pane.copy(status = Status.WORKING))
        }

        fun cards(items: List<Item>): List<BangCard> {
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

        fun passes() = repeat(4) {
            state("link", Link.CONNECTED)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_200))
            repeat(20) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
        }

        fun writes() = commands.filter { "'pane' 'run'" in it || "'send-keys'" in it || "'send-text'" in it }

        private val paneJson get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"$status",
            "agent_session":{"kind":"id","agent":"claude","value":"${pane.sessionId}"},"cwd":"/fixture","terminal_id":"terminal-1",
            "scroll":{"offset_from_bottom":0}}""".replace("\n", "")

        override suspend fun bulk(command: String) =
            ExecResult(0, """{"result":{"panes":[$paneJson]}}""" + "\n@@herdrdroid-tabs@@\n" + """{"result":{"tabs":[]}}""", "")

        /** The transcript read answers with the log this test set; every other input is a refusal. */
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("transcript" in command) {
                logReads++
                val start = SystemClock.uptimeMillis()
                try {
                    kotlinx.coroutines.delay(logDelay)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelledReadsMs += SystemClock.uptimeMillis() - start
                    throw e
                }
                if (logAvailable) return ExecResult(0, encode(log), "")
            }
            return ExecResult(3, "", "")
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if ("'pane' 'run'" in command) submittedAt = System.nanoTime()
            commands += command
            val out = when {
                "'pane' 'get'" in command -> """{"result":{"pane":$paneJson}}"""
                "'pane' 'read'" in command -> sim.screen
                "'pane' 'run'" in command || "'pane' 'send-keys'" in command || "'pane' 'send-text'" in command ->
                    sim.write(command).let { "" }
                else -> error("Unexpected command: $command")
            }
            return ExecResult(0, out, "")
        }

        private fun encode(items: List<Item>): String {
            val arr = org.json.JSONArray()
            for (i in items) arr.put(org.json.JSONObject().put("k", i.key).put("t", when (i) {
                is UserItem -> "user"
                is TextItem -> "text"
                else -> "text"
            }).put("text", when (i) {
                is UserItem -> i.text
                is TextItem -> i.text
                else -> ""
            }))
            return """{"ok":true,"items":$arr}"""
        }

        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) { (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value }
    }

    private fun chat(vararg commands: String): List<Item> =
        listOf(UserItem("u0", "go on"), TextItem("a1", commands.joinToString("\n\n") { "Please run this:\n\n```\n! $it\n```" }))
}
