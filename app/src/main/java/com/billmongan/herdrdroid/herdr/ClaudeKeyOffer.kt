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
    /**
     * 2.2.13 (Bill, 2026-12-01: force send): no task Claude can move, but Claude is working and holds [queued]
     * messages under its own "Queued · ctrl+enter to send now" rows. Only "Send now (interrupt)", after a confirmation.
     */
    data class QueuedOnly(val queued: List<String>, val composerRegion: String) : ClaudeOffer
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

/** Claude Code's row under a message it holds until the turn ends (captured 2.1.334: "  ⎿  Queued · ctrl+enter to send now"). */
private val CLAUDE_QUEUED_ROW = Regex("""^⎿\s+Queued · ctrl\+enter to send now$""")
/** Claude Code's footer while a turn runs ("⏵⏵ auto mode on · 1 shell · esc to interrupt · ↓ to manage"). */
private val CLAUDE_INTERRUPT_FOOTER = Regex("""(^|·)\s*esc to interrupt(\s|·|$)""")

/**
 * The messages Claude Code holds until its turn ends, each whole: its "❯ " prompt row and every wrapped row under it
 * (indented two spaces, with at most one blank row at a time) down to its "Queued" row, joined with newlines. Review
 * round 2 (codex): a queue marker with no prompt row directly above its message (ordinary output, two blank rows) makes the screen ambiguous,
 * so the whole screen gives no queue (null), never a partial one. Kept in step with `queued()` in [BACKGROUND_CHECK].
 */
internal fun claudeQueuedMessages(screen: String): List<String> = claudeQueuedOrNull(screen).orEmpty()

private fun claudeQueuedOrNull(screen: String): List<String>? {
    val all = stripAnsi(screen).replace("\r", "").split("\n").map { it.trimEnd() }
    val box = all.indexOfLast { it.trimStart().startsWith("❯") }
    val rows = if (box >= 0) all.take(box) else all
    val out = mutableListOf<String>()
    for (i in rows.indices) {
        if (!CLAUDE_QUEUED_ROW.matches(rows[i].trim())) continue
        // Walk up the message's own rows: indented continuation rows, then its "❯ " prompt row. Nothing else.
        // 2.2.18: no row limit (a long message wraps past 12 rows), and a single blank row inside the message
        // (a paragraph break) is part of it; two blank rows in a row end the walk.
        var j = i - 1
        while (j >= 0 && !rows[j].trimStart().startsWith("❯")) {
            if (rows[j].isBlank()) { if (j == 0 || rows[j - 1].isBlank()) break; j--; continue }
            if (!rows[j].startsWith("  ")) break
            j--
        }
        if (j < 0 || !rows[j].startsWith("❯ ")) return null
        out += (j until i).joinToString("\n") { rows[it] }
    }
    return out
}

/** What the check on the computer compares for Send now (interrupt): every queued message, whole, in order. */
internal fun claudeQueuedIdentity(screen: String): String? = claudeQueuedOrNull(screen)?.takeIf { it.isNotEmpty() }?.joinToString("\n\n")

/** Claude's footer, under its input box, says a turn is running ("esc to interrupt"). Kept in step with `turn()` in [BACKGROUND_CHECK]. */
internal fun claudeTurnRunning(screen: String): Boolean {
    val plain = stripAnsi(screen).replace("\r", "").split("\n").map { it.trimEnd() }
    val at = plain.indexOfLast { it.trimStart().startsWith("❯") }
    if (at < 1) return false
    val end = (at + 1 until plain.size).firstOrNull { COMPOSER_RULE.containsMatchIn(plain[it].trimStart()) } ?: return false
    return plain.drop(end + 1).any { CLAUDE_INTERRUPT_FOOTER.containsMatchIn(it.trim()) }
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
    if (tasks.isEmpty()) {
        // 2.2.13 (Bill, 2026-12-01): nothing to background, but Claude works with messages queued: offer its own send-now key.
        val queued = claudeQueuedMessages(screen)
        if (queued.isNotEmpty() && claudeTurnRunning(screen))
            return ClaudeOffer.QueuedOnly(queued, claudeComposerRegion(screen) ?: return ClaudeOffer.Refused("Claude's input box isn't on the screen"))
        return ClaudeOffer.Refused("no running task that Claude can move is on its screen right now")
    }
    if (tasks.size > 1) return ClaudeOffer.Refused("Claude shows ${tasks.size} running tasks and the app can't tell which one a key would move. Use Terminal")
    val row = claudeComposerRegion(screen) ?: return ClaudeOffer.Refused("Claude's input box isn't on the screen")
    return ClaudeOffer.Ready(tasks.single(), row, claudeBackgroundShellCountShown(screen))
}

/**
 * 2.2.18 (Bill, 2026-12-15: "Yes, send it now"): whether Send now (Claude's own Ctrl+Enter, `chat:sendNow`) is offered
 * for the messages Claude holds on [screen]: queued messages shown whole, a running turn ("esc to interrupt"), the
 * input box on screen, no draft and no dialog. Running tasks do not matter: the key is not bound to a task, it sends
 * the queue into the running turn (and Claude moves running work that can go to the background there). Kept in step
 * with `queued()` in [BACKGROUND_CHECK].
 */
internal fun claudeSendNowOffer(screen: String, draftHold: String?, dialogOpen: Boolean): ClaudeOffer {
    if (dialogOpen) return ClaudeOffer.Refused("a question, approval or panel is open in Claude. Answer it first")
    if (draftHold != null) return ClaudeOffer.Refused("Claude's input box has text in it. Clear it first")
    val queued = claudeQueuedMessages(screen)
    if (queued.isEmpty()) return ClaudeOffer.Refused("Claude's screen shows no queued message right now")
    if (!claudeTurnRunning(screen)) return ClaudeOffer.Refused("Claude isn't running a turn, so its queued messages go on their own")
    return ClaudeOffer.QueuedOnly(queued, claudeComposerRegion(screen) ?: return ClaudeOffer.Refused("Claude's input box isn't on the screen"))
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

/**
 * After Send now (interrupt), said neutrally: only that Claude shows fewer queued rows now. Nothing here says what
 * Claude did with them.
 */
internal fun claudeSendNowAfterText(before: Int, after: Int?): String =
    if (after != null && after < before) "Claude no longer shows ${if (before - after == 1) "1 of the queued messages" else "${before - after} of the queued messages"} as queued."
    else "No change seen yet."

/** The confirmation's text: what the key does (captured on Claude Code 2.1.334) and what it costs. */
internal fun claudeSendNowConfirmText(agentName: String, queued: Int) =
    "$agentName holds ${if (queued == 1) "a queued message" else "$queued queued messages"} until its turn ends. " +
        "Send now sends Ctrl+Enter, $agentName's own \"send now\" key: it interrupts what $agentName is doing and takes the queued " +
        "${if (queued == 1) "message" else "messages"} at once. A running command or subagent moves to the background. " +
        "Work in progress in this turn may be cut short."
