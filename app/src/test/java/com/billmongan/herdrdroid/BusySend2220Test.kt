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
 * 2.2.20: a message the computer had no free channel for (exit -3) was never typed: it waits and goes out once. One the
 * computer never answered (exit -2) may be in: it is never typed a second time.
 */
@RunWith(AndroidJUnit4::class)
class BusySend2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-busy", name = "FixtureBusy", host = "127.0.0.1", port = 1, user = "fixbusy", herdrPath = "/fixture/herdr")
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

    @Test fun aBusyComputerKeepsTheMessageWaitingAndItArrivesOnce() {
        fake.exits += listOf(-3, -3)
        send()
        assertEquals("asked once, with no second way tried", 1, fake.tries)
        assertTrue("it waits: $row", row.waiting && !row.undelivered)
        assertFalse("never told as maybe sent", row.held.orEmpty().contains("may have reached"))
        wait(seconds = 10)
        assertEquals("it arrived once", listOf("hello"), fake.arrived)
        assertFalse("$row", row.waiting || row.undelivered)
        wait(seconds = 10)
        assertEquals(1, fake.arrived.size)
    }

    @Test fun aMessageThatMayBeInIsNeverTypedAgain() {
        fake.exits += -2
        send()
        wait(seconds = 20)
        assertEquals("one try only", 1, fake.tries)
        assertEquals(MAY_HAVE_SENT, row.held)
        assertTrue(row.undelivered)
    }

    @Test fun aRowRemovedWhileItWaitsIsNotSent() {
        fake.exits += -3
        send()
        vm.dismissPending(row.id)
        wait(seconds = 10)
        assertEquals(1, fake.tries)
        assertTrue(fake.arrived.isEmpty())
    }

    @Test fun aLockSetWhileItWaitsHoldsItUntilTheAppIsUnlocked() {
        fake.exits += -3
        send()
        state("locked", true)
        wait(seconds = 20)
        assertEquals(1, fake.tries)
        assertTrue("$row", row.waiting)
        state("locked", false)
        wait(seconds = 20)
        assertEquals(listOf("hello"), fake.arrived)
    }

    @Test fun textThatAppearedInTheBoxWhileItWaitedIsNotTypedOver() {
        fake.exits += -3
        send()
        fake.screen = composer.replace("\u276f ", "\u276f half a thought")
        wait(seconds = 10)
        assertEquals(1, fake.tries)
        fake.screen = composer
        wait(seconds = 10)
        assertEquals(listOf("hello"), fake.arrived)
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
        @Volatile var tries = 0
        val arrived = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val paneJson = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)

        private fun answer(command: String): ExecResult = when {
            "'agent' 'prompt'" in command || "'pane' 'run'" in command -> {
                tries++
                val exit = exits.removeFirstOrNull() ?: 0
                if (exit == 0) arrived += "hello"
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
