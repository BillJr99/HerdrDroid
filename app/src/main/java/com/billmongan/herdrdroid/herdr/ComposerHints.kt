package com.billmongan.herdrdroid.herdr

/**
 * The hints agents draw in an empty input line (1.4.4, the user: the warning said "press up to edit
 * queued messages"). Each is the agent's own text, confirmed from its program or a live pane:
 * Claude Code's queued-message hints (2.1.325), Codex's empty composer (0.169, and the screen
 * library), Kiro's (a live pane, with its "↵") and Junie's idle and working composer placeholders
 * (26.12.1, fixture-idle and fixture-working-*). Keyed by herdr's agent name.
 * 2.1.1 (the user, 2026-11-20: "don't see the grey suggestion template text as active text"): Claude's
 * background-session prompt, Codex's follow-up hint and Hermes's hints (locales/en.yaml).
 */
internal val COMPOSER_HINTS: Map<String, Set<String>> = mapOf(
    "claude" to setOf(
        "Press up to edit queued messages",
        "Press up to edit queued messages, Enter to send them immediately",
        // 2.1.356 (from its program).
        "Press up to edit queued messages, Enter to send them now",
        "Press up to select a queued message to edit, or Enter to send them now",
        "Press up to select a queued message, then Enter to edit it",
        "describe a task for a new session",
    ),
    "codex" to setOf("Ask Codex to do anything", "Ask a follow-up question"),
    "kiro" to setOf("ask a question or describe a task ↵", "ask a question, or describe a task ↵"),
    "hermes" to setOf("Ask anything, or type / for commands…", "Type / to browse commands, or Ctrl+P for the palette",
        // 2.2.12: the hint under a slash-command confirm (cli.tui.placeholder_choice).
        "type 1/2/3, or use ↑/↓ then Enter",
        // herdr-core reads are plain (hc read has no --format ansi), so on that backend the
        // example prompts (locales/en.yaml placeholder p02..p10) must count here as well, or
        // 9 of hermes's 11 launch slots hold every send as a draft. A user who literally typed
        // one of these sentences on a core backend would read as an empty box; the alternative
        // (never sending) is worse. The busy hints (placeholder_busy_*) are unambiguous.
        "Summarize what's in this folder", "Draft a reply to the last email in my inbox",
        "Plan a feature, then build it step by step", "Find and fix a failing test",
        "Research this topic and write me a brief", "What changed in this repo recently?",
        "Turn these notes into a to-do list", "Explain this error and how to fix it",
        "Set a reminder or schedule a recurring task",
        "type to steer this turn · Tab queues it for after",
        "type to redirect this turn · Tab queues it for after",
        "type to queue a message for after this turn"),
    // Freehand 0.1.5 (tui.py:1265-1268): the idle and busy composer placeholders.
    "freehand" to setOf(
        "Ask anything · / commands · @ files",
        "Write to the model; it reads this before its next step",
    ),
    // Junie 26.12.1: the idle and working composer placeholders (fixture-idle, fixture-working-*).
    "junie" to setOf("What can I do?", "Type your prompt..."),
)

/**
 * Hermes's example prompts (locales/en.yaml placeholder p02 to p10). On a styled read they count as
 * a placeholder when the whole row is one of them and every character is drawn in a colour, faint or
 * italic: Hermes draws typed text in the terminal's default colour ("input-area": "") and these in
 * its dim skin colour, italic (2.1.1; a skin without the italic still reads as empty, the same words
 * in normal type as typing).
 */
internal val STYLED_HINTS: Map<String, Set<String>> = mapOf(
    "hermes" to setOf(
        "Summarize what's in this folder", "Draft a reply to the last email in my inbox",
        "Plan a feature, then build it step by step", "Find and fix a failing test",
        "Research this topic and write me a brief", "What changed in this repo recently?",
        "Turn these notes into a to-do list", "Explain this error and how to fix it",
        "Set a reminder or schedule a recurring task",
    ),
)

/** The start of one of Claude's `Try "..."` examples, cut before its closing quote. */
private val CLAUDE_TRY_CUT = Regex("""^Try "(?:fix |how do|refactor |write a test |edit |create a util)[^"]*$""")

/**
 * 2.2.33: Claude Code never wraps a hint wider than its box: it cuts it at the right edge and puts "…" last ("Press up to
 * edit queued…" in 26 columns, captured from 2.1.356). For a read without styles, [typed] is such a cut hint only when the
 * row it is on ([row]) ends where the rule [above] it ends; the same words anywhere else in the box are typing.
 */
private fun cutClaudeHint(agent: String?, typed: String, row: String, above: String?): Boolean {
    if (!agent.equals("claude", true) || !typed.endsWith('\u2026')) return false
    val edge = above?.trimEnd().orEmpty()
    if (edge.isEmpty() || edge.last() !in "\u2500\u2501\u2550" || row.trimEnd().length !in edge.length - 2..edge.length) return false
    val said = typed.dropLast(1).trimEnd()
    return said.length >= 8 && (COMPOSER_HINTS["claude"].orEmpty().any { it.length > said.length && it.startsWith(said) } || CLAUDE_TRY_CUT.matches(said))
}

/** Whether [typed], alone in [agent]'s box on a read without styles, is that agent's own hint, whole or cut at the box's edge. */
internal fun plainHint(agent: String?, typed: String, row: String, above: String?): Boolean =
    isComposerHint(agent, typed) || cutClaudeHint(agent, typed, row, above)

/**
 * 2.2.33 (the user: running a "!" command "puts something generic like press up to edit" in the box): an agent draws the
 * hint of its empty box behind the "!" of its shell mode too. True when [typed], the text behind the "!" on the only row of
 * the box, is that hint: by its style when [raw] has styles, else by its words. [above] is the row over [raw].
 */
internal fun shellModeHint(agent: String?, typed: String, raw: String, above: String?): Boolean {
    if (typed.isEmpty()) return false
    if (!raw.contains('\u001B')) return plainHint(agent, typed, raw, above?.let(::stripAnsi))
    val chars = styledChars(raw)
    val plain = chars.joinToString("") { it.ch.toString() }
    val start = plain.indexOf(typed, plain.indexOf('!') + 1)
    if (start < 0) return false
    val key = agent?.lowercase()
    return chars.subList(start, start + typed.length).all { it.ch.isWhitespace() || placeholderStyled(agent, it) } &&
        (key == "claude" || key == "grok" || isPlaceholderPhrase(agent, typed))
}
