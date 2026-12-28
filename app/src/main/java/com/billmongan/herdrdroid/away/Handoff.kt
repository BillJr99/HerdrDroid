package com.billmongan.herdrdroid.away

import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.board.boardStatusLabel
import com.billmongan.herdrdroid.board.parseBoardTime
import com.billmongan.herdrdroid.board.string

/*
 * 2.3.10: the handoff of the Summary page: what changed on the boards since your last visit. It reads only
 * [BoardStore]'s cache, so it works while the app is offline and never asks a server anything.
 */

/** One server's cached board, with its id and the label to show when there is more than one server. */
internal data class HandoffBoard(val label: String, val id: String, val server: BoardServer)

/** The most changed cards a handoff lists. */
private const val HANDOFF_KEEP = 20

/**
 * The cards changed after [since], newest first, then one line for each board that cannot be read. A board that has
 * not loaded yet is left out; one that is gone says so instead of listing stale cards.
 */
internal fun handoffLines(
    boards: List<HandoffBoard>,
    since: Long,
    manyServers: Boolean,
    clock: (Long) -> String,
    openBoard: (String) -> Unit,
): List<SummaryLine> {
    val offline = boards.filter { !it.server.available || it.server.replaced }
        .map { SummaryLine("Board for ${it.label} is offline", urgent = true) }
    val changed = boards.filter { it.server.loaded && it.server.available && !it.server.replaced }
        .flatMap { b -> b.server.cards.values.mapNotNull { cardLine(b.label, b.id, it, since, manyServers, clock, openBoard) } }
        .sortedByDescending { it.first }
        .take(HANDOFF_KEEP)
        .map { it.second }
    return changed + offline
}

/** The card as one line, or null when neither its update nor its creation can be placed in time. */
private fun cardLine(
    label: String,
    id: String,
    card: BoardCard,
    since: Long,
    manyServers: Boolean,
    clock: (Long) -> String,
    openBoard: (String) -> Unit,
): Pair<Long, SummaryLine>? {
    val at = parseBoardTime(card.data.string("updated"))
        ?: parseBoardTime(card.data.string("created")) ?: return null
    if (at <= since) return null
    val prefix = if (manyServers) "$label: " else ""
    val parts = mutableListOf(prefix + card.title.ifBlank { card.id })
    if (card.owner.isNotBlank()) parts += "owner ${card.owner}"
    boardStatusLabel(card.status).takeIf { it.isNotBlank() }?.let { parts += it }
    nextStep(card)?.let { parts += "next: $it" }
    val time = clock(at)
    val text = if (time.isBlank()) parts.joinToString(" · ") else parts.joinToString(" · ") + " · " + time
    return at to SummaryLine(text, urgent = card.status == "blocked", opens = "Open board", open = { openBoard(id) })
}

/** What to do next, as the card says it: its next step, its state, or the first line of its notes. */
private fun nextStep(card: BoardCard): String? =
    card.data.string("next")?.trim()?.takeIf { it.isNotEmpty() }
        ?: card.data.string("state")?.trim()?.takeIf { it.isNotEmpty() }
        ?: card.data.string("resume_notes")?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
