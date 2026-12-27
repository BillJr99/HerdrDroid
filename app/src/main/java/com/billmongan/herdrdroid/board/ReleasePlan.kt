package com.billmongan.herdrdroid.board

import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.paneIsPrivate

/** A card's release tag: `[name]` at the very start of its title. */
private val RELEASE_TAG = Regex("^\\[([^\\[\\]]+)]")

/**
 * The release named at the start of a card's title, or null. The board has no release field,
 * label or link, so the title is the only place a card can name its release without a format change.
 */
internal fun releaseTag(title: String): String? =
    RELEASE_TAG.find(title.trimStart())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

/** Every release named on any visible board, in the order the titles first name them. */
internal fun releaseNames(boards: Map<String, BoardServer>): List<String> {
    val seen = linkedMapOf<String, String>()
    for (board in boards.values) for (card in board.cards.values) {
        val tag = releaseTag(card.title) ?: continue
        seen.putIfAbsent(tag.lowercase(), tag)
    }
    return seen.values.sorted()
}

/** One row of the release page. All values come from the board; nothing is guessed. */
internal data class ReleaseRow(
    val serverId: String,
    val cardId: String,
    val title: String,
    val owner: String,
    val status: String,
    val state: String,
    val blocker: String?,
    val needsYou: Boolean,
    val build: String?,
)

/** The whole release: counts for the top line and the rows in the order the page shows them. */
internal data class ReleasePlan(
    val release: String,
    val total: Int,
    val done: Int,
    val blocked: Int,
    val needsYouCount: Int,
    val rows: List<ReleaseRow>,
)

/** A build result only where the card itself holds one: a `build` field, or a note with a `build` string. */
internal fun buildResult(card: BoardCard): String? =
    card.data.string("build")?.takeIf { it.isNotBlank() }
        ?: card.notes.firstNotNullOfOrNull { it.string("build")?.takeIf { text -> text.isNotBlank() }}

/** The blocker text: the titles of the cards this one waits on, or their ids when they are gone. */
internal fun blockerText(card: BoardCard, cardsById: Map<String, BoardCard>): String? {
    if (card.waitingOn.isEmpty()) return null
    return card.waitingOn.joinToString(", ") { id -> cardsById[id]?.title?.takeIf { it.isNotBlank() } ?: id }
}

private fun releaseRank(row: ReleaseRow): Int = when {
    row.needsYou -> 0
    row.status == "blocked" -> 1
    row.status == "doing" || row.status == "review" -> 2
    row.status == "waiting" || row.status == "waiting-on-user" -> 3
    row.status == "backlog" -> 4
    else -> 5
}

/**
 * Builds the page for [release]. [needsYou] decides the live half of "needs you"; the card's own
 * `waiting-on-user` status always counts. Cards whose title does not start with `[release]` stay out.
 */
internal fun buildReleasePlan(
    release: String,
    boards: Map<String, BoardServer>,
    needsYou: (String, BoardCard) -> Boolean,
): ReleasePlan {
    val cardsById = boards.values.flatMap { it.cards.values }.associateBy { it.id }
    val rows = boards.flatMap { (serverId, board) ->
        board.cards.values.filter { releaseTag(it.title)?.equals(release, ignoreCase = true) == true }
            .map { card ->
                // A card already waiting on the user needs you whatever its owner's panes do.
                val pending = card.status == "waiting-on-user" || needsYou(serverId, card)
                ReleaseRow(
                    serverId = serverId,
                    cardId = card.id,
                    title = card.title,
                    owner = card.owner,
                    status = card.status,
                    state = boardStatusLabel(card.status),
                    blocker = blockerText(card, cardsById),
                    needsYou = pending,
                    build = buildResult(card),
                )
            }
    }.sortedWith(compareBy({ releaseRank(it) }, { it.title.lowercase() }))
    return ReleasePlan(
        release = release,
        total = rows.size,
        done = rows.count { it.status == "done" },
        blocked = rows.count { it.status == "blocked" },
        needsYouCount = rows.count { it.needsYou },
        rows = rows,
    )
}

/**
 * hd237-release-page: the live half of "needs you". A card owned by a pane that has an open question
 * or approval now needs you, unless that pane is private for recommendations. A card already waiting on
 * the user needs you whatever its owner's panes do.
 */
internal fun AppViewModel.releaseNeedsYou(serverId: String, card: BoardCard): Boolean {
    if (card.status == "waiting-on-user") return true
    if (card.owner.isBlank()) return false
    val owners = sessions().filter { it.server.id == serverId }.map { it.pane }.filter {
        it.id == card.owner || it.tabLabel.equals(card.owner, true) ||
            it.serverTabLabel?.equals(card.owner, true) == true
    }
    if (owners.isEmpty()) return false
    if (owners.any { paneIsPrivate(serverId, it) == true }) return false
    return visibleQuestions().any { entry ->
        entry.source.serverId == serverId && owners.any { pane -> pane.id == entry.source.pane.id }
    }
}
