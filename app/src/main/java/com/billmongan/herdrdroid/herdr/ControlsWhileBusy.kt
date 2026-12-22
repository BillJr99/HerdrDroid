package com.billmongan.herdrdroid.herdr

/** 2.2.33: what a pane control changes. A pane keeps one waiting choice per control; a newer one replaces it. */
enum class PaneControl { MODE, APPROVALS, THINKING, MODEL, SESSION }

/** The control an agent's own [command] changes: "/effort high" is thinking, "/model opus" is the model. */
fun controlOfCommand(command: String): PaneControl =
    if (Regex("""^/(effort|reasoning|thinking)\b|--reasoning=""").containsMatchIn(command)) PaneControl.THINKING else PaneControl.MODEL

/**
 * 2.2.33: whether [agent] takes a change of [control] while its turn runs, so the app makes it at once. Each "true" was seen
 * in a throwaway session of the version named, with the turn still running afterwards. Everything else waits for the turn to
 * end: the agent refuses it, keeps it for later, ends the turn over it, or could not be tried.
 */
fun takesWhileWorking(agent: String?, control: PaneControl, command: String? = null): Boolean {
    if (control == PaneControl.SESSION) return false
    return when (footerAgent(agent)) {
        // Claude Code 2.1.355: Shift+Tab, /effort, /model and its list. Codex 0.179.0: /permissions and /model, with
        // --reasoning, and its list. Grok 1.0.116: /auto-review, /effort, /model.
        "claude", "codex", "grok" -> true
        // Antigravity 1.6.1: Shift+Tab, /effort and the /model list. Vibe 3.2.3: Shift+Tab and the /model list.
        "agy", "antigravity", "vibe" -> true
        // OpenCode 2.5.1: Shift+Tab and the /models list. Muse Code 1.5.1: /effort and the /model list.
        "opencode", "muse" -> true
        // pi 1.10.0: /thinking and /model.
        "pi" -> true
        // Oh My Pi 19.6.1: /effort and /model. Its /plan ended the running turn.
        "omp" -> control == PaneControl.THINKING || control == PaneControl.MODEL
        // Hermes (its source): "/model NAME" runs at once. The bare list and /reasoning are kept until the turn ends.
        "hermes" -> control == PaneControl.MODEL && command?.trim()?.contains(' ') == true
        // Freehand 0.1.5 answers "runs once the model is done". Kiro, Copilot and Junie could not be tried at work.
        else -> false
    }
}
