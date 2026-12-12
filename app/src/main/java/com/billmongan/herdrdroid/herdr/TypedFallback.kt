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
     */
    fun freeTextPlan(agent: String, prompt: Prompt, text: String): String? {
        return when (agent.lowercase()) {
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