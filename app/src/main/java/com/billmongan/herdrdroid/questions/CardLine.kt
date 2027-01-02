package com.billmongan.herdrdroid.questions

/*
 * hd-async-questions-1231, part 7 (the user, 2026-12-31: "Inline chat questions appear over top of other
 * questions. It is usable but would be better if they queued"): one ordered line for every question card,
 * and one card open at a time.
 *
 * Every source files its question here: a question found in chat text ([CHAT]), a live dialog on the pane's
 * screen ([DIALOG]) and a request from an approval queue ([APPROVAL]). [QUEUE] is the seam for the server
 * question queue that lands later; nothing builds it yet. The line holds no Android, no SSH and no clock of
 * its own, so the whole of part 7 can be tested as plain Kotlin.
 *
 * The rules, as the design states them:
 *  - A new item never covers, moves or closes the open card. It takes its place in the line and waits.
 *  - Items that hold up an agent come first, then the oldest first. The open card keeps its place.
 *  - Skipped goes to the end of the line, never away.
 *  - The same question from two sources is one item; the source that can answer it exactly wins.
 *  - A card's typed words and tapped picks live here, by identity, so they survive other arrivals and the
 *    app going to the background.
 *  - [CardItem.generation] counts every change to what a card shows, so a tap that was aimed at the old card
 *    can tell that the card moved under it and not land ([confirm]).
 *  - A card whose source went away waits briefly with [CardItem.gone] if open or edited, so its typed
 *    words are not lost; it is never answered again ([markGone], [dismiss]).
 *  - Part 9: a card answered here waits in [CardState.ANSWERED] with its pick, and [sendAll] hands the whole
 *    batch to one Send with one code.
 */

/** Where a line item came from. [QUEUE] is reserved for the server question queue; no source fills it yet. */
enum class CardSource {
    /** A question read out of the agent's own message in chat. */
    CHAT,
    /** A dialog on the pane's screen. */
    DIALOG,
    /** A request in a server's approval queue. */
    APPROVAL,
    /** The server question queue (part 7 leaves this seam; nothing builds it yet). */
    QUEUE,
}

enum class CardState {
    /** Waiting its turn, or open. */
    WAITING,
    /** The one card the line shows. */
    OPEN,
    /** Answered, waiting for the one Send that takes the whole batch (part 9). */
    ANSWERED,
}

/**
 * One question in the line. [identity] is the question itself, so the same ask from two sources is one item;
 * [id] is the same string, kept as its own field for readers. [blocks] sorts it ahead of the others.
 * [exact] marks a source that can answer the question as asked, over one that can only speak about it.
 */
data class CardItem(
    val identity: String,
    val source: CardSource,
    val blocks: Boolean,
    val since: Long,
    val exact: Boolean = true,
    val title: String = "",
    val state: CardState = CardState.WAITING,
    val draft: String = "",
    val pick: String? = null,
    val generation: Long = 0L,
    /** Its source went away while it was the open card: still shown, with its words, never answered again. */
    val gone: Boolean = false,
) {
    val id: String get() = identity
    /** The card can no longer be opened: answered, waiting its Send, or gone. */
    val openable: Boolean get() = !gone && (state == CardState.WAITING || state == CardState.OPEN)
}

/**
 * The ordered line. [slots] is the display order of identities; the open card's place in it never changes
 * while it is open. A skipped identity goes to the end of [slots].
 */
class CardLine(private val clock: () -> Long = System::currentTimeMillis) {
    private val items = LinkedHashMap<String, CardItem>()
    private val slots = ArrayList<String>()
    private val skipped = HashSet<String>()
    private val arrival = HashMap<String, Long>()
    private var seq = 0L
    private var openId: String? = null

    /** Every item in display order, answered ones included. */
    fun order(): List<CardItem> = slots.mapNotNull { items[it] }

    /** The open card, or null while the line is empty. */
    fun open(): CardItem? = openId?.let { items[it] }

    fun openId(): String? = openId

    /** The cards that can still be opened, in display order. */
    fun openable(): List<CardItem> = order().filter { it.openable }

    /** 1-based place of [identity] among the openable cards, for "1 of 3"; 0 when it is not openable. */
    fun place(identity: String): Int = openable().indexOfFirst { it.identity == identity } + 1

    /** How many cards can still be opened. */
    fun openableCount(): Int = openable().size

