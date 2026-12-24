package com.billmongan.herdrdroid.herdr

/**
 * hd232-ask-two: ask two agents the same question and compare their answers side by side.
 * Step 1: the two pickers. Every pane with an agent on a connected server is offered, except a
 * private one (unknown counts as private: what it answers would have to leave it). A pane that
 * is not idle is shown greyed with why, and can never be picked.
 */

/** One pane on one server, with what the picker needs to know about it. */
internal data class AskTwoPaneState(
    val serverId: String,
    val serverLabel: String,
    val pane: Pane,
    val status: Status,
    /** Null when the app cannot tell whether this pane is private. */
    val private: Boolean?,
)

/** One offered pane. [note]: why it is greyed; null means it takes the question. */
internal data class AskTwoPick(val serverId: String, val serverLabel: String, val pane: Pane, val note: String?)

internal fun askTwoPicks(panes: List<AskTwoPaneState>): List<AskTwoPick> = panes.mapNotNull { s ->
    if (s.private == true || s.private == null) return@mapNotNull null
    if (s.pane.agent.isNullOrBlank() || s.pane.isProbe) return@mapNotNull null
    val note = when (s.status) {
        Status.IDLE, Status.DONE -> null
        Status.WORKING -> "busy"
        Status.NEEDS_YOU -> "waiting on you"
        Status.UNKNOWN -> "unknown"
    }
    AskTwoPick(s.serverId, s.serverLabel, s.pane, note)
}

/** Two different panes, both taking the question. */
internal fun askTwoValid(a: AskTwoPick?, b: AskTwoPick?): Boolean =
    a != null && b != null && a.note == null && b.note == null && (a.serverId != b.serverId || a.pane.id != b.pane.id)
