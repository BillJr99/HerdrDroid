package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 (card hd2217-question-free-text): fallback typed answer for harnesses
 * that don't have a built-in typed row but should offer a "Type a different answer" button.
 * Based on real captures and existing patterns in FreeText2215.kt.
 */
object TypedFallback {

    /**
     * Returns the typed answer text for a given harness, or null if no
     * proven typed path exists.
     *
     * 2.2.17 cheap review: the plan must match what [com.billmongan.herdrdroid.AppViewModel.answerTyped]
     * actually accepts unbound. It refuses text for these prompts (OMP's approval box most of all), so
     * they get no plan and the card offers no button that could not send. The agent name is canonicalized
     * here too ([canonicalAgent], with Oh My Pi's spaced label folded in), so a display name ("Antigravity",
     * "Oh My Pi") reaches its own branch.
     */
    fun freeTextPlan(agent: String, prompt: Prompt, text: String): String? {
        if (prompt.codexQueued || prompt.guardedShortcutApproval || prompt.claudeWriteIn != null ||
            prompt.copilotAsk || prompt.grokAsk || prompt.hermesTypedClarify ||
            prompt.openCodeQuestionFrame != null || prompt.ompApproval || prompt.ompForm != null ||
            prompt.ompAsk != null) return null
        val id = if (agent.trim().equals("oh my pi", ignoreCase = true)) "omp" else canonicalAgent(agent)
        return when (id) {
            "claude" -> text
            "codex" -> text
            "grok" -> text
            "copilot" -> text
            "omp" -> text
            "opencode" -> text
            "agy" -> text
            else -> null
        }
    }
}
