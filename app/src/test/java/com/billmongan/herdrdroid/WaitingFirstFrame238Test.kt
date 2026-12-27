package com.billmongan.herdrdroid

import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.questions.QuestionSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(AndroidJUnit4::class)
class WaitingFirstFrame238Test {
    @Test fun slowServerFirstFrame() {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val side = rig.a
            val pane = side.pane().copy(status = Status.NEEDS_YOU)
            rig.state("panes", listOf(pane))
            val prompt = Prompt("Choose the folder?", listOf(Choice("Here", "1", false)), claudeAsk = true)
            vm.cardCache.put(side.server.id, CachedCard(pane, prompt, "", SystemClock.elapsedRealtime()))
            val src = QuestionSource(side.server.id, side.server.label, true, pane, connection = side.connection)
            val feed = vm.questionsFeed
            val start = SystemClock.elapsedRealtime()
            // The first composition precedes the effect which starts the feed.
            val initial = vm.visibleInboxQuestions().singleOrNull { it.key == src.key }
            val at = SystemClock.elapsedRealtime() - start
            vm.viewModelScope.launch {
                feed.aggregator.update(listOf(src))
                feed.publish()
                delay(2500)
                feed.aggregator.applyRead(src, QuestionRead(prompt, Any()))
                feed.publish()
            }
            rig.idle()
            val loading = vm.visibleInboxQuestions().singleOrNull { it.key == src.key }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2500))
            val fresh = vm.visibleInboxQuestions().single { it.key == src.key }
            assertEquals(EntryState.READY, fresh.state)
            assertEquals(prompt, fresh.prompt)
            assertEquals("initial=$at ms, loading=${loading?.prompt != null}, live=${SystemClock.elapsedRealtime() - start} ms", prompt, initial?.prompt)
            assertEquals(EntryState.READING, initial?.state)
            assertNull(initial?.target)
            assertEquals(prompt, loading?.prompt)
            assertNull(loading?.target)
            assertEquals(0L, at)
        } finally { rig.close() }
    }
}
