package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.ClaudeTaskKey
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** 2.2.32 review of the sending changes: each test is one finding. */
@RunWith(AndroidJUnit4::class)
class ReviewSending2232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val idle = checkNotNull(javaClass.getResource("/screens/claude/derived-2.1.330-shells/working-3-shells.ansi"))
        .readText().replace("\r", "").replace("esc to interrupt", "")
    private val emptyLine = "──\n❯ \n──"

    private fun fixture(status: Status = Status.IDLE, test: SendNowVm227Test.Fixture.() -> Unit) {
        val f = SendNowVm227Test.Fixture("claude", idle)
        val wait = typingWaitMs
        val window = heldWindowMs
        try { f.status(status); f.test() } finally {
            typingWaitMs = wait
            heldWindowMs = window
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SendNowVm227Test.Fixture.typed(line: String) =
        vm.noteInputLineForPaneRead("p1", "\u001B[0m──\n❯ $line\n──")

    private fun SendNowVm227Test.Fixture.typedAMomentAgo() {
        typed("ty")
        typed("typ")
        typed("")
    }

    private fun SendNowVm227Test.Fixture.second() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        Thread.sleep(100)
    }

    /** Someone keeps typing until [done] or [seconds] passed. */
    private fun SendNowVm227Test.Fixture.keepTyping(seconds: Int, done: () -> Boolean = { false }) {
        var n = 0
        while (n < seconds && !done()) {
            typed("still ${n++}")
            second()
        }
    }

    @Test fun steerNeverGoesAheadOfAnEarlierMessage() = fixture(Status.WORKING) {
        queue("first")
        for (terminal in listOf(false, true)) {
            val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "second $terminal", null, null, terminalView = terminal, steer = true)
            assertEquals(AppViewModel.ComposerRoute.QUEUED, route)
        }
        drain()
        assertTrue(writes.isEmpty())
        assertEquals(listOf("first", "second false", "second true"), vm.queued.map { it.text })
    }

    @Test fun typingThatGoesOnIsSaidOnTheRowAndTheMessageGoesOnceItStops() = fixture {
        typingWaitMs = 0
        heldWindowMs = 200
        typedAMomentAgo()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "never quiet")
        drain()
        var note: String? = null
        keepTyping(40) { note = note ?: vm.heldNoteFor("p1"); false }
        assertTrue("a reason is shown while it waits: $note", note.orEmpty().contains("typing"))
        assertTrue("and it waits on", vm.pendingSends.single().waiting)
        assertTrue(writes.isEmpty())
        typed("")
        var n = 0
        // The typing guard reads the real clock, so this waits in real time.
        while (writes.isEmpty() && n++ < 200) second()
        assertEquals(listOf("prompt:never quiet"), writes)
    }

    @Test fun aWaitForAnotherServersPaneNotesNothingHere() = fixture {
        typedAMomentAgo()
        var reads = 0
        var got: String? = null
        val scope = MainScope()
        scope.launch { got = vm.quietScreen("p1", emptyLine, "other") { reads++; emptyLine } }
        repeat(3) { second() }
        scope.cancel()
        assertEquals("no read of the other server is noted under this one", 0, reads)
        assertEquals(emptyLine, got)
    }

    @Test fun aCardAnswerGetsThePaneWhileASendWaitsOutTyping() = fixture {
        typedAMomentAgo()
        vm.sendMessage(checkNotNull(vm.pane("p1")), "waits its turn")
        drain()
        val lane = "fixture" to "p1"
        assertNull("the send has the pane", vm.paneDispatch.tryAcquire(lane))
        keepTyping(4)
        val release = vm.paneDispatch.tryAcquire(lane)
        assertNotNull("the waiting send gave the pane up", release)
        release?.invoke()
        assertTrue(writes.isEmpty())
        assertEquals(listOf("waits its turn"), vm.pendingSends.map { it.text })
        // The typing guard reads the real clock, so this waits in real time.
        val deadline = System.nanoTime() + 20_000_000_000L
        while (writes.isEmpty() && System.nanoTime() < deadline) second()
        assertEquals(listOf("prompt:waits its turn"), writes)
    }

    @Test fun theAppsOwnTextIsKnownHoweverLongItWaitedToBeTyped() = fixture {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "queued a while ago")
        drain()
        val field = AppViewModel::class.java.getDeclaredField("pendingSends\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val rows = field.get(vm) as MutableState<List<AppViewModel.PendingSend>>
        rows.value = rows.value.map { it.copy(at = it.at - 120_000) }
        typed("")
        typed("queued a while ago")
        typed("")
        assertNull(vm.holdReasonForPaneRead("p1", emptyLine))
    }

    @Test fun aShortLineInsideTheSentTextIsStillSomeoneTyping() = fixture {
        vm.sendMessage(checkNotNull(vm.pane("p1")), "that looks ok to me")
        drain()
        typed("")
        typed("ok")
        typed("")
        assertEquals(TYPING_HOLD, vm.holdReasonForPaneRead("p1", emptyLine))
    }

    @Test fun aSteerKeyThatCannotStartSaysSo() = fixture(Status.WORKING) {
        val heard = mutableListOf<String>()
        vm.claudeTaskKey("gone", ClaudeTaskKey.CTRL_ENTER, { true }, queuedOnly = true) { heard += it }
        assertEquals("an unlisted pane", 1, heard.size)
        vm.claudeTaskKey("p1", ClaudeTaskKey.CTRL_ENTER, { true }, queuedOnly = true) { }
        vm.claudeTaskKey("p1", ClaudeTaskKey.CTRL_ENTER, { true }, queuedOnly = true) { heard += it }
        assertEquals("an earlier key still being checked", 2, heard.size)
        assertTrue(heard.all { it.startsWith("Not sent") })
        drain()
    }
}
