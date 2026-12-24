package com.billmongan.herdrdroid.herdr

/*
 * Freehand 0.1.5's picker, as its tui.py picker_body draws it. Top to bottom: the title on one row (cut with "…"), what it
 * is about in rows with one leading space, a blank row, the options ("   label", the chosen one " ❯ label" on a band as
 * wide as the pane), a blank row and the keys. A detail stands beside its label, or under it five columns in. A list of at
 * most six options wraps its labels; a longer one cuts them, and past ten options shows a window with "   4 of 15" under it.
 * In a short pane everything is one row each, cut, with " 1 of 2" right over the keys.
 */

private val FREEHAND_COUNT = Regex("""^( {1}| {3})(\d{1,6}) of (\d{1,6})$""")
private val FREEHAND_MARK = Regex("""^ ❯ """)
/** The pickers that act on files, folders or a conversation: their card has to name what they act on. */
private val FREEHAND_ACTS = Regex("""^(?:Do you trust|Undo these|Overwrite those|Put back|Rewind to|Delete )""")
/** How those start, to know a title that the pane cut earlier ("Overwrite tho…"). */
private val FREEHAND_ACT_TITLES = listOf("Do you trust", "Undo these", "Overwrite those", "Put back", "Rewind to", "Delete ")
/**
 * The pickers that change which provider or sign-in Freehand uses: remove a saved one, keep one in a plain file, or take
 * another provider for new sessions. The model and effort pickers are easy to change back and stay one tap.
 */
private val FREEHAND_SETTINGS = Regex("""^(?:Remove |Keep the |Use .+(?: for new sessions\?|…)$)""")
private val FREEHAND_KEEPS = Regex("""^(?:No\b|Never mind$|Cancel$)""")
private const val FREEHAND_TRUST_NOTE = "Either way, commands run with your permissions"

/**
 * Freehand's picker as a card, or null when its keys row is not the last thing on the screen (2.2.20: an answered picker).
 * A live picker the app can't read with certainty is a card that points to the terminal ([dialogForTerminal]): a label that
 * may be wrapped, no chosen row, or a folder or file list that is not all on the screen.
 */
