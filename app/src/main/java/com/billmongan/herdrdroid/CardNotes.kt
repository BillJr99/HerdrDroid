package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt

/**
 * 2.3.8: every read between the keys of a note must still be the [card]'s own question. A new question
 * with the same option keys would otherwise take the note and the Enter.
 */
internal fun sameNoteQuestion(card: Prompt, live: Prompt): Boolean {
    if (live.codexQuestion != card.codexQuestion || live.claudeAsk != card.claudeAsk || live.museAsk != card.museAsk) return false
    if (live.question.trim() != card.question.trim()) return false
    if (live.choices.isEmpty()) return true // an open Muse note keeps the highlight, no buttons
    return live.choices.map { it.keys to it.label } == card.choices.map { it.keys to it.label }
}

/** The key that opens the dialog's own note field; null where it has none. */
internal fun dialogNoteKey(live: Prompt): String? = when {
    live.codexQuestion || live.museAsk -> "tab"
    live.claudeAsk -> "n"
    else -> null
}

/** The draft key for [choice] on this question; the question text tells two same-labelled dialogs apart. */
internal fun cardNoteKey(server: String?, paneId: String, prompt: Prompt, choice: Choice): String =
    "$server|$paneId|${prompt.question}|${choice.keys}"
