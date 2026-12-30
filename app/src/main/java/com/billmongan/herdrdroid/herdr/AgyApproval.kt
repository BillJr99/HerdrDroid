package com.billmongan.herdrdroid.herdr

private const val FEEDBACK_TITLE = "How's the CLI experience so far? Help us improve:"
private val feedbackOptions = Regex("""\[1] Good\s+\[2] Fine\s+\[3] Bad\s+\[0] Skip""")

/** Agy leaves the survey above its shortcuts footer even when Herdr reports the turn done. */
internal fun agyFeedback(screen: String): Prompt? {
    val rows = stripAnsi(screen).lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList().takeLast(3)
    if (rows.size != 3 || rows[0] != FEEDBACK_TITLE || !feedbackOptions.matches(rows[1]) ||
        !rows[2].startsWith("? for shortcuts")) return null
    return Prompt(FEEDBACK_TITLE, listOf(
        Choice("Good", "1", false), Choice("Fine", "2", false),
        Choice("Bad", "3", false), Choice("Skip", "0", false)
    ), numberKeys = true, region = rows)
}

private val MANAGE_HINT = Regex("""(?i:ctrl[+-]k|\^k|c-k) approve · alt\+j manage""")
private val GUTTER = Regex("""^( {0,2})┃ +(.+)$""")
private const val AGENT_NAME = "[A-Za-z0-9][A-Za-z0-9._-]{0,79}"
private val HEADER = Regex("""^($AGENT_NAME) needs approval for Bash$""")
private val PICKER_HEADER = Regex("""^($AGENT_NAME) has a question$""")
private val COMMAND = Regex("""^● Bash\((.+)\)$""")
private val RULE = Regex("""^─{3,}$""")

/** An AGY subagent can request approval underneath its parent's composer while it is working. */
internal fun agySubagentApproval(screen: String): Prompt? {
    val rows = stripAnsi(screen).lines().dropLastWhile { it.isBlank() }.takeLast(4).map(String::trimEnd)
    val footer = rows.lastOrNull()?.let(GUTTER::matchEntire)
    if (footer == null || !MANAGE_HINT.matches(footer.groupValues[2])) return agyManagedApprovalReview(screen)
    val review = Prompt("Review the AGY approval", emptyList(), region = rows, terminalReview = true,
        agyApproval = true)
    if (rows.size != 4) return review
    val gutters = rows.map { GUTTER.matchEntire(it) ?: return review }
    if (gutters.any { it.groupValues[1] != footer.groupValues[1] }) return review
    val heading = gutters[0].groupValues[2]
    if (!HEADER.matches(heading) || !RULE.matches(gutters[1].groupValues[2])) return review
    val command = COMMAND.matchEntire(gutters[2].groupValues[2])?.groupValues?.get(1) ?: return review
    if (command.isBlank() || command.contains('…') || command.contains("...") ||
        command.any { it.isISOControl() || it == '\uFFFD' }) return review
    return Prompt(heading, listOf(Choice("Approve once (Ctrl+K)", "ctrl+k", false)),
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.COMMAND, command))),
        approvalIdentity = rows.joinToString("\n"), agyApproval = true)
}

private val QUESTION_ANSWER_HINT = Regex("""(?i:ctrl[+-]k|\^k|c-k) answer · alt\+j manage""")
private val QUESTION_PICKER_HINT = "↑/↓ Navigate · enter Select · esc Skip"
/** Antigravity 1.5.22's open Write-in answer box under its question picker (2.2.13). */
private const val QUESTION_WRITE_IN_HINT = "enter Submit · esc Back"
private const val QUESTION_WRITE_IN_LABEL = "Your answer:"
/** agy's status row under a dialog: "esc to cancel", then its mode chip ("Orchestrator · <model> · <effort>"). */
private val AGY_STATUS_ROW = Regex("""esc to cancel\s{2,}Orchestrator · .+""")
private val QUESTION_PICKER_HEADER = Regex("""Question (\d+)/([1-9]\d*): (.+)""")
private val QUESTION_PICKER_ROW = Regex("""(> )?([1-9]\d*)\. (.+)""")
private val ORCHESTRATOR_FOOTER = Regex("""Orchestrator · .+ · \d+ subagent\(s\)""")
private val ORCHESTRATOR_SHORTCUTS = Regex("""\? for shortcuts\s{2,}Orchestrator · .+ · \d+ subagent\(s\)""")
private val BLOCKED_AGENT = Regex("""● Agent\(($AGENT_NAME)(?:: [^)]+)?\) · .+\s+Blocked · (AskQuestion|Bash) · .+""")
private const val MANAGED_APPROVAL_HINT = "↑/↓ navigate · / select · enter confirm · esc cancel"

