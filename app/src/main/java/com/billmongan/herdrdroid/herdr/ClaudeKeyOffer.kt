package com.billmongan.herdrdroid.herdr

/**
 * 2.2.13, best effort and honest (Bill, 2026-11-30). Two keys the app can send to a Claude Code pane that is
 * running a task it can move to the background:
 *  - Ctrl+B ("Background running tasks", Claude Code docs, `task:background`).
 *  - Ctrl+Enter (`chat:sendNow`, Claude Code 2.1.275 or later): "Running shell commands, subagents, or other work
 *    that can move to the background: that work moves to the background". In a terminal that does not report
 *    extended keys it arrives as plain Enter, which submits nothing while the input box is empty.
 *
 * Neither key can be bound to one invocation (herdr 0.9.5 has no compare-and-send and Claude has no move
 * call), so the key is offered only while the screen shows exactly one task, an empty input box (a muted
 * suggestion counts as empty) and no dialog, and each tap sends one key. The check on the computer repeats
 * those rules just before the key. The race between that check and the key is not closed: if Claude's screen
 * changes in that gap, the key reaches whatever Claude shows then. The app never claims the task moved.
 */
internal enum class ClaudeTaskKey(val key: String, val label: String) {
    CTRL_B("ctrl+b", "Ctrl+B"),
    CTRL_ENTER("ctrl+enter", "Ctrl+Enter"),
}

internal sealed interface ClaudeOffer {
    /** The key may be sent: [shellsBefore] is the footer's background count on this read, null when it shows none. */
    data class Ready(val task: String, val composerRegion: String, val shellsBefore: Int?) : ClaudeOffer
    data class Refused(val why: String) : ClaudeOffer
}

private val COMPOSER_RULE = Regex("""^[─━]{4,}""")
private val COMPOSER_TRAIL = Regex("""(?:[ \t\u00A0]|\u001B\[0?m)+$""")

/**
 * The whole input box as the host compares it (2.2.13, Codex review 2): every row between the box's top rule and
 * the next rule, from the prompt row down, as read WITH its styles (a muted suggestion and the same words typed
 * differ only in their styles), each row without trailing blanks and resets. Null when no box with a rule above
 * and below shows. The computer hashes the same region; any change at all refuses the key. Kept in step with
 * the `region()` of [BACKGROUND_CHECK].
 */
internal fun claudeComposerRegion(screen: String): String? {
    val raw = screen.replace("\r", "").split("\n")
    val plain = raw.map { stripAnsi(it) }
    val at = plain.indexOfLast { it.trimStart().startsWith("❯") }
    if (at < 1 || !COMPOSER_RULE.containsMatchIn(plain[at - 1].trimStart())) return null
    val end = (at + 1 until plain.size).firstOrNull { COMPOSER_RULE.containsMatchIn(plain[it].trimStart()) } ?: return null
    return (at until end).joinToString("\n") { raw[it].replace(COMPOSER_TRAIL, "") }
}

/**
 * Whether Background / Ctrl+Enter is offered on [screen] (a fresh read). [draftHold] is the pane's draft check on
 * the same read ([AppViewModel] holdReason: null for an empty box, muted suggestions included); [dialogOpen]
 * is true for any question, approval or panel.
 */
internal fun claudeKeyOffer(screen: String, draftHold: String?, dialogOpen: Boolean): ClaudeOffer {
    if (dialogOpen) return ClaudeOffer.Refused("a question, approval or panel is open in Claude. Answer it first")
    if (draftHold != null) return ClaudeOffer.Refused("Claude's input box has text in it. Clear it first")
    val tasks = claudeRunningTasks(screen)
    if (tasks.isEmpty()) return ClaudeOffer.Refused("no running task that Claude can move is on its screen right now")
    if (tasks.size > 1) return ClaudeOffer.Refused("Claude shows ${tasks.size} running tasks and the app can't tell which one a key would move. Use Terminal")
    val row = claudeComposerRegion(screen) ?: return ClaudeOffer.Refused("Claude's input box isn't on the screen")
    return ClaudeOffer.Ready(tasks.single(), row, claudeBackgroundShellCountShown(screen))
}

/** What the app says right after the one key: no claim that anything moved. */
internal fun claudeKeySentText(key: ClaudeTaskKey) = "Sent ${key.label}; check the pane"

/**
 * What a later read shows, said neutrally: a count is mentioned only when it went up from a count the app
 * had read before the key. A missing count, or the same one, is "No change seen yet". Nothing here says the
 * task moved: another shell could account for an increase.
 */
internal fun claudeKeyAfterText(before: Int?, after: Int?): String =
    if (before != null && after != null && after > before) "Claude now shows $after background ${if (after == 1) "task" else "tasks"} (it showed $before)."
    else "No change seen yet."
