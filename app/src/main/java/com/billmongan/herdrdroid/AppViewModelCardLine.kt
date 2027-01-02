package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.CardApproval
import com.billmongan.herdrdroid.questions.CardQueue
import com.billmongan.herdrdroid.questions.QuestionAnswer
import com.billmongan.herdrdroid.questions.QuestionItem
import com.billmongan.herdrdroid.questions.QuestionSaid
import com.billmongan.herdrdroid.questions.questionAnswer
import com.billmongan.herdrdroid.questions.questionSaid

/*
 * hd-async-questions-1231 part 7: the one question line's app-side door. [WaitingOnYou.cardLine] owns the
 * lines; every screen reads and writes the same one, so a card opened in a pane's chat is the same open card
 * the Waiting-for-you list shows, and a new question waits behind it instead of covering it.
 *
 * A line is keyed "server|pane". A card's identity is its question, so the same ask from a chat, a dialog or
 * an approval queue is one item; [com.billmongan.herdrdroid.questions.CardSource.QUEUE] is left for the server
 * question queue, which files in later.
 */

/** The pane's line key: its server and pane, the same string every screen uses. */
internal fun cardLineKey(serverId: String?, paneId: String): String = "$serverId|$paneId"

/** The identity a question's card carries: the pane and the question's own letters and digits. */
internal fun cardIdentity(paneId: String, question: String): String =
    "$paneId|${com.billmongan.herdrdroid.questions.cardQuestionKey(question)}"

/** A missing parse during a redraw cannot release a confirmed dialog's duplicate-send guard. */
internal fun AppViewModel.fileCardDialog(paneId: String, question: String?, since: Long,
    exact: Boolean = true, title: String = ""): Boolean {
    val key = cardLineKey(current?.id, paneId)
    val feed = waiting.cardLine
    if (question == null && feed.awaitingDialogExit(key)) {
        val target = paneTextTarget ?: return false
        if (paneReadProblem != null || paneTextPane != paneId || target.pane.id != paneId ||
            !target.isCurrent(target.client) || target.pane.scrollOffset != 0 || target.pane.agent != "claude" ||
            !com.billmongan.herdrdroid.herdr.claudeComposerConfirmedEmpty(paneText) ||
            com.billmongan.herdrdroid.herdr.hasRealDialogSignal(paneText, "claude")) return false
    }
    return feed.fileDialog(key, paneId, question, since, exact, title)
}

/**
 * Files the question in the agent's own message. It waits until it is answered, you write something newer in
 * that chat, or the agent settles it; [draft] and [pick] are the words and choice already given to its card.
 */
internal fun AppViewModel.fileCardChat(paneId: String, question: String?, since: Long,
    draft: String = "", pick: String? = null): Boolean =
    waiting.cardLine.fileChat(cardLineKey(current?.id, paneId), paneId, question, since, draft, pick)

/**
 * The cards of one pane by their identity in its line, oldest first. It is the question's words, so that a dialog with the
 * same question is the same card; only a second card with the very same words, over another list, needs its mark as well.
 */
internal fun proseCards(paneId: String, waits: List<ProseWait>): Map<String, ProseWait> = LinkedHashMap<String, ProseWait>().apply {
    for (w in waits) cardIdentity(paneId, w.question.words).let { put(if (it in this) "$it|${w.mark.substringBefore('/')}" else it, w) }
}

/** Files all of a pane's chat cards in one round, so none is withdrawn as another arrives. */
internal fun AppViewModel.fileCardChats(paneId: String, cards: List<com.billmongan.herdrdroid.questions.CardLineFeed.CardChat>): Boolean =
    waiting.cardLine.fileChatList(cardLineKey(current?.id, paneId), cards)

/** Files one pane's server-queue requests, so approvals stand in the same line as its chat and dialog questions. */
internal fun AppViewModel.fileCardApprovals(serverId: String, paneId: String, rows: List<CardApproval>): Boolean =
    waiting.cardLine.fileApprovals(cardLineKey(serverId, paneId), rows)

/** Files one pane's question-queue rows into the same one line. */
internal fun AppViewModel.fileCardQueue(serverId: String, paneId: String, rows: List<CardQueue>): Boolean =
    waiting.cardLine.fileQueue(cardLineKey(serverId, paneId), rows)

/** Takes question cards that the queue no longer holds off the line. */
internal fun AppViewModel.dismissCardQueue(serverId: String, paneId: String, identities: List<String>): Boolean =
    waiting.cardLine.dismissQueue(cardLineKey(serverId, paneId), identities)

/**
 * Sends one answer for [item], once. Success only after the tool confirms it; a refusal names a closed or changed
 * question. No code and nothing that reads like an approval of a command.
 */
internal suspend fun AppViewModel.sendQuestionAnswer(serverId: String, item: QuestionItem, answers: List<QuestionAnswer>): QuestionSaid {
    val queue = waiting.questionRows
    if (!queue.start(serverId, item)) return QuestionSaid.Refused("check the current card")
    try {
        val client = clientFor(serverId)
        val connection = client?.connectionIdentity
        val reply = try {
            if (connection == null) null else client.questionAnswer(connection, item, answers)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        val said = reply?.let { questionSaid(it, item.id) }
        if (said == QuestionSaid.Accepted) queue.accepted(this, serverId, item)
        else {
            queue.unconfirmed[com.billmongan.herdrdroid.questions.questionIdentity(serverId, item)] = true
            queue.round(this, serverId, servers.firstOrNull { it.id == serverId }?.label ?: serverId)
        }
        return said ?: QuestionSaid.Refused("the connection ended before confirmation")
    } finally {
        queue.finish(serverId, item)
    }
}

/**
 * The card a tap was drawn for, only while it is still that card. A tap carries the identity and the
 * generation of the card it was drawn for; if the line changed between finger down and up, this is false and
 * nothing is answered, so no tap lands on the wrong card.
 */
internal fun AppViewModel.confirmCardTap(serverId: String?, paneId: String, identity: String, generation: Long): Boolean =
    waiting.cardLine.line(cardLineKey(serverId, paneId)).confirm(identity, generation) != null

/** Opens the next card in the pane's line, without answering the open one. */
internal fun AppViewModel.cardLineNext(serverId: String?, paneId: String): Boolean =
    waiting.cardLine.nextCard(cardLineKey(serverId, paneId))

/** Skips the open card to the end of the line and opens what follows it. */
internal fun AppViewModel.cardLineSkip(serverId: String?, paneId: String): Boolean =
    waiting.cardLine.skipCard(cardLineKey(serverId, paneId))

/** Takes a gone card off the screen and opens whatever follows it. */
internal fun AppViewModel.cardLineDismiss(serverId: String?, paneId: String, identity: String): Boolean =
    waiting.cardLine.dismiss(cardLineKey(serverId, paneId), identity)
