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
    val state: AskTwoSideState = AskTwoSideState.WAITING,
    val sent: Boolean = false,
    /** Why it could not be sent, or that its server is not connected. */
    val note: String? = null,
    val answer: String? = null,
)

/** How often one side's answer is read while it has none. */
internal const val ASK_TWO_READ_MS = 10_000L

/**
 * One side's line under the question: waiting to send, sent, answering, answered, could not be sent,
 * uncertain whether it went, or stopped on a question.
 */
internal enum class AskTwoSideState { WAITING, SENT, ANSWERING, STOPPED, FAILED, UNCERTAIN, ANSWERED }

/** The states after which there is nothing more to wait for on that line. */
internal val ASK_TWO_OVER = setOf(AskTwoSideState.ANSWERED, AskTwoSideState.FAILED, AskTwoSideState.UNCERTAIN)

internal data class AskTwoSession(
    val id: String,
    val question: String,
    val at: Long,
    val sides: List<AskTwoSide>,
    val compare: AskTwoCompare? = null,
)

/** A new session with one side or the compare changed. */
internal fun AskTwoSession.withSide(index: Int, change: (AskTwoSide) -> AskTwoSide) =
    copy(sides = sides.mapIndexed { i, s -> if (i == index) change(s) else s })

internal fun AskTwoSession.withCompare(change: (AskTwoCompare?) -> AskTwoCompare?) = copy(compare = change(compare))

/** The state from what is known: an answer wins, then a send failure, then whether it went, then what the pane does now. */
internal fun askTwoSideState(answered: Boolean, error: String?, sent: Boolean, status: Status?): Pair<AskTwoSideState, String?> = when {
    answered -> AskTwoSideState.ANSWERED to null
    error != null -> AskTwoSideState.FAILED to error
    status == Status.WORKING -> AskTwoSideState.ANSWERING to null
    status == Status.NEEDS_YOU -> AskTwoSideState.STOPPED to null
    sent -> AskTwoSideState.SENT to null
    else -> AskTwoSideState.WAITING to null
}

/** True when every side and the compare, when asked, are past waiting for. */
internal fun askTwoDone(session: AskTwoSession): Boolean =
    session.sides.all { it.state in ASK_TWO_OVER } && (session.compare == null || session.compare.state in ASK_TWO_OVER)

/** Marks the sent message so the answer is read after it. */
internal fun askTwoMarker(id: String) = "ASK TWO $id"

/** Marks the compare message, read the same way. */
internal fun askTwoCompareMarker(id: String) = "ASK TWO $id COMPARE"

/** The last sessions, newest first. */
internal fun askTwoToJson(s: AskTwoSession): String = JSONObject()
    .put("id", s.id).put("question", s.question).put("at", s.at)
    .put("sides", JSONArray(s.sides.map { side ->
        JSONObject().put("server", side.serverId).put("label", side.serverLabel).put("pane", side.paneId)
            .put("agent", side.agentName).put("state", side.state.name).put("sent", side.sent)
            .put("note", side.note).put("answer", side.answer)
    }))
    .put("compare", s.compare?.let { c ->
        JSONObject().put("server", c.serverId).put("label", c.serverLabel).put("pane", c.paneId)
            .put("agent", c.agentName).put("state", c.state.name).put("sent", c.sent)
            .put("note", c.note).put("answer", c.answer)
    }).toString()

internal fun askTwoFromJson(raw: String): AskTwoSession? = runCatching {
    val o = JSONObject(raw)
    fun side(q: JSONObject) = AskTwoSide(
        q.getString("server"), q.getString("label"), q.getString("pane"), q.getString("agent"),
        AskTwoSideState.valueOf(q.optString("state", "WAITING")), q.optBoolean("sent", false),
        q.optString("note").ifEmpty { null }, q.optString("answer").ifEmpty { null })
    val sides = mutableListOf<AskTwoSide>()
    val all = o.getJSONArray("sides")
    for (i in 0 until all.length()) sides += side(all.getJSONObject(i))
    AskTwoSession(o.getString("id"), o.getString("question"), o.getLong("at"), sides,
        if (o.isNull("compare")) null else o.getJSONObject("compare").let { q ->
            AskTwoCompare(q.getString("server"), q.getString("label"), q.getString("pane"), q.getString("agent"),
                AskTwoSideState.valueOf(q.optString("state", "WAITING")), q.optBoolean("sent", false),
                q.optString("note").ifEmpty { null }, q.optString("answer").ifEmpty { null })
        })
}.getOrNull()

/** How one send went: through, uncertain, or refused with why not. */
internal sealed interface AskTwoPost {
    data object Sent : AskTwoPost
    data class Uncertain(val note: String) : AskTwoPost
    data class Refused(val note: String) : AskTwoPost
}

/** Who the compare goes to, and what it said. */
internal data class AskTwoCompare(
    val serverId: String,
    val serverLabel: String,
    val paneId: String,
    val agentName: String,
    val state: AskTwoSideState = AskTwoSideState.WAITING,
    val sent: Boolean = false,
    val note: String? = null,
    val answer: String? = null,
)

/** How much of each answer the compare message carries. */
internal const val ASK_TWO_COMPARE_MAX = 4_000

/**
 * The compare message: both answers, and what is asked of the third eye. Plain words, no tool tags:
 * the question and the answers go in as quoted text. A long answer is cut short, and says so.
 */
internal fun askTwoCompareMessage(id: String, question: String, aName: String, aAnswer: String, bName: String, bAnswer: String) =
    "Two agents were asked: \"$question\"\n\n$aName said:\n${askTwoCapped(aAnswer)}\n\n$bName said:\n${askTwoCapped(bAnswer)}\n\n" +
        "What are the differences, and which answer is better supported? Say which and why in a few lines.\n\n${askTwoCompareMarker(id)}"

private fun askTwoCapped(answer: String) =
    if (answer.length > ASK_TWO_COMPARE_MAX) answer.take(ASK_TWO_COMPARE_MAX) + "… (shortened)" else answer

/** Cap for one kept answer, as the checking agent's. */
internal const val ASK_TWO_ANSWER_MAX = 20_000

/**
 * What the agent said after the marked message: the text rows after it, until its next message.
 * Null while the agent works or waits on a question: the first words are not the answer.
 * The answer only when it is over.
 */
internal fun askTwoReply(items: List<Item>, marker: String, over: Boolean): String? {
    if (!over) return null
    val asked = items.indexOfLast { it is UserItem && marker in it.text }
    if (asked < 0) return null
    val texts = items.drop(asked + 1).takeWhile { it !is UserItem }.filterIsInstance<TextItem>().map { it.text }
    if (texts.isEmpty()) return null
    return redactSecrets(texts.joinToString("\n")).let { if (it.length > ASK_TWO_ANSWER_MAX) it.take(ASK_TWO_ANSWER_MAX) + "…" else it }
}
