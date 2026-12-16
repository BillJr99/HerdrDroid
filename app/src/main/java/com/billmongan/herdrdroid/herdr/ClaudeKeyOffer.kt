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
 * (indented two spaces) down to its "Queued" row, joined with newlines. Review round 2 (codex): a queue marker with no
 * prompt row directly above its message (ordinary output, a blank gap, more than 12 rows) makes the screen ambiguous,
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
        var j = i - 1
        while (j >= 0 && j > i - 13 && rows[j].startsWith("  ") && rows[j].isNotBlank() && !rows[j].trimStart().startsWith("❯")) j--
        if (j < 0 || j <= i - 13 || !rows[j].startsWith("❯ ")) return null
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
    "$agentName shows no task the app can move to the background, but holds ${if (queued == 1) "a queued message" else "$queued queued messages"} until its turn ends. " +
        "Send now sends Ctrl+Enter, $agentName's own \"send now\" key: it interrupts what $agentName is doing and takes the queued " +
        "${if (queued == 1) "message" else "messages"} at once. Work in progress in this turn may be cut short."

// ---- Remove a queued message from Claude's own queue (2.2.18, card hd2218-remove-queued) -------------------

/**
 * Claude Code's row under the messages it holds, in either wording captured so far: "Queued · ctrl+enter to send
 * now" (2.1.334) and "Queued · ctrl+x ctrl+s to send now" (2.1.346, one row under all of them). Kept in step with
 * `queued(loose=True)` in [BACKGROUND_CHECK].
 */
private val CLAUDE_QUEUED_ROW_ANY = Regex("""^⎿\s+Queued · .+ to send now$""")

/**
 * The messages Claude holds queued, each whole as its screen rows (its "❯ " row and wrapped rows), one per
 * Queued row; null when the screen can't say which messages are queued. On 2.1.346 several queued messages
 * share one Queued row, stacked as "❯ " rows over it, and the running turn's own prompt is a "❯ " row too, so a
 * "❯ " row directly above a queued message (blank rows aside) makes the screen ambiguous: null, never a guess.
 */
internal fun claudeEditableQueue(screen: String): List<String>? {
    val all = stripAnsi(screen).replace("\r", "").split("\n").map { it.trimEnd() }
    val box = all.indexOfLast { it.trimStart().startsWith("❯") }
    val rows = if (box >= 0) all.take(box) else all
    val out = mutableListOf<String>()
    for (i in rows.indices) {
        if (!CLAUDE_QUEUED_ROW_ANY.matches(rows[i].trim())) continue
        var j = i - 1
        while (j >= 0 && j > i - 13 && rows[j].startsWith("  ") && rows[j].isNotBlank() && !rows[j].trimStart().startsWith("❯")) j--
        if (j < 0 || j <= i - 13 || !rows[j].startsWith("❯ ")) return null
        val above = (j - 1 downTo 0).firstOrNull { rows[it].isNotBlank() }
        if (above != null && rows[above].trimStart().startsWith("❯")) return null
        out += (j until i).joinToString("\n") { rows[it] }
    }
    return out
}

private fun queueWords(s: String) = s.removePrefix("❯").split(Regex("""\s+""")).filter { it.isNotEmpty() }

/** Whether Claude's queued [rows] (as [claudeEditableQueue] gives them) are the message [text], wrapping aside. */
internal fun claudeQueuedIs(rows: String, text: String): Boolean = queueWords(rows) == queueWords(text)

internal sealed interface ClaudeRemoveOffer {
    /** Up may go: [identity] is the queued message's rows (the computer compares its hash), [composerRegion] the empty box. */
    data class Ready(val identity: String, val composerRegion: String) : ClaudeRemoveOffer
    data class Refused(val why: String) : ClaudeRemoveOffer
}

/**
 * Whether Remove may take [text] out of Claude's own queue on [screen] (a fresh read). Claude's Up ("Press up to
 * edit queued messages") pulls every queued message back into the input box, so Remove runs only when the screen
 * shows exactly one queued message and it is [text]; with more, Up would take the others out of the queue too.
 * Captured on Claude Code 2.1.346 (captured-2.1.346-remove-queued): Up moves the message into the empty box and its
 * Queued row goes; Backspace then empties the box; the turn ends without it.
 */
internal fun claudeRemoveOffer(screen: String, text: String, draftHold: String?, dialogOpen: Boolean): ClaudeRemoveOffer {
    if (dialogOpen) return ClaudeRemoveOffer.Refused("a question, approval or panel is open in Claude. Answer it first")
    if (draftHold != null) return ClaudeRemoveOffer.Refused("Claude's input box has text in it. Clear it first")
    if (!claudeTurnRunning(screen)) return ClaudeRemoveOffer.Refused("Claude isn't holding queued messages now")
    if (claudeRunningTasks(screen).isNotEmpty())
        return ClaudeRemoveOffer.Refused("Claude is running a command in the foreground. Use Terminal to edit its queue")
    val queue = claudeEditableQueue(screen)
        ?: return ClaudeRemoveOffer.Refused("Claude's screen doesn't show which messages are queued. Use Terminal")
    if (queue.isEmpty()) return ClaudeRemoveOffer.Refused("Claude doesn't show this message as queued now")
    if (queue.size > 1) return ClaudeRemoveOffer.Refused(
        "Claude holds ${queue.size} queued messages and its Up key pulls them all back together. Use Terminal")
    if (!claudeQueuedIs(queue.single(), text)) return ClaudeRemoveOffer.Refused("Claude's queued message isn't this one")
    val region = claudeComposerRegion(screen) ?: return ClaudeRemoveOffer.Refused("Claude's input box isn't on the screen")
    return ClaudeRemoveOffer.Ready(queue.single(), region)
}

/** The confirmation's text: which keys go and what they do (captured on Claude Code 2.1.346). */
internal fun claudeRemoveConfirmText(agentName: String) =
    "The app presses Up in $agentName's pane, which moves the queued message back into its input box, then checks the " +
        "box holds only this message and empties it with Backspace. $agentName never receives it. Nothing else is typed."

/**
 * 2.2.18: why Remove is off for a message queued inside [agent], or null where the app knows a checked key sequence
 * (Claude Code only). No other agent's own queue has been captured with a safe edit key, so none is guessed.
 */
internal fun removeQueuedInAgentOff(agent: String?, agentName: String): String? =
    if (agent.equals("claude", true)) null
    else "$agentName has no key the app has checked for taking one message out of its own queue. Use Terminal"
