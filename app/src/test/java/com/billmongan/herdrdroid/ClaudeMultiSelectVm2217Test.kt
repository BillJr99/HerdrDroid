package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.17 (the user: down arrow does nothing on a Claude multi-select Ask). A clipped Q2
 * multi-select frame: the terminal down arrow must be delivered, not refused, including
 * after a tall-Ask scan ran for the pane.
 */
@RunWith(AndroidJUnit4::class)
class ClaudeMultiSelectVm2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun screen(name: String): String =
        checkNotNull(javaClass.getResource("/captures/claude-2217-multiselect/$name.txt")) { name }.readText()

    internal inner class Fixture(var screen: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "fixture-g8", name = "FixtureG8", host = "127.0.0.1", port = 1, user = "fixg8", herdrPath = "/fixture/herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override var connection: Any? = Any()
        val sent = mutableListOf<String>()
        var onKeySent: ((String) -> Unit)? = null

        init {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
            state("servers", listOf(server))
            state("current", server)
            state("link", Link.CONNECTED)
            state(
                "panes",
                listOf(Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture", tabLabel = "claude", scrollOffset = 0, terminalId = "t1", sessionId = "s1")),
            )
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.screen = Screen.Agent("p1")
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun settle() {
            drainUntil { !vm.answerInFlight("p1") }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun drainUntil(done: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250))
                if (done()) return
                Thread.sleep(1)
            } while (System.nanoTime() < deadline)
            throw AssertionError("Answer handler did not finish")
        }

        override suspend fun beforeAdmit(command: String, expectedConnection: Any?) {}

        override suspend fun bulk(command: String): ExecResult = when {
            command.contains("'pane' 'read' 'p1'") -> ok(screen)
            else -> ok("{}")
        }

        private val paneJson: String
            get() = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"blocked","cwd":"/fixture","terminal_id":"t1","agent_session":{"kind":"id","agent":"claude","value":"s1"},"scroll":{"offset_from_bottom":0}}"""

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            return when {
                command.contains("'pane' 'send-keys' 'p1' ") -> {
                    // The app sends check-and-act in one command (occupant check, then the
                    // keys); only the keys after the final send-keys are what the pane gets.
                    val keys = command.substringAfterLast("'pane' 'send-keys' 'p1' ").replace("'", "").trim()
                    sent += keys
                    keys.split(' ').forEach { onKeySent?.invoke(it) }
                    ok("")
                }
                command.contains("'pane' 'get' 'p1'") -> ok("""{"result":{"pane":$paneJson}}""")
                command.contains("'pane' 'read' 'p1'") -> ok(screen)
                else -> ok("")
            }
        }

        private fun ok(out: String) = ExecResult(0, out, "")
        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any?) {
            (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
        }
    }

    private fun fixture(screen: String, test: Fixture.() -> Unit) {
        val f = Fixture(screen)
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun downArrowOnClippedMultiSelectIsDelivered() = fixture(screen("q2-clipped")) {
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1"); vm.readTerminalPane("p1") }
        val frame = checkNotNull(vm.terminalFrame("p1"))
        vm.sendTerminalKeys("p1", frame, "down")
        settle()
        assertTrue("down arrow was refused, nothing sent: $sent", sent.isNotEmpty())
        assertEquals("down", sent.last())
        assertNull(vm.error)
    }

    @Test fun downArrowOnFullMultiSelectIsDelivered() = fixture(screen("q2-full")) {
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1"); vm.readTerminalPane("p1") }
        val frame = checkNotNull(vm.terminalFrame("p1"))
        vm.sendTerminalKeys("p1", frame, "down")
        settle()
        assertTrue("down arrow on non-clipped multi-select was refused: $sent", sent.isNotEmpty())
        assertEquals("down", sent.last())
        assertNull(vm.error)
    }

    @Test fun downArrowStillDeliveredAfterTallAskScan() = fixture(screen("q2-clipped")) {
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
        // A tall-Ask scan was started for the pane first; whatever it concludes on this
        // static screen, the user's key must still go through afterwards, not be refused.
        runBlocking { vm.scanTallClaudeAskNow("fixture-g8", "p1") }
        runBlocking { vm.readTerminalPane("p1") }
        val frame = checkNotNull(vm.terminalFrame("p1"))
        vm.sendTerminalKeys("p1", frame, "down")
        settle()
        assertTrue("down arrow was refused after the scan: $sent", sent.lastOrNull() == "down")
        assertNull(vm.error)
    }

    @Test fun spaceToggleAndSubmitOnClippedMultiSelectAreDelivered() {
        fun withCheckedFixture(block: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
            val f = SuccessiveCardAnswerTest.Fixture("claude", screen("q2-clipped"))
            try {
                f.block()
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        withCheckedFixture {
            readSelectedPane()
            readSelectedPane()
            val parsed = checkNotNull(vm.cardParse("p1", vm.paneText))
            val card = checkNotNull(vm.questionCardFor("p1", parsed, "claude", vm.paneText)) {
                "expected answerable clipped multi-select card"
            }
            assertEquals("card=${card.question} parsed=${parsed.question} reading=${card.readingQuestion}", "", card.question)
            assertTrue(card.topOffScreen)
            assertFalse(card.terminalReview)

            sent.clear()
            vm.answerChoice("p1", card, card.choices[2], target = vm.paneTextTarget)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("down space", sent.lastOrNull())
            assertNull(vm.error)
        }
        withCheckedFixture {
            readSelectedPane()
            readSelectedPane()
            val parsed = checkNotNull(vm.cardParse("p1", vm.paneText))
            val card = checkNotNull(vm.questionCardFor("p1", parsed, "claude", vm.paneText))
            assertEquals("", card.question)
            assertFalse(card.terminalReview)

            sent.clear()
            vm.answerChoice("p1", card, checkNotNull(card.claudeCheckboxAction), target = vm.paneTextTarget)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("down down down enter", sent.lastOrNull())
            assertNull(vm.error)
        }
    }
}