private fun blockedAgyBanner(rows: List<String>, tool: String): Pair<String, List<String>>? {
    if (rows.size < 10 || !ORCHESTRATOR_SHORTCUTS.matches(rows.last().trim())) return null
    val tail = rows.filter { it.trim() != "┃" }.takeLast(10)
    if (tail.size != 10) return null
    if (listOf(4, 6, 8).any { !RULE.matches(tail[it].trim()) } || tail[5].trim() != ">") return null
    val blocked = BLOCKED_AGENT.matchEntire(tail[7].trim()) ?: return null
    if (blocked.groupValues[2] != tool) return null
    val banner = tail.take(4).map { GUTTER.matchEntire(it) ?: return null }
    val gutter = banner.first().groupValues[1]
    if (banner.any { it.groupValues[1] != gutter } || !RULE.matches(banner[1].groupValues[2])) return null
    return blocked.groupValues[1] to banner.map { it.groupValues[2] }
}

private fun agyManagedApprovalReview(screen: String): Prompt? {
    val rows = stripAnsi(screen).lines().takeLast(80).map(String::trimEnd).filter(String::isNotBlank)
    fun review(question: String, command: String, frame: List<String>) =
        Prompt(question, emptyList(), region = frame, terminalReview = true,
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, command))), agyApproval = true)

    blockedAgyBanner(rows, "Bash")?.let { (agent, banner) ->
        val heading = "$agent needs approval for Bash"
        val command = COMMAND.matchEntire(banner[2])?.groupValues?.get(1)
        if (banner[0] == heading && MANAGE_HINT.matches(banner[3]) && !command.isNullOrBlank()) {
            return review(heading, command, banner)
        }
    }
    val last = rows.lastOrNull() ?: return null
    val footerIndex = rows.lastIndex - if (ORCHESTRATOR_FOOTER.matches(last.trim())) 1 else 0
    if (rows.getOrNull(footerIndex)?.trim() != MANAGED_APPROVAL_HINT) return null
    val heading = rows.take(footerIndex).indexOfLast { it.trim() == "⚠ Approval Required" }
    if (heading < 0 || heading + 7 >= footerIndex || rows[heading + 1].trim() != "> Bash" ||
        rows[heading + 3].trim().removePrefix("> ") != "1. Yes, approve" ||
        rows[heading + 4].trim().removePrefix("> ") != "2. No, deny" ||
        !RULE.matches(rows[heading + 5].trim()) ||
        !rows[heading + 6].trim().startsWith("Trajectory ") || heading + 8 != footerIndex) {
        return Prompt("Review the AGY approval", emptyList(),
            region = listOf(MANAGED_APPROVAL_HINT), terminalReview = true, agyApproval = true)
    }
    return review("Review the AGY approval", rows[heading + 2].trim(), rows.subList(heading, footerIndex + 1))
}

