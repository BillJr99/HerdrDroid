package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 2.2.8: keeps the Questions view live while it is on screen. Each round takes the panes needing
 * you ([sources], from the lists the app already keeps: the open server's and the watcher's), reads
 * the ones due ([read], over each server's one shared connection, with the card's two-read
 * confirmation), and publishes [entries]. A round runs when [poke]d (a pane's state changed: the
 * screen pokes on every change of the lists, which the status push and the watcher keep current)
 * and every [POLL_MS] as the fallback. Nothing runs while the view is hidden ([hide]).
 */
class QuestionsFeed(
    private val scope: CoroutineScope,
    private val sources: () -> List<QuestionSource>,
    private val read: suspend (QuestionSource) -> QuestionRead?,
    /** An answer to this pane is being sent now (the per-pane card's own in-flight flag). */
    private val inFlight: (QuestionSource) -> Boolean,
    /** The most a single pane's read may take before it counts as failed (a slow server never holds the others). */
    private val readTimeoutMs: Long = READ_TIMEOUT_MS,
    private val onPublished: (List<QuestionEntry>, List<QuestionEntry>) -> Unit = { _, _ -> },
    /** 2.2.22: the card kept for a pane already confirmed in this visit, drawn without reading the pane again. */
    private val cached: (QuestionSource) -> QuestionRead? = { null },
    /** 2.2.22: forgets the kept card for a `server|pane` key when a fresh read is explicitly asked for. */
    private val dropCached: (String) -> Unit = {},
    /** hd-waiting-speed-1231: the answer target for a streamed screen's question, so it can show without the SSH read. */
    private val streamedTarget: (QuestionSource) -> Any? = { null },
    clock: () -> Long = System::currentTimeMillis,
) {
    private val clock = clock
    /** Monotonic across [hide] cycles so a new visit never reuses an earlier visit's generation ids. */
    private var nextGeneration = 0L

    /** The list's state; a new one each time the view is hidden, so nothing shown before (or its targets) outlives a visit. */
    var aggregator = QuestionsAggregator(clock, { ++nextGeneration }, emptyMap())
        private set

    var entries by mutableStateOf<List<QuestionEntry>>(emptyList())
        private set

    /** Entries the screen holds still, kept apart by why: a finger on it, and a typed answer open. */
    private val pressHolds = HashSet<String>()
    private val typingHolds = HashSet<String>()
    private var job: Job? = null
    private val checking = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    internal fun checking(key: String) = checking[key] == true
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val reads = Semaphore(MAX_PARALLEL_READS)

    /** Whether the view is on screen and the loop runs. */
    var visible = false
        private set

    fun show() {
        if (!visible) entries.forEach { aggregator.reread(it.key) }
        visible = true
        if (job?.isActive != true) job = scope.launch {
            // A previous visit can still be unwinding a cancelled read. This loop must
            // keep its own refresh rather than leave it with that cancelled visit.
            while (isActive && visible) {
                refreshRound(waitForRound = true)
                val wait = if (entries.any { it.state == EntryState.ANSWERED }) QuestionsAggregator.ANSWERED_SHOW_MS else POLL_MS
                withTimeoutOrNull(wait) { wake.receive() }
            }
        }
        poke()
    }

    /** Stops reading and forgets the list: its entries, their targets and every hold, while preserving question identities for unchanged cards on return. */
    fun hide(forget: Boolean = false) {
        visible = false
        job?.cancel()
        job = null
        checking.clear()
        pressHolds.clear()
        typingHolds.clear()
        val saved = if (forget) emptyMap() else aggregator.snapshotForRestore()
        aggregator = QuestionsAggregator(clock, { ++nextGeneration }, saved)
        entries = emptyList()
    }

    internal fun streamed(key: String, pane: Pane, prompt: Prompt) {
        if (!visible) return
        syncHolds()
        val old = aggregator.entry(key)
        if (old != null && old.state == EntryState.READY) {
            if (aggregator.changedOnScreen(key, pane, prompt)) {
                publish()
                poke()
            }
            return
        }
        // hd-waiting-speed-1231: the stream already proved the whole question (the caller only sends a
        // complete one). Show it now, with the target bound as a live read would, instead of waiting for the
        // SSH read and the 5 s reread. A half-read question never reaches here.
        if (old != null && old.state != EntryState.READING && old.state != EntryState.UNREAD) return
        if (key in pressHolds || key in typingHolds) return
        val src = sources().firstOrNull { it.key == key } ?: return
        if (old != null && !QuestionsAggregator.sameOccupant(old.source.pane, pane)) return
        aggregator.applyRead(src, QuestionRead(prompt, streamedTarget(src)))
        publish()
    }

    /** Something changed (a pane's state, an answer sent) or Refresh was tapped: a round now, through the loop's one conflated wake. */
    fun poke() { wake.trySend(Unit) }

    /** Marks [key] immediately due and wakes the feed (e.g. after an explicit tall-Ask scan). */
    fun reread(key: String) { dropCached(key); aggregator.reread(key); poke() }

    /** Keep the same question visible, but only a read started after this step can enable another answer. */
    internal fun afterStep(key: String, generation: Long) {
        val entry = aggregator.entry(key) ?: return
        if (entry.generation != generation || entry.state != EntryState.READY) return
        dropCached(key)
        aggregator.reread(key, disableAnswers = true)
        publish()
        poke()
    }

    /** A final check at the tap found the question closed. Supersede older reads without retiring its successor. */
    internal fun answered(key: String, generation: Long) {
        val entry = aggregator.entry(key) ?: return
        if (entry.generation != generation || entry.state != EntryState.READY) return
        syncHolds()
        aggregator.applyRead(entry.source, QuestionRead(null, null))
        publish()
    }

    /** Shows why an answer from the view wasn't sent on its entry; on the feed's own thread. */
    fun note(key: String, text: String) {
        scope.launch { aggregator.note(key, text); publish() }
    }

    /** Takes the note of an answer that was not sent off its entry. */
    fun clearNote(key: String) { aggregator.clearNote(key); publish() }

    /** A finger is on the entry (released in a finally when the press ends or is cancelled). */
    fun holdPress(key: String) { pressHolds += key; aggregator.hold(key) }

    fun releasePress(key: String) { if (pressHolds.remove(key)) poke() }

    /** Its typed-answer box is open (released when the box leaves the screen, however it goes). */
    fun holdTyping(key: String) { typingHolds += key; aggregator.hold(key) }

    fun releaseTyping(key: String) { if (typingHolds.remove(key)) poke() }

    internal fun isHeldByUi(key: String) = key in pressHolds || key in typingHolds

    /** One round at a time: a round asked for while one runs makes that one run once more, never a second beside it. */
    private val round = Mutex()
    @Volatile private var again = false

    /**
     * A round now, or (when one is running) once more right after it. Repeated asks while a round
     * runs add at most one more round, and its reads are only of panes due by then.
     */
    suspend fun refreshNow() = refreshRound(waitForRound = false)
    /** A whole round of its own: one that is running is waited for first. */
    suspend fun refreshAfter() = refreshRound(waitForRound = true)

    private suspend fun refreshRound(waitForRound: Boolean) {
        if (waitForRound) round.lock()
        else if (!round.tryLock()) { again = true; return }
        try {
            do { again = false; oneRound() } while (again)
        } finally {
            round.unlock()
        }
    }

    /** The list of panes needing you, then reads of the ones due. */
    private suspend fun oneRound() {
        syncHolds()
        aggregator.update(sources())
        val agg = aggregator
        val due = agg.due(REREAD_MS)
        // A kept card can be drawn immediately. Opening the list or regaining a link still needs a live check this round.
        if (visible) for (s in due) {
            if (agg.entry(s.key)?.state == EntryState.READING) cached(s)?.let { checking[s.key] = true; agg.applyRead(s, it) }
        }
        publish()
        if (due.isEmpty()) return
        coroutineScope {
            for (s in due) {
                val token = agg.beginRead(s.key)
                launch {
                    val r = reads.withPermit {
                        try {
                            // 2.2.22: a card kept for an entry that is still new is drawn from memory; an entry
                            // already shown is read live, so a newer question in the same pane replaces it.
                            val kept = if (!visible && agg.entry(s.key)?.state == EntryState.READING) cached(s) else null
                            kept ?: withTimeoutOrNull(readTimeoutMs) { read(s) }
                        } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
                    }
                    // Each read shows as soon as it is in, so one slow server never holds the others back.
                    if (agg !== aggregator) return@launch
                    syncHolds()
                    // The list as it is now: a pane that stopped needing you during the read is settled, not re-filled.
                    agg.update(sources())
                    agg.applyRead(s, r, token)
                    if (r != null) checking.remove(s.key)
                    if (agg.entry(s.key)?.state == EntryState.ANSWERED) dropCached(s.key)
                    publish()
                }
            }
        }
    }

    private fun syncHolds() {
        for (e in aggregator.all()) {
            if (isHeldByUi(e.key) || inFlight(e.source)) aggregator.hold(e.key) else aggregator.release(e.key)
        }
    }

    internal fun publish() {
        val next = aggregator.entries()
        val previous = entries
        if (next != previous) {
            // First the list, then who counts it: the tile and the notification were one step behind.
            entries = next
            onPublished(previous, next)
        }
    }

    companion object {
        /** The fallback round while the view is on screen. */
        const val POLL_MS = 3_000L
        /** A question already shown is read again after this long (a new question in the same dialog). */
        const val REREAD_MS = 5_000L
        /** Reads at once, over the shared connections. */
        const val MAX_PARALLEL_READS = 3
        /** A pane's read (its confirmation reads included) that takes longer than this counts as failed. */
        const val READ_TIMEOUT_MS = 15_000L
    }
}
