package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.questions.ASK_LOCKED
import com.billmongan.herdrdroid.ui.TEXT_QUESTION_NEW
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.3.24 (hd-run-note-dismiss-0101; the user: "the toast for when a command runs can be self dismissing rather than
 * requiring me to click dismiss"): a note that only says a command was sent, is running or finished well goes away
 * by itself after a few seconds, and longer with a screen reader. Dismiss still works before then. A note about a
 * failed, unsure or waiting command, a changed question, an approval or a command that did not run stays until it
 * is dismissed.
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

    @Test fun withAScreenReaderTheCommandNoteStaysLonger() = fixture {
        val am = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        shadowOf(am).setTouchExplorationEnabled(true)
        try {
            vm.flashNote(commandSent)
            pass(13_000)
            assertEquals("a spoken note is read before it goes", commandSent, vm.notice)
            pass(2_500)
            assertNull(vm.notice)
        } finally {
            shadowOf(am).setTouchExplorationEnabled(false)
        }
    }

    @Test fun aTapStillDismissesTheCommandNoteBeforeItsTime() = fixture {
        vm.flashNote(commandSent)
        assertNotNull(vm.notice)
        vm.notice = null
        pass(7_000)
        assertNull("a dismissed note does not come back", vm.notice)
    }

    @Test fun notesThatAreNotAboutARunNeverGoAwayByThemselves() = fixture {
        val stays = listOf(
            "Not run: it waited for over an hour. Tap Run to run it now.",
            "One command was not confirmed. Check the chat before you run it again.",
            "The command being sent may still run.",
            TEXT_QUESTION_NEW,
            ASK_LOCKED,
            "Not run: the app is locked."
        )
        for (said in stays) {
            vm.notice = null
            vm.flashNote(said)
            assertEquals(said, vm.notice)
            pass(12_000)
            assertEquals("$said must stay until it is dismissed", said, vm.notice)
        }
    }
}