/** A native question may sit above the default parent composer, or inside an open subagent picker. */
internal fun agySubagentQuestion(screen: String): Prompt? {
    val rows = stripAnsi(screen).lines().takeLast(80).map(String::trimEnd).filter(String::isNotBlank)
    val last = rows.lastOrNull() ?: return null
    fun review(question: String, details: List<String>, frame: List<String>) =
        Prompt(question, emptyList(), region = frame, terminalReview = true,
            parts = QuestionParts(emptyList(), details.map { QBlock(QKind.TEXT, it) }))

    val footerIndex = rows.lastIndex - if (ORCHESTRATOR_FOOTER.matches(last.trim())) 1 else 0
    if (rows.getOrNull(footerIndex)?.trim() == QUESTION_PICKER_HINT) {
        val options = rows.take(footerIndex).asReversed()
            .takeWhile { QUESTION_PICKER_ROW.matches(it.trim()) }.asReversed()
            .map { QUESTION_PICKER_ROW.matchEntire(it.trim())!! }
        val headerIndex = footerIndex - options.size - 1
        val header = rows.getOrNull(headerIndex)?.trim()?.let(QUESTION_PICKER_HEADER::matchEntire)
        if (header != null && options.size >= 2 &&
            options.map { it.groupValues[2].toIntOrNull() } == (1..options.size).toList() &&
            options.count { it.groupValues[1].isNotEmpty() } == 1 &&
            rows.getOrNull(headerIndex - 1)?.trim()?.let(RULE::matches) == true &&
            rows.getOrNull(headerIndex - 2)?.trim() == "Question") {
            val current = header.groupValues[1].toIntOrNull()
            val total = header.groupValues[2].toIntOrNull()
            if (current != null && total != null && current in 1..total) {
                return review(header.groupValues[3], options.map { it.groupValues[3] },
                    rows.subList(headerIndex - 2, footerIndex + 1))
            }
        }
        return review("Review the AGY question", emptyList(), listOf(QUESTION_PICKER_HINT))
    }

    // 2.2.13 (the user: "antigravity doesn't show blocked ... when it has a question"): with its Write-in row
    // open ("Your answer:" over "enter Submit · esc Back") herdr calls agy done, though the question still
    // waits. The same picker, its rows unchanged above the answer box, is a question to answer in Terminal.
    // Its hint sits on the last row, or over agy's own status row ("esc to cancel   Orchestrator · …").
    val writeIn = listOf(footerIndex, footerIndex - 1).firstOrNull { i ->
        rows.getOrNull(i)?.trim() == QUESTION_WRITE_IN_HINT && (i == footerIndex || (AGY_STATUS_ROW.matches(rows[footerIndex].trim()) || AGY_LIVE_FOOTER.matches(rows[footerIndex].trim())))
    }
    if (writeIn != null) {
        val footerIndex = writeIn
        val box = rows.take(footerIndex).indexOfLast { it.trim() == QUESTION_WRITE_IN_LABEL }
        if (box >= 0 && footerIndex - box <= 6) {
            val options = rows.take(box).asReversed()
                .takeWhile { QUESTION_PICKER_ROW.matches(it.trim()) }.asReversed()
                .map { QUESTION_PICKER_ROW.matchEntire(it.trim())!! }
            val headerIndex = box - options.size - 1
            val header = rows.getOrNull(headerIndex)?.trim()?.let(QUESTION_PICKER_HEADER::matchEntire)
            if (header != null && options.size >= 2 &&
                options.map { it.groupValues[2].toIntOrNull() } == (1..options.size).toList() &&
                options.count { it.groupValues[1].isNotEmpty() } == 1 &&
                rows.getOrNull(headerIndex - 1)?.trim()?.let(RULE::matches) == true) {
                return review(header.groupValues[3], options.map { it.groupValues[3] },
                    rows.subList(headerIndex - 1, footerIndex + 1))
            }
        }
        return null
    }

    val row = GUTTER.matchEntire(last)?.groupValues?.get(2)
    if (row != null && PICKER_HEADER.matches(row)) return review(row, emptyList(), listOf(row))

    // Only accept an earlier banner when the complete native footer binds it to a blocked agent.
    val (agent, banner) = blockedAgyBanner(rows, "AskQuestion") ?: return null
    if (banner[0] != "$agent has a question" || !QUESTION_ANSWER_HINT.matches(banner[3])) return null
    val question = banner[2].takeIf { it.startsWith("? ") }?.drop(2)?.takeIf { it.isNotBlank() }
        ?: return null
    return review(question, listOf("$agent has a question"), banner)
}

private val SHELL_APPROVAL_HINT = Regex(
    """↑/↓ Navigate · tab Amend · ctrl\+g edit/expand command""", RegexOption.IGNORE_CASE,
)
private val AGY_APPROVAL_FOOTER = Regex("""esc to cancel(?:\s{2,}\S.*)?""", RegexOption.IGNORE_CASE)

/** A native shell approval can omit the command's tail from both the viewport and recent history. */
internal fun agyClippedShellCommand(screen: String): String? {
    val rows = stripAnsi(screen).lines().takeLast(80).map(String::trim)
        .filter(String::isNotEmpty)
    if (rows.size < 8 || !AGY_APPROVAL_FOOTER.matches(rows.last()) ||
        !SHELL_APPROVAL_HINT.matches(rows[rows.lastIndex - 1])) return null
    val question = rows.indexOfLast { it == "Run this command?" }
    if (question < 2 || question >= rows.size - 4 ||
        rows[question + 1].removePrefix("> ").trim() != "1. Yes, run command" ||
        rows[rows.lastIndex - 2].removePrefix("> ").trim() != "4. No, cancel") return null
    val intro = rows.subList(0, question).indexOfLast { it == "Requesting permission for:" }
    if (intro < 0 || intro + 1 >= question) return null
    val lastCommandRow = rows[question - 1]
    if (!lastCommandRow.endsWith("...") && !lastCommandRow.endsWith("…")) return null
    return rows.subList(intro + 1, question).joinToString("\n")
}

private val FILE_ACCESS_PATH = Regex("""(Read|Write): (\S.*)""")
/** The create dialog names the new file bare, then a "+N" (or "+N -M") change count. */
private val FILE_CREATE_PATH = Regex("""([/~]\S.*?)(?:\s+\+\d+(?:\s+-\d+)?)?""")
/** The native footer's own status chip, and nothing else after it: "esc to cancel", two or more spaces, "[mode · ]model · effort", e.g. "Orchestrator · Gemini 4 Neon · high" or the older "Gemini 3.8 Flash · low". */
// hd236-agy-file: the task count may precede the needs-you chip and the agents hint.
private val AGY_LIVE_FOOTER = Regex("""esc to cancel\s{2,}(?:[A-Za-z]+ · )?[^·]+ · [A-Za-z]+(?: · \d+ task\(s\) · /tasks)?(?: · ⚑ \d+ needs? you · alt\+\[ agents)?""", RegexOption.IGNORE_CASE)
private val FILE_NAV_HINT = Regex("""↑/↓ Navigate(?: · f full diff)?""")

private fun fileChoice(row: String) = row.trim().removePrefix("> ").removePrefix("❯ ")

/** One of the native file dialogs: its title row, its question and its three choices. */
private class AgyFileDialog(val title: String, val question: String, val choices: List<String>)

private val FILE_ACCESS_DIALOG = AgyFileDialog("File access", "Allow access to this file?",
    listOf("Yes, allow access", "Yes, and always allow non-workspace access", "No, deny access"))
private val FILE_CREATE_DIALOG = AgyFileDialog("Create file", "Allow creation of this file?",
    listOf("Yes, allow creation", "Yes, and always allow non-workspace access", "No, deny creation"))
private val FILE_DIALOGS = listOf(FILE_ACCESS_DIALOG, FILE_CREATE_DIALOG)

/** A complete native picker above newer activity cannot supply the generic parser's question or hint. */
internal fun agyAfterFileDialog(rows: List<String>): Int? {
    for (footer in rows.indices.reversed()) {
        if (!AGY_APPROVAL_FOOTER.matches(rows[footer].trim())) continue
        val tail = rows.subList(footer + 1, rows.size)
        if (!agentWentOn(tail) && tail.none { it.trimStart().startsWith("? for shortcuts") }) continue
        var at = footer
        fun previous(): String? {
            do { at-- } while (at >= 0 && rows[at].isBlank())
            return rows.getOrNull(at)?.trim()
        }
        if (previous()?.let(FILE_NAV_HINT::matches) != true) continue
        val last = previous() ?: continue
        val dialog = FILE_DIALOGS.firstOrNull { fileChoice(last) == "3. ${it.choices[2]}" }
        if (dialog != null &&
            fileChoice(previous() ?: continue) == "2. ${dialog.choices[1]}" &&
            fileChoice(previous() ?: continue) == "1. ${dialog.choices[0]}" &&
            previous() == dialog.question) return footer + 1
        // hd236-agy-file: the two-row form (first and last label only): No is 2 here.
        val short = FILE_DIALOGS.firstOrNull { fileChoice(last) == "2. ${it.choices[2]}" }
        if (short != null &&
            fileChoice(previous() ?: continue) == "1. ${short.choices[0]}" &&
            previous() == short.question) return footer + 1
    }
    return null
}

/**
 * The file access and file create pickers have their own digit shortcuts and an Esc cancel. The create
 * dialog (2.2.13) also shows the new path and a short diff, and its hint row can end in "f full diff".
 */
internal fun agyFileAccess(screen: String): Prompt? {
    val raw = stripAnsi(screen).lines().takeLast(80)
    val rows = raw.withIndex().filter { it.value.isNotBlank() }
    // Anchor recognition to the last numbered run, not to a title left in the transcript.
    // The question and distinctive labels can identify a file dialog even if its chrome changed.
    val lastChoice = rows.indexOfLast { MENU_OPTION_ROW.matches(it.value) }
    if (lastChoice < 0) return null
    var choiceStart = lastChoice
    while (choiceStart > 0 && MENU_OPTION_ROW.matches(rows[choiceStart - 1].value)) choiceStart--
    val labels = (choiceStart..lastChoice).mapNotNull { at ->
        MENU_OPTION_ROW.matchEntire(rows[at].value)?.groups?.get(6)?.value?.trimEnd()
    }
    val footer = rows.lastIndex
    val below = rows.subList(lastChoice + 1, rows.size)
    if (below.count { row -> FILE_DIALOGS.none { it.question == row.value.trim() } } > 2 ||
        below.any { it.value.trim().startsWith("? for shortcuts") } ||
        agentWentOn(raw.subList(rows[lastChoice].index + 1, raw.size))) return null
    val question = choiceStart - 1
    val nearby = maxOf(0, choiceStart - 2) until rows.size
    // Exact native chrome (title, question directly above the numbered run, hint row, cancel footer) also
    // identifies the dialog when every choice label is clipped; such a capture must stay in Terminal review
    // and never fall through to the generic numbered menu.
    fun nativeChrome(candidate: AgyFileDialog) =
        question >= 0 && footer >= 2 && rows[question].value.trim() == candidate.question &&
            AGY_APPROVAL_FOOTER.matches(rows[footer].value.trim()) &&
            FILE_NAV_HINT.matches(rows[footer - 1].value.trim()) &&
            rows.subList(0, question).any { it.value.trim() == candidate.title }
    val dialog = FILE_DIALOGS.firstOrNull { candidate ->
        val distinctive = candidate.choices.first() in labels || candidate.choices.last() in labels
        (distinctive && candidate.choices.count { it in labels } >= 2) ||
            (candidate.choices.any { it in labels } && nearby.any { rows[it].value.trim() == candidate.question })
    } ?: FILE_DIALOGS.firstOrNull(::nativeChrome) ?: return null

    fun review(frame: List<String>, parts: QuestionParts? = null) =
        Prompt(dialog.question, emptyList(), region = frame, parts = parts,
            terminalReview = true, agyFileAccess = true)
    fun reviewTail() = review(raw.takeLast(16))
    // hd236-agy-file: the dialog lists three rows, or two when the middle row is gone (first
    // and last only). The digits come from the rows, never the index: No is 2 here, 3 there.
    val rowDigits = when (labels) {
        dialog.choices -> labels.mapIndexed { index, _ -> (index + 1).toString() }
        listOf(dialog.choices.first(), dialog.choices.last()) -> listOf("1", "2")
        else -> return reviewTail()
    }
    if (lastChoice != choiceStart + rowDigits.size - 1 || lastChoice != footer - 2 ||
        !AGY_APPROVAL_FOOTER.matches(rows[footer].value.trim()) ||
        !FILE_NAV_HINT.matches(rows[footer - 1].value.trim()) ||
        rows.getOrNull(question)?.value?.trim() != dialog.question) return reviewTail()

    val create = dialog === FILE_CREATE_DIALOG
    val rule = (question - 1 downTo maxOf(1, question - if (create) 39 else 15)).firstOrNull {
        val row = rows[it].value.trim()
        RULE.matches(row) || AGY_APPROVAL_FOOTER.matches(row) || FILE_DIALOGS.any { it.question == row }
    } ?: return reviewTail()
    val title = rule - 1
    if (rows[title].value.trim() != dialog.title || !RULE.matches(rows[rule].value.trim()) ||
        title + 3 >= question) return reviewTail()
    val frame = raw.subList(rows[title].index, rows[footer].index + 1)
    val reason = rows.subList(title + 2, question - 1).map { it.value.trim() }
    val access = rows[question - 1].value.trim()
    val detail = if (create) rows.subList(title + 3, question).map { it.value.trim() } else listOf(access)
    val parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, dialog.question)) +
        (if (create) listOf(rows[title + 2].value.trim()) + detail else reason + access).map { QBlock(QKind.TEXT, it) })
    val path = if (create && rows[title + 2].value.trim().startsWith("Reason: "))
        FILE_CREATE_PATH.matchEntire(detail.first())?.groupValues?.get(1)
    else if (!create && reason.first().startsWith("Reason: "))
        FILE_ACCESS_PATH.matchEntire(access)?.groupValues?.get(2)
    else null
    if (path == null || "…" in path || "..." in path ||
        frame.any { row -> row.any { c -> c.isISOControl() && c != '\t' || c == '\uFFFD' } }) return review(frame, parts)
    val focused = mutableListOf<String>()
    for ((index, digit) in rowDigits.withIndex()) {
        val choice = rows[choiceStart + index].value.trim()
        if (fileChoice(choice) != "$digit. ${labels[index]}") return review(frame, parts)
        if (choice.startsWith("> ") || choice.startsWith("❯ ")) focused += digit
    }
    // Live evidence: the native footer carries the right-aligned status chip and exactly one choice has focus.
    // A trimmed or quoted copy of the dialog may lack either, so it gets Terminal review, not answer buttons.
    if (!AGY_LIVE_FOOTER.matches(rows[footer].value.trim()) || focused.size != 1) return review(frame, parts)
    return Prompt(dialog.question,
        labels.mapIndexed { index, label -> Choice(label, rowDigits[index], false) } +
            Choice("Cancel", "esc", false),
        selected = focused.singleOrNull(), parts = parts, letterKeys = true,
        approvalIdentity = frame.joinToString("\n"), agyFileAccess = true)
}

