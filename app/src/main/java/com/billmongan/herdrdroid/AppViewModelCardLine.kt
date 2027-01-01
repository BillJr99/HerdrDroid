package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.questions.CardApproval
import com.billmongan.herdrdroid.questions.CardItem

/*
 * hd-async-questions-1231 part 7: the one question line's app-side door. [AppViewModel.cardLine] owns the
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

/** Files the live dialog [question] of [paneId]; a null question withdraws it. */
internal fun AppViewModel.fileCardDialog(paneId: String, question: String?, since: Long,
    exact: Boolean = true, title: String = ""): Boolean =
    cardLine.fileDialog(cardLineKey(current?.id, paneId), paneId, question, since, exact, title)

/**
 * Files the question in the agent's own message. It waits until it is answered, you write something newer in
 * that chat, or the agent settles it; [draft] and [pick] are the words and choice already given to its card.
 */
internal fun AppViewModel.fileCardChat(paneId: String, question: String?, since: Long,
    draft: String = "", pick: String? = null): Boolean =
    cardLine.fileChat(cardLineKey(current?.id, paneId), paneId, question, since, draft, pick)

/** Files one pane's server-queue requests, so approvals stand in the same line as its chat and dialog questions. */
internal fun AppViewModel.fileCardApprovals(serverId: String, paneId: String, rows: List<CardApproval>): Boolean =
    cardLine.fileApprovals(cardLineKey(serverId, paneId), rows)

/** The pane's open card, the one both views show. */
internal fun AppViewModel.cardLineOpenCard(serverId: String?, paneId: String): CardItem? =
    cardLine.line(cardLineKey(serverId, paneId)).open()

/** 1-based place of the open card among the pane's openable cards, and how many there are. */
internal fun AppViewModel.cardLinePlace(serverId: String?, paneId: String): Pair<Int, Int> {
    val line = cardLine.line(cardLineKey(serverId, paneId))
    val open = line.open()
    return (open?.let { line.place(it.identity) } ?: 0) to line.openableCount()
}

/** Opens the next card in the pane's line, without answering the open one. */
internal fun AppViewModel.cardLineNext(serverId: String?, paneId: String): Boolean =
    cardLine.nextCard(cardLineKey(serverId, paneId))

/** Skips the open card to the end of the line and opens what follows it. */
internal fun AppViewModel.cardLineSkip(serverId: String?, paneId: String): Boolean =
    cardLine.skipCard(cardLineKey(serverId, paneId))

/** Opens a named card of the pane's line (the Waiting-for-you list's own row). */
internal fun AppViewModel.cardLineOpen(serverId: String?, paneId: String, identity: String): Boolean =
    cardLine.openCard(cardLineKey(serverId, paneId), identity)

/** Takes a card whose source went away off the screen and opens what follows it. */
internal fun AppViewModel.cardLineDismiss(serverId: String?, paneId: String, identity: String): Boolean =
    cardLine.dismiss(cardLineKey(serverId, paneId), identity)

/**
 * The card a tap was drawn for, only while it is still that card. A tap carries the identity and the
 * generation of the card it was drawn for; if the line changed between finger down and up, this is false and
 * nothing is answered, so no tap lands on the wrong card.
 */
internal fun AppViewModel.confirmCardTap(serverId: String?, paneId: String, identity: String, generation: Long): Boolean =
    cardLine.line(cardLineKey(serverId, paneId)).confirm(identity, generation) != null

/** Answers the card a tap was drawn for, with the words and the pick it carries. */
internal fun AppViewModel.answerCard(serverId: String?, paneId: String, identity: String, generation: Long,
    draft: String = "", pick: String? = null): Boolean =
    cardLine.answer(cardLineKey(serverId, paneId), identity, generation, draft, pick)
