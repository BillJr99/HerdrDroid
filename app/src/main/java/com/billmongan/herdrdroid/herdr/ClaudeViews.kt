package com.billmongan.herdrdroid.herdr

// Verified live by claude before merge.
private const val KEY_MOVE_DOWN = "down"
private const val KEY_MOVE_UP = "up"
private const val KEY_OPEN = "enter"

/** One row of Claude Code's view list under the composer: main or a named helper. [label] keeps the name plus its summary so two helpers of one type stay distinguishable. */
internal data class ClaudeView(val name: String, val selected: Boolean, val row: Int, val label: String = name)

/** The trailing agent list rows: two spaces, then the selected (●) or unselected (◯) glyph. */
private val AGENT_ROW = Regex("""^  ([◯●]) (\S+)(?:\s{2,}(.*))?$""")

/**
 * The views Claude Code's input can go to, in the order the list draws them (main first). The list is
 * the trailing block of rows under the composer box; the "↓ N more" row and everything else are not
 * views. Empty when the screen has no agent list.
 */
internal fun claudeViews(screen: String): List<ClaudeView> {
    // Live reads carry ANSI styles on these rows; match the plain text.
    val lines = stripAnsi(screen).lines()
    // The list sits under the composer box's closing rule: bound the backward scan to the
    // trailing block below the last full-width rule, so transcript rows shaped like agent
    // rows above it are never read as views.
    val ruleAt = lines.indexOfLast { it.trim().all { c -> c == '─' } && it.trim().length >= 20 }
    if (ruleAt < 0) return emptyList()
    var end = lines.size
    while (end > ruleAt + 1 && AGENT_ROW.find(lines[end - 1]) == null) end--
    var start = end
    while (start > ruleAt + 1 && AGENT_ROW.find(lines[start - 1]) != null) start--
    if (start == end) return emptyList()
    return (start until end).mapIndexed { i, index ->
        val m = AGENT_ROW.find(lines[index])!!
        val summary = m.groupValues[3].trim()
        ClaudeView(m.groupValues[2], m.groupValues[1] == "●", i,
            label = if (summary.isEmpty()) m.groupValues[2] else "${m.groupValues[2]} · ${summary.take(48)}")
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

/**
 * The switch keys for [targetLabel] recomputed on a fresh read, or null to refuse:
 * the view list must still be there, exactly one row must carry [targetLabel], and
 * the composer must be empty (a draft would eat the Down/Enter keys). Matching by
 * label, not row, so a selection that moved between display and tap still lands on
 * the intended row.
 */
internal fun claudeViewSwitchKeys(screen: String, targetLabel: String): List<String>? {
    val views = claudeViews(screen)
    if (views.isEmpty()) return null
    if (claudeComposerHasDraft(screen)) return null
    val targets = views.filter { it.label == targetLabel }
    if (targets.size != 1) return null
    return claudeSwitchKeys(views, targets.single().row)
}

/** Writer's block glyphs that lead Claude Code's composer prompt row. */
private val COMPOSER_LEAD = Regex("""^[!❯>]\s?(.*)$""")

/**
 * True when the composer box on this screen holds unsent text. The box is the block
 * between the last two full-width rules above the agent list; its prompt row leads
 * with ❯ (or ! in bash mode). The empty placeholder ("Message @…" and friends) is
 * not a draft. [composerDraftOf] is tried first for framed boxes; this covers the
 * unframed box the view list sits under.
 */
internal fun claudeComposerHasDraft(screen: String): Boolean {
    if (composerDraftOf(screen, "claude") != null) return true
    val lines = stripAnsi(screen).lines()
    // A rule line is a long run of ─ at the start; the opening rule may carry the box title after it.
    val rules = lines.indices.filter { lines[it].trim().takeWhile { c -> c == '─' }.length >= 20 }
    if (rules.size < 2) return false
    val box = lines.subList(rules[rules.size - 2] + 1, rules.last())
    return box.any { row ->
        val text = COMPOSER_LEAD.find(row.trim())?.groupValues?.get(1)?.trim().orEmpty()
        text.isNotEmpty() && !text.startsWith("Message @") && !isComposerHint("claude", text)
    }
}