internal fun detectFreehandPicker(text: String): Prompt? {
    val raw = text.lines().map { it.trimEnd('\r') }
    val lines = raw.map { it.trimEnd() }
    val footer = lines.indexOfLast { FREEHAND_PICKER_FOOTER.matches(it) }
    if (footer < 1 || !liveAtBottom(lines, footer)) return null
    fun up(from: Int, take: (String) -> Boolean): Int { var i = from; while (i > 0 && take(lines[i - 1])) i--; return i }

    val count = lines.subList(0, footer).indexOfLast { it.isNotBlank() }.takeIf { it >= 0 }?.let { FREEHAND_COUNT.matchEntire(lines[it])?.to(it) }
    val compact = count != null && count.second == footer - 1 && count.first.groupValues[1].length == 1
    // Only a list of more than ten has the counter in its option column; a shorter one has an option of that name.
    val counted = count?.takeIf { compact || it.first.groupValues[1].length == 3 && it.first.groupValues[3].toInt() > 10 }
    val end = counted?.second ?: up(footer) { it.isBlank() }
    val top = up(end) { it.startsWith("  ") && it.isNotBlank() || FREEHAND_MARK.containsMatchIn(it) || it == " ❯" }
    val aboutEnd = if (compact) top else up(top) { it.isBlank() }
    val titleAt = up(aboutEnd) { it.length > 1 && it[0] == ' ' && it[1] != ' ' && it[1] != '❯' }
    val about = lines.subList(titleAt, aboutEnd).map { it.trim() }
    val title = about.firstOrNull().orEmpty()
    if (lines.subList(top, end).singleOrNull()?.trim() == "nothing matches") return null
    fun forTerminal() = dialogForTerminal(title.ifEmpty { "Freehand asks a question." }, lines.subList(if (about.isEmpty()) top else titleAt, footer + 1), "freehand")
    if (about.isEmpty() || title.first() in "│├╰╭") return forTerminal()

    if (title.endsWith("…") && !FREEHAND_ACTS.containsMatchIn(title) && FREEHAND_ACT_TITLES.any { it.startsWith(title.dropLast(1)) })
        return dialogForTerminal("$title\nFile names do not fit, see the terminal.", lines.subList(titleAt, footer + 1), "freehand")
    val changes = FREEHAND_ACTS.containsMatchIn(title) && !title.startsWith("Do you trust") || FREEHAND_SETTINGS.containsMatchIn(title)

    // The pane's width, or less when the screen does not show it: the keys row is cut one short of it, the band is as wide.
    val width = raw.subList(titleAt, footer + 1).maxOf(::cells).let { if (lines[footer].endsWith("…")) maxOf(it, cells(lines[footer]) + 1) else it }
    val room = maxOf(width - 4, 12)
    class Row(val at: Int, val text: String)
    val found = mutableListOf<Row>()
    val under = mutableMapOf<Int, MutableList<String>>()
    for (i in top until end) when (val lead = if (FREEHAND_MARK.containsMatchIn(lines[i])) 3 else lines[i].length - lines[i].trimStart().length) {
        3 -> found.add(Row(i, lines[i].drop(3)))
        else -> if (lead < 5 || found.isEmpty()) return forTerminal() else under.getOrPut(found.lastIndex) { mutableListOf() }.add(lines[i].trim())
    }
    val marked = found.indices.singleOrNull { FREEHAND_MARK.containsMatchIn(lines[found[it].at]) }
    if (marked == null || found.size !in 2..20 || found.any { it.text.isBlank() || it.text.first() == ' ' }) return forTerminal()

    // Details beside the labels start in one column for every row, two blank columns past the longest label.
    val gap = if (under.isNotEmpty()) null else found.flatMap { r -> Regex(""" {2,}(?=\S)""").findAll(r.text).map { cells(r.text.take(it.range.last + 1)) } }
        .distinct().sorted().firstOrNull { c ->
            val longest = found.maxOf { r -> cells(cut(r.text, c).first) }
            longest == c - 2 || longest < c - 2 && c - 2 >= maxOf(room - 14, 10)
        }
    val split = found.map { r -> if (gap == null) r.text to "" else cut(r.text, gap) }
    // A label that did not fit goes on in the next row, which looks like one more option. A row is certain to be an option
    // only when its first word would have fitted on the row over it. A long or a short-pane list never wraps.
    val labelRoom = if (gap == null) room else (gap - 2).takeIf { it >= maxOf(room - 14, 10) }
    val neverWraps = compact || counted != null
    if (!neverWraps && labelRoom != null && found.indices.drop(1).any { n ->
            found[n].at == found[n - 1].at + 1 && split[n].second.isEmpty() &&
                cells(split[n - 1].first) + 1 + cells(split[n].first.substringBefore(' ')) > labelRoom }) return forTerminal()

    val first = (counted?.first?.groupValues?.get(2)?.toInt() ?: (marked + 1)) - marked
    if (first < 1) return forTerminal()
    val choices = split.mapIndexed { n, (label, beside) ->
        Choice(label, (first + n).toString(), pressEnter = true, description = beside.ifEmpty { under[n]?.joinToString(" ").orEmpty() }.ifEmpty { null },
            changes = changes && !FREEHAND_KEEPS.containsMatchIn(label))
    }
    val subject = if (!FREEHAND_ACTS.containsMatchIn(title)) null else {
        if (choices.any { it.label.endsWith("…") }) return forTerminal()
        freehandSubject(title, about.drop(1), compact, lines.subList(0, titleAt)) ?: return forTerminal()
    }
    // A long list, or any list in a short pane, shows only some of its options.
    val part = counted?.first?.groupValues?.get(3)?.toInt()?.takeIf { it > choices.size }
        ?.let { "Options $first to ${first + choices.size - 1} of $it are shown. The others are in the terminal." }
    val notes = (about.drop(1).filter { subject == null || it !in subject.lines() } + listOfNotNull(part)).joinToString(" ")
    return Prompt(title, choices, selected = (first + marked).toString(), freehandPicker = true,
        parts = QuestionParts(emptyList(), listOfNotNull(QBlock(QKind.HEADING, title), subject?.takeIf { it != title }?.let { QBlock(QKind.COMMAND, it) },
            notes.takeIf { it.isNotEmpty() }?.let { QBlock(QKind.TEXT, it) })),
        approvalIdentity = subject?.let { (listOf(title, it) + choices.map { c -> c.label }).joinToString("\n") })
}

/** [s] before and from cell column [at]. */
private fun cut(s: String, at: Int): Pair<String, String> {
    var i = 0
    while (i < s.length && displayColumn(s, i) < at) i++
    return s.take(i).trimEnd() to s.drop(i).trim()
}

/** What the picker [title] acts on, all of it as the screen shows it, or null when part of it is missing. */
private fun freehandSubject(title: String, about: List<String>, compact: Boolean, over: List<String>): String? {
    if (title.startsWith("Do you trust")) {
        if (compact) return about.singleOrNull()?.let { Regex("""^(\S.*?) Either\b.*$""").find(it)?.groupValues?.get(1) }?.takeIf { '…' !in it }
        val note = about.indexOfFirst { it.startsWith("Either ") && FREEHAND_TRUST_NOTE.startsWith(it.take(FREEHAND_TRUST_NOTE.length)) }
        return about.take(maxOf(note, 0)).joinToString("\n").ifEmpty { null }
    }
    // These two ask under a message that lists the files.
    val lists = title.startsWith("Undo these") || title.startsWith("Overwrite those")
    if (!lists) return title.takeIf { '…' !in it }
    val said = over.dropLastWhile { it.isBlank() }.takeLastWhile { it.startsWith("  ") && it.isNotBlank() }.map { it.drop(2) }
    val all = said.joinToString(" ") { it.trim() }
    val whole = if (title.startsWith("Undo these")) all.startsWith("Restore the files to how they were before ") && !Regex("""… \d+ more$""").containsMatchIn(all)
        else Regex("""^\S.* changed after the agent edited (?:it|them)\b""").containsMatchIn(all) && !Regex(""" and \d+ more changed after """).containsMatchIn(all)
    return said.joinToString("\n").takeIf { whole && said.last().trim() != "Kept." }
}
