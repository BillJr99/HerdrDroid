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

/** One asked pair: the same question sent once to each side. */
internal data class AskTwoSide(
    val serverId: String,
    val serverLabel: String,
    val paneId: String,
    val agentName: String,
    var state: AskTwoSideState = AskTwoSideState.WAITING,
    /** Why it could not be sent. */
    var note: String? = null,
    var answer: String? = null,
)

/** One side's line under the question: waiting, answering, answered, could not be sent, or stopped on a question. */
internal enum class AskTwoSideState { WAITING, ANSWERING, STOPPED, FAILED, ANSWERED }

internal data class AskTwoSession(val id: String, val question: String, val at: Long, val sides: List<AskTwoSide>)

/** The state from what is known: an answer wins, then a send failure, then what the pane does now. */
internal fun askTwoSideState(answered: Boolean, error: String?, status: Status?): Pair<AskTwoSideState, String?> = when {
    answered -> AskTwoSideState.ANSWERED to null
    error != null -> AskTwoSideState.FAILED to error
    status == Status.WORKING -> AskTwoSideState.ANSWERING to null
    status == Status.NEEDS_YOU -> AskTwoSideState.STOPPED to null
    else -> AskTwoSideState.WAITING to null
}

/** Marks the sent message so the answer is read after it. */
internal fun askTwoMarker(id: String) = "ASK TWO $id"
