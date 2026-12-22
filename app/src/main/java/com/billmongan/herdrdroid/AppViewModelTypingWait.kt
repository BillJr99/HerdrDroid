package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.harnessSuggestionShown
import kotlinx.coroutines.delay

/** 2.2.32: why a send waits on someone typing at the computer. Never shown: the app waits it out. */
internal const val TYPING_HOLD = "someone was typing in it a moment ago"

/** How long a send waits where it is before it joins the pane's held queue, which waits on as long as typing goes on. */
internal var typingWaitMs = 120_000L
private const val TYPING_POLL_MS = 1_000L

/** One window of the held queue. */
internal var heldWindowMs = 120_000L

/**
 * [first] unless recent typing is all that holds [paneId]: then the screen is [read] again each second until the pane
 * has been quiet, and that read is returned for the caller's own checks. Null when another computer was opened
 * meanwhile, so nothing is judged by another computer's pane of the same id.
 */
internal suspend fun AppViewModel.quietScreen(
    paneId: String, first: String?, server: String? = current?.id, read: suspend () -> String?,
): String? {
    val until = System.currentTimeMillis() + typingWaitMs
    var screen = first
    // [first] is not noted here: only the chat's polling and the reads made while waiting count as seeing typing.
    while (screen != null && holdReasonForPaneRead(paneId, screen) == TYPING_HOLD && System.currentTimeMillis() < until) {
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
        it.isFor(current?.id, paneId) && System.currentTimeMillis() - it.at < 30_000 && words in it.text.filterNot(Char::isWhitespace)
    }
}
