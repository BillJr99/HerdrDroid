package com.billmongan.herdrdroid.herdr

/*
 * 2.2.33 (asked for: a question in a message shows as a question on every agent). On a pane whose log is not read, the
 * message ends where the agent's input box starts, and some agents draw a row of their own between the two.
 */

private val LONG_RULE = Regex("""^\s*[─━]{20,}.*$""")
private val HALF_BLOCKS = Regex("""^\s*╹▀{10,}.*$""")
/** The rows an agent draws under a finished message: how long it took, its model, its notices. */
private val AFTER_MESSAGE = mapOf(
    "opencode" to Regex("""^\s*(?:[▣■]\s+)?\S.* · .+ · [\d.]+m?s\b.*$|^\s*\+ \d+ .*$"""),
    "codex" to Regex("""^\s*Worked for (?:\d+[hms]\s?)+.*$"""),
    "hermes" to Regex("""^─ [\d.]+m?s · .*$"""),
    "muse" to Regex("""^\s*Skills: \d+ loaded.*$"""),
    "agy" to Regex("""^\s*┃.*$"""),
)

/** [screen] up to the end of the agent's last message. As it is when no input box shows. Claude has its own rows and reader. */
internal fun withoutInputBox(screen: String, agent: String?): String {
    val key = agent?.lowercase() ?: return screen
    val text = if (isOpenCode(agent)) openCodeChatColumn(screen) else screen
    val rows = text.lines()
    val plain = rows.map { stripAnsi(it).trimEnd() }
    val top = inputBoxTop(plain, text, key) ?: return screen
    val after = AFTER_MESSAGE[key]
    var end = top
    while (end > 0 && (plain[end - 1].isBlank() || after?.matches(plain[end - 1]) == true)) end--
    return rows.take(end).joinToString("\n")
}

private fun inputBoxTop(plain: List<String>, text: String, key: String): Int? {
    val last = plain.indexOfLast { it.isNotBlank() }
    // The box is among the last rows: a frame further up is part of a message.
    val near = maxOf(0, last - 9)..last
    fun lastRow(test: (String) -> Boolean) = near.lastOrNull { test(plain[it]) }
    fun above(from: Int, test: (String) -> Boolean) = (from - 1 downTo maxOf(0, from - 14)).firstOrNull { test(plain[it]) }
    return when (key) {
        "hermes" -> composerBoxStart(text, key)
        "codex" -> lastRow { it.startsWith("›") }
        "kiro" -> lastRow { it.startsWith("›") }?.let { above(it, LONG_RULE::matches) ?: it }
        "opencode", "copilot" -> lastRow(HALF_BLOCKS::matches)?.let { foot -> foot - plain.take(foot).takeLastWhile { it.trimStart().startsWith("┃") || it.trimStart().startsWith("╻▄") }.size }
        "grok" -> lastRow { it.trimStart().startsWith("╰──") }?.let { foot -> above(foot) { it.trimStart().startsWith("╭──") } }
        "omp" -> lastRow { it.startsWith("╰─") }?.let { foot -> above(foot) { it.trimStart().startsWith("π ") || it.startsWith("╭─") } }
        "agy", "pi", "vibe", "muse" -> lastRow(LONG_RULE::matches)?.let { foot -> above(foot, LONG_RULE::matches) }
        else -> null
    }
}
