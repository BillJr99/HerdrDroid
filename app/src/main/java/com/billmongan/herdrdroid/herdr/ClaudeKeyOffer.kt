package com.billmongan.herdrdroid.herdr

/**
 * 2.2.13, best effort and honest (the user, 2026-11-30). Two keys the app can send to a Claude Code pane that is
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
    /** Claude Code 2.1.346 and later name this send-now key on the queued row ("ctrl+x ctrl+s to send now"): two keys, in order. */
    CTRL_X_CTRL_S("ctrl+x ctrl+s", "Ctrl+X Ctrl+S"),
}

internal sealed interface ClaudeOffer {
    /** The key may be sent: [shellsBefore] is the footer's background count on this read, null when it shows none. */
    data class Ready(val task: String, val composerRegion: String, val shellsBefore: Int?) : ClaudeOffer
    /**
     * 2.2.13 (the user, 2026-12-01: force send): no task Claude can move, but Claude is working and holds [queued]
     * messages under its own "Queued · ctrl+enter to send now" rows. Only "Send now (interrupt)", after a confirmation.
     */
    data class QueuedOnly(val queued: List<String>, val composerRegion: String,
                          /** 2.2.18: the send-now key the queued row names (Ctrl+Enter before Claude Code 2.1.346, then Ctrl+X Ctrl+S). */
                          val sendKey: ClaudeTaskKey = ClaudeTaskKey.CTRL_ENTER) : ClaudeOffer
    /** [hide]: the item is hidden, not greyed (2.2.18: the queued row names a send-now key the app doesn't know). */
    data class Refused(val why: String, val hide: Boolean = false) : ClaudeOffer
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
 * Claude Code's row under the messages it holds until the turn ends, naming its send-now key (captured 2.1.334:
 * "  ⎿  Queued · ctrl+enter to send now"; 2.1.346: "  ⎿  Queued · ctrl+x ctrl+s to send now", one row under them all).
 */
private val CLAUDE_QUEUED_ROW = Regex("""^⎿\s+Queued · (\S.*?) to send now$""")

/**
 * 2.2.32 (captured 2.1.355): a message a helper sent, which Claude holds in the same queue. It is not one of the user's
 * messages, so the queue is read past it. When it is the last one, the key stands alone under it, with no "Queued":
 * "  ctrl+enter to send now".
 */
private const val CLAUDE_HELPER_MESSAGE = "› Message from @"
private val CLAUDE_BARE_SEND_NOW_ROW = Regex("""^  (\S.*?) to send now$""")

/** The key's own row at [i], right under a helper's message, which a narrow pane may wrap onto indented rows. */
private fun bareSendNowRow(rows: List<String>, i: Int): MatchResult? {
    val m = CLAUDE_BARE_SEND_NOW_ROW.matchEntire(rows[i]) ?: return null
    var k = i - 1
    while (k > 0 && rows[k].startsWith("  ") && rows[k].isNotBlank()) k--
    if (k < 0 || !rows[k].startsWith(CLAUDE_HELPER_MESSAGE)) return null
    return m.takeIf { k == i - 1 || rows.subList(k, i).joinToString(" ") { it.trim() }.endsWith("(ctrl+o to expand)") }
}

/** The key a queued row's hint names, or null for a key the app doesn't know (it never guesses one). */
internal fun claudeSendNowKey(hint: String): ClaudeTaskKey? = when (hint.trim().lowercase()) {
    "ctrl+enter" -> ClaudeTaskKey.CTRL_ENTER
    "ctrl+x ctrl+s" -> ClaudeTaskKey.CTRL_X_CTRL_S
    else -> null
}

/** A "❯ " row Claude draws muted, as it draws a queued message: no style change between the "❯ " and its text (a sent prompt has one). */
private fun mutedPromptRow(raw: String): Boolean {
    val at = raw.indexOf('❯')
    if (at < 0) return false
    var k = at + 1
    while (k < raw.length && (raw[k] == ' ' || raw[k] == '\u00A0')) k++
    return k < raw.length && raw[k] != '\u001B'
}

private class ClaudeQueue(val messages: List<String>, val hint: String?)
/** Claude Code's footer while a turn runs ("⏵⏵ auto mode on · 1 shell · esc to interrupt · ↓ to manage"). */
private val CLAUDE_INTERRUPT_FOOTER = Regex("""(^|·)\s*esc to interrupt(\s|·|$)""")

