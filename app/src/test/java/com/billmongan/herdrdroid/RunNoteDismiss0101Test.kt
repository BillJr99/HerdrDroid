package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.questions.ASK_LOCKED
import com.billmongan.herdrdroid.ui.TEXT_QUESTION_NEW
import com.billmongan.herdrdroid.ui.wentThrough
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.3.24 (hd-run-note-dismiss-0101; the user: "the toast for when a command runs can be self dismissing rather than
 * requiring me to click dismiss"): a note that only says a command was sent, is running or finished well goes away
 * by itself after a few seconds, and longer with a screen reader. Every other note does exactly what it did before:
 * it still goes after five seconds here, and it is still drawn as a banner with **Dismiss** (2.3.24UiTest), which a
 * near miss such as an error that quotes the same words keeps.
 */
@RunWith(AndroidJUnit4::class)
class RunNoteDismiss0101Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val commandSent = "Command sent to Claude. Check the chat for the result."
    private val runningInTab = "Running in Command tab w1:t2."
    private val ranTheCommand = "Claude ran the command: All 12 tests passed"

    private fun fixture(block: Fixture.() -> Unit) {
        val f = Fixture("claude", "idle")
        try {
            f.block()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun pass(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    /** A held answer is being tried, so [answerAttempt] is set while the note is flashed, as on the device. */
    private fun Fixture.withHeldAnswer(block: Fixture.() -> Unit) {
        answerAttempt.set(AnswerAttempt())
        try {
            block()
        } finally {
            answerAttempt.remove()
        }
    }

    @Test fun commandSentGoesAwayByItself() = fixture {
        vm.flashNote(commandSent)
        assertEquals(commandSent, vm.notice)
        pass(4_000)
        assertEquals("the note must still be up before its own time", commandSent, vm.notice)
        pass(2_500)
        assertNull("the sent note goes away by itself", vm.notice)
    }

    @Test fun runningInCommandTabGoesAwayByItself() = fixture {
        vm.flashNote(runningInTab)
        assertEquals(runningInTab, vm.notice)
        pass(4_000)
        assertEquals(runningInTab, vm.notice)
        pass(2_500)
        assertNull(vm.notice)
    }

    @Test fun ranTheCommandGoesAwayByItself() = fixture {
        vm.flashNote(ranTheCommand)
        assertEquals(ranTheCommand, vm.notice)
        pass(4_000)
        assertEquals(ranTheCommand, vm.notice)
        pass(2_500)
        assertNull(vm.notice)
    }

    /** The fault this card fixes: on main the clear was armed only when no answer was held, so the note stayed. */
    @Test fun aRunNoteGoesAwayWhileAnotherAnswerIsHeld() = fixture {
        withHeldAnswer {
            vm.flashNote(commandSent)
            assertEquals("the note is up at once", commandSent, vm.notice)
            pass(8_000)
            assertNull("it goes away by itself even while another answer is held", vm.notice)
        }
    }

    /** Fault 2: only a run note passes while an answer is held; "Sent ..." keeps main's wait for the drop. */
    @Test fun aSentNoteWhileAnAnswerIsHeldWaitsForTheHoldToDrop() = fixture {
        withHeldAnswer {
            val attempt = answerAttempt.get()!!
            vm.flash("Sent 1 to Claude: Yes")
            assertNull("an ordinary sent note waits, as on main", vm.notice)
            assertEquals("it is kept as the held answer's result", "Sent 1 to Claude: Yes", attempt.said)
            pass(9_000)
            assertNull("and it never shows while the hold lasts", vm.notice)
        }
    }

    /** The run note is not the held answer's result, so it leaves [AnswerAttempt.said] alone. */
    @Test fun aRunNoteWhileAnAnswerIsHeldLeavesTheHeldResultAlone() = fixture {
        withHeldAnswer {
            val attempt = answerAttempt.get()!!
            attempt.said = "held result"
            vm.flash(commandSent)
            assertEquals("the note is up at once", commandSent, vm.notice)
            assertEquals("held result", attempt.said)
            pass(8_000)
            assertNull(vm.notice)
        }
    }

    /** An ordinary note keeps main's five seconds, and a later one still replaces an earlier clear. */
    @Test fun anOrdinaryNoteStillGoesAwayAfterFiveSeconds() = fixture {
        vm.flashNote(TEXT_QUESTION_NEW)
        assertEquals(TEXT_QUESTION_NEW, vm.notice)
        pass(4_000)
        assertEquals(TEXT_QUESTION_NEW, vm.notice)
        pass(2_000)
        assertNull(vm.notice)
    }

    @Test fun withAScreenReaderARunNoteStaysLongerAndAnOrdinaryNoteDoesNot() = fixture {
        val am = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        shadowOf(am).setTouchExplorationEnabled(true)
        try {
            vm.flashNote(commandSent)
            pass(7_000)
            assertEquals("a spoken run note is read before it goes", commandSent, vm.notice)
            pass(9_000)
            assertNull(vm.notice)
            vm.flashNote(TEXT_QUESTION_NEW)
            pass(6_000)
            assertNull("an ordinary note is not given the longer spoken time", vm.notice)
        } finally {
            shadowOf(am).setTouchExplorationEnabled(false)
        }
    }

    /** A refusal while an answer is held is not a run note: it keeps its old path and never becomes a banner. */
    @Test fun aRefusalShownWhileAnAnswerIsHeldIsNotABanner() = fixture {
        withHeldAnswer {
            vm.flash(OCCUPANT_REFUSAL)
            assertNull("the refusal keeps its toast path, not the self clearing banner", vm.notice)
            assertFalse(wentThrough(OCCUPANT_REFUSAL))
        }
    }

    @Test fun nearMissTextsAreNotRunNotes() {
        val near = listOf(
            "Command sent to Claude. Check the chat for the result. It may have failed.",
            "Not sent. Command sent to Claude. Check the chat for the result.",
            "Running in Command tab w1:t2. It did not open.",
            "It is Running in Command tab w1:t2.",
            "Claude ran the command yesterday.",
            "Could not send. Claude ran the command: no",
            "Claude ran the command",
            ASK_LOCKED,
        )
        for (said in near) assertFalse("$said must keep the banner", wentThrough(said))
        for (said in listOf(commandSent, runningInTab, ranTheCommand, "Claude ran the command.")) {
            assertTrue("$said is a run note", wentThrough(said))
        }
    }
}
