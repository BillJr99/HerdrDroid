package com.billmongan.herdrdroid.herdr

private val CLIPPED_CONFIRM = Regex("""(?:⇆|←→)\s+select\s+enter\s+confir$""")
private val FULLSCREEN_TOGGLE = Regex("""^\S+\s+(?:fullscreen|minimize)$""")

/** OpenCode 2.4.3 clips the last character of its stacked hint in a 46-column viewport. */
internal fun openCodeClippedPermissionHint(rows: List<String>, footer: Int, control: String): MatchResult? {
    val hint = CLIPPED_CONFIRM.find(control) ?: return null
    if (!FULLSCREEN_TOGGLE.matches(control.substring(0, hint.range.first).trimEnd())) return null
    val row = rows[footer]
    val gutter = row.takeWhile { it == ' ' } + '┃'
    if (!row.startsWith(gutter) || footer < 2 || !rows[footer - 1].startsWith(gutter) ||
        rows[footer - 1].removePrefix(gutter).isNotBlank() || !rows[footer - 2].startsWith(gutter)) return null
    // OpenCode reserves a column inside the pane. Retain the complete hint requirement if the
    // shortened word is followed by whitespace or was cut out of a wider frame.
    if (row.lastOrNull() != 'r' || rows[footer - 2].length - row.length !in 0..1) return null
    return hint
}

internal fun openCodePermissionEscRejects(control: String, hint: MatchResult): Boolean =
    !control.substring(0, hint.range.first).trimEnd().endsWith(" minimize")

internal fun openCodePermissionTwoButtonFocus(chars: List<Styled>, fills: List<List<Int>?>): String? {
    if (fills.size != 2 || fills.any { it == null } || fills[0] == fills[1]) return null
    // In 2.4.3 the left border's foreground uses the focused button's background color.
    val border = chars.firstOrNull { !it.ch.isWhitespace() }?.takeIf { it.ch == '┃' } ?: return null
    val fill = when {
        border.rgb >= 0 -> listOf(48, 2, (border.rgb shr 16) and 255, (border.rgb shr 8) and 255, border.rgb and 255)
        border.idx >= 0 -> listOf(48, 5, border.idx)
        else -> return null
    }
    return fills.indexOf(fill).takeIf { it >= 0 }?.let { (it + 1).toString() }
}
