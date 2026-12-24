package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONArray
import org.json.JSONObject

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
    /** When its answer was last read, so the page polls gently. */
    var lastReadAt: Long = 0,
)

/** How often one side's answer is read while it has none. */
internal const val ASK_TWO_READ_MS = 10_000L

/** One side's line under the question: waiting, answering, answered, could not be sent, or stopped on a question. */
internal enum class AskTwoSideState { WAITING, ANSWERING, STOPPED, FAILED, ANSWERED }

internal data class AskTwoSession(
    val id: String,
    val question: String,
    val at: Long,
    val sides: List<AskTwoSide>,
    var compare: AskTwoCompare? = null,
)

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

/** Marks the compare message, read the same way. */
internal fun askTwoCompareMarker(id: String) = "ASK TWO $id COMPARE"

/** The last sessions, newest first. */
internal fun askTwoToJson(s: AskTwoSession): String = JSONObject()
    .put("id", s.id).put("question", s.question).put("at", s.at)
    .put("sides", JSONArray(s.sides.map { side ->
        JSONObject().put("server", side.serverId).put("label", side.serverLabel).put("pane", side.paneId)
            .put("agent", side.agentName).put("state", side.state.name).put("note", side.note).put("answer", side.answer)
    }))
    .put("compare", s.compare?.let { c ->
        JSONObject().put("server", c.serverId).put("label", c.serverLabel).put("pane", c.paneId)
            .put("agent", c.agentName).put("state", c.state.name).put("note", c.note).put("answer", c.answer)
    }).toString()

internal fun askTwoFromJson(raw: String): AskTwoSession? = runCatching {
    val o = JSONObject(raw)
    fun side(q: JSONObject) = AskTwoSide(
        q.getString("server"), q.getString("label"), q.getString("pane"), q.getString("agent"),
        AskTwoSideState.valueOf(q.optString("state", "WAITING")),
        q.optString("note").ifEmpty { null }, q.optString("answer").ifEmpty { null })
    val sides = mutableListOf<AskTwoSide>()
    val all = o.getJSONArray("sides")
    for (i in 0 until all.length()) sides += side(all.getJSONObject(i))
    AskTwoSession(o.getString("id"), o.getString("question"), o.getLong("at"), sides,
        if (o.isNull("compare")) null else o.getJSONObject("compare").let { q ->
            AskTwoCompare(q.getString("server"), q.getString("label"), q.getString("pane"), q.getString("agent"),
                AskTwoSideState.valueOf(q.optString("state", "WAITING")),
                q.optString("note").ifEmpty { null }, q.optString("answer").ifEmpty { null })
        })
}.getOrNull()

/** Who the compare goes to, and what it said. */
internal data class AskTwoCompare(
    val serverId: String,
    val serverLabel: String,
    val paneId: String,
    val agentName: String,
    var state: AskTwoSideState = AskTwoSideState.WAITING,
    var note: String? = null,
    var answer: String? = null,
    var lastReadAt: Long = 0,
)

/**
 * The compare message: both answers, and what is asked of the third eye. Plain words, no tool tags:
 * the question and the answers go in as quoted text.
 */
internal fun askTwoCompareMessage(id: String, question: String, aName: String, aAnswer: String, bName: String, bAnswer: String) =
    "Two agents were asked: \"$question\"\n\n$aName said:\n$aAnswer\n\n$bName said:\n$bAnswer\n\n" +
        "What are the differences, and which answer is better supported? Say which and why in a few lines.\n\n${askTwoCompareMarker(id)}"

/** Cap for one kept answer, as the checking agent's. */
internal const val ASK_TWO_ANSWER_MAX = 20_000

/**
 * What the agent said after the marked message: the text rows after it, until its next message.
 * Null when the message is not in the log yet, or when nothing followed it and it is still working.
 */
internal fun askTwoReply(items: List<Item>, marker: String, over: Boolean): String? {
    val asked = items.indexOfLast { it is UserItem && marker in it.text }
    if (asked < 0) return null
    val texts = items.drop(asked + 1).takeWhile { it !is UserItem }.filterIsInstance<TextItem>().map { it.text }
    if (texts.isEmpty()) return null
    val whole = texts.joinToString("\n")
    if (whole.isBlank() && !over) return null
    return redactSecrets(whole).let { if (it.length > ASK_TWO_ANSWER_MAX) it.take(ASK_TWO_ANSWER_MAX) + "…" else it }
}
