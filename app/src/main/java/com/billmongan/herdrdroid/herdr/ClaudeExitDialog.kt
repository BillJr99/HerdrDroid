package com.billmongan.herdrdroid.herdr

private const val EXIT_TITLE = "Background work is running"
private const val EXIT_WARNING = "The following will stop when you exit:"
private const val EXIT_FOOTER = "Enter to confirm · Esc to cancel"
private val EXIT_RULE = Regex("""^▔{20,}$""")
private val EXIT_TASK = Regex("""^ {2}(?:shell|agent) · \S.*$""")
private val EXIT_OPTION = Regex("""^(?:  ❯ | {4})([1-3])\. (.+)$""")
private val EXIT_LABELS = listOf("Exit and stop tasks", "Move to background and exit", "Stay")

/** Parse the bottom of the native exit dialog. An incomplete frame owns no card keys. */
internal fun claudeExitDialog(screen: String): Prompt? {
    val rows = screen.lines().map(String::trimEnd).dropLastWhile(String::isBlank)
    val top = rows.indexOfLast { it == "  $EXIT_TITLE" }
    val content = rows.drop(top + 1).filterNot(String::isBlank)
    val lastOptions = content.takeLast(if (content.lastOrNull()?.trim() == EXIT_FOOTER) 4 else 3)
        .mapNotNull(EXIT_OPTION::matchEntire)
    val matchingOptions = lastOptions.count { EXIT_LABELS[it.groupValues[1].toInt() - 1] == it.groupValues[2] }
    if (top == -1 && matchingOptions < 2) return null
    if (top != -1 && content.lastOrNull()?.trim() != EXIT_FOOTER &&
        content.drop(1).any { !EXIT_TASK.matches(it) && !EXIT_OPTION.matches(it) } &&
        matchingOptions < 2) return null

    val tasks = content.drop(1).takeWhile(EXIT_TASK::matches)
    val frame = rows.drop((top - 1).coerceAtLeast(0))
    val body = content.drop(1 + tasks.size)
    val options = body.take(3).mapNotNull(EXIT_OPTION::matchEntire)
    val focus = options.singleOrNull { it.value.startsWith("  ❯ ") }?.groupValues?.get(1)
    val complete = top > 0 && EXIT_RULE.matches(rows[top - 1]) &&
        content.firstOrNull() == "  $EXIT_WARNING" && tasks.isNotEmpty() &&
        body.size == 4 && body.last() == "  $EXIT_FOOTER" && options.size == 3 &&
        options.map { it.groupValues[1] } == listOf("1", "2", "3") &&
        options.map { it.groupValues[2] } == EXIT_LABELS && focus != null
    val displayOrder = listOf(3, 1, 2)
    val choices = if (complete) displayOrder.map { Choice(EXIT_LABELS[it - 1], it.toString(), false) }
        else emptyList()
    // Retain the task rows when matching a tap against a fresh read. The focus may move.
    val identityRows = if (complete) frame.map { row ->
        if (row.startsWith("  ❯ ") && EXIT_OPTION.matches(row)) "    " + row.removePrefix("  ❯ ") else row
    } else frame
    return Prompt(EXIT_TITLE, choices, selected = focus.takeIf { complete }, region = identityRows,
        terminalReview = !complete, claudeExitControl = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, EXIT_TITLE), QBlock(QKind.TEXT, EXIT_WARNING)) +
            tasks.map { QBlock(QKind.TEXT, it.trim()) })).also { prompt ->
        if (complete) prompt.dialogRows = DialogRows(
            frame.map(::cardRegionRow),
            displayOrder.map { frame.indexOf(options[it - 1].value) },
        )
    }
}

internal fun claudeExitKeys(prompt: Prompt, choice: Choice): List<String>? {
    if (choice !in prompt.choices) return null
    val from = prompt.selected?.toIntOrNull() ?: return null
    val to = choice.keys.toIntOrNull() ?: return null
    return List(kotlin.math.abs(to - from)) { if (to > from) "down" else "up" } + "enter"
}
