package com.billmongan.herdrdroid.herdr

/*
 * 2.3.2 (asked for: "sometimes a pane thinks a message is queued when it is not"): a message counts as queued in an agent
 * only while that agent's live screen shows that it holds it, and as taken once the agent's log has it.
 */

/** Agents wrap and indent a queued message, so only its letters and digits are compared. */
internal fun sameMessage(shown: String, text: String): Boolean {
    fun key(t: String) = t.filter { it.isLetterOrDigit() }.ifEmpty { t.filterNot { it.isWhitespace() || it == '❯' } }
    return key(shown) == key(text)
}

/** The row over the messages that Codex, Muse Code, Kiro, pi, Oh My Pi and Hermes hold. */
private val QUEUE_HEAD = Regex("""^\W*(?:Queued follow-up inputs|Queued input|Messages to be submitted .*|\d+ messages? queued|(?:Steering|Follow-up|Queued for the next turn): .*)(?:\s+·.*)?$""")
/** Kiro says only how many it holds. */
private val QUEUE_COUNT = Regex("""\d+ messages? queued""")
/** How far up from the end of the screen that row is looked for. */
private const val QUEUE_ROWS = 24
/** Enough of a message to know it by: an agent cuts a long one. */
private const val QUEUE_TEXT = 24

/** Whether [agent]'s live [screen] shows now that it holds [text] in its own queue. */
internal fun agentHoldsNow(agent: String?, screen: String, text: String): Boolean {
    if (agent.equals("claude", true)) return claudeHoldsNow(screen, text)
    val rows = stripAnsi(screen).lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(QUEUE_ROWS)
    val head = rows.indexOfFirst(QUEUE_HEAD::matches)
    if (head < 0) return false
    val key = letters(text).take(QUEUE_TEXT)
    return QUEUE_COUNT.containsMatchIn(rows[head]) || key.isNotEmpty() && key in letters(rows.drop(head).joinToString(""))
}

/** What stands over the [sent] messages that the agent's log doesn't show yet, of which it holds [held]. */
internal fun sentNote(agentName: String, held: Int, sent: Int): String = when {
    held == 0 -> "Sent to $agentName · not in its chat yet"
    held < sent -> "$held of $sent queued in $agentName · it reads queued messages when its current step ends"
    else -> "Queued in $agentName · it reads these when its current step ends"
}

/** Whether [logged], one of your messages in an agent's log, holds [sent] whole among other lines: agents may join what they held. */
internal fun joinedIn(logged: String, sent: String): Boolean {
    fun rows(t: String) = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val all = rows(logged)
    val mine = rows(sent)
    return mine.isNotEmpty() && all.size > mine.size && all.windowed(mine.size).any { it == mine }
}