    /**
     * The card the line shows: the open one while it can still be answered, otherwise the next one that
     * waits. A gone card keeps its place in the line until it is dismissed, but it is no longer the card on
     * screen, so the question the pane asks now takes the display.
     */
    fun shown(): CardItem? {
        val open = openId?.let { items[it] }
        if (open != null && open.openable) return open
        return openable().firstOrNull()
    }

    /** The cards answered and waiting for the one Send, oldest first (part 9). */
    fun pending(): List<CardItem> = order().filter { it.state == CardState.ANSWERED && !it.gone }

    fun has(identity: String): Boolean = identity in items

    fun item(identity: String): CardItem? = items[identity]

    fun isCurrent(identity: String, generation: Long): Boolean = items[identity]?.generation == generation

    /**
     * The card a tap or Send was drawn for, only while it is still that card: the same identity, the same
     * generation and still answerable. A tap whose line changed between finger down and up confirms nothing,
     * so it lands on no card at all.
     */
    fun confirm(identity: String, generation: Long): CardItem? =
        items[identity]?.takeIf { it.generation == generation && it.openable }

    fun draft(identity: String): String = items[identity]?.draft.orEmpty()

    fun pick(identity: String): String? = items[identity]?.pick

    /** Types into the open card, or the card [identity] names. Nothing arrives and nothing is lost by it. */
    fun setDraft(identity: String, text: String) { items[identity]?.let { items[identity] = it.copy(draft = text) } }

    fun setPick(identity: String, choice: String?) {
        items[identity]?.let { items[identity] = it.copy(pick = choice, draft = "") }
    }

    /**
     * Files [item]. A new identity takes its place in the line: ahead of the cards that do not hold up an
     * agent, behind the ones that do, oldest first, and after the skipped ones. The open card's place is
     * never moved. The same identity again keeps one item, its earliest wait and its words; a source that can
     * answer exactly takes the place of one that cannot.
     *
     * @return true when the line changed, so the caller can re-read.
     */
    fun arrive(item: CardItem): Boolean {
        val now = clock()
        val was = items[item.identity]
        if (was == null) {
            // A later ask can have the exact same identity. Never reuse a retired tap's generation.
            items[item.identity] = item.copy(generation = ++seq)
            arrival[item.identity] = seq
            insert(item.identity)
            // The first card in an empty line opens; a later arrival never opens itself.
            if (openId == null && item.openable) open(item.identity)
            return true
        }
        val merged = merge(was, item, now)
        if (merged == was) return false
        items[item.identity] = merged
        return true
    }

    /** [item] folds into [was]: one identity, earliest wait, exact source wins, the answer so far is kept. */
    private fun merge(was: CardItem, item: CardItem, now: Long): CardItem {
        // The answer already given belongs to the question, whichever source repeats it.
        val draft = was.draft.ifEmpty { item.draft }
        val pick = was.pick ?: item.pick
        // A repeat of the question never closes the open card, and an answered one stays answered.
        val state = when (was.state) {
            CardState.ANSWERED -> CardState.ANSWERED
            CardState.OPEN -> CardState.OPEN
            CardState.WAITING -> item.state
        }
        val exact = was.exact || item.exact
        // The source that can answer exactly wins, whichever came second.
        val source = if (item.exact && !was.exact) item.source else was.source
        // The exact source's words win; two sources of equal authority leave the newest statement of the
        // question, so a question restated differently is a change and not the same card again.
        val title = when {
            item.exact && !was.exact -> item.title
            was.exact && !item.exact -> was.title.ifEmpty { item.title }
            else -> item.title.ifEmpty { was.title }
        }
        val since = minOf(was.since, item.since)
        val blocks = was.blocks || item.blocks
        val folded = CardItem(item.identity, source, blocks, since, exact, title, state, draft, pick,
            generation = was.generation, gone = false)
        // Nothing a reader can see changed, so the generation stands: the same ask filed again by a second
        // source is not a new card, and a tap aimed at the old one still lands. A change to the question's
        // own words is a new card, so the generation bumps.
        if (folded == was) return was
        return folded.copy(generation = ++seq)
    }

    /** Puts a new identity in the line, leaving the open card where it is. */
    private fun insert(identity: String) {
        val open = openId
        val others = slots.filterNot { it == open }.toMutableList()
        others += identity
        others.sortWith(::compare)
        if (open != null) {
            val at = slots.indexOf(open).coerceAtLeast(0)
            others.add(at.coerceAtMost(others.size), open)
        }
        slots.clear()
        slots.addAll(others)
    }

