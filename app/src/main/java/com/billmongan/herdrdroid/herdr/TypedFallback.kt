package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 (card hd2217-question-free-text): fallback typed answer for harnesses
 * that don't have a built-in typed row but have a proven raw-text-plus-Enter
 * path. Based on real captures and existing patterns in FreeText2215.kt.
 */
object TypedFallback {

    /**
     * Returns the typed answer text for a given harness, or null if no
     * proven unbound typed path exists.
     *
     * Permission and structured-approval prompts (including [Prompt.openCodePermission] and
     * [Prompt.ompApproval]) are excluded because raw text followed by Enter would bypass
     * choice/focus guards. Only harnesses with a captured and ViewModel-tested raw-text-plus-Enter
     * path are enabled; unproven harnesses remain disabled until captured.
     */
    fun freeTextPlan(agent: String, prompt: Prompt, text: String): String? {
        if (prompt.codexQueued || prompt.guardedShortcutApproval || prompt.claudeWriteIn != null ||
            prompt.copilotAsk || prompt.grokAsk || prompt.hermesTypedClarify ||
            prompt.openCodeQuestionFrame != null || prompt.openCodePermission ||
            prompt.ompApproval || prompt.ompForm != null || prompt.ompAsk != null) return null
        val trimmed = agent.trim()
        val id = when {
            trimmed.equals("oh my pi", ignoreCase = true) -> "omp"
            trimmed.equals("claude code", ignoreCase = true) -> "claude"
            else -> canonicalAgent(trimmed)
        }
        return when (id) {
            "claude" -> text
            else -> null
        }
    }
}
