package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (the user: "it just comes back up again with the same question"): what a card's answer did, read from
 * the screen after its keys.
 *
 * [GONE]: the dialog is no longer on screen (answered), another one took its place, or something else on the
 * screen changed (a next step or tab, new output): the agent took the answer. Nothing is said or sent.
 * [LOST_ENTER]: the very same dialog still shows, the highlight is on the chosen option, the answer's last
 * key was Enter, and nothing else on the screen changed (see [screenOutsideOptions]):
 * the Enter did not land. The app may press Enter once more, under the same occupant and exact-screen check.
 * [WAITING]: the same dialog still shows and nothing else changed, but the extra Enter does not apply (another
 * highlight, an answer that is not a plain Enter on a single-choice menu, or a dialog not wholly on screen):
 * nothing more is pressed, and the card says so ([submitWaitingNote]).
 */
internal enum class SubmitReceipt { GONE, LOST_ENTER, WAITING, UNSURE }

/** Part of the dialog is off screen, so the next one could end in the same rows (2.2.32). */
private val Prompt.partlySeen get() = topOffScreen || rebuiltTallDialog || recoveredClippedApproval

internal fun submitWaitingNote(agent: String, shown: Prompt): String =
    if (shown.partlySeen) "$agent shows a question that ends like the one you answered. Its top is off screen, so the app can't tell if your answer went through. Check it before you answer again."
    else "$agent still shows this question: the answer did not go through. Answer it again here."

/** Whether [shown]'s answer may ever be followed by the one extra Enter: a plain single-choice menu answered with Enter. */
internal fun submitRetryEligible(shown: Prompt, choice: Choice, sentKeys: List<String>?): Boolean =
    sentKeys?.lastOrNull() == "enter" && choice in shown.choices && !isTypedAnswerChoice(choice.label) &&
        !shown.multi && shown.claudeCheckboxAction == null && shown.ompAsk == null && shown.ompForm == null &&
        !shown.openCodeForm && !shown.hermesClarify && !shown.hermesTypedClarify && !shown.codexQuestion &&
        !shown.terminalReview && !shown.historyReviewOnly && !shown.clipped && !shown.partlySeen && !shown.grokAsk &&
        shown.claudeWriteIn == null && shown.copilotOtherInput == null && shown.shownParts().tabs.isEmpty()

/**
 * [before]: the screen the answer's keys were checked against; [after]: the screen read after them, and
 * [afterPrompt] its card (null: no dialog). [shown]: the card answered with [choice] by [sentKeys].
 */
internal fun submitReceipt(before: String, after: String, shown: Prompt, afterPrompt: Prompt?, choice: Choice, sentKeys: List<String>?): SubmitReceipt {
    if (afterPrompt == null || !cardAnswerStillFits(shown, afterPrompt)) return SubmitReceipt.GONE
    // Anything else on the screen changed (a next step, a tab, output): the agent took the answer and moved on.
    if (screenOutsideOptions(before) != screenOutsideOptions(after)) return SubmitReceipt.GONE
    if (!submitRetryEligible(shown, choice, sentKeys)) return SubmitReceipt.WAITING
    return if (afterPrompt.selected == choice.keys) SubmitReceipt.LOST_ENTER else SubmitReceipt.WAITING
}

/**
 * The screen as text with what a lost Enter leaves unchanged taken out: the option rows (the highlight moved there
 * on purpose), each spinner glyph, the dot Claude blinks beside a waiting tool, each running time and token count.
 */
internal fun screenOutsideOptions(raw: String): List<String> = cardRows(stripAnsi(raw))
    .map { it.trimEnd() }
    .filter { MENU_OPTION_ROW.find(it) == null }
    .map { row -> SUBMIT_COUNTER.replace(row.replace(SUBMIT_SPINNER, "*").replace(SUBMIT_DOT, "  "), " T") }
    .dropLastWhile { it.isBlank() }

private val SUBMIT_DOT = Regex("^● ")
private val SUBMIT_SPINNER = Regex("[⠀-⣿]")
private val SUBMIT_COUNTER = Regex("""\s*(?:\b(?:\d+h ?)?(?:\d+m ?)?\d+(?:\.\d+)?[smh]|↓ \d+(?:\.\d+)?[kKmM]?(?= tokens))\b""")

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
