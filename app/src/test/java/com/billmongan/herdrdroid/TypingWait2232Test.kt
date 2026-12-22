package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** 2.2.32: someone typing at the computer a moment ago only delays a send; it then goes by itself, with no warning. */
@RunWith(AndroidJUnit4::class)
class TypingWait2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val idle = checkNotNull(javaClass.getResource("/screens/claude/derived-2.1.330-shells/working-3-shells.ansi"))
        .readText().replace("\r", "").replace("esc to interrupt", "")

    private fun fixture(test: SendNowVm227Test.Fixture.() -> Unit) {
        val f = SendNowVm227Test.Fixture("claude", idle)
        try { f.status(Status.IDLE); f.test() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A styled read of the input line, as the chat's own polling notes it. */
    private fun SendNowVm227Test.Fixture.typed(line: String) =
        vm.noteInputLineForPaneRead("p1", "\u001B[0m──\n❯ $line\n──")

    private fun SendNowVm227Test.Fixture.typedAMomentAgo() {
        typed("ty")
        typed("typ")
        typed("")
    }

    private fun SendNowVm227Test.Fixture.pass(seconds: Int) = repeat(seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        Thread.sleep(5)
    }

    /** The typing guard reads the real clock, so this waits in real time. */
    private fun SendNowVm227Test.Fixture.untilSent() {
        val deadline = System.nanoTime() + 20_000_000_000L
        while (writes.isEmpty() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            Thread.sleep(100)
        }
        pass(5)
    }

    private fun SendNowVm227Test.Fixture.assertQuiet() {
        assertNull(vm.heldNoteFor("p1"))
        assertNull(vm.sendNoticeFor("p1"))
        // A row in the held queue carries the reason, which no view shows.
        assertTrue(vm.pendingSends.none { it.held != null && it.held != TYPING_HOLD || it.undelivered })
    }

    @Test fun aChatMessageWaitsOutTypingAndGoesOnceWithNoNotice() = fixture {
        typedAMomentAgo()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "hello there")
        drain()
        assertTrue("not typed over someone typing", writes.isEmpty())
        assertEquals("the message stays visible", listOf("hello there"), vm.pendingSends.map { it.text })
        assertQuiet()
        untilSent()
        assertEquals(listOf("prompt:hello there"), writes)
        assertQuiet()
    }

    @Test fun sendNowOnAQueuedMessageWaitsOutTypingAndGoesByItself() = fixture {
        typedAMomentAgo()
        vm.sendQueuedNow(queue("from the queue"))
        drain()
        assertTrue(writes.isEmpty())
        assertNull(vm.queued.single().note)
        untilSent()
        assertEquals(listOf("prompt:from the queue"), writes)
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun typingThatGoesOnKeepsTheMessageQueuedQuietlyPastTheWaitInPlace() = fixture {
        val wait = typingWaitMs
        typingWaitMs = 0
        typedAMomentAgo()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "patient")
        drain()
        typingWaitMs = wait
        repeat(60) {
            typed("still $it")
            pass(1)
            Thread.sleep(100)
        }
        assertTrue(writes.isEmpty())
        assertEquals(listOf("patient"), vm.pendingSends.map { it.text })
        assertQuiet()
        untilSent()
        assertEquals(listOf("prompt:patient"), writes)
    }

    @Test fun anotherServerOpenedDuringTheWaitGetsNothing() = fixture {
        typedAMomentAgo()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "for the first computer")
        drain()
        val field = AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(vm) as MutableState<Any?>).value = Server(id = "other", name = "Other", host = "127.0.0.1", port = 2, user = "u", herdrPath = "herdr")
        pass(12)
        assertTrue(writes.isEmpty())
        assertEquals(listOf("for the first computer"), vm.pendingSends.map { it.text })
    }

    @Test fun theAppsOwnTextSeenInTheBoxIsNotSomeoneTyping() = fixture {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "what the app typed")
        drain()
        typed("")
        typed("what the app typed")
        typed("")
        assertNull(vm.holdReasonForPaneRead("p1", "──\n❯ \n──"))
    }

    @Test fun groksOwnSuggestionIsNotSomeoneTyping() = fixture {
        agent = "grok"
        status(Status.IDLE)
        fun grok(text: String, footer: String) = "  ╭" + "─".repeat(70) + "╮\n  │ ❯ " + text.padEnd(66) + "│\n  ╰" +
            "─".repeat(52) + " Grok 4.7 (high) ─╯\n\n  " + footer
        val empty = grok("", "Ctrl+.:shortcuts")
        vm.noteInputLineForPaneRead("p1", empty)
        vm.noteInputLineForPaneRead("p1", grok("Write the report.", "Tab/→:accept suggestion │ Ctrl+.:shortcuts"))
        vm.noteInputLineForPaneRead("p1", empty)
        assertNull(vm.holdReasonForPaneRead("p1", empty))
    }
}
