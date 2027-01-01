package com.billmongan.herdrdroid.herdr

/**
 * 2.3.24 (hd-kiro-draft-copy-0101): Kiro's own working line while a turn runs, "Kiro is working <dot>
 * 3m 42s <dot> Type to steer <dot> Ctrl+S to queue", in each of its three glyph sets and each time form
 * (seconds alone, minutes and seconds, hours, minutes and seconds). Its own text, not a draft. No free
 * suffix: any other words after it are typing, so "Kiro is working on it" stays a draft. A narrow pane
 * cuts the line with an ellipsis at any point of the tail, or right after the time.
 */
fun kiroWorkingLine(dot: String): Regex {
    val time = """(?:\d+h )?(?:\d+m )?\d+s"""
    val tail = " $dot Type to steer $dot Ctrl+S to queue"
    // The tail cut at any character, then an ellipsis (or a plain "...").
    val cut = (0..tail.length).joinToString("|") { k -> Regex.escape(tail.substring(0, k)) + """(?:\u2026|\.\.\.)""" }
    return Regex("""^Kiro is working ${Regex.escape(dot)} $time(?:${Regex.escape(tail)}|$cut)$""")
}
