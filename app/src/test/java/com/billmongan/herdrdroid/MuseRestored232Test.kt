package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.LostEnter
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.2 (card hd232-muse-restored): muse gives a message back ("Message not sent ... draft restored"); Enter goes once more. */
@RunWith(AndroidJUnit4::class)
class MuseRestored232Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val box = screen("muse-draft.ansi")
    private val empty = screen("muse-draft-cleared.ansi")
    private val notice = "  ! Message not sent \u2014 runtime admission timed out \u00b7 draft restored"
    /** SIMULATION: the notice line, as muse writes it, over the box that holds the message again. */
    private val restored = box.lines().toMutableList().also { rows -> rows.add(rows.indexOfFirst { "alpha beta gamma" in it } - 1, notice) }.joinToString("\n")
    private val message = "alpha beta gamma"

    private fun screen(name: String) = checkNotNull(javaClass.getResource("/screens/muse/live-2026-11-25-probe/$name")).readText()

    @Test fun onlyMusesOwnNoticeLetsEnterGoAfterTheBoxWasEmpty() {
        assertTrue(LostEnter.museRestored(restored))
        assertFalse(LostEnter.museRestored(box))
        assertFalse(LostEnter.museRestored("\u25c6 it said: Message not sent, draft restored"))
        val watch = LostEnter.Watch(message, LostEnter.MUSE_LOOKS, awaitRestore = true)
        assertEquals(LostEnter.Step.LookAgain, watch.next(LostEnter.Verdict.EMPTY, null))
        repeat(3) { assertEquals(LostEnter.Step.LookAgain, watch.next(LostEnter.Verdict.SUBMIT, message)) }
        assertEquals(LostEnter.Step.LookAgain, watch.next(LostEnter.Verdict.SUBMIT, message, restored = true))
        assertEquals(LostEnter.Step.Press(message), watch.next(LostEnter.Verdict.SUBMIT, message, restored = true))
        assertTrue(watch.next(LostEnter.Verdict.SUBMIT, message, restored = true) is LostEnter.Step.Stop)
    }

    private fun sendThen(later: String, check: SuccessiveCardAnswerTest.Fixture.(afterSend: Int) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("muse", empty)
        try {
            with(f) {
                acceptAgentPrompt = true
                recordPrompts = true
                status(Status.IDLE)
                readSelectedPane()
                this.afterSend = empty
                vm.sendMessage(checkNotNull(vm.pane("p1")), message)
                drainUntil { sent.isNotEmpty() }
                val before = sent.size
                // The box stays empty for a while, then muse gives up and puts the message back.
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(8))
                assertTrue("still watched after an empty box", vm.lostEnterWatching("p1"))
                afterKeys = { keys -> if (keys == "enter") empty else null }
                frame = later
                drainWithTime { !vm.lostEnterWatching("p1") }
                check(before)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun aRestoredMessageGetsOneMoreEnter() = sendThen(restored) { before ->
        assertEquals(listOf("enter"), sent.drop(before))
    }

    @Test fun otherTextUnderTheNoticeIsLeftAlone() = sendThen(restored.replace("alpha beta gamma", "something else")) { before ->
        assertEquals(emptyList<String>(), sent.drop(before))
    }

    @Test fun theSameTextWithoutTheNoticeIsLeftAlone() = sendThen(box) { before ->
        assertEquals(emptyList<String>(), sent.drop(before))
    }
}
