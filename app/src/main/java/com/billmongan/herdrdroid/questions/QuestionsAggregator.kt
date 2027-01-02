package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.sameOmpBox
import com.billmongan.herdrdroid.herdr.keepOmpCommand

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status

/*
 * 2.2.8 (the user, 2026-11-24: "in the left menu that lists the agents in chat mode, another menu item
 * at the bottom called Questions ... it shows me all the open question cards in a compact view from
 * all the agents it can see, with the appropriate buttons, so I can resolve all the permissions and
 * see what's being asked and what the choices are"; and "have the Questions view auto-refresh so as
 * new questions come along they appear, and as questions get answered they disappear").
 *
 * The list's state, with no Android or SSH in it, so it can be tested on its own. Every pane the app
 * shows as needing you is a [QuestionSource]; each becomes one [QuestionEntry]. Its question comes
 * from a confirmed read of the pane's screen ([applyRead]), the same two-read confirmation the open
 * pane's card uses. The list stays still under the finger: an entry that is [hold]ing (a button
 * pressed, an answer in flight, a typed answer being written) is never re-read, reordered or
 * removed; an entry whose pane no longer needs you shows "Answered" for [ANSWERED_SHOW_MS] first.
 */

/** A pane the app shows as needing you, on the open server ([current]) or one the app watches. */
data class QuestionSource(
    val serverId: String,
    val serverLabel: String,
    val current: Boolean,
    val pane: Pane,
    /**
     * A pane herdr doesn't call blocked, but whose agent can wait on an approval while herdr says
     * it works (Oh My Pi's "Allow tool", pi's Ask dialog): read like the others, and listed only
     * once a read confirms a question on its screen.
     */
    val candidate: Boolean = false,
    /** Connection identity for a locally answerable source, or null while disconnected or remote. */
    val connection: Any? = null,
) {
    val key: String get() = "$serverId|${pane.id}"
}

enum class EntryState {
    /** Not read yet, or being read: the question shows once two reads agree. */
    READING,
    /** Optional feedback. Keep polling so the next question can replace it. */
    FEEDBACK,
    /** A confirmed question with its answers. */
    READY,
    /** The pane needs you, but its screen showed no question the app could read. */
    UNREAD,
    /** The pane no longer needs you, or its dialog closed: shown briefly, then removed. */
    ANSWERED,
}

/** One open question. [target] is what an answer is sent through (the open server's card target), or null. */
data class QuestionEntry(
    val source: QuestionSource,
    val state: EntryState,
    /** When this question was first seen waiting (milliseconds). */
    val since: Long,
    val prompt: Prompt? = null,
    val target: Any? = null,
    val readAt: Long = 0L,
    val answeredAt: Long = 0L,
    /** Why the last answer from the view wasn't sent, or what changed in the pane; shown on the entry. */
    val note: String? = null,
    /** Monotonic per-instance id assigned by [QuestionsAggregator]; preserved across highlight moves, bumped on a new question. */
    val generation: Long = 0L,
) {
    val key: String get() = source.key
}

/**
 * One read of a pane for the list: the confirmed card (null when the screen confirmed none) and the
 * target bound before the read. [unreadable]: why the app can't read this pane at all (its herdr,
 * a pane scrolled back, no agent identity); [timedOut]: the dialog kept changing and never read the
 * same twice. Neither of those says the question is gone.
 */
data class QuestionRead(val prompt: Prompt?, val target: Any?, val unreadable: String? = null, val timedOut: Boolean = false, val feedbackOnly: Boolean = false)

/** hd-waiting-speed-1231: how long one question took to become readable, kept for Diagnostics (never its words). */
data class QuestionStage(val paneId: String, val readyMs: Long, val viaStream: Boolean)

/** Saved question identity across a Questions-view hide/show cycle (no target or UI hold retained). */
internal data class SavedQuestion(
    val pane: Pane,
    val prompt: Prompt,
    val generation: Long,
    val since: Long,
)

