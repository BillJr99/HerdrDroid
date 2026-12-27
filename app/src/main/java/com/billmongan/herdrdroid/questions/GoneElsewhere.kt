package com.billmongan.herdrdroid.questions

/**
 * 2.3.6 (hd236-gone-elsewhere, points 10 and 11 of brief-10): a question answered elsewhere must
 * leave Chat and Waiting on you at once, within one normal poll and at most 2 s after the server
 * shows no question. Two cooperating halves:
 *
 * - A queue read that confirms a row gone (decided elsewhere, or absent from a good read) drops
 *   the pane's chat card in the same round that drops its list row: one source clears both.
 * - A screen read that shows no question no longer drops an open card at once: the first such
 *   read keeps it ([GoneConfirm]), the next consecutive one drops it. A redraw hiding the
 *   question for a moment (a half-drawn frame, a spinner) therefore never blinks an open card,
 *   while a truly answered question costs one quick second read, never a long hold.
 */
internal class GoneConfirm(private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    private val firstSeen = HashMap<String, Long>()

    /**
     * A read showing no question for [key] (`server|pane`): false the first time (the card stays),
     * true when the previous such sighting is still inside [CONFIRM_WINDOW_MS]. Anything else
     * (a question found, a failed read) must call [reset].
     */
    fun confirm(key: String): Boolean {
        val now = clock()
        val first = firstSeen[key]
        return if (first == null || now - first > CONFIRM_WINDOW_MS) {
            firstSeen[key] = now
            false
        } else {
            firstSeen.remove(key)
            true
        }
    }

    fun reset(key: String) {
        firstSeen.remove(key)
    }

    companion object {
        /** Two rounds a minute apart still confirm (background polls); older sightings start over. */
        const val CONFIRM_WINDOW_MS = 120_000L
    }
}

/**
 * Whether the queue's verdict on [rowId] drops its card: decided elsewhere and absent from the
 * fresh list. A new question under the same id keeps the card; its own reads manage it.
 */
internal fun shouldDropResolvedCard(fresh: List<AskItem>, rowId: String, decided: AskDecided?): Boolean =
    decided != null && fresh.none { it.id == rowId }

/** What a tap on a card the server already closed says: where it went, or that it is gone. */
internal fun alreadyTextForTap(decided: AskDecided?): String = decided?.let(::alreadyText) ?: ASK_GONE
