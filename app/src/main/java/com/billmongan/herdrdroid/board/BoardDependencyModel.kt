package com.billmongan.herdrdroid.board

/**
 * 2.2.16 board dependency model: pure functions for resolving, summarizing and
 * labeling the depends_on / waiting_on relationships between Board cards.
 */

/** The dependency target of a card, resolved against the known cards. */
internal data class BoardDepTarget(
    val id: String,
    val title: String,
    val status: String,
    val owner: String,
    /** Ids of the cards this target waits on (its own waiting_on), one level. */
    val waitsOn: List<String>,
)

/** One row of a dependency list: the target id, its display title, status chip and owner. */
internal data class BoardDepRow(
    val id: String,
    val title: String,
    val status: String,
    val owner: String,
    val waitsOn: List<String>,
)

/** Distinct ids a card depends on or waits on: depends_on plus waiting_on. */
internal fun dependencyIds(card: BoardCard): List<String> = (card.dependsOn + card.waitingOn).distinct()

/** All cards that list [card] in depends_on or waiting_on. */
internal fun dependentsOf(card: BoardCard, cards: List<BoardCard>): List<BoardCard> =
    cards.filter { card.id in it.dependsOn || card.id in it.waitingOn }

/** Resolve a card by id against [cardsById], or null when unknown. */
internal fun findCard(cardsById: Map<String, BoardCard>, id: String): BoardCard? = cardsById[id]

/** The dependency rows for [card]: each target's id, title, status, owner and its own waitsOn. */
internal fun dependencyRows(card: BoardCard, cardsById: Map<String, BoardCard>): List<BoardDepRow> {
    val rows = mutableListOf<BoardDepRow>()
    for (id in dependencyIds(card)) {
        val target = cardsById[id]
        rows.add(
            BoardDepRow(
                id = id,
                title = target?.title?.ifBlank { id } ?: id,
                status = target?.status.orEmpty(),
                owner = target?.owner.orEmpty(),
                waitsOn = target?.let { dependencyIds(it) }.orEmpty(),
            )
        )
    }
    return rows
}

/** The "Waiting on N cards: x waiting, y review" chip text for a card with dependencies, or null. */
internal fun waitingChipText(card: BoardCard, cardsById: Map<String, BoardCard>): String? {
    val ids = dependencyIds(card)
    if (ids.isEmpty()) return null
    val counts = linkedMapOf<String, Int>()
    for (id in ids) {
        val status = cardsById[id]?.status.orEmpty()
        counts[status] = (counts[status] ?: 0) + 1
    }
    val parts = counts.entries.joinToString(", ") { (status, count) -> "$count $status" }
    return "Waiting on ${boardCountLabel(ids.size, "card")}: $parts"
}

/** The dependency targets of [card] that are themselves waiting (status waiting/waiting-on-user). */
internal fun waitingTargets(card: BoardCard, cardsById: Map<String, BoardCard>): List<BoardCard> =
    dependencyIds(card).mapNotNull { id -> cardsById[id] }.filter { it.status == "waiting" || it.status == "waiting-on-user" }
/** One bar on the dependency chart: a card's span from created to done (or now). */
internal data class BoardGanttBar(
    val id: String,
    val title: String,
    val owner: String,
    val status: String,
    val startMs: Long,
    val endMs: Long,
)

/** One lane: cards grouped by owner or by status. */
internal data class BoardGanttLane(val label: String, val bars: List<BoardGanttBar>)

/**
 * A link from a card to something it waits for. [toId] is null when the waiting_on entry is a
 * job label rather than a known card, so the chart shows the text instead of a row.
 */
internal data class BoardGanttEdge(val fromId: String, val toId: String?, val label: String)

/** The whole chart: lanes of bars, the links between them and the time window they span. */
internal data class BoardGantt(
    val lanes: List<BoardGanttLane>,
    val edges: List<BoardGanttEdge>,
    val windowStartMs: Long,
    val windowEndMs: Long,
) {
    private val span: Long get() = (windowEndMs - windowStartMs).coerceAtLeast(1L)

    /** Where [bar] starts across the window, in 0..1. */
    fun startFraction(bar: BoardGanttBar): Float =
        ((bar.startMs - windowStartMs).toDouble() / span).toFloat().coerceIn(0f, 1f)

    /** Where [bar] ends across the window, in 0..1. */
    fun endFraction(bar: BoardGanttBar): Float =
        ((bar.endMs - windowStartMs).toDouble() / span).toFloat().coerceIn(0f, 1f)

    /** The links that come from [bar]. */
    fun edgesFrom(bar: BoardGanttBar): List<BoardGanttEdge> = edges.filter { it.fromId == bar.id }
}

/** Parse an ISO offset date-time ("created"/"updated") to epoch milliseconds, or null. */
internal fun parseBoardTime(value: String?): Long? = try {
    value?.let { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }
} catch (failure: java.time.format.DateTimeParseException) {
    null
}

/**
 * Build the dependency chart from [cards]. Bars run from created to done (or [nowMs]), lanes group
 * by owner (or status), and every depends_on / waiting_on entry becomes a link. An entry that names
 * no known card becomes a job label on the link instead of a target row.
 */
internal fun boardGantt(cards: List<BoardCard>, nowMs: Long, byOwner: Boolean = true): BoardGantt {
    val byId = cards.associateBy { it.id }
    val bars = cards.map { card ->
        val start = parseBoardTime(card.data.string("created"))
            ?: parseBoardTime(card.data.string("updated")) ?: nowMs
        val end = if (card.status == "done") {
            parseBoardTime(card.data.string("updated")) ?: nowMs
        } else {
            nowMs
        }
        BoardGanttBar(
            id = card.id,
            title = card.title.ifBlank { card.id },
            owner = card.owner,
            status = card.status,
            startMs = start,
            endMs = end.coerceAtLeast(start),
        )
    }
    val lanes = bars
        .groupBy { bar -> if (byOwner) bar.owner.lowercase() else bar.status }
        .map { (key, laneBars) ->
            val label = if (byOwner) key.ifBlank { "No owner" } else key
            BoardGanttLane(
                label = label,
                bars = laneBars.sortedWith(compareBy<BoardGanttBar> { it.startMs }.thenBy { it.title.lowercase() }),
            )
        }
        .sortedBy { it.label.lowercase() }
    val edges = cards.flatMap { card ->
        dependencyIds(card).map { target ->
            val known = byId[target]
            BoardGanttEdge(
                fromId = card.id,
                toId = if (known != null) target else null,
                label = known?.title?.ifBlank { target } ?: target,
            )
        }
    }
    val start = bars.minOfOrNull { it.startMs } ?: nowMs
    val end = maxOf(bars.maxOfOrNull { it.endMs } ?: nowMs, nowMs)
    return BoardGantt(lanes, edges, start, if (end > start) end else start + 1)
}
