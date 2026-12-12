package com.billmongan.herdrdroid.herdr

// Verified live by claude before merge.
private const val KEY_MOVE_DOWN = "down"
private const val KEY_MOVE_UP = "up"
private const val KEY_OPEN = "enter"

/** One row of Claude Code's view list under the composer: main or a named helper. */
internal data class ClaudeView(val name: String, val selected: Boolean, val row: Int)

/** The trailing agent list rows: two spaces, then the selected (●) or unselected (◯) glyph. */
private val AGENT_ROW = Regex("""^  ([◯●]) (\S+)""")

/**
 * The views Claude Code's input can go to, in the order the list draws them (main first). The list is
 * the trailing block of rows under the composer box; the "↓ N more" row and everything else are not
 * views. Empty when the screen has no agent list.
 */
internal fun claudeViews(screen: String): List<ClaudeView> {
    val lines = screen.lines()
    var end = lines.size
    while (end > 0 && AGENT_ROW.find(lines[end - 1]) == null) end--
    var start = end
    while (start > 0 && AGENT_ROW.find(lines[start - 1]) != null) start--
    return (start until end).mapIndexed { i, index ->
        val m = AGENT_ROW.find(lines[index])!!
        ClaudeView(m.groupValues[2], m.groupValues[1] == "●", i)
    }
}

/** The view input goes to: the selected row's name, or null when there is no list. */
internal fun claudeActiveView(screen: String): String? =
    claudeViews(screen).firstOrNull { it.selected }?.name

/**
 * The key names that move Claude Code's selection from its selected row to [target] and open it:
 * one move per row, then the open key. Null when [target] is the selected row or out of range.
 */
internal fun claudeSwitchKeys(views: List<ClaudeView>, target: Int): List<String>? {
    val selected = views.firstOrNull { it.selected } ?: return null
    if (target == selected.row || target !in views.indices) return null
    val move = if (target > selected.row) KEY_MOVE_DOWN else KEY_MOVE_UP
    return List(kotlin.math.abs(target - selected.row)) { move } + KEY_OPEN
}
