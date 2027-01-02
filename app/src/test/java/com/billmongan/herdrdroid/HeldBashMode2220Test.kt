package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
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
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.20: Claude's box in "!" mode runs what is typed as a shell command. A message that waited leaves that mode first,
 * as a direct send does, and is never typed behind a command that is already in the box.
 */
@RunWith(AndroidJUnit4::class)
class HeldBashMode2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-bash", name = "FixtureBash", host = "127.0.0.1", port = 1, user = "fixbash", herdrPath = "/fixture/herdr")
    private val pane = Pane("w1:p1", "w1:t1", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1", scrollOffset = 0)
    private val rule = "\u2500".repeat(60)
    private val composer = "earlier output\n\n$rule\n\u276f \n$rule\n  ? for shortcuts"
    private val fake = Fake(composer)

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun send(text: String = "hello") {
        field(vm, "herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(pane))
        idle()
        vm.sendMessage(pane, text)
        idle()
    }

    private val row get() = vm.pendingSends.single { it.text == "hello" }

    private fun box(text: String) = composer.replace("\u276f ", text)

    private fun assertLeavesShellModeFirst(write: String) {
        assertTrue(write, "'send-keys' 'w1:p1' 'backspace' && " in write)
        assertTrue(write, write.indexOf("'backspace'") < write.indexOf("'hello'"))
    }

    @Test fun aMessageThatWaitedForADraftLeavesTheEmptyShellModeFirst() {
        fake.screen = box("\u276f half a thought")
        send()
        assertTrue("it waits for the draft: $row", row.waiting && fake.writes.isEmpty())
        fake.screen = box("! ")
        wait(seconds = 6)
        assertLeavesShellModeFirst(fake.writes.single())
    }

    @Test fun aMessageTheComputerHadNoChannelForLeavesTheEmptyShellModeFirst() {
        fake.exits += -3
        send()
        fake.screen = box("! ")
        wait(seconds = 6)
        assertEquals(2, fake.writes.size)
        assertFalse("no shell mode at the first try", "backspace" in fake.writes[0])
        assertLeavesShellModeFirst(fake.writes[1])
    }

    @Test fun aForcedMessageTheComputerHadNoChannelForLeavesTheEmptyShellModeFirst() {
        fake.screen = box("\u276f half a thought")
        send()
        vm.forceSendPending(row.id)
        idle()
        assertTrue("Force send must leave the draft alone", row.waiting && fake.writes.isEmpty())
        fake.screen = composer
        fake.exits += -3
        vm.forceSendPending(row.id)
        idle()
        assertTrue("refused a channel, it waits: $row", row.waiting && fake.writes.size == 1)
        fake.screen = box("! ")
        wait(seconds = 6)
        assertEquals(2, fake.writes.size)
        assertLeavesShellModeFirst(fake.writes[1])
    }

    @Test fun aResendLeavesTheEmptyShellModeFirst() {
        fake.exits += -2
        send()
        vm.screen = Screen.Agent(pane.id)
        fake.screen = box("! ")
        vm.askPendingResend(row.id)
        vm.confirmResend()
        wait(seconds = 6)
        assertEquals(2, fake.writes.size)
        assertLeavesShellModeFirst(fake.writes[1])
    }

    @Test fun aMessageIsNeverTypedBehindAShellCommandInTheBox() {
        fake.exits += -3
        send()
        fake.writes.clear()
        for (command in listOf("! ls -la", "! \n  ls -la")) {
            fake.screen = box(command)
            wait(seconds = 6)
            assertTrue("held behind $command: $row", row.waiting && fake.writes.isEmpty())
        }
        vm.forceSendPending(row.id)
        wait(seconds = 6)
        assertTrue("Force send: ${fake.writes}", fake.writes.isEmpty())
        fake.screen = composer
        wait(seconds = 10)
        assertFalse("out of shell mode, nothing is deleted", "backspace" in fake.writes.single())
    }

    @Test fun aShellCommandInTheBoxIsNotPutAsideForAMessage() {
        fake.screen = box("\u276f half a thought")
        send()
        assertTrue(vm.stashAllowed(row, server.id, fake.screen))
        assertFalse(vm.stashAllowed(row, server.id, box("! ls -la")))
        assertFalse("nor typed once the command is cleared", vm.stashAllowed(row, server.id, box("! ")))
    }

    private fun wait(seconds: Int) = repeat(seconds * 2) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        idle()
    }

    private fun idle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field(vm, "$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    /** One idle Claude pane. Each write takes the next of [exits], then succeeds. */
    private class Fake(@Volatile var screen: String) : Herdr.Commands {
        private val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override val connection: Any = Any()
        val exits = ArrayDeque<Int>()
        val writes = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val paneJson = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)

        private fun answer(command: String): ExecResult = when {
            "'agent' 'prompt'" in command || "'pane' 'run'" in command -> {
                writes += command
                val exit = exits.removeFirstOrNull() ?: 0
                ExecResult(exit, "", if (exit == 0) "" else "no answer")
            }
            "'pane' 'list'" in command -> ok("{\"result\":{\"panes\":[$paneJson]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}")
            "'pane' 'get'" in command -> ok("{\"result\":{\"pane\":$paneJson}}")
            "'pane' 'read'" in command -> ok(screen)
            else -> ExecResult(1, "", "not in the fake")
        }

        private fun ok(out: String) = ExecResult(0, out, "")
    }
}
