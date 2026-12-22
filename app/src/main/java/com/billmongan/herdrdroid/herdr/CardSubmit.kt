package com.billmongan.herdrdroid.herdr

/** How [submitUnsureNote] starts. */
internal const val SUBMIT_UNSURE = "The app can't tell if your answer went through."

/**
 * 2.2.32: what a card says when its question still shows after the answer's keys. The keys may have been lost, or this may
 * be the next question with the same words: the screen can't tell the two apart, so nothing more is pressed.
 */
internal fun submitUnsureNote(agent: String): String =
    "$SUBMIT_UNSURE If $agent still asks this 8 seconds after your tap, tap it again here."

/**
 * 2.2.15 ("I can't hit down arrow with any effect in terminal view"): whether a card's key button
 * [key] goes to the pane as a Terminal key. A card shown for reading (Terminal review: the app can't answer it from
 * its buttons) has no card answer to make, so its arrows, Space, Enter, Esc, Tab and digits are the user's own keys
 * for the dialog it shows. Ctrl+C keeps its own path.
 */
internal fun cardKeysGoToTerminal(p: Prompt, key: String): Boolean = p.terminalReview && key != "ctrl+c"

/**
 * Final review of 2.2.15 (agy finding 3): a key from a card shown for reading goes only while a fresh read of the pane
 * shows that very dialog ([expected]), read as a waiting pane or not (a dialog only a waiting pane shows is not taken
 * for "no dialog"), and, when the card named its occupant, the same occupant ([sameOccupant]). A closed dialog (an idle
 * pane), a replaced one, or another agent gets no key.
 */
internal fun reviewKeyFits(expected: Prompt, occupant: Pane?, live: Pane, text: String, version: String?): Boolean {
    if (occupant != null && !sameOccupant(occupant, live)) return false
    val want = expected.forCard()
    return listOf(false, true).any { b -> detectPrompt(text, blocked = b, live.agent, version)?.forCard() == want }
}