private val AGY_QUESTION_HEAD = Regex("""^Question [1-9]\d*/[1-9]\d*: \S""")

/**
 * 2.2.15 (the user: "It still doesn't render all questions"): agy's question picker always opens its question with
 * "Question N/M: ". A picker at the bottom whose "Question N/M:" row is not on the screen has its start above
 * it (a long question on a short pane): its rows, read only, never a card with the question's tail as its text.
 */
internal fun agyClippedQuestion(screen: String): Prompt? {
    val rows = stripAnsi(screen).lines().takeLast(80).map(String::trimEnd).filter(String::isNotBlank)
    val hint = rows.takeLast(3).indexOfLast { it.trim() == QUESTION_PICKER_HINT }.takeIf { it >= 0 } ?: return null
    val footer = rows.size - 3.coerceAtMost(rows.size) + hint
    if (rows.take(footer).any { AGY_QUESTION_HEAD.containsMatchIn(it.trim()) }) return null
    val optionMatches = rows.take(footer).mapNotNull { QUESTION_PICKER_ROW.matchEntire(it.trim()) }
    if (optionMatches.size < 2) return null
    val sequential = optionMatches.map { it.groupValues[2].toIntOrNull() } == (1..optionMatches.size).toList()
    val choices = if (sequential) optionMatches.map { Choice(it.groupValues[3].trim(), it.groupValues[2], true) } else emptyList()
    val selected = if (sequential) optionMatches.singleOrNull { it.groupValues[1].isNotEmpty() }?.groupValues?.get(2) else null
    val title = CLIPPED_TOP_UNAVAILABLE_NOTE
    val shown = rows.subList((footer - 30).coerceAtLeast(0), footer)
    return Prompt(
        title,
        choices,
        selected = selected,
        region = shown + rows[footer],
        terminalReview = choices.isEmpty(),
        topOffScreen = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.TEXT, title)) + shown.map { QBlock(QKind.TEXT, it.trim()) }),
    )
}
