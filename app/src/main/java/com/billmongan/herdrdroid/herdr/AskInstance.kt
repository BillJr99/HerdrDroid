package com.billmongan.herdrdroid.herdr

/*
 * 2.2.20: telling one question from a later one with the same words. An agent may ask "git push?" again after the first
 * was answered at the computer; an answer that waited was given to the first. What was on the screen above the question
 * tells them apart: new work leaves new rows there.
 */

/** Fewer rows than this above a question prove nothing. */
private const val ROWS_NEEDED = 8
private const val LETTERS_NEEDED = 80
private const val LETTERS_KEPT = 2_000
/** So many letters at both ends of the rows are a repetition, not chance. */
private const val REPEAT = 4
/** How far over its options a question can start, and how far over a part of it its own frame can be. */
private const val ASK_WITHIN = 60
private const val FRAME_WITHIN = 6
private val LEADING_MARKS = Regex("""^[^\p{L}\p{N}$/~.]+""")

/**
 * 2.2.32: a row that changes by itself while a question waits: a spinner, how long a turn took, a clock, and what
 * Claude's background agents are doing. It is no sign of new work, so it never counts.
 */
private val MOVING = listOf(
    Regex("""^[⠀-⣿·✢✳✶✻✽✺◐◓◑◒] .*(?:…|\bfor (?:\d+[hms] ?)+).*$"""),
    Regex("""\bbackground (?:agents?|tasks?|shells?|terminals?)\b""", RegexOption.IGNORE_CASE),
    Regex("""\besc to interrupt\b""", RegexOption.IGNORE_CASE),
    Regex("""^[├└]─? ?\S.*$"""),
    Regex("""^\W*\d{1,2}:\d\d(?::\d\d)?(?: ?[AP]M)?\W*$""", RegexOption.IGNORE_CASE),
)

private fun moves(row: String) = MOVING.any { it.containsMatchIn(row) }

/** The rows of [screen] above the question [p], oldest first; null when the question is not found there. */
internal fun rowsAboveAsk(screen: String, p: Prompt): List<String>? {
    val rows = stripAnsi(screen).replace("\r", "").lines()
    val heads = p.choices.filter { it.keys != OMP_STEER }.map(::headOf).filter { it.isNotEmpty() }
    var first = rows.size
    if (heads.isEmpty()) return null
    for (h in heads.asReversed()) {
        val from = if (first == rows.size) 0 else maxOf(0, first - 12)
        first = (minOf(first, rows.lastIndex) downTo from).firstOrNull { letters(rows[it]).contains(h) } ?: return null
    }
    val asks = ((p.parts?.blocks?.map { it.text } ?: p.question.lines()) + p.question.lines()).map { letters(it).take(40) }.filter { it.length >= 3 }
    val width = widthOf(rows)
    var top = (first - 1 downTo maxOf(0, first - ASK_WITHIN)).firstOrNull { e ->
        topEdge(rows[e], width) && letters(rows.subList(e, first).joinToString("")).let { body -> asks.all { it in body } }
    } ?: return null
    // The frame around it all is drawn over its title rows.
    (top - 1 downTo maxOf(0, top - FRAME_WITHIN)).firstOrNull { r -> rows[r].trim().let { it.length >= 3 && it.all { c -> c in "─━═" } } && topEdge(rows[r], width) }
        ?.let { top = it }
    return rows.take(top).filterNot { moves(it.trim()) }.map { volatileFreeRow(it).replace(LEADING_MARKS, "").trim() }.filter { it.isNotEmpty() }
}

/** Whether [above] is enough to know the question by later. */
internal fun tellsApart(above: List<String>?): Boolean = above != null && above.size >= ROWS_NEEDED

/**
 * Whether [now] can only be the question [before] was read over: the same words stand above it, enough of them, and they
 * do not repeat themselves, as an agent in a loop leaves the same rows above each of its questions. Only letters and
 * digits count (2.2.32), so a pane of another width, which wraps the same rows elsewhere, still agrees.
 */
internal fun sameAskInstance(before: List<String>?, now: List<String>?): Boolean {
    if (before == null || now == null || !tellsApart(before)) return false
    val was = letters(before.joinToString(""))
    val here = letters(now.joinToString(""))
    val tail = was.takeLast(minOf(was.length, here.length, LETTERS_KEPT))
    if (tail.length < LETTERS_NEEDED || !here.endsWith(tail)) return false
    // New work that ends in the words before it would leave this tail as it was.
    if ((1..tail.length - REPEAT).any { tail.startsWith(tail.substring(it)) }) return false
    return listOf(was, here).all { it.indexOf(tail) == it.length - tail.length }
}
