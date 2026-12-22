package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.harnessSuggestionShown
import kotlinx.coroutines.delay

/** 2.2.32: why a send waits on someone typing at the computer. Not shown for a short wait. */
internal const val TYPING_HOLD = "someone was typing in it a moment ago"

/** How long a send waits where it is before it joins the pane's held queue; typing is shown only after this long. */
internal var typingWaitMs = 120_000L
private const val TYPING_POLL_MS = 1_000L

/** One window of the held queue. */
internal var heldWindowMs = 120_000L

/** The reason shown for a message queued [at] that time and held for [held]: one that passes by itself only after a while. */
internal fun shownHold(held: String?, at: Long): String? =
    held?.takeUnless { passingHold(it) && System.currentTimeMillis() - at < typingWaitMs }

/**
 * [first] unless recent typing is all that holds [paneId]: then the screen is [read] again each second until the pane
 * has been quiet, and that read is returned for the caller's own checks. It also ends as soon as anything else
 * asks for the pane (a card answer, another send): the message then waits in the held queue. A pane of a computer
 * other than the open one is not waited for, since the typing noted here is the open one's. Null when another
 * computer was opened meanwhile, so nothing is judged by another computer's pane of the same id.
 */
internal suspend fun AppViewModel.quietScreen(
    paneId: String, first: String?, server: String? = current?.id, read: suspend () -> String?,
): String? {
    if (server != current?.id) return first
    val until = System.currentTimeMillis() + typingWaitMs
    var screen = first
    // [first] is not noted here: only the chat's polling and the reads made while waiting count as seeing typing.
    while (screen != null && holdReasonForPaneRead(paneId, screen) == TYPING_HOLD && System.currentTimeMillis() < until &&
        !paneDispatch.wanted(server.orEmpty() to paneId)
    ) {
        delay(TYPING_POLL_MS)
        screen = if (current?.id == server) read() else null
        screen?.let { noteInputLineForPaneRead(paneId, it) }
    }
    return screen
}

/** The input line shows what the app typed a moment ago, or the agent's own suggestion: neither is someone typing. */
internal fun AppViewModel.notTyping(paneId: String, line: String, screen: String, agent: String?): Boolean {
    val words = line.filterNot(Char::isWhitespace)
    return harnessSuggestionShown(screen, agent) || pendingSends.any {
        it.isFor(current?.id, paneId) && System.currentTimeMillis() - it.wrote.get() < 30_000 && it.text.filterNot(Char::isWhitespace).startsWith(words)
    }
}
