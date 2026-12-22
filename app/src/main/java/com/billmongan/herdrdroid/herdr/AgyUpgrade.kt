package com.billmongan.herdrdroid.herdr

private val quotaHeading = Regex(
    """(?i)(?:Model quota exhausted|Out of AI credits|Upgrade your plan to continue:|You've reached your (?:.+ )?quota limit\..*|You have exhausted your quota on this model\.)"""
)
private val quotaOption = Regex(
    """(?i)Upgrade your plan|Upgrade to keep going|Use AI credits|Add AI credits|Get more AI credits|Switch model|Wait until quota resets|Not now|Dismiss"""
)

/** AGY draws descriptions in the same column as actions. Only action titles consume an arrow step. */
internal fun agyUpgradeMenu(raw: List<String>): Prompt? {
    fun String.clean() = trim { it.isWhitespace() || it in "│┃|" }
    val rows = raw.takeLast(60).map { it.clean() }.filter { it.isNotEmpty() }
    val footer = rows.indexOfLast { it.startsWith("↑/↓ Navigate") }
    if (footer < 0 || rows.size - footer > 3) return null
    val focus = Regex("""^[>❯›▶➤⟩→]\s+""")
    val at = rows.take(footer).indexOfLast { focus.containsMatchIn(it) }
    if (at < 0) return null
    // "Upgrade to keep going" can also be an option under a quota heading.
    val start = rows.take(footer).indexOfLast { it.startsWith("↑/↓ Navigate") } + 1
    val above = at - 1 downTo start
    val head = above.firstOrNull { quotaHeading.matches(rows[it]) }
        ?: above.firstOrNull { rows[it] == "Upgrade to keep going" } ?: return null
    val frame = rows.subList(head, footer + 1)
    val labels = mutableListOf<String>()
    var selected: Int? = null
    for (i in head + 1 until footer) {
        val line = rows[i].replaceFirst(focus, "")
        if (line.all { it in "─━═" }) continue
        // A description can start with an action title. Match the entire row or wrapped pair.
        if (quotaOption.matches(line) || (i + 1 < footer && quotaOption.matches("$line ${rows[i + 1]}"))) {
            labels += line
            if (i == at) selected = labels.size
        } else if (labels.isNotEmpty()) {
            labels[labels.lastIndex] += " $line"
        }
    }
    // Never guess an arrow distance if the highlight is clipped or points at an unknown action.
    if (selected == null || labels.size !in 2..10 || frame.count { focus.containsMatchIn(it) } != 1) {
        return Prompt(rows[head], emptyList(), terminalReview = true, region = frame)
    }
    return Prompt(rows[head], labels.mapIndexed { i, label -> Choice(label, (i + 1).toString(), false) },
        selected.toString(), region = frame)
}