/**
 * The messages Claude Code holds until its turn ends, each whole: its "❯ " prompt row and every wrapped row under it
 * (indented two spaces, with at most one blank row at a time) down to its "Queued" row, joined with newlines. Review
 * round 2 (codex): a queue marker with no prompt row directly above its message (ordinary output, two blank rows) makes the screen ambiguous,
 * so the whole screen gives no queue (null), never a partial one. Kept in step with `queued()` in [BACKGROUND_CHECK].
 */
internal fun claudeQueuedMessages(screen: String): List<String> = claudeQueuedOrNull(screen)?.messages.orEmpty()

/** The send-now key hint every queued row on [screen] names ("ctrl+enter", "ctrl+x ctrl+s"), or null when none or they differ. */
internal fun claudeQueuedHint(screen: String): String? = claudeQueuedOrNull(screen)?.hint

private fun claudeQueuedOrNull(screen: String): ClaudeQueue? {
    val rawAll = screen.replace("\r", "").split("\n")
    val styled = screen.contains('\u001B')
    val all = rawAll.map { stripAnsi(it).trimEnd() }
    val box = all.indexOfLast { it.trimStart().startsWith("❯") }
    val rows = if (box >= 0) all.take(box) else all
    val out = mutableListOf<String>()
    val hints = mutableSetOf<String>()
    for (i in rows.indices) {
        val marker = CLAUDE_QUEUED_ROW.matchEntire(rows[i].trim()) ?: bareSendNowRow(rows, i) ?: continue
        hints += marker.groupValues[1]
        // Walk up the message's own rows: indented continuation rows, then its "❯ " prompt row. Nothing else.
        // 2.2.18: no row limit (a long message wraps past 12 rows), and a single blank row inside the message
        // (a paragraph break) is part of it; two blank rows in a row end the walk.
        var j = i - 1
        while (j >= 0 && !rows[j].trimStart().startsWith("❯") && !rows[j].startsWith(CLAUDE_HELPER_MESSAGE)) {
            if (rows[j].isBlank()) { if (j == 0 || rows[j - 1].isBlank()) break; j--; continue }
            if (!rows[j].startsWith("  ")) break
            j--
        }
        val helper = j >= 0 && rows[j].startsWith(CLAUDE_HELPER_MESSAGE)
        if (j < 0 || !helper && !rows[j].startsWith("❯ ")) return null
        // 2.2.18 (Claude Code 2.1.346): earlier queued messages stack above under the same Queued row, each a muted
        // "❯ " row with its wrapped rows, one blank row apart. The sent prompt above them is not muted. Without styles the two look
        // alike, so a "❯ " row there makes the queue unreadable (null), never a guess.
        val group = if (helper) mutableListOf() else mutableListOf((j until i).joinToString("\n") { rows[it] })
        while (true) {
            var k = j - 1
            // One blank row at a time, between messages and (2.2.32, with styles to tell a sent prompt) inside one.
            while (k >= 0 && !rows[k].trimStart().startsWith("❯") && CLAUDE_QUEUED_ROW.matchEntire(rows[k].trim()) == null) {
                if (rows[k].isBlank()) { if (k == 0 || rows[k - 1].isBlank() || !(styled || k == j - 1)) break }
                else if (!rows[k].startsWith("  ")) break
                k--
            }
            if (k >= 0 && rows[k].startsWith(CLAUDE_HELPER_MESSAGE)) { j = k; continue }
            if (k < 0 || !rows[k].startsWith("❯ ")) break
            if (!styled) return null
            if (!mutedPromptRow(rawAll[k])) break
            group.add(0, (k until j).joinToString("\n") { rows[it] }.trimEnd('\n'))
            j = k
        }
        out += group
    }
    if (hints.size > 1) return null
    return ClaudeQueue(out, hints.singleOrNull())
}

/**
 * How many of the user's messages Claude still holds on [screen] (2.2.32). With several commands in one step, Claude
 * takes the key, drops the Queued row and delivers only seconds later; until then its input box still says "Press up
 * to edit queued messages", so that is [CLAUDE_HELD_UNCOUNTED]. Null when the queue can't be seen: a dialog, or a
 * helper's view, stands where the main session's input box was.
 */
internal fun claudeQueueHeld(screen: String): Int? {
    claudeQueuedMessages(screen).size.takeIf { it > 0 }?.let { return it }
    val box = stripAnsi(claudeComposerRegion(screen) ?: return null)
    val below = stripAnsi(withoutHelperList(screen)).replace("\r", "").split("\n").takeLastWhile { !it.trimStart().startsWith("❯") }
    if (backgroundDialogShown((listOf(box) + below).joinToString("\n")) || claudeSubagentView(screen) != null) return null
    return if ("Press up to edit queued messages" in box) CLAUDE_HELD_UNCOUNTED else 0
}

/** [claudeQueueHeld]: Claude holds messages, but its screen doesn't say how many. */
private const val CLAUDE_HELD_UNCOUNTED = -1

/** What the check on the computer compares for Send now (interrupt): every queued message, whole, in order. */
internal fun claudeQueuedIdentity(screen: String): String? = claudeQueuedOrNull(screen)?.takeIf { it.messages.isNotEmpty() }
    ?.let { q -> (q.messages + "Queued · ${q.hint}").joinToString("\n\n") }

/** 2.2.18: why there is no send-now key on [screen]: no single hint, or (hidden) a key the app doesn't know. */
private fun noSendNowKey(screen: String): ClaudeOffer.Refused {
    val hint = claudeQueuedHint(screen) ?: return ClaudeOffer.Refused("Claude's queued rows name no single send-now key")
    return ClaudeOffer.Refused(
        "Claude's queued row names \"$hint\" as its send-now key, which the app doesn't know, so it sends nothing. Use Terminal", hide = true)
}

/** Claude's footer, under its input box, says a turn is running ("esc to interrupt"). Kept in step with `turn()` in [BACKGROUND_CHECK]. */
internal fun claudeTurnRunning(screen: String): Boolean {
    val plain = stripAnsi(screen).replace("\r", "").split("\n").map { it.trimEnd() }
    val at = plain.indexOfLast { it.trimStart().startsWith("❯") }
    if (at < 1) return false
    val end = (at + 1 until plain.size).firstOrNull { COMPOSER_RULE.containsMatchIn(plain[it].trimStart()) } ?: return false
    return plain.drop(end + 1).any { CLAUDE_INTERRUPT_FOOTER.containsMatchIn(it.trim()) }
}

private val CLAUDE_VIM_FOOTER = Regex("""^ {1,4}-- [A-Z][A-Z ]* -- (?:⏵⏵?|⏸) \S""")
private val CLAUDE_CUT_FOOTER = Regex("""^ {1,4}(?:-- [A-Z][A-Z ]* -- )?(?:⏵⏵?|⏸) \S.* · ([e/][^·]*)…$""")
private val REVERSE_VIDEO = Regex("\u001B\\[(?:[01];)*7[;m]")

/**
 * Claude's footer [raw], with its styles, can't say "esc to interrupt": vim mode leaves it out ("  -- INSERT -- ⏵⏵ auto
 * mode on"), a narrow pane cuts it ("… · e…") or the hint before it ("… · /tasks to s…"). Not when the task row in it has the keyboard: that is drawn in reverse
 * video, and reads "enter to view tasks" outside vim mode.
 */
private fun claudeFooterHidesHint(raw: String): Boolean {
    val row = stripAnsi(raw).trimEnd()
    if ('\u001B' !in raw || REVERSE_VIDEO.containsMatchIn(raw) || "enter to" in row || "esc to stop" in row) return false
    return if (row.endsWith("…")) CLAUDE_CUT_FOOTER.find(row)?.let { m -> listOf("esc to interrupt", "/tasks to see subagents").any { it.startsWith(m.groupValues[1]) } } == true
    else CLAUDE_VIM_FOOTER.containsMatchIn(row)
}

/**
 * 2.2.32, Send now only: [claudeTurnRunning], or a footer with no room for its words while Claude's spinner is the last
 * row at the left edge above the input box (a tip or task list hangs indented under it). Kept in step with `queued()` in [BACKGROUND_CHECK].
 */
private fun claudeTurnShown(screen: String): Boolean {
    if (claudeTurnRunning(screen)) return true
    val raw = screen.replace("\r", "").split("\n")
    val plain = raw.map { stripAnsi(it).trimEnd() }
    val at = plain.indexOfLast { it.trimStart().startsWith("❯") }
    if (at < 1) return false
    val end = (at + 1 until plain.size).firstOrNull { COMPOSER_RULE.containsMatchIn(plain[it].trimStart()) } ?: return false
    val last = plain.take(at - 1).lastOrNull { it.isNotBlank() && !it.startsWith("  ") } ?: return false
    // "✻ Waiting for 3 background agents to finish", cut by a narrow pane, is no spinner: no turn runs.
    return claudeFooterHidesHint(raw.getOrElse(end + 1) { "" }) && CLAUDE_SPINNER_ROW.matches(last) && !last.drop(1).trimStart().startsWith("Waiting for ")
}

/** Why a key stays off while text is in Claude's box. */
internal const val CLAUDE_BOX_TEXT = "Claude's input box has text in it. Clear it first"

/** The queue part of [backgroundCheckPasses]: messages held, and a turn running. */
internal fun claudeQueueRunning(screen: String) = claudeQueuedMessages(screen).isNotEmpty() && claudeQueueIsLive(screen) && claudeTurnShown(screen)

/**
 * 2.3.2: whether the queue on [screen] is Claude's own, right over its input box: only its spinner, with the tip or task
 * list under that, may stand between. A Queued row further up, or under a prompt that is not muted, is text in the chat.
 */
internal fun claudeQueueIsLive(screen: String): Boolean {
    val raw = screen.replace("\r", "").split("\n")
    val rows = raw.map { stripAnsi(it).trimEnd() }
    val box = rows.indexOfLast { it.trimStart().startsWith("❯") }
    if (box < 1 || !COMPOSER_RULE.containsMatchIn(rows[box - 1].trimStart())) return false
    val at = (box - 2 downTo 0).firstOrNull { CLAUDE_QUEUED_ROW.matches(rows[it].trim()) || bareSendNowRow(rows, it) != null } ?: return false
    val top = (at downTo 0).firstOrNull { rows[it].startsWith("❯ ") || rows[it].startsWith(CLAUDE_HELPER_MESSAGE) } ?: return false
    if ('\u001B' in screen && rows[top].startsWith("❯ ") && !mutedPromptRow(raw[top])) return false
    return rows.subList(at + 1, box - 1).all { it.isEmpty() || it.startsWith("  ") || CLAUDE_SPINNER_ROW.matches(it) || it.startsWith(CLAUDE_HELPER_MESSAGE) }
}

/**
 * 2.3.2: whether Claude holds [text] now, by its live [screen]: the text over its Queued row, or, when no such row can be
 * read, the hint that Claude puts in its own input box while it holds messages (cut in a narrow pane).
 */
internal fun claudeHoldsNow(screen: String, text: String): Boolean {
    val hint = "Press up to edit queued" in stripAnsi(claudeComposerRegion(screen) ?: return false)
    val queue = if (claudeQueueIsLive(screen)) claudeQueuedMessages(screen) else emptyList()
    return if (queue.isEmpty()) hint else (hint || claudeTurnShown(screen)) && queue.any { sameMessage(it, text) }
}

/**
 * Whether Background / Ctrl+Enter is offered on [screen] (a fresh read). [draftHold] is the pane's draft check on
 * the same read ([AppViewModel] holdReason: null for an empty box, muted suggestions included); [dialogOpen]
 * is true for any question, approval or panel.
 */
internal fun claudeKeyOffer(screen: String, draftHold: String?, dialogOpen: Boolean): ClaudeOffer {
    if (dialogOpen) return ClaudeOffer.Refused("a question, approval or panel is open in Claude. Answer it first")
    if (draftHold != null) return ClaudeOffer.Refused(CLAUDE_BOX_TEXT)
    val tasks = claudeRunningTasks(screen)
    if (tasks.isEmpty()) {
        // 2.2.13 (the user, 2026-12-01): nothing to background, but Claude works with messages queued: offer its own send-now key.
        val queued = claudeQueuedMessages(screen)
        if (claudeQueueRunning(screen)) {
            val key = claudeQueuedHint(screen)?.let(::claudeSendNowKey) ?: return noSendNowKey(screen)
            return ClaudeOffer.QueuedOnly(queued, claudeComposerRegion(screen) ?: return ClaudeOffer.Refused("Claude's input box isn't on the screen"), key)
        }
        return ClaudeOffer.Refused("no running task that Claude can move is on its screen right now")
    }
    if (tasks.size > 1) return ClaudeOffer.Refused("Claude shows ${tasks.size} running tasks and the app can't tell which one a key would move. Use Terminal")
    val row = claudeComposerRegion(screen) ?: return ClaudeOffer.Refused("Claude's input box isn't on the screen")
    return ClaudeOffer.Ready(tasks.single(), row, claudeBackgroundShellCountShown(screen))
}

/**
 * 2.2.18 (the user, 2026-12-15: "Yes, send it now"): whether Send now (Claude's own Ctrl+Enter, `chat:sendNow`) is offered
 * for the messages Claude holds on [screen]: queued messages shown whole, a running turn ("esc to interrupt"), the
 * input box on screen, no draft and no dialog. Running tasks do not matter: the key is not bound to a task, it sends
 * the queue into the running turn (and Claude moves running work that can go to the background there). Kept in step
 * with `queued()` in [BACKGROUND_CHECK].
 */
