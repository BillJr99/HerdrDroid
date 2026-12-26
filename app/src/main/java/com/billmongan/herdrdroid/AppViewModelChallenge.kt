package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Challenge
import com.billmongan.herdrdroid.herdr.Challenges
import com.billmongan.herdrdroid.herdr.Changes
import com.billmongan.herdrdroid.herdr.Criterion
import com.billmongan.herdrdroid.herdr.DoneWhen
import com.billmongan.herdrdroid.herdr.DoneWhenBook
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TurnProof
import com.billmongan.herdrdroid.herdr.WorkFacts
import com.billmongan.herdrdroid.herdr.canonicalAgent
import com.billmongan.herdrdroid.transcript.Transcript
import java.time.Instant
import kotlinx.coroutines.CancellationException

internal const val CHALLENGE_PRIVATE = "This pane is private, so its work is not sent to another agent."
internal const val CHALLENGE_PRIVATE_UNKNOWN = "The app cannot tell whether this pane is private. Read the message before you send it to another agent."

/** An agent that can be asked to check. [warn]: why the app does not choose it by itself: it may not answer soon, or may be private. [other]: another kind of agent than the one that did the work. */
internal data class Checker(val pane: Pane, val other: Boolean, val warn: String?)

/** Keeps the criteria of a message that has reached the agent in [pane], if it has any. */
internal fun AppViewModel.noteDoneWhen(serverId: String, pane: Pane, text: String, at: Long, during: Boolean) {
    val now = paneOn(serverId, pane.id)?.takeIf { it.agent == pane.agent && it.terminalId == pane.terminalId } ?: pane
    DoneWhen.sent(text, now, at, during)?.let { doneWhen.put(DoneWhenBook.place(serverId, pane.id), it) }
}

/** What is kept for [paneId] on the open server, oldest first. */
internal fun AppViewModel.doneWhenOf(paneId: String): List<DoneWhen> = current?.let { doneWhen.of(DoneWhenBook.place(it.id, paneId)) }.orEmpty()

internal fun AppViewModel.keepDoneWhen(paneId: String, d: DoneWhen) { current?.let { doneWhen.put(DoneWhenBook.place(it.id, paneId), d) } }

/**
 * The other agents on the open server, the best one to ask first: free and of another kind. A private pane is not among them:
 * what it answers would have to leave it.
 */
internal fun AppViewModel.checkersFor(pane: Pane): List<Checker> {
    val server = current?.id ?: return emptyList()
    val kind = canonicalAgent(pane.agent.orEmpty())
    return panes.filter { it.id != pane.id && !it.agent.isNullOrBlank() && !it.isProbe && paneIsPrivateForReport(server, it) != true }.map { p ->
        val unsure = "The app cannot tell whether this pane is private.".takeIf { paneIsPrivateForReport(server, p) == null }
        val late = when {
            holdFor(server, p)?.active(Instant.now()) == true -> "On hold: its quota is used up, so it may not answer."
            shownStatus(p) == Status.NEEDS_YOU -> "It waits for your answer. The message goes after that."
            shownStatus(p) == Status.WORKING -> "It is working. The message goes when it is done."
            else -> null
        }
        Checker(p, canonicalAgent(p.agent.orEmpty()) != kind, listOfNotNull(unsure, late).joinToString(" ").ifEmpty { null })
    }.sortedWith(compareBy({ it.warn != null }, { !it.other }))
}

/** What Git says of the work in the folder of [pane] since [since], on the computer's clock; null when that is not known. */
internal suspend fun AppViewModel.readWork(pane: Pane, since: Long?): WorkFacts {
    val git = changesOf(pane.id, "proof", { put("since", since ?: 0L).put("until", 0L) }, TurnProof::git).getOrNull()
    val list = changesOf(pane.id, "list", {}, Changes::list).getOrNull()
    return WorkFacts(pane.cwd.ifBlank { "~" }, git?.commits?.map { it.id }, git?.more == true, list?.files?.map { it.path }?.distinct(), list?.more == true)
}

/** When the work that [d] is about began, on the computer's clock: when its criteria were sent, else the start of the newest turn. */
internal fun AppViewModel.workBegan(paneId: String, d: DoneWhen): Long? =
    if (d.about != null) d.at - hostOffsetMs()
    else if (transcriptPane != paneId) null
    else TurnProof.turns(transcriptItems, transcriptLogTimes, over = true).lastOrNull()?.started

/**
 * Sends [text], as shown, to [checker] and keeps what it was asked. Returns why nothing was sent, or null.
 * [shown]: the pane whose work it is about, as it was when the message was made.
 */
internal fun AppViewModel.sendChallenge(shown: Pane, d: DoneWhen, id: String, criteria: List<Criterion>, checker: Pane, text: String): String? {
    val server = current?.id ?: return "Not connected."
    if (shown.id == checker.id) return "An agent can't check its own work here. Choose another one."
    if (paneIsPrivateForReport(server, shown) == true || paneIsPrivateForReport(server, checker) == true) return CHALLENGE_PRIVATE
    sendReviewed(checker, text, "Not sent. The message is still here.")?.let { return it }
    keepDoneWhen(shown.id, d.copy(challenge = Challenge(id, checker.id, checker.agent, checker.agentName, checker.terminalId, System.currentTimeMillis(), criteria)))
    return null
}

/** The agent asked in [c], while it is still in its pane. */
internal fun AppViewModel.checkerOf(c: Challenge): Pane? = pane(c.pane)?.takeIf { it.agent == c.agent && it.terminalId == c.terminal }

/** Reads the answer to the check of [d] from the checking agent's log and keeps it. Returns why there is none, or null. */
internal suspend fun AppViewModel.readChallenge(paneId: String, d: DoneWhen): String? {
    val c = d.challenge ?: return null
    val server = current?.id ?: return "Not connected."
    val p = checkerOf(c) ?: return "${c.name} is no longer in that pane, so its answer can't be read."
    if (paneIsPrivateForReport(server, p) == true) return "That pane is private now, so its answer stays there."
    if (!hasTranscriptReader(p.id)) return "The app can't read a log of ${c.name}. Open its chat to see the answer."
    val h = herdr ?: return "Not connected."
    val read = try {
        h.transcript(paneForLogRead(p), "", transcriptScript)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    if (read?.ok != true) return "The log of ${c.name} could not be read. Open its chat to see the answer."
    val over = shownStatus(p).let { it == Status.IDLE || it == Status.DONE }
    val answer = Challenges.reply(c, Transcript.merge(emptyList(), read.items, true), over) ?: return "No answer from ${c.name} yet."
    // It can have been changed or asked again while the log was read.
    if (current?.id != server) return null
    doneWhenOf(paneId).firstOrNull { it.id == d.id }?.let { now ->
        now.challenge?.takeIf { it.id == c.id }?.let { keepDoneWhen(paneId, now.copy(challenge = it.copy(answer = answer))) }
    }
    return null
}