class QuestionsAggregator internal constructor(
    private val clock: () -> Long,
    private val nextGen: () -> Long,
    restored: Map<String, SavedQuestion>,
) {
    constructor(clock: () -> Long = System::currentTimeMillis) : this(
        clock = clock,
        nextGen = localGenerationCounter(),
        restored = emptyMap(),
    )

    private val byKey = LinkedHashMap<String, QuestionEntry>()
    private val held = HashSet<String>()
    /** Per pane: the last read handed out ([beginRead]) and the newest one applied, so a slower older read never overwrites a newer one. */
    private val issued = HashMap<String, Long>()
    private val applied = HashMap<String, Long>()
    /** Last confirmed prompt per pane across a rebind, so a different question gets a fresh generation and wait. */
    private val lastPrompt = HashMap<String, Prompt>()
    /** Pending identities carried across a feed hide/show until the pane is re-read or confirmed gone. */
    private val restored = HashMap<String, SavedQuestion>(restored)
    /** Keys whose confirmed question vanished on an empty read while the pane stayed listed (next question gets a fresh wait). */
    private val retiredAfterEmpty = HashSet<String>()
    private var updated = false
    /** hd-waiting-speed-1231: when the current wait for a key began, so a second question in one pane still measures real latency. */
    private val stageStart = HashMap<String, Long>()
    /** hd-waiting-speed-1231: recent stage results, oldest first, most recent [STAGE_KEEP] kept. */
    private val stageRing = ArrayDeque<QuestionStage>()

    /** A token for a read of [key] about to start; reads are applied only newest-first ([applyRead]). */
    fun beginRead(key: String): Long = ((issued[key] ?: 0L) + 1).also { issued[key] = it }

    /** Whether the list shows [e]: a candidate pane only once it showed a question. */
    private fun shown(e: QuestionEntry): Boolean {
        if (e.state == EntryState.READY || e.state == EntryState.ANSWERED) return true
        if (e.source.candidate) return false
        // Muse can briefly report blocked between tool calls. Keep reading, but only show
        // an unconfirmed wait after the same grace period as an unreadable dialog.
        return !e.source.pane.agent.equals("muse", true) || clock() - e.since >= SETTLE_MS
    }

    /** Entries grouped by server (the open one first, then by name), oldest waiting first in each. */
    fun entries(): List<QuestionEntry> = byKey.values.filter(::shown).sortedWith(
        compareBy<QuestionEntry>({ !it.source.current }, { it.source.serverLabel.lowercase() }, { it.source.serverId },
            { it.since }, { it.source.pane.id }),
    )

    /** How many questions are still open (an entry showing "Answered" doesn't count). */
    fun openCount(): Int = byKey.values.count { shown(it) && it.state != EntryState.ANSWERED && it.state != EntryState.FEEDBACK }

    /**
     * The approvals inbox: every READY question on every server, oldest waiting first. The Questions
     * screen shows all visible rows in this same oldest-first order via [inboxOrdered]; `entries()`
     * still groups them by server for the per-server views.
     */
    fun inboxEntries(): List<QuestionEntry> = inboxOrdered(byKey.values.filter { shown(it) && it.state == EntryState.READY })

    fun entry(key: String): QuestionEntry? = byKey[key]

    /** Every entry, those the list doesn't show yet included (candidates still being read). */
    fun all(): List<QuestionEntry> = byKey.values.toList()

    /** Active `(key, generation)` ids, including pending restored identities awaiting their first read. */
    fun liveQuestionIds(): Set<Pair<String, Long>> = buildSet {
        for (e in byKey.values) add(e.key to e.generation)
        for ((key, saved) in restored) add(key to saved.generation)
    }

    /** Lightweight snapshot of confirmed question identities (no targets or holds) to carry across [QuestionsFeed.hide]. */
    internal fun snapshotForRestore(): Map<String, SavedQuestion> {
        if (!updated) return restored.toMap()
        val out = HashMap<String, SavedQuestion>()
        for (e in byKey.values) {
            when {
                e.state == EntryState.READY && e.prompt != null ->
                    out[e.key] = SavedQuestion(e.source.pane, e.prompt, e.generation, e.since)
                e.state == EntryState.READING || e.state == EntryState.UNREAD -> {
                    val pending = lastPrompt[e.key]?.let { SavedQuestion(e.source.pane, it, e.generation, e.since) }
                        ?: restored[e.key]
                    if (pending != null) out[e.key] = pending
                }
            }
        }
        return out
    }

    /** A return visit may show the words while the first live read checks the target. */
    internal fun previous(source: QuestionSource): Prompt? = restored[source.key]?.takeIf {
        source.pane.status == com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU &&
            sameOccupant(it.pane, source.pane) && it.pane.stateChangeSeq == source.pane.stateChangeSeq
    }?.prompt

    fun isHeld(key: String): Boolean = key in held

    /** hd-waiting-speed-1231: makes a listed pane's entry exist, so a streamed confirmation can fill it before the first round. */
    fun ensure(source: QuestionSource) {
        if (byKey.containsKey(source.key) || source.key in held) return
        val now = clock()
        byKey[source.key] = QuestionEntry(source, EntryState.READING, since = now, generation = nextGen())
        stageStart[source.key] = now
    }

    /** Holds an entry still: no re-read, reorder or removal until [release]. */
    fun hold(key: String) { held += key }

    fun release(key: String) { held -= key }

    /** Shows [text] on the entry (why an answer wasn't sent); a new question in it clears it. */
    fun note(key: String, text: String) { byKey[key]?.let { byKey[key] = it.copy(note = text) } }

    fun clearNote(key: String) { byKey[key]?.let { byKey[key] = it.copy(note = null) } }

    /** Marks [key] due for an immediate re-read on the next round without dropping its wait time. */
    fun reread(key: String, disableAnswers: Boolean = false) {
        val entry = byKey[key] ?: return
        // A picker can open before the read of its collapsed indicator returns.
        // That older result must not clear this request for a fresh viewport.
        applied[key] = issued[key] ?: 0L
        stageStart[key] = clock()
        byKey[key] = entry.copy(readAt = 0L, target = if (disableAnswers) null else entry.target)
    }

    /** The stream can retire obsolete buttons, but never authorize new ones. */
    internal fun changedOnScreen(key: String, pane: Pane, prompt: Prompt): Boolean {
        val old = byKey[key] ?: return false
        if (key in held || old.state != EntryState.READY || !sameOccupant(old.source.pane, pane) ||
            sameQuestion(old.prompt, prompt)) return false
        reread(key)
        stageStart[key] = clock()
        byKey[key] = old.copy(state = EntryState.READING, readAt = 0L, prompt = null, target = null, note = null)
        return true
    }

    /** Test seam: backdate [key]'s wait, so a timed-default test can make it due. */
    fun backdateForTest(key: String, since: Long) { byKey[key]?.let { byKey[key] = it.copy(since = since) } }

    /**
     * The panes needing you now. A new one is added as READING; one whose pane changed occupant
     * (another agent or session in the same pane) starts again; one no longer listed shows
     * "Answered", then goes after [ANSWERED_SHOW_MS]. Held entries are left exactly as they are.
     */
    fun update(sources: List<QuestionSource>) {
        updated = true
        val now = clock()
        val listed = sources.associateBy { it.key }
        restored.entries.removeAll { (key, saved) ->
            val src = listed[key]
            src == null || !sameOccupant(saved.pane, src.pane)
        }
        for ((key, src) in listed) {
            if (key in held) continue
            val old = byKey[key]
            val next = when {
                old == null -> QuestionEntry(src, EntryState.READING, since = now, generation = nextGen())
                !sameOccupant(old.source.pane, src.pane) -> {
                    lastPrompt.remove(key)
                    retiredAfterEmpty.remove(key)
                    QuestionEntry(src, EntryState.READING, since = now, note = OCCUPANT_NOTE, generation = nextGen())
                }
                // Its dialog closed while herdr still says it needs you: "Answered" shows its full
                // time; once it has gone, a pane still needing you is read again as a new entry.
                old.state == EntryState.ANSWERED -> old
                // The link dropped on a confirmed question: its answers stay for when it is back, with the
                // offline promise, instead of degrading to unread and hiding the wait. A reconnect still
                // reads it afresh, and another occupant still starts it again.
                old.state == EntryState.READY && old.prompt != null && old.source.connection != null && src.connection == null ->
                    // The target was bound to the dead connection: without clearing it the offline promise never shows.
                    old.copy(source = src, target = null)
                // A reconnect invalidates the target, not a queued question from this same occupant.
                (old.source.connection !== src.connection || old.source.current != src.current ||
                    old.source.pane.status != src.pane.status) && old.state == EntryState.READY &&
                    old.prompt?.codexQuestion == true && (old.prompt.codexQueued || old.prompt.terminalReview) ->
                    old.copy(source = src, target = null, readAt = 0L,
                        prompt = if (old.prompt.terminalReview) old.prompt
                            else com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.preview(old.prompt))
                old.source.connection !== src.connection || old.source.current != src.current ||
                    (old.source.candidate && !src.candidate && old.state == EntryState.UNREAD) -> {
                    if (old.state == EntryState.READY && old.prompt != null) lastPrompt[key] = old.prompt
                    QuestionEntry(src, EntryState.READING, since = old.since, generation = old.generation)
                }
                // A working agent can still have a question. Verify the change without hiding the buttons.
                old.source.candidate != src.candidate || old.source.pane.status != src.pane.status ->
                    old.copy(source = src, readAt = 0L)
                // A target bound to a dead connection sends nothing: forget it with the link, a fresh read binds again.
                // Only on a genuine death (it had one): without a link on either side the target stays, so an
                // unchanged refresh still publishes nothing.
                else -> old.copy(source = src, target = if (old.source.connection != null && src.connection == null) null else old.target)
            }
            // hd-waiting-speed-1231: a round that finds the same question still reading keeps the wait it
            // began with; only a fresh wait (a new entry, or a return to reading) starts the clock. reread
            // and changedOnScreen reset it themselves.
            if (next.state == EntryState.READING && (old == null || old.state != EntryState.READING)) {
                stageStart[key] = now
            }
            byKey[key] = next
        }
        val gone = byKey.keys.filter { it !in listed && it !in held }
        for (key in gone) settle(key, now)
        prune(now)
    }

    /**
     * A confirmed read of [source]'s pane, started with [token] from [beginRead]. Ignored when a
     * newer read of the pane was already taken, when the entry is held, gone, or now belongs to
     * another occupant (a read that started before the change). A different question than before
     * starts its own wait time. No question on a pane that showed one means its dialog closed.
     */
    fun applyRead(source: QuestionSource, read: QuestionRead?, token: Long = beginRead(source.key), viaStream: Boolean = false) {
        val key = source.key
        // An older read finishing after a newer one was applied (or dropped) is superseded.
        if (token <= (applied[key] ?: 0L)) return
        applied[key] = token
        if (key in held) return
        val old = byKey[key] ?: return
        if (old.state == EntryState.ANSWERED || !sameOccupant(old.source.pane, source.pane) ||
            old.source.connection !== source.connection || old.source.current != source.current ||
            (source.candidate && !old.source.candidate && read?.prompt == null)) return
        val now = clock()
        byKey[key] = when {
            // The read itself failed: keep a question shown, try again next time; a pane never read says so.
            read == null -> if (old.state == EntryState.READING) old.copy(state = EntryState.UNREAD, readAt = now, note = READ_FAILED_NOTE)
                else if (old.state == EntryState.READY) old
                else old.copy(readAt = now)
            // The app can't read this pane at all: say why, with Open pane; read again after the usual wait.
            // A scrolled viewport cannot prove a queued question was answered.
            read.unreadable != null && old.state == EntryState.READY && old.prompt?.codexQuestion == true &&
                (old.prompt.codexQueued || old.prompt.terminalReview) ->
                old.copy(prompt = if (old.prompt.terminalReview) old.prompt
                    else com.billmongan.herdrdroid.herdr.CodexQueuedQuestion.preview(old.prompt),
                    target = null, readAt = now)
            read.unreadable != null -> old.copy(state = EntryState.UNREAD, readAt = now, target = null, prompt = null, note = read.unreadable)
            // The dialog never read the same twice: not a sign it's gone. A question shown stays; one never
            // shown says it kept changing, with Open pane; either is read again after the usual wait.
            // 2.3.6: a pane that stopped blocking cannot still be asking; a screen that keeps
            // changing is no reason to hold its old question. A candidate (an omp/pi/agy dialog while it works)
            // still waits for its second read.
            read.timedOut -> when {
                old.state == EntryState.READY && source.pane.status != Status.NEEDS_YOU && !source.candidate ->
                    old.copy(state = EntryState.ANSWERED, answeredAt = now, target = null, readAt = now)
                old.state == EntryState.READY -> old.copy(readAt = now)
                else -> old.copy(state = EntryState.UNREAD, readAt = now, target = null, prompt = null, note = KEPT_CHANGING_NOTE)
            }
            read.prompt == null -> {
                val hadRestored = restored.remove(key) != null
                val hadLast = lastPrompt.remove(key) != null
                val hadConfirmed = hadRestored || hadLast
                if (read.feedbackOnly) {
                    if (hadConfirmed) retiredAfterEmpty += key
                    old.copy(state = EntryState.FEEDBACK, prompt = null, target = null, note = null, readAt = now)
                } else if (old.state == EntryState.READY) {
                    retiredAfterEmpty.remove(key)
                    old.copy(state = EntryState.ANSWERED, answeredAt = now, target = null, readAt = now)
                } else if (old.state == EntryState.READING && !old.source.candidate && !hadConfirmed && now - old.since < SETTLE_MS) {
                    // 2.2.33: an agent can say it waits for a moment and then work on. Only a wait that lasts is called unreadable.
                    old.copy(readAt = now)
                } else if (hadConfirmed) {
                    retiredAfterEmpty += key
                    old.copy(state = EntryState.UNREAD, since = now, readAt = now, target = null, generation = nextGen())
                } else {
                    old.copy(state = EntryState.UNREAD, readAt = now, target = null)
                }
            }
            else -> {
                val saved = restored.remove(key)
                val wasRetired = retiredAfterEmpty.remove(key)
                val previous = if (old.state == EntryState.READY) old.prompt else lastPrompt[key]
                val prompt = read.prompt.keepOmpCommand(previous ?: saved?.takeIf { sameOccupant(it.pane, old.source.pane) }?.prompt)
                if (!wasRetired && saved != null && sameOccupant(saved.pane, old.source.pane) && sameQuestion(saved.prompt, prompt)) {
                    lastPrompt[key] = prompt
                    old.copy(
                        state = EntryState.READY, since = saved.since, prompt = prompt, target = read.target,
                        readAt = now, generation = saved.generation,
                        note = old.note.takeUnless { old.state == EntryState.UNREAD },
                    )
                } else {
                    lastPrompt[key] = prompt
                    if (old.state == EntryState.FEEDBACK || wasRetired || (previous != null && !sameQuestion(previous, prompt))) {
                        val redraw = !wasRetired && previous != null && samePermission(previous, prompt)
                        QuestionEntry(old.source, EntryState.READY, since = if (redraw) old.since else now,
                            prompt = prompt, target = read.target, readAt = now, generation = nextGen())
                    } else {
                        old.copy(
                            state = EntryState.READY, prompt = prompt, target = read.target, readAt = now,
                            note = old.note.takeUnless { old.state == EntryState.UNREAD },
                        )
                    }
                }
            }
        }
        val result = byKey[key]
        if (result?.state == EntryState.READY && old.state != EntryState.READY) {
            recordStage(key, source.pane.id, now, viaStream, old.since)
        }
    }

    /** hd-waiting-speed-1231: records how long this pane's current question took to become readable. */
    private fun recordStage(key: String, paneId: String, now: Long, viaStream: Boolean, fallbackSince: Long) {
        val start = stageStart.remove(key) ?: fallbackSince
        stageRing.addLast(QuestionStage(paneId, (now - start).coerceAtLeast(0L), viaStream))
        while (stageRing.size > STAGE_KEEP) stageRing.removeFirst()
    }

    /** hd-waiting-speed-1231: recent question-read stage times, oldest first, for Diagnostics. */
    fun stages(): List<QuestionStage> = stageRing.toList()

    /** The entries due a read: not held, not answered, and not read in the last [rereadMs]. */
    fun due(rereadMs: Long): List<QuestionSource> {
        val now = clock()
        return byKey.values.filter { it.key !in held && it.state != EntryState.ANSWERED &&
            (it.readAt == 0L || now - it.readAt >= rereadMs) }
            .sortedWith(compareBy({ it.source.candidate }, { it.readAt != 0L }, { !it.source.current }, { it.since }))
            .map { it.source }
    }

    /** Removes "Answered" entries shown long enough; true when any went. */
    fun prune(now: Long = clock()): Boolean {
        val old = byKey.values.filter { it.state == EntryState.ANSWERED && it.key !in held && now - it.answeredAt >= ANSWERED_SHOW_MS }
        old.forEach { byKey.remove(it.key); lastPrompt.remove(it.key); restored.remove(it.key); retiredAfterEmpty.remove(it.key); stageStart.remove(it.key) }
        return old.isNotEmpty()
    }

    private fun settle(key: String, now: Long) {
        restored.remove(key)
        lastPrompt.remove(key)
        retiredAfterEmpty.remove(key)
        stageStart.remove(key)
        val old = byKey[key] ?: return
        if (old.state == EntryState.ANSWERED) return
        // Never read as a question (still reading, or unreadable): nothing to show as answered.
        if (old.state != EntryState.READY) { byKey.remove(key); return }
        byKey[key] = old.copy(state = EntryState.ANSWERED, answeredAt = now, target = null)
    }

    companion object {
        private fun localGenerationCounter(): () -> Long {
            var n = 0L
            return { ++n }
        }

        /** How long an answered entry stays, saying so, before it goes. */
        const val ANSWERED_SHOW_MS = 1_500L
        /** How long a new wait with no question on its screen may still be one that ends by itself. */
        const val SETTLE_MS = 5_000L
        /** hd-waiting-speed-1231: how many question-read stage times Diagnostics keeps. */
        const val STAGE_KEEP = 24
        /** What an entry says once another agent or session took its pane. */
        const val OCCUPANT_NOTE = "Another agent or session is in this pane now; this is what it shows."
        /** What an entry says when its dialog never read the same twice before it was ever shown. */
        const val KEPT_CHANGING_NOTE = "The question kept changing while the app read it; open the pane to see it."
        /** What an entry says when its first read failed. */
        const val READ_FAILED_NOTE = "The app couldn't read this pane's screen just now."

        /** The same agent session in the same terminal: what the card's own occupant check compares. */
        fun sameOccupant(a: Pane, b: Pane): Boolean = a.id == b.id && a.agent == b.agent && a.sessionId == b.sessionId &&
            a.terminalId == b.terminalId && a.tabId == b.tabId && a.workspaceId == b.workspaceId && a.cwd == b.cwd

        /** The same question: its words and its answers (the highlight may move). */
        fun sameQuestion(a: Prompt?, b: Prompt?): Boolean = a != null && b != null && a.codexQueuePosition == b.codexQueuePosition &&
            if (a.ompApproval || b.ompApproval) sameOmpBox(a, b) else a.approvalIdentity == b.approvalIdentity && a.parts?.command == b.parts?.command &&
            a.question.filterNot(Char::isWhitespace) == b.question.filterNot(Char::isWhitespace) &&
            a.choices.map { it.label to it.keys } == b.choices.map { it.label to it.keys }
    }
}

/**
 * Orders visible inbox rows oldest-waiting first across all servers, keeping non-READY status rows
 * in their chronological position with deterministic tie-breaking.
 */
internal fun inboxOrdered(entries: List<QuestionEntry>): List<QuestionEntry> = entries.sortedWith(
    compareBy<QuestionEntry>({ it.since }, { it.source.serverLabel.lowercase() }, { it.source.serverId }, { it.source.pane.id }),
)
