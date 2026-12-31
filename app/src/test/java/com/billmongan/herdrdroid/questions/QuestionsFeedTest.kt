package com.billmongan.herdrdroid.questions

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.8: the Questions view's live feed (its entries are Compose state, so Robolectric). */
@RunWith(AndroidJUnit4::class)
class QuestionsFeedTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private var now = 1_000_000L
    private val READ_TIMEOUT = 777L

    private fun pane(id: String) = Pane(id, "tab-$id", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = id, terminalId = "t-$id")
    private fun src(server: String, id: String) = QuestionSource(server, server, server == "open", pane(id))
    private fun prompt(q: String, vararg options: String) = Prompt(q, options.mapIndexed { i, o -> Choice(o, "${i + 1}", false) })

    @Test fun openingReturningAndReconnectingCheckTheKeptQuestionInOneRound() = runBlocking {
        var source = src("open", "p1").copy(connection = Any())
        val kept = QuestionRead(prompt("Continue?", "Yes"), Any())
        var live = kept
        var reads = 0
        val feed = QuestionsFeed(this, { listOf(source) }, { reads++; live }, { false }, cached = { kept }) { now }
        try {
            feed.show()
            feed.refreshAfter()
            assertEquals(1, reads)
            assertEquals(EntryState.READY, feed.entries.single().state)
            feed.hide()
            feed.show()
            feed.refreshAfter()
            assertEquals(2, reads)
            source = source.copy(connection = Any())
            live = QuestionRead(null, null)
            feed.refreshAfter()
            assertEquals(3, reads)
            assertEquals(EntryState.ANSWERED, feed.entries.single().state)
        } finally {
            feed.hide()
        }
    }

    @Test fun aPaneThatStartedWorkingIsCheckedEvenIfItsLastReadWasJustNow() = runBlocking {
        var source = src("open", "p1").copy(connection = Any())
        val feed = QuestionsFeed(this, { listOf(source) }, {
            QuestionRead(if (it.candidate) null else prompt("Continue?", "Yes"), Any())
        }, { false }) { now }
        feed.refreshNow()
        source = source.copy(pane = source.pane.copy(status = Status.WORKING), candidate = true)
        feed.refreshNow()
        assertEquals(EntryState.ANSWERED, feed.entries.single().state)
    }

    @Test fun theTapThatFindsAnAnsweredQuestionRetiresOnlyThatGeneration() = runBlocking {
        val source = src("open", "p1")
        val first = prompt("Continue?", "Yes")
        var live = first
        val feed = QuestionsFeed(this, { listOf(source) }, { QuestionRead(live, Any()) }, { false }) { now }
        feed.refreshNow()
        val old = feed.entries.single()
        val lateRead = feed.aggregator.beginRead(source.key)
        feed.answered(old.key, old.generation)
        assertEquals(EntryState.ANSWERED, feed.entries.single().state)
        feed.aggregator.applyRead(source, QuestionRead(first, Any()), lateRead)
        assertEquals(EntryState.ANSWERED, feed.aggregator.entry(source.key)?.state)
        now += QuestionsAggregator.ANSWERED_SHOW_MS
        feed.refreshNow()
        live = prompt("Which one?", "Red", "Blue")
        feed.refreshNow()
        feed.answered(old.key, old.generation)
        assertEquals(live, feed.entries.single().prompt)
        assertEquals(EntryState.READY, feed.entries.single().state)
    }

    @Test fun reopeningWaitsForTheCancelledReadBeforeRefreshing() = runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val reopened = kotlinx.coroutines.CompletableDeferred<Unit>()
        var attempts = 0
        val feed = QuestionsFeed(this, { listOf(src("open", "p1")) }, {
            if (++attempts == 1) {
                started.complete(Unit)
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
            } else {
                reopened.complete(Unit)
            }
            QuestionRead(prompt("Continue?", "Yes"), Any())
        }, { false }) { now }
        try {
            feed.show()
            started.await()
            feed.hide()
            feed.show()
            kotlinx.coroutines.yield()
            release.complete(Unit)
            kotlinx.coroutines.withTimeout(1_000) { reopened.await() }
        } finally {
            release.complete(Unit)
            feed.hide()
        }
    }

    /** 2.3.0: a look for the review step must not be spent while a slow server's round is still running. */
    @Test fun aRefreshThatNeedsItsOwnRoundWaitsForTheOneThatRuns() = runBlocking {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val question = src("open", "p1")
        var reads = 0
        val feed = QuestionsFeed(this, { listOf(question) }, {
            if (++reads == 1) release.await()
            QuestionRead(prompt("Read $reads", "Yes"), Any())
        }, { false }) { now }
        val slow = launch { feed.refreshNow() }
        while (reads == 0) kotlinx.coroutines.yield()
        val looks = launch { feed.refreshAfter(); feed.reread(question.key); feed.refreshAfter() }
        repeat(20) { kotlinx.coroutines.yield() }
        assertFalse("it waits", looks.isCompleted)
        release.complete(Unit)
        kotlinx.coroutines.withTimeout(5_000) { looks.join(); slow.join() }
        assertEquals("Read 2", feed.entries.single().prompt?.question)
    }

    @Test fun theFeedHoldsAnEntryWhileItsAnswerIsInFlight() = runBlocking {
        val p1 = src("open", "p1")
        var listed = listOf(p1)
        var inFlight = false
        var reads = 0
        var question = "Run it?"
        val feed = QuestionsFeed(this, { listed }, { reads++; QuestionRead(prompt(question, "Yes", "No"), "target") }, { inFlight }) { now }
        feed.refreshNow()
        assertEquals(1, reads)
        assertEquals(EntryState.READY, feed.entries.single().state)
        assertEquals("target", feed.entries.single().target)
        // The tap is in flight; a refresh lands with the pane gone and a different screen.
        inFlight = true
        listed = emptyList()
        question = "Other?"
        now += 10_000
        feed.refreshNow()
        assertEquals(1, reads)
        assertEquals(EntryState.READY, feed.entries.single().state)
        assertEquals("Run it?", feed.entries.single().prompt?.question)
        // The answer went: the entry says so, then goes.
        inFlight = false
        feed.refreshNow()
        assertEquals(EntryState.ANSWERED, feed.entries.single().state)
        now += QuestionsAggregator.ANSWERED_SHOW_MS
        feed.refreshNow()
        assertTrue(feed.entries.isEmpty())
    }

    @Test fun theFeedHoldsWhatTheScreenHoldsAndReadsANewPaneAtOnce() = runBlocking {
        val p1 = src("open", "p1")
        val p2 = src("other", "p2")
        var listed = listOf(p1)
        val read = mutableListOf<String>()
        val feed = QuestionsFeed(this, { listed }, { read += it.key; QuestionRead(prompt("Q ${it.key}", "Yes"), null) }, { false }) { now }
        feed.refreshNow()
        feed.holdPress(p1.key)
        listed = listOf(p1, p2)
        now += 10_000
        feed.refreshNow()
        assertEquals(listOf("open|p1", "other|p2"), read)
        assertEquals(listOf("open|p1", "other|p2"), feed.entries.map { it.key })
        feed.releasePress(p1.key)
        feed.refreshNow()
        assertEquals(listOf("open|p1", "other|p2", "open|p1"), read)
        assertFalse(feed.visible)
    }

    @Test fun repeatedRefreshesWhileARoundRunsAddOneRoundAndNoExtraReads() = runBlocking {
        val p1 = src("open", "p1")
        val p2 = src("open", "p2")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var reads = 0
        var inRead = 0
        var maxInRead = 0
        var sourcesAsked = 0
        val feed = QuestionsFeed(this, { sourcesAsked++; listOf(p1, p2) }, {
            reads++; inRead++; maxInRead = maxOf(maxInRead, inRead)
            gate.await()
            inRead--
            QuestionRead(prompt("Q ${it.key}", "Yes"), null)
        }, { false }) { now }
        val first = launch { feed.refreshNow() }
        while (reads < 2) kotlinx.coroutines.yield()
        // Ten taps while the first round's reads are still out: none starts a round beside it.
        val taps = (1..10).map { launch { feed.refreshNow() } }
        taps.forEach { it.join() }
        assertEquals("only the first round's reads", 2, reads)
        gate.complete(Unit)
        first.join()
        assertEquals("the panes just read are not read again", 2, reads)
        assertEquals(2, maxInRead)
        // The first round (once, then once per read as it lands) and one more round with nothing due: never one per tap.
        assertEquals(4, sourcesAsked)
        assertEquals(listOf(EntryState.READY, EntryState.READY), feed.entries.map { it.state })
    }

    @Test fun aPressAndATypedAnswerHoldApartAndHidingClearsBoth() = runBlocking {
        val p1 = src("open", "p1")
        var listed = listOf(p1)
        val feed = QuestionsFeed(this, { listed }, { QuestionRead(prompt("Q", "Yes"), null) }, { false }) { now }
        feed.refreshNow()
        feed.holdTyping(p1.key)
        feed.holdPress(p1.key)
        feed.releasePress(p1.key)
        listed = emptyList()
        feed.refreshNow()
        assertEquals("the typed answer still holds it", EntryState.READY, feed.entries.single().state)
        // The view is hidden with the box open (its dispose never ran): nothing is held or kept.
        feed.hide()
        assertTrue(feed.entries.isEmpty())
        assertFalse(feed.isHeldByUi(p1.key))
        listed = listOf(p1)
        feed.refreshNow()
        assertEquals(EntryState.READY, feed.entries.single().state)
        feed.releaseTyping(p1.key)
        listed = emptyList()
        feed.refreshNow()
        assertEquals(EntryState.ANSWERED, feed.entries.single().state)
    }

    @Test fun aSlowServerDoesNotHoldBackAnotherServersQuestion() = runBlocking {
        val fast = src("open", "fast")
        val slow = src("slow", "s1")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val feed = QuestionsFeed(this, { listOf(fast, slow) }, {
            if (it.key == slow.key) gate.await()
            QuestionRead(prompt("Q ${it.key}", "Yes"), null)
        }, { false }, readTimeoutMs = 60_000) { now }
        val round = launch { feed.refreshNow() }
        while (feed.entries.none { it.key == fast.key && it.state == EntryState.READY }) kotlinx.coroutines.yield()
        assertEquals("the fast one shows while the slow one is still out", EntryState.READING, feed.entries.single { it.key == slow.key }.state)
        gate.complete(Unit)
        round.join()
        assertTrue(feed.entries.all { it.state == EntryState.READY })
    }

    @Test fun aReadThatHangsCountsAsFailedAfterItsTime() = runBlocking {
        val s1 = src("open", "p1")
        val feed = QuestionsFeed(this, { listOf(s1) }, { kotlinx.coroutines.awaitCancellation() }, { false }, readTimeoutMs = 50) { now }
        feed.refreshNow()
        assertEquals(EntryState.UNREAD, feed.entries.single().state)
    }

    /**
     * Runs everything inline and records each timeout the feed's loop asks for instead of waiting it out, so a test reads
     * the fallback wait without sleeping in real time.
     */
    @OptIn(InternalCoroutinesApi::class)
    private class WaitRecorder : CoroutineDispatcher(), Delay {
        val waits = mutableListOf<Long>()
        override fun isDispatchNeeded(context: CoroutineContext) = false
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) { waits += timeMillis }
        override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
            waits += timeMillis
            return DisposableHandle { }
        }
    }

    @Test fun aThrowingReadShowsTheFailureThenReadsAgainAndTheFeedStaysAlive() = runBlocking {
        val s1 = src("open", "p1")
        var attempts = 0
        val feed = QuestionsFeed(this, { listOf(s1) }, {
            if (++attempts == 1) throw IllegalStateException("read blew up")
            QuestionRead(prompt("Continue?", "Yes", "No"), "target")
        }, { false }) { now }
        val first = runCatching { feed.refreshNow() }
        assertTrue("a read that throws must not break the round: ${first.exceptionOrNull()}", first.isSuccess)
        assertEquals(1, attempts)
        assertEquals(EntryState.UNREAD, feed.entries.single().state)
        assertEquals(QuestionsAggregator.READ_FAILED_NOTE, feed.entries.single().note)
        // The failure is not final: once the usual wait passes, the pane is read again and its question shows.
        now += QuestionsFeed.REREAD_MS
        feed.refreshNow()
        assertEquals(2, attempts)
        assertEquals(EntryState.READY, feed.entries.single().state)
        assertEquals("Continue?", feed.entries.single().prompt?.question)
        assertNull(feed.entries.single().note)
    }

    @Test fun anAnsweredEntryShortensTheFallbackWait() {
        val recorder = WaitRecorder()
        val scope = CoroutineScope(recorder + SupervisorJob())
        var listed = listOf(src("open", "p1"))
        val feed = QuestionsFeed(scope, { listed }, { QuestionRead(prompt("Run it?", "Yes"), null) }, { false }) { now }
        runBlocking { feed.refreshNow() }
        listed = emptyList()
        runBlocking { feed.refreshNow() }
        assertEquals(EntryState.ANSWERED, feed.entries.single().state)
        try {
            feed.show()
            assertEquals(QuestionsAggregator.ANSWERED_SHOW_MS, recorder.waits.first())
        } finally {
            feed.hide()
        }
    }

    @Test fun aListWithNothingAnsweredKeepsTheFullFallbackWait() {
        val recorder = WaitRecorder()
        val scope = CoroutineScope(recorder + SupervisorJob())
        val feed = QuestionsFeed(scope, { listOf(src("open", "p1")) }, { QuestionRead(prompt("Run it?", "Yes"), null) }, { false }, readTimeoutMs = READ_TIMEOUT) { now }
        try {
            feed.show()
            assertEquals(EntryState.READY, feed.entries.single().state)
            // The read's own time limit is also a timeout the loop asks for; the loop's wait is the other one.
            assertEquals(QuestionsFeed.POLL_MS, recorder.waits.first { it != READ_TIMEOUT })
        } finally {
            feed.hide()
        }
    }

    @Test fun theFeedPublishesOnlyWhenTheEntriesChange() = runBlocking {
        val s1 = src("open", "p1")
        var question = "Run it?"
        val calls = mutableListOf<Pair<List<QuestionEntry>, List<QuestionEntry>>>()
        val feed = QuestionsFeed(this, { listOf(s1) }, { QuestionRead(prompt(question, "Yes", "No"), "target") }, { false },
            onPublished = { before, after -> calls += before to after }) { now }
        feed.refreshNow()
        // The pane showing up, then its question read: two changes.
        assertEquals(2, calls.size)
        assertTrue(calls[0].first.isEmpty())
        assertEquals(EntryState.READING, calls[0].second.single().state)
        assertEquals(calls[0].second, calls[1].first)
        assertEquals(EntryState.READY, calls[1].second.single().state)
        assertEquals(feed.entries, calls[1].second)
        // Nothing changed: a round that reads nothing and shows the same list publishes nothing.
        feed.refreshNow()
        assertEquals("an unchanged list must not be published again", 2, calls.size)
        // A different question is.
        question = "Delete it?"
        now += QuestionsFeed.REREAD_MS
        feed.refreshNow()
        assertEquals(3, calls.size)
        assertEquals("Run it?", calls[2].first.single().prompt?.question)
        assertEquals("Delete it?", calls[2].second.single().prompt?.question)
    }

    /** hd-waiting-speed-1231: a screen the stream already confirmed fills the card in the same frame, with no SSH read. */
    @Test fun aConfirmedStreamedScreenFillsTheCardWithNoRead() = runBlocking {
        val s1 = src("open", "p1")
        var reads = 0
        val feed = QuestionsFeed(this, { listOf(s1) }, { reads++; QuestionRead(prompt("Live?", "Yes"), null) }, { false },
            targetFor = { "target" }) { now }
        try {
            feed.show()
            feed.streamed(s1.key, s1.pane, prompt("From the stream?", "Yes"))
            assertEquals(EntryState.READY, feed.entries.single().state)
            assertEquals("From the stream?", feed.entries.single().prompt?.question)
            assertEquals("target", feed.entries.single().target)
            assertEquals("a confirmed streamed screen needs no SSH read", 0, reads)
            assertTrue(feed.entries.single().readAt > 0L)
        } finally {
            feed.hide()
        }
    }

    /** hd-waiting-speed-1231: the token the stream takes is newer than a read already out, so that read cannot overwrite it. */
    @Test fun aStreamedCardSurvivesAnOlderReadLandingAfterIt() = runBlocking {
        val s1 = src("open", "p1")
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val feed = QuestionsFeed(this, { listOf(s1) }, {
            started.complete(Unit)
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
            QuestionRead(prompt("Stale?", "Yes"), "old-target")
        }, { false }) { now }
        try {
            feed.show()
            started.await()
            feed.streamed(s1.key, s1.pane, prompt("From the stream?", "Yes"))
            assertEquals("From the stream?", feed.entries.single().prompt?.question)
            release.complete(Unit)
            feed.refreshAfter()
            assertEquals("an older read must not overwrite a newer streamed card", "From the stream?",
                feed.entries.single().prompt?.question)
            assertEquals(EntryState.READY, feed.entries.single().state)
        } finally {
            release.complete(Unit)
            feed.hide()
        }
    }
}