    /** Skipped last, then the cards that hold up an agent, then the oldest. */
    private fun compare(a: String, b: String): Int {
        val x = items[a] ?: return 0
        val y = items[b] ?: return 0
        return compareBy<CardItem>({ it.identity in skipped }, { !it.blocks }, { arrival[it.identity] ?: 0L }, { it.identity })
            .compare(x, y)
    }

    /** Opens [identity], which keeps its place. True when the open card changed. */
    fun open(identity: String): Boolean {
        if (identity !in items || !items[identity]!!.openable) return false
        if (openId == identity) return false
        openId = identity
        items[identity] = items[identity]!!.copy(state = CardState.OPEN)
        return true
    }

    /**
     * The next card, without answering this one. Opens the card after the open one in line order, wrapping
     * around; skipped cards are in the line, so they are reached in their turn. Nothing opens a closed line.
     */
    fun next(): CardItem? {
        val from = openId ?: slots.firstOrNull { items[it]?.openable == true } ?: return null
        val at = slots.indexOf(from)
        if (at < 0) return null
        for (step in 1..slots.size) {
            val candidate = slots[(at + step) % slots.size]
            if (candidate == from) break
            if (items[candidate]?.openable == true) return items[candidate].also { open(candidate) }
        }
        return null
    }

    /**
     * Skips the open card: it goes to the end of the line, not away, and the card after it opens. The line's
     * order otherwise stands.
     */
    fun skip(): CardItem? {
        val from = openId ?: return null
        skipped += from
        slots.remove(from)
        slots.add(from)
        items[from] = items[from]!!.copy(state = CardState.WAITING)
        val at = slots.indexOf(from)
        val next = slots.drop(at + 1).firstOrNull { items[it]?.openable == true }
            ?: slots.firstOrNull { items[it]?.openable == true && it != from }
            // A lone card cannot be put behind anything, so skipping it opens it again.
            ?: from
        openId = null
        return items[next].also { open(next) }
    }

    /** Answers the open card. It waits in [CardState.ANSWERED] for the one Send, and the next card opens. */
    fun answer(identity: String, draft: String = "", pick: String? = null): CardItem? {
        val it = items[identity] ?: return null
        if (it.gone) return null
        val answered = it.copy(state = CardState.ANSWERED, draft = draft.ifEmpty { it.draft }, pick = pick ?: it.pick)
        items[identity] = answered
        if (openId != identity) return answered
        openId = null
        val at = slots.indexOf(identity)
        val next = slots.drop(at + 1).firstOrNull { items[it]?.openable == true }
            ?: slots.firstOrNull { items[it]?.openable == true && it != identity }
        // Answered even with nothing after it: the caller needs the card to hand to its one Send.
        return next?.let { id -> items[id].also { open(id) } } ?: answered
    }

    /** Hands every answered card to one Send (part 9) and takes them out of the line. */
    fun sendAll(): List<CardItem> {
        val sent = pending()
        sent.forEach { items.remove(it.identity); slots.remove(it.identity); arrival.remove(it.identity); skipped.remove(it.identity) }
        if (openId != null && openId !in items) openId = null
        return sent
    }

    /** The card is gone (answered elsewhere, withdrawn, its pane gone): it leaves the line. */
    fun remove(identity: String) {
        if (items.remove(identity) == null) return
        slots.remove(identity)
        arrival.remove(identity)
        skipped.remove(identity)
        if (openId == identity) openId = slots.firstOrNull { items[it]?.openable == true }
    }

    /**
     * Keep an open or edited card through a brief gap in the source,
     * marked [CardItem.gone], so its typed words are still there and nothing can answer it by accident.
     */
    fun markGone(identity: String): CardItem? {
        val it = items[identity] ?: return null
        if (it.gone) return it
        if (it.openable && (openId == identity || it.draft.isNotEmpty() || it.pick != null)) {
            val gone = it.copy(gone = true)
            items[identity] = gone
            return gone
        }
        remove(identity)
        return null
    }

    /** Takes a gone card off the screen and opens whatever follows it. */
    fun dismiss(identity: String) {
        if (items[identity]?.gone != true) return
        remove(identity)
    }

    /** The identities still in the line, display order, for a caller that keeps its own cards. */
    fun identities(): List<String> = slots.toList()
}
