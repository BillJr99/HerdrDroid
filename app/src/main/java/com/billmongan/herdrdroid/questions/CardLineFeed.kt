package com.billmongan.herdrdroid.questions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/*
 * hd-async-questions-1231 part 7: the one [CardLine] per pane, owned here so the card on a pane's chat and
 * the Waiting-for-you list read and write the same open card.
 *
 * The feed is told what each source asks right now: [fileDialog] the live dialog on the pane's screen,
 * [fileChat] the question in the agent's own message, [fileApprovals] the requests in that pane's server
 * queue. A source that stops asking withdraws its card. A card that is open while its source goes away stays
 * in memory, marked gone, so its typed words survive and nothing answers it by accident ([CardLine.markGone]).
 *
 * Nothing here touches Android or SSH; [tick] is bumped on every change so Compose recomposes, and the rules
 * are plain Kotlin and tested on their own.
 */

/**
 * Letters and digits of a question, its tail: the same ask from two sources must land on one identity. Case
 * is kept, because two different questions can differ only in the case of an option or a path.
 */
internal fun cardQuestionKey(question: String): String =
    question.filter { it.isLetterOrDigit() }.takeLast(80)

/** One request of a pane's server queue, as the line sees it. */
data class CardApproval(
    val identity: String,
    val since: Long,
    val blocks: Boolean = false,
    val title: String = "",
)

/**
 * The ordered lines, one per pane key ("server|pane"). [tick] changes on every edit, so a reader that
 * observes it recomposes; the lines themselves are [CardLine], which holds the ordering rules.
 */
class CardLineFeed(private val clock: () -> Long = System::currentTimeMillis) {
    var tick by mutableStateOf(0L)
        private set

    private val lines = LinkedHashMap<String, CardLine>()
    private val dialogIds = HashMap<String, String>()
    private val confirmedDialogs = androidx.compose.runtime.mutableStateMapOf<String, () -> Unit>()
    private val chatIds = HashMap<String, MutableSet<String>>()
    private val approvals = HashMap<String, MutableSet<String>>()
    private val privateQueues = HashMap<String, MutableSet<String>>()

    /** The pane's line, made on first use. */
    fun line(key: String): CardLine = lines.getOrPut(key) { CardLine(clock) }

    /** Every pane key with a line, oldest first. */
    fun keys(): List<String> = lines.keys.toList()

    /**
     * Files the live dialog [question] of [paneId]. A new question never covers the open card: the old one
     * stays open (gone, once it left the screen) and the new one takes its place behind it. A null question
     * withdraws the pane's dialog.
     */
    fun fileDialog(lineKey: String, paneId: String, question: String?, since: Long,
        exact: Boolean = true, title: String = ""): Boolean = changed {
        val id = question?.let { "$paneId|${cardQuestionKey(it)}" }
        val was = dialogIds[lineKey]
        var done = if (question != null) replaceQueueForWords(lineKey, question) else false
        if (was != null && was != id) {
            val received = confirmedDialogs.remove(lineKey)
            if (received == null) done = withdraw(lineKey, was, visible = true)
            else {
                line(lineKey).remove(was)
                received()
                done = true
            }
        }
        if (id == null) {
            dialogIds.remove(lineKey)
        } else {
            dialogIds[lineKey] = id
            done = line(lineKey).arrive(CardItem(id, CardSource.DIALOG, blocks = true, since = since,
                exact = exact, title = title.ifEmpty { question })) || done
        }
        done
    }

    /**
     * Files the question in the agent's own message. It stays in the line until it is answered, you write
     * something newer in that chat, or the agent settles it; a null question withdraws it. Words already
     * typed into the card ([draft], [pick]) come with it, so they are not lost to another arrival.
     * 2.3.24: one pane may hold several cards, so every chat question is filed and only the ones no longer
     * asked are withdrawn.
     */
    fun fileChat(lineKey: String, paneId: String, question: String?, since: Long,
        draft: String = "", pick: String? = null): Boolean = changed {
        val id = question?.let { "$paneId|${cardQuestionKey(it)}" }
        val had = chatIds.getOrPut(lineKey) { HashSet() }
        var done = false
        for (old in had.toList()) {
            if (old == id) continue
            done = withdraw(lineKey, old, visible = id != null) || done
            had -= old
        }
        if (id == null) {
            chatIds.remove(lineKey)
        } else {
            val queued = queueCardId(lineKey, question.orEmpty())
            if (queued != null) {
                // The queue's own card is the one that waits and is answered; the chat copy stays hidden.
                had -= id
                if (id != queued && line(lineKey).item(id) != null) {
                    line(lineKey).remove(id)
                    done = true
                }
            } else {
                had += id
                done = line(lineKey).arrive(CardItem(id, CardSource.CHAT, blocks = false, since = since,
                    title = question.orEmpty(), draft = draft, pick = pick)) || done
            }
        }
        done
    }

    /** One chat card to file into a pane's line, under [id]. */
    data class CardChat(val id: String, val question: String, val since: Long, val draft: String = "", val pick: String? = null)

    /**
     * Files several chat cards at once: every one in [cards] is filed and only an id absent from the list
     * withdraws. The drafts come with them, so a round of filing never drops another card or a typed word.
     */
    fun fileChatList(lineKey: String, cards: List<CardChat>): Boolean = changed {
        val had = chatIds.getOrPut(lineKey) { HashSet() }
        val want = cards.map { it.id }.toHashSet()
        var done = false
        for (old in had.toList()) {
            if (old in want) continue
            done = withdraw(lineKey, old, visible = true) || done
            had -= old
        }
        for (c in cards.sortedBy { it.since }) {
            val queued = queueCardId(lineKey, c.question)
            if (queued != null) {
                // The queue card for these words is the one that answers; this chat copy stays hidden.
                had -= c.id
                if (c.id != queued && line(lineKey).item(c.id) != null) {
                    line(lineKey).remove(c.id)
                    done = true
                }
                continue
            }
            had += c.id
            val prior = line(lineKey).item(c.id)
            if (prior?.source == CardSource.CHAT && prior.state != CardState.ANSWERED &&
                (prior.draft != c.draft || prior.pick != c.pick)) {
                line(lineKey).setPick(c.id, c.pick)
                line(lineKey).setDraft(c.id, c.draft)
                done = true
            }
            done = line(lineKey).arrive(CardItem(c.id, CardSource.CHAT, blocks = false, since = c.since,
                title = c.question, draft = c.draft, pick = c.pick)) || done
        }
        done
    }

    /**
     * Files the pane's server-queue requests. A request no longer in [rows] leaves the line, unless it is
     * answered and still waits for its one Send (part 9).
     */
    fun fileApprovals(lineKey: String, rows: List<CardApproval>): Boolean = changed {
        val want = rows.map { it.identity }.toHashSet()
        val had = approvals.getOrPut(lineKey) { HashSet() }
        var done = false
        for (id in had.toList()) {
            if (id in want) continue
            // An answered one waits for its one Send, whatever the server's list says now. The server
            // dropping it is still a change a reader must see, but the answer stays until [sendAll].
            if (line(lineKey).item(id)?.state == CardState.ANSWERED) {
                had -= id
                done = true
                continue
            }
            line(lineKey).remove(id)
            had -= id
            done = true
        }
        for (row in rows) {
            if (!had.add(row.identity)) continue
            done = line(lineKey).arrive(CardItem(row.identity, CardSource.APPROVAL, blocks = row.blocks,
                since = row.since, title = row.title)) || done
        }
        done
    }

    /**
     * Files the pane's server question-queue rows. A row no longer in [rows] leaves the line unless it was answered.
     * The same words from a chat or a dialog already share the identity, so they stay one card.
     */
    fun fileQueue(lineKey: String, rows: List<CardQueue>): Boolean = changed {
        var done = false
        val want = rows.map { it.identity }.toHashSet()
        privateQueues[lineKey] = rows.filter { it.private }.map { it.identity }.toHashSet()
        for (id in line(lineKey).identities().toList()) {
            val item = line(lineKey).item(id) ?: continue
            if (item.source != CardSource.QUEUE || id in want || item.state == CardState.ANSWERED) continue
            line(lineKey).remove(id)
            done = true
        }
        for (row in rows) {
            // A question already filed from this pane's own live dialog is the same card, whatever the server
            // calls the queue row. A chat copy never wins: the queue's own card shows, so the answer goes to it.
            val id = if (row.private) row.identity else queueJoinId(lineKey, row.title) ?: run {
                done = hideChatForWords(lineKey, row.title) || done
                row.identity
            }
            done = line(lineKey).arrive(CardItem(id, CardSource.QUEUE, blocks = row.blocks, since = row.since,
                exact = true, title = row.title)) || done
        }
        done
    }

    fun dismissQueue(lineKey: String, identities: List<String>): Boolean = changed {
        var done = false
        for (id in identities) {
            val item = line(lineKey).item(id) ?: continue
            if (item.source != CardSource.QUEUE || item.state == CardState.ANSWERED) continue
            line(lineKey).remove(id)
            done = true
        }
        done
    }

    fun openCard(lineKey: String, identity: String): Boolean = changed { line(lineKey).open(identity) }

    /** Answers [identity] and opens what follows; a card whose line changed under the tap confirms nothing. */
    fun answer(lineKey: String, identity: String, generation: Long, draft: String = "", pick: String? = null): Boolean =
        changed { line(lineKey).confirm(identity, generation)?.let { line(lineKey).answer(it.identity, draft, pick) } != null }

    /** Retire only the same withdrawal after a stable read. Leave unsent words selectable while the box is busy. */
    fun retire(lineKey: String, card: CardItem, emptyBox: Boolean): String? {
        val current = line(lineKey).item(card.identity)
        if (current !== card || !card.gone) return null
        val words = unsent(card)
        if (words.isNotEmpty() && !emptyBox) return null
        dismiss(lineKey, card.identity)
        return words.ifEmpty { null }
    }

    fun unsent(card: CardItem): String =
        listOfNotNull(card.draft.takeIf { it.isNotEmpty() }, card.pick).distinct().joinToString("\n")

    internal fun awaitingDialogExit(lineKey: String) = lineKey in confirmedDialogs

    /** A receipt alone may precede a redraw. Wait for this dialog to leave the live screen too. */
    internal fun dialogSent(lineKey: String, id: String, onGone: () -> Unit) {
        if (dialogIds[lineKey] == id && line(lineKey).item(id)?.source == CardSource.DIALOG)
            confirmedDialogs[lineKey] = onGone
    }

    /** An answer that reached the pane must never be recovered as a new message. */
    fun sent(lineKey: String, id: String) {
        val line = line(lineKey)
        if (line.item(id)?.source == CardSource.CHAT) {
            line.remove(id)
            tick++
        }
    }

    /** Takes a gone card off the screen and opens whatever follows it. */
    fun dismiss(lineKey: String, identity: String): Boolean = changed { line(lineKey).dismiss(identity); true }

    /** The cards answered and waiting for the one Send (part 9), oldest first. */
    fun pending(lineKey: String): List<CardItem> = line(lineKey).pending()

    /** Hands the answered cards to one Send and takes them out of the line. */
    fun sendAll(lineKey: String): List<CardItem> {
        val sent = line(lineKey).pending()
        if (sent.isEmpty()) return emptyList()
        line(lineKey).sendAll()
        approvals[lineKey]?.removeAll(sent.map { it.identity }.toSet())
        tick++
        return sent
    }

    /**
     * Takes a queue card off when its words are already a card this pane can show and answer, so the same
     * question does not sit in the line twice. An answered queue card stays until its one Send.
     */
    private fun replaceQueueForWords(lineKey: String, question: String): Boolean {
        val key = cardQuestionKey(question)
        if (key.isEmpty()) return false
        var took = false
        for (item in line(lineKey).order().toList()) {
            if (item.source == CardSource.QUEUE && item.state != CardState.ANSWERED &&
                item.title.isNotBlank() && cardQuestionKey(item.title) == key
            ) {
                line(lineKey).remove(item.identity)
                took = true
            }
        }
        return took
    }

    /**
     * The card a queue row joins: this pane's live dialog with the same words, else the queue's own card.
     * Never the chat copy, which the queue card hides instead.
     */
    private fun queueJoinId(lineKey: String, title: String): String? {
        val key = cardQuestionKey(title)
        if (key.isEmpty()) return null
        val privates = privateQueues[lineKey].orEmpty()
        val order = line(lineKey).order()
        val dialog = order.firstOrNull {
            it.source == CardSource.DIALOG && it.openable && it.title.isNotBlank() &&
                cardQuestionKey(it.title) == key
        }
        if (dialog != null) return dialog.identity
        return order.firstOrNull {
            it.source == CardSource.QUEUE && !it.gone && it.identity !in privates &&
                it.title.isNotBlank() && cardQuestionKey(it.title) == key
        }?.identity
    }

    /** The queue's own card for [title], when one is listed: the chat copy stays hidden behind it. */
    private fun queueCardId(lineKey: String, title: String): String? {
        val key = cardQuestionKey(title)
        if (key.isEmpty()) return null
        val privates = privateQueues[lineKey].orEmpty()
        return line(lineKey).order().firstOrNull {
            it.source == CardSource.QUEUE && !it.gone && it.identity !in privates &&
                it.title.isNotBlank() && cardQuestionKey(it.title) == key
        }?.identity
    }

    /** Takes the pane's chat cards off when the queue carries the same words and no queue card stands in yet. */
    private fun hideChatForWords(lineKey: String, title: String): Boolean {
        val key = cardQuestionKey(title)
        if (key.isEmpty()) return false
        val order = line(lineKey).order()
        if (order.any {
            it.source == CardSource.QUEUE && !it.gone && it.title.isNotBlank() && cardQuestionKey(it.title) == key
        }) return false
        var hid = false
        for (item in order.toList()) {
            if (item.source == CardSource.CHAT && item.state != CardState.ANSWERED &&
                item.title.isNotBlank() && cardQuestionKey(item.title) == key
            ) {
                line(lineKey).remove(item.identity)
                hid = true
            }
        }
        return hid
    }

    /**
     * Takes a source's card out. An answered one waits for its one Send and is never dropped here. A card
     * the source left while it was open stays on screen, marked gone, so [visible] keeps its typed words.
     */
    private fun withdraw(lineKey: String, id: String, visible: Boolean): Boolean {
        val item = line(lineKey).item(id) ?: return false
        if (item.state == CardState.ANSWERED) return false
        if (visible || item.draft.isNotEmpty() || item.pick != null) line(lineKey).markGone(id) else line(lineKey).remove(id)
        return true
    }

    private fun changed(block: () -> Boolean): Boolean {
        val did = block()
        if (did) tick++
        return did
    }
}