internal fun claudeSendNowOffer(screen: String, draftHold: String?, dialogOpen: Boolean): ClaudeOffer {
    if (dialogOpen) return ClaudeOffer.Refused("a question, approval or panel is open in Claude. Answer it first")
    if (draftHold != null) return ClaudeOffer.Refused(CLAUDE_BOX_TEXT)
    val queued = claudeQueuedMessages(screen)
    if (queued.isEmpty() || !claudeQueueIsLive(screen)) return ClaudeOffer.Refused("Claude's screen shows no queued message right now")
    if (!claudeTurnShown(screen)) return ClaudeOffer.Refused("Claude isn't running a turn, so its queued messages go on their own")
    val key = claudeQueuedHint(screen)?.let(::claudeSendNowKey) ?: return noSendNowKey(screen)
    return ClaudeOffer.QueuedOnly(queued, claudeComposerRegion(screen) ?: return ClaudeOffer.Refused("Claude's input box isn't on the screen"), key)
}

/** What the app says right after the one key: no claim that anything moved. */
internal fun claudeKeySentText(key: ClaudeTaskKey) = "Sent ${key.label}; check the pane"

/** 2.3.8: what of [said] is shown. A send-now key that went shows nothing; a queue Claude still holds, or one that can't be read, does. */
internal fun claudeKeyShown(said: String): String? {
    val sent = ClaudeTaskKey.entries.filter { it != ClaudeTaskKey.CTRL_B }.map(::claudeKeySentText).firstOrNull(said::startsWith) ?: return said
    return said.removePrefix("$sent. ").takeIf { it.startsWith("Claude still") || it.startsWith("The app could not") }
}

/**
 * What a later read shows, said neutrally: a count is mentioned only when it went up from a count the app
 * had read before the key. A missing count, or the same one, is "No change seen yet". Nothing here says the
 * task moved: another shell could account for an increase.
 */
internal fun claudeKeyAfterText(before: Int?, after: Int?): String =
    if (before != null && after != null && after > before) "Claude now shows $after background ${if (after == 1) "task" else "tasks"} (it showed $before)."
    else "No change seen yet."

/**
 * After Send now (interrupt), from the last read ([claudeQueueHeld]): the queue is empty, or Claude still holds
 * messages (2.2.32), or its queue could not be seen (null). Nothing here says what Claude did with them.
 */
internal fun claudeSendNowAfterText(before: Int, after: Int?): String = when (after) {
    null -> "The app could not confirm that Claude took the queued messages. Check the pane."
    CLAUDE_HELD_UNCOUNTED -> "Claude still holds queued messages. Open Terminal to send them there."
    0 -> "Claude no longer shows $before of the queued messages as queued."
    1 -> "Claude still holds the queued message. Open Terminal to send it there."
    else -> "Claude still holds $after queued messages. Open Terminal to send them there."
}

/** The confirmation's text: what the key does (captured on Claude Code 2.1.334) and what it costs. */
internal fun claudeSendNowConfirmText(agentName: String, queued: Int, key: ClaudeTaskKey = ClaudeTaskKey.CTRL_ENTER) =
    "$agentName holds ${if (queued == 1) "a queued message" else "$queued queued messages"} until its turn ends. " +
        "Send now sends ${key.label}, $agentName's own \"send now\" key: it interrupts what $agentName is doing and takes the queued " +
        "${if (queued == 1) "message" else "messages"} at once. A running command or subagent moves to the background. " +
        "Work in progress in this turn may be cut short."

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
        // No row limit, and one blank row at a time inside the message (kept in step with claudeQueuedOrNull).
        while (j >= 0 && !rows[j].trimStart().startsWith("❯")) {
            if (rows[j].isBlank()) { if (j == 0 || rows[j - 1].isBlank()) break; j--; continue }
            if (!rows[j].startsWith("  ")) break
            j--
        }
        if (j < 0 || !rows[j].startsWith("❯ ")) return null
        // An earlier stacked message may end with indented continuations or a paragraph break.
        val above = (j - 1 downTo 0).firstOrNull {
            rows[it].isNotBlank() && (!rows[it].startsWith("  ") || rows[it].trimStart().startsWith("❯"))
        }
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
    if (draftHold != null) return ClaudeRemoveOffer.Refused(CLAUDE_BOX_TEXT)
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

/** A shortened row can be read in chat but cannot identify the input a key would affect. */
internal fun claudeQueueComplete(rows: List<String>): Boolean = rows.isNotEmpty() && rows.none {
    "(ctrl+o to expand)" in it || "[Pasted text" in it || it.trimEnd().endsWith("…") ||
        Regex("""(?:…|\.\.\.)\s*\+?\d+ (?:more )?lines?""").containsMatchIn(it)
}
