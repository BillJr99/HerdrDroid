package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.NOT_CONFIRMED
import com.billmongan.herdrdroid.questions.bangChecking
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.ssh.ExecResult
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.33: a command whose screen never shows it is proven by the agent's log, matched on its text and on a time after the
 * send, and is never offered as not sent while that is unknown. Commands, output and screens are invented.
 */
@RunWith(RobolectricTestRunner::class)
class BangReceipt2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val rule = "─".repeat(60)
    private val idle = (1..10).joinToString("\n") { "earlier output $it" } + "\n\n$rule\n❯ \n$rule\n  ? for shortcuts"
    /** A reply began at once: the typed line has scrolled off and the box is empty again. */
    private val replying = (1..10).joinToString("\n") { "● reply line $it" } + "\n\n$rule\n❯ \n$rule\n  esc to interrupt"
    private val command = "my-tool apply --all"

    private class Entry(val type: String, val text: String, val at: Long)
    private var log = listOf<Entry>()
    private fun ran(text: String = "! $command", printed: String = "my-tool: nothing to apply", at: Long = System.currentTimeMillis()) =
        listOf(Entry("user", text, at), Entry("note", printed, at))

    private fun fixture(screen: String = idle, block: Fixture.() -> Unit) {
        val f = Fixture("claude", idle)
        f.afterScreen = screen
        f.inputResult = {
            ExecResult(0, JSONObject().put("ok", true).put("cur", "1").put("items", JSONArray(log.mapIndexed { i, e ->
                JSONObject().put("k", "k$i-${e.at}").put("t", e.type).put("text", e.text).put("at", e.at)
            })).toString(), "")
        }
        try { f.block() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun Fixture.pass(seconds: Int, until: () -> Boolean = { false }) {
        repeat(seconds) {
            if (until()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            Thread.sleep(5)
        }
    }

    private fun Fixture.asked() = card("Please run `! $command`.")
    private fun Fixture.runs() = writes().count { "'pane' 'run'" in it }

    private fun Fixture.provenByTheLog(late: Int) {
        val card = asked()
        assertEquals(BangState.MAYBE, run(card))
        assertEquals(bangChecking("Claude"), vm.bangRun(card).note)
        if (late > 0) {
            pass(late)
            assertEquals("still looking", bangChecking("Claude"), vm.bangRun(card).note)
        }
        log = ran()
        pass(120) { vm.bangCards.cards.isEmpty() }
        assertTrue(vm.bangCards.cards.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertEquals("once", 1, runs())
        assertEquals("Claude ran the command: my-tool: nothing to apply", vm.notice)
    }

    @Test fun aQuickFailureWithOnlyErrorOutputIsFoundInTheLog() = fixture { provenByTheLog(late = 0) }

    @Test fun aLongCommandWhoseEntryComesLateIsFoundWhenItDoes() = fixture { provenByTheLog(late = 55) }

    @Test fun aReplyThatScrollsTheLineAwayDoesNotHideTheRun() = fixture(replying) { provenByTheLog(late = 0) }

    @Test fun anOlderEntryWithTheSameTextIsNotThisRun() = fixture {
        log = ran(at = System.currentTimeMillis() - 60_000)
        val card = asked()
        assertEquals(BangState.MAYBE, run(card))
        pass(300) { vm.bangRun(card).note == NOT_CONFIRMED }
        assertEquals(NOT_CONFIRMED, vm.bangRun(card).note)
        assertEquals(BangState.MAYBE, vm.bangRun(card).state)
        assertEquals("never sent again by the app", 1, runs())
    }

    @Test fun aLineFromTheMessageBoxIsFoundInTheLogToo() = fixture {
        assertTrue(!runTyped("! $command"))
        assertEquals(bangChecking("Claude"), vm.queued.single().note)
        log = ran()
        pass(120) { vm.queued.isEmpty() }
        assertTrue("${vm.queued.map { it.note }}", vm.queued.isEmpty())
        assertEquals(1, runs())
    }
}
