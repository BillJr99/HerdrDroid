package com.billmongan.herdrdroid.herdr

/**
 * 2.2.8 (the user: codex "sat blocked" on its own update prompt, which the app showed nothing for): Codex's
 * "Update available · <from> → <to>" prompt, its release-notes row, then "› 1. Update now (runs `…`)",
 * "2. Skip", "3. Skip until next version" and the footer "enter continue · esc skip". A card with the
 * three options, "Update now" with the exact command it runs; answered with the arrows from the
 * highlighted row and Enter, under the usual check. Only with that footer as the screen's last row
 * (blank rows aside), the heading over it and a single highlight; otherwise null.
 */
private val CODEX_UPDATE_HEAD = Regex("""^Update available · \S+ → \S+$""")
private val CODEX_UPDATE_FOOTER = Regex("""^enter continue · esc skip$""")
private val CODEX_UPDATE_OPTION = Regex("""^(›\s*)?(\d)\.\s+(\S.*)$""")

internal fun codexUpdatePrompt(text: String): Prompt? {
    val rows = text.lines().takeLast(80).map { it.trim() }
    val footer = rows.indexOfLast { it.isNotBlank() }
    if (footer < 0 || !CODEX_UPDATE_FOOTER.matches(rows[footer])) return null
    val head = (footer - 1 downTo maxOf(0, footer - 30)).firstOrNull { CODEX_UPDATE_HEAD.matches(rows[it]) } ?: return null
    val notes = mutableListOf<String>()
    val options = mutableListOf<Triple<String, String, Boolean>>()
    val optionAt = mutableListOf<Int>()
    var lastRow = -1
    for (i in head + 1 until footer) {
        val r = rows[i]
        if (r.isBlank()) continue
        val m = CODEX_UPDATE_OPTION.matchEntire(r)
        when {
            m != null -> { optionAt += i; lastRow = i; options += Triple(m.groupValues[2], m.groupValues[3].trim(), m.groupValues[1].isNotEmpty()) }
            // A long option the terminal wrapped goes on its row, as the terminal cut it.
            options.isNotEmpty() -> { lastRow = i; options[options.size - 1] = options.last().let { Triple(it.first, it.second + r, it.third) } }
            else -> notes += r
        }
    }
    if (options.size < 2 || options.map { it.first } != (1..options.size).map { it.toString() } || options.count { it.third } != 1) return null
    // "1.2.0 → 1.3.0" reads "1.2.0 to 1.3.0": a lone arrow on a card or alert reads as a row mark.
    val heading = rows[head].replace(" → ", " to ")
    val lines = listOf(QLine(heading)) + notes.map { QLine(it) }
    return Prompt(
        (listOf(heading) + notes).joinToString(" "),
        options.map { Choice(it.second, it.first, false) },
        selected = options.single { it.third }.first,
        parts = questionParts(lines),
        updateAvailable = true,
    ).also { p ->
        val screen = text.lines().takeLast(80)
        p.dialogRows = DialogRows(screen.subList(head, lastRow + 1).map { cardRegionRow(it) }, optionAt.map { it - head })
    }
}

/** Codex's resume-directory picker (2.2.17): its heading, four numbered options and footer. */
private val CODEX_RESUME_HEAD = Regex("""^Working directory · resume$""")
private val CODEX_RESUME_FOOTER = Regex("""^enter continue · esc use session · \^c quit$""")
private val CODEX_RESUME_OPTION = Regex("""^(›\s*)?(\d)\.\s+(\S.*)$""")

/**
 * 2.2.17 (the user: "codex update card says runs and then does black background text in the card"): after an update Codex
 * asks which directory to resume in. Its exact heading, four options and footer as the screen's last row prove its own
 * frame; the generic menu read finds no top edge above it (its header rows join into one run-on question), so the card
 * never left "reading" and the chat showed the raw screen in its dark terminal box. This reads the heading whole.
 */
internal fun codexResumePickerPrompt(text: String): Prompt? {
    val raw = stripAnsi(text).lines().takeLast(80)
    val rows = raw.map { it.trim() }
    val footer = rows.indexOfLast { it.isNotBlank() }
    if (footer < 0 || !CODEX_RESUME_FOOTER.matches(rows[footer])) return null
    data class Option(val at: Int, val key: String, val label: String, val marked: Boolean)
    // The heading is its own row and scopes the options below it: scrollback or a version banner above it must
    // not take its place, and a numbered scrollback row above it must not be read as one of the picker's options.
    // Options stay within 12 rows of the footer; the heading may sit up to 12 rows above option 1 (up to 24 above footer).
    val head = (footer - 1 downTo maxOf(0, footer - 24)).firstOrNull { CODEX_RESUME_HEAD.matches(rows[it]) } ?: return null
    val options = (maxOf(head + 1, footer - 12) until footer).mapNotNull { i ->
        CODEX_RESUME_OPTION.matchEntire(rows[i])?.let { Option(i, it.groupValues[2], it.groupValues[3].trim(), it.groupValues[1].isNotEmpty()) }
    }.sortedBy { it.at }
    if (options.size != 4 || options.map { it.key } != listOf("1", "2", "3", "4") ||
        options.count { it.marked } != 1 || options.first().at - head > 12) return null
    val heading = rows[head]
    val notes = rows.subList(head + 1, options.first().at).filter { it.isNotBlank() }
    return Prompt(
        heading,
        options.map { Choice(it.label, it.key, false) },
        selected = options.single { it.marked }.key,
        parts = QuestionParts(emptyList(),
            listOf(QBlock(QKind.HEADING, heading)) + notes.map { QBlock(QKind.TEXT, it) }),
        codexResumePicker = true,
    ).also { p ->
        p.dialogRows = DialogRows(raw.subList(head, options.last().at + 1).map { cardRegionRow(it) },
            options.map { it.at - head })
    }
}
