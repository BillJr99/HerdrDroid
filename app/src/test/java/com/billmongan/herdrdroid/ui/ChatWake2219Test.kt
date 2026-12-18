package com.billmongan.herdrdroid.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionConfirm
import com.billmongan.herdrdroid.herdr.QuestionRead
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * 2.2.19: an idle pane whose agent has a log is read every 2 s, so a question could take 2,440 ms to show. The log and
 * the status are streamed anyway: a change in them ends the wait early. Run on Robolectric's own clock.
 */
@RunWith(AndroidJUnit4::class)
class ChatWake2219Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val settled = Prompt("Which region should get the patch?", listOf(Choice("us-east", "1", false), Choice("us-west", "2", false)))
    private var signs by mutableStateOf("before")

    /** The screen loop from [phase] ms before the dialog appears; its card's time after the dialog settles. */
    private fun cardMs(phase: Long, complete: Boolean, wakeAfter: Long?): Long {
        signs = "before"
        val cadence = ChatCadence()
        val confirm = QuestionConfirm()
        val appears = SystemClock.uptimeMillis() + phase
        val settles = appears + 300L
        var card = -1L
        val scope = CoroutineScope(Dispatchers.Main)
        if (wakeAfter != null) Handler(Looper.getMainLooper()).postDelayed({ signs = "entry"; Snapshot.sendApplyNotifications() }, phase + wakeAfter)
        scope.launch {
            while (card < 0) {
                val seen = signs
                val now = SystemClock.uptimeMillis()
                val v = confirm.decide("s|p", when {
                    now < appears -> null
                    now < settles -> QuestionRead(settled.copy(question = "partial $now"), topped = false, complete = false)
                    else -> QuestionRead(settled, topped = true, complete = complete)
                })
                if (v.shows == CardShows.CARD) { card = now - settles; break }
                cadence.pause(cadence.gapMs(Status.IDLE, false, false, true, v.shows == CardShows.READING), seen) { signs }
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(12))
        scope.cancel()
        assertTrue("never confirmed", card >= 0)
        return card
    }

    @Test fun aLogEntryOrStatusChangeBringsAnIdlePanesCardInAboutASecond() {
        val rows = mutableListOf<String>()
        for (complete in listOf(true, false)) {
            val before = (0L until 2_000L step 50).maxOf { cardMs(it, complete, null) }
            // The stream brings the entry up to about a third of a second after the agent writes it.
            val after = listOf(0L, 150L, 350L).maxOf { wake -> (0L until 2_000L step 50).maxOf { cardMs(it, complete, wake) } }
            rows += "${if (complete) "footer" else "no footer"}: worst $before -> $after ms"
            assertTrue(rows.last(), after <= if (complete) 1_000L else 1_500L)
        }
        println("2.2.19 idle pane with a log: " + rows.joinToString("; "))
    }

    /** No change, no extra reads: the pane's read count is the 2 s gap's, as before. */
    @Test fun anIdlePaneWithNoChangeIsReadNoMoreOften() {
        signs = "before"
        val cadence = ChatCadence()
        var reads = 0
        val scope = CoroutineScope(Dispatchers.Main)
        scope.launch { while (true) { val seen = signs; reads++; cadence.pause(cadence.gapMs(Status.IDLE, false, false, true, false), seen) { signs } } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(59_900))
        assertEquals(30, reads)
        // One change costs at most three early reads.
        signs = "entry"
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        scope.cancel()
        assertTrue("$reads reads", reads in 60..63)
    }
}
