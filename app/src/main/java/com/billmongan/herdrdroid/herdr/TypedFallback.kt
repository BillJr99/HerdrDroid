package com.billmongan.herdrdroid.herdr

/**
 * 2.2.17 (card hd2217-question-free-text): fallback typed answer key sequences for harnesses
 * that don't have a built-in typed row but should offer a "Type a different answer" button.
 * Based on real captures and existing patterns in FreeText2215.kt.
 */
object TypedFallback {
    
    /**
     * Returns the key sequence to send a typed answer for a given harness, or null if no
     * proven typed path exists.
     */
    fun freeTextPlan(agent: String, prompt: Prompt, text: String): List<String>? {
        return when (agent.lowercase()) {
            "claude" -> claudeKeys(prompt, text)
            "codex" -> codexKeys(prompt, text)
            "grok" -> grokKeys(prompt, text)
            "copilot" -> copilotKeys(prompt, text)
            "omp" -> ompKeys(prompt, text)
            "opencode" -> opencodeKeys(prompt, text)
            "agy" -> agyKeys(prompt, text)
            else -> null
        }
    }
    
    private fun claudeKeys(prompt: Prompt, text: String): List<String> {
        // Claude: Select "Type something." row, type text, Enter
        return listOf("down", "down", "down", "enter", text, "enter")
    }
    
    private fun codexKeys(prompt: Prompt, text: String): List<String> {
        // Codex: Select "None of the above" row, type text in notes field, Enter
        return listOf("down", "down", "down", "down", "tab", text, "enter")
    }
    
    private fun grokKeys(prompt: Prompt, text: String): List<String> {
        // Grok: Press "z", type text, Enter
        return listOf("z", text, "enter")
    }
    
    private fun copilotKeys(prompt: Prompt, text: String): List<String> {
        // Copilot: Select "Other" row first, type text in box, Enter
        return listOf("down", "down", "down", "enter", text, "enter")
    }
    
    private fun ompKeys(prompt: Prompt, text: String): List<String> {
        // OMP: Select "Other" row, type text, Enter
        return listOf("down", "down", "down", "down", "enter", text, "enter")
    }
    
    private fun opencodeKeys(prompt: Prompt, text: String): List<String> {
        // OpenCode: Select numbered row with custom text, type text, Enter
        // Find the typed row (usually the last numbered choice)
        val typedRow = prompt.choices.lastOrNull { isTypedAnswerChoice(it.label) }
        val index = prompt.choices.indexOf(typedRow)
        if (index >= 0) {
            val downs = (0 until index).map { "down" }
            return downs + "enter" + text + "enter"
        }
        return null
    }
    
    private fun agyKeys(prompt: Prompt, text: String): List<String> {
        // AGY: Select "Write-in..." row, type text, Enter
        return listOf("down", "down", "down", "down", "enter", text, "enter")
    }
}