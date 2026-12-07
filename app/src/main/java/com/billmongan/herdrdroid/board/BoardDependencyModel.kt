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

/** The "Waiting on N: x waiting, y review" chip text for a card with dependencies, or null. */
internal fun waitingChipText(card: BoardCard, cardsById: Map<String, BoardCard>): String? {
    val ids = dependencyIds(card)
    if (ids.isEmpty()) return null
    val counts = linkedMapOf<String, Int>()
    for (id in ids) {
        val status = cardsById[id]?.status.orEmpty()
        counts[status] = (counts[status] ?: 0) + 1
    }
    val parts = counts.entries.joinToString(", ") { (status, count) -> "$count $status" }
    return "Waiting on ${ids.size}: $parts"
}

/** The dependency targets of [card] that are themselves waiting (status waiting/waiting-on-user). */
internal fun waitingTargets(card: BoardCard, cardsById: Map<String, BoardCard>): List<BoardCard> =
    dependencyIds(card).mapNotNull { id -> cardsById[id] }.filter { it.status == "waiting" || it.status == "waiting-on-user" }