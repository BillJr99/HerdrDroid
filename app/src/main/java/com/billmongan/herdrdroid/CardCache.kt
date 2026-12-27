package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.sameOmpBox
import com.billmongan.herdrdroid.herdr.keepOmpCommand
import com.billmongan.herdrdroid.questions.GoneConfirm
import com.billmongan.herdrdroid.questions.adviceRequestOut

import androidx.compose.runtime.mutableStateMapOf
import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.claudeAskActivity
import com.billmongan.herdrdroid.herdr.claudeChatAnswerFits
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isOpenCode
import com.billmongan.herdrdroid.herdr.questionRead
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText

/** A question as some read last showed it, with the pane it was read from and that read's [screen] (for its layout only). */
internal data class CachedCard(val pane: Pane, val prompt: Prompt, val screen: String, val at: Long)

/**
 * 2.2.20 (asked for: "cache the question cards in memory so they can appear immediately when I switch to them"): the last
 * question read in each pane. Memory only. Every read the app already makes feeds it, and nothing is ever sent on its
 * word: an answer reads the live screen first ([HeldAnswer]).
 */
internal class CardCache(private val clock: () -> Long = android.os.SystemClock::elapsedRealtime) {
    private val cards = mutableStateMapOf<String, CachedCard>()
    /** Consecutive no-question reads per `server|pane`, so one redraw never blinks an open card away. */
    internal val goneConfirm = GoneConfirm(clock)
    private fun key(server: String, pane: String) = "$server|$pane"

    fun put(server: String, card: CachedCard) {
        if (cards.size >= MAX) cards.minByOrNull { it.value.at }?.let { cards.remove(it.key) }
        val prompt = if (card.prompt.ompApproval)
            card.prompt.keepOmpCommand(get(server, card.pane.id, card.pane)?.prompt) else card.prompt
        cards[key(server, card.pane.id)] = if (prompt === card.prompt) card else card.copy(prompt = prompt)
    }

    /** The card kept for the pane, when [now] (the pane as listed; null when it is not) can still be asking it. */
    fun get(server: String, pane: String, now: Pane?): CachedCard? = cards[key(server, pane)]?.takeIf { c ->
        (now == null || c.fits(now)) &&
            // An approval read while herdr calls the agent working has no status to end it, so it is only good for a moment.
            (c.pane.status == Status.NEEDS_YOU || clock() - c.at < UNCONFIRMED_MS)
    }

    /** When the pane's card was last read, however old that is. */
    fun seenAt(server: String, pane: String): Long? = cards[key(server, pane)]?.at

    /** hd237-advice-in-place: the last card whatever the pane's status now, for the pending-request hold only. */
    fun peek(server: String, pane: String): CachedCard? = cards[key(server, pane)]

    private fun CachedCard.fits(now: Pane) = now.sameCardOccupant(pane) &&
        (pane.status != Status.NEEDS_YOU || now.status == Status.NEEDS_YOU || now.status == Status.UNKNOWN)

    fun drop(server: String, pane: String) { cards.remove(key(server, pane)) }

    /** Drops the card kept under a `server|pane` [key], as the Questions feed's explicit re-read asks. */
    fun dropKey(key: String) { cards.remove(key) }

    fun dropServer(server: String) { cards.keys.filter { it.startsWith("$server|") }.forEach(cards::remove) }

    fun clear() = cards.clear()

    /** A fresh pane list: an agent that stopped waiting, was replaced or (in a [complete] list) is gone takes its card with it. */
    fun listed(server: String, panes: List<Pane>, complete: Boolean) {
        cards.entries.filter { it.key.startsWith("$server|") }.forEach { (k, c) ->
            val now = panes.firstOrNull { it.id == c.pane.id }
            if (if (now == null) complete else !c.fits(now)) cards.remove(k)
        }
    }

    companion object {
        const val MAX = 64
        const val UNCONFIRMED_MS = 15_000L
    }
}

private fun Prompt.worthKeeping() = choices.isNotEmpty() && !terminalReview && !historyReviewOnly && !clipped &&
    !readingQuestion && !unreadQuestion

internal fun sameAsk(a: Prompt, b: Prompt) = sameOmpBox(a, b) || cardAnswerStillFits(a, b) || claudeChatAnswerFits(a, b)

/** Keep the full card for display only when a shorter read still shows the same question rows and every option. */
private fun Prompt.coversTail(tail: Prompt): Boolean {
    if (!tail.topOffScreen || !tail.claudeAsk || !claudeAsk || topOffScreen || shownParts().tabs.size != 1 ||
        choices != tail.choices || selected != tail.selected || preview != tail.preview) return false
    val rows = tail.dialogRows?.rows ?: return false
    val visible = rows.dropWhile(::claudeAskActivity)
    return visible.firstOrNull()?.startsWith("│ ") == true && dialogRows?.rows?.takeLast(visible.size) == visible
}

/** A confirmed read of [pane] showed [prompt] (null for none). */
internal fun AppViewModel.rememberCard(server: String, pane: Pane, prompt: Prompt?, screen: String,
    readAt: Long = android.os.SystemClock.elapsedRealtime()) {
    val key = "$server|${pane.id}"
    if (prompt == null || !prompt.worthKeeping()) {
        // hd237-advice-in-place: the typed request covers the dialog, so the read sees no question. The kept
        // card stands while its recommendation is still out; anything else really closes it.
        if (prompt == null && cardCache.peek(server, pane.id)?.let { adviceRequestOut(server, pane.id, it.prompt) } == true) return
        // A redraw can hide a question for a moment: the first read without one keeps the open
        // card, the next consecutive one drops it.
        if (pane.status == Status.NEEDS_YOU && cardCache.get(server, pane.id, pane) != null && !cardCache.goneConfirm.confirm(key)) return
        cardCache.drop(server, pane.id)
        return
    }
    cardCache.goneConfirm.reset(key)
    // The agent may not have redrawn yet: the card just answered is not a question to come back to.
    if (recentAnswerAge(server, pane.id) { sameAsk(it, prompt) } != null) return
    val full = if (prompt.topOffScreen) cardCache.get(server, pane.id, pane)?.takeIf { it.prompt.coversTail(prompt) } else null
    cardCache.put(server, full?.copy(at = readAt) ?: CachedCard(pane, prompt, screen, readAt))
}

/** What the open pane's read showed, confirmed or not yet. */
internal fun AppViewModel.rememberOpenCard(server: String?, paneId: String, prompt: Prompt?, shows: CardShows, screen: String) {
    val pane = server?.let { paneOn(it, paneId) } ?: return
    when (shows) {
        CardShows.CARD, CardShows.NONE -> {
            rememberCard(server, pane, prompt, screen)
            if (prompt == null) questionClosed(server, pane, screen)
        }
        // Another question is being drawn: the old one is over, whatever the next read says.
        CardShows.READING -> cardCache.get(server, paneId, pane)?.let { old ->
            cardCache.goneConfirm.reset("$server|$paneId")
            if (prompt != null && prompt.worthKeeping()) {
                if (!sameAsk(old.prompt, prompt) && !old.prompt.coversTail(prompt)) cardCache.drop(server, paneId)
                // 2.2.32: the same question, still open while rows around it move: seen now.
                else cardCache.put(server, old.copy(at = android.os.SystemClock.elapsedRealtime()))
            }
        }
        CardShows.UNREAD -> Unit
    }
}

/**
 * The entry point for background readers: [rows] is the live screen of [pane] (not joined scrollback), read at [readAt]
 * ([android.os.SystemClock.elapsedRealtime] when the read began), with [pane] as it was listed then and the [occupant]
 * the read was made for. Its question is kept only when the screen alone proves the dialog whole; anything else leaves
 * the cache as it is. It only fills the memory: it never confirms a card and never counts towards a failed question
 * ([com.billmongan.herdrdroid.herdr.QuestionReads]). Main thread.
 */
internal fun AppViewModel.onPaneText(server: String, pane: Pane, occupant: Occupant, rows: String, readAt: Long) {
    if (occupant != Occupant.of(pane) || paneOn(server, pane.id)?.let { Occupant.of(it) != occupant } == true) return
    if ((cardCache.get(server, pane.id, pane)?.at ?: Long.MIN_VALUE) > readAt) return // a newer read was faster
    // These agents' cards need the screen's styles or a read of their own.
    if (isOpenCode(pane.agent) || pane.agent?.lowercase() in setOf("muse", "vibe") || requiresLivePiQuestion(pane)) return
    val blocked = pane.status == Status.NEEDS_YOU
    val screen = sanitizeLivePaneText(rows)
    val version = versionFor(server, pane.agent)
    val detected = detectPrompt(screen, blocked, pane.agent, version)?.forCard()
    if (detected == null) {
        // hd237-advice-in-place: the typed request covers the dialog, so the read sees no question. The kept card
        // stands while its recommendation is still out; anything else really closes it.
        val kept = cardCache.peek(server, pane.id)?.takeIf { adviceRequestOut(server, pane.id, it.prompt) }
        if (kept == null) questionClosed(server, pane, screen)
        return
    }
    val prompt = detected
    val read = questionRead(screen, prompt, pane.agent, version, blocked)
    if (read.topped && read.complete && !read.refused && prompt.worthKeeping()) rememberCard(server, pane, prompt, screen, readAt)
}

/**
 * The card to draw for the open pane before its fresh read has settled, or while it can't be read: the kept one.
 * A confirmed card replaces it unless the pane now shows only the end of the same question.
 */
internal fun AppViewModel.instantCard(paneId: String): CachedCard? {
    val server = current?.id ?: return null
    val decision = cardDecisions["$server|$paneId"]
    val shows = decision?.verdict?.shows
    val now = paneOn(server, paneId)
    // 2.2.33: the stream saw it asked after the last read of the open pane, which shows no card: it needn't wait for the next one.
    fun askedSince() = shows != CardShows.CARD && now?.status == Status.NEEDS_YOU &&
        (cardCache.seenAt(server, paneId) ?: 0L) > (paneReader.openRead["$server|$paneId"] ?: 0L)
    val cached = cardCache.get(server, paneId, now)
        // hd237-advice-in-place: herdr stopped calling the pane blocked while the request was typed in; the kept
        // card still stands while its recommendation is out.
        ?: cardCache.peek(server, paneId)?.takeIf { adviceRequestOut(server, paneId, it.prompt) }
        ?: return null
    // hd237-advice-in-place: while this very question's recommendation is out, a screen that changed under the
    // typed notice does not take the kept card away.
    val advicePending = cached.prompt.let { adviceRequestOut(server, paneId, it) }
    if (!advicePending && paneTextPane == paneId && paneText.isNotEmpty() && paneReadProblem == null && shows != CardShows.READING && !askedSince()) {
        if (shows != CardShows.CARD || decision?.parsed?.let { cached.prompt.coversTail(it) } != true) return null
    }
    if (now == null && serverLive(server)) return null
    // hd237-advice-in-place: the read under the typed notice says the dialog ended, but the recommendation is
    // still out, so the card stands until a suggestion comes back or the screen really stops asking.
    if (advicePending) return cached
    return cached.takeUnless {
        val last = questionsFor(paneId).lastOrNull()
        last?.state == com.billmongan.herdrdroid.transcript.QState.ANSWERED &&
            com.billmongan.herdrdroid.transcript.QuestionLog.coveredByCard(last, cached.prompt, last)
    }
}
