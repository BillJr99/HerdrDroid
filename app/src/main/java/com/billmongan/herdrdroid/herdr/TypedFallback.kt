package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 (card hd2217-question-free-text; card hd2217-safe-answers): the safe-answer guard.
 *
 * Free text is never sent into a dialog prompt. Once a Prompt is detected, answers go only as
 * the keys of a detected option ([menuKeys]), except where the detector itself marks a text
 * field: a typed-answer row ("Type something.", Copilot's Other, a write-in) whose text is
 * answered by its harness's own verified path; a zero-choice prompt, which has nothing to
 * choose between and is a plain composer. A captured case (Junie trust typed "u" plus part of
 * the answer into its dialog) shows what unbound text does there, so [freeTextPlan] refuses it
 * on every choice prompt, whatever the harness.
 */
object TypedFallback {

    /**
     * Returns [text] only for a prompt with no choices (the ordinary composer path), never for
     * a choice prompt. Permission and structured-approval prompts are refused on choice grounds
     * alike; their typed rows go through `answerTyped`'s verified per-harness paths.
     */
    fun freeTextPlan(agent: String, prompt: Prompt, text: String): String? =
        if (prompt.choices.isEmpty()) text else null

    /**
     * The short preview a choice names before it is sent, like "Send: Down, Enter -> Yes,
     * proceed", built from the same [menuKeys] the send itself uses. An option no key reaches
     * says to choose it on the card instead of inventing a send.
     */
    fun unboundTypedPreview(prompt: Prompt, choice: Choice): String {
        val keys = menuKeys(prompt, choice) ?: return "Choose this option on the card"
        val names = keys.map {
            when (it) {
                "up" -> "Up"; "down" -> "Down"; "left" -> "Left"; "right" -> "Right"
                "enter" -> "Enter"; "esc" -> "Esc"; "space" -> "Space"; "tab" -> "Tab"
                else -> it.replaceFirstChar { c -> c.uppercaseChar() }
            }
        }
        return "Send: ${names.joinToString(", ")} -> ${shownChoiceLabel(prompt.choices, choice, prompt.copilotAsk)}"
    }
}
