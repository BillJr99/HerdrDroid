package com.billmongan.herdrdroid.herdr

private val liveHead = Regex("""ask ([1-9][0-9]*) questions?""")
private val historyHead = Regex("""ask \([1-9][0-9]* questions?\)""")
private val expiredNotice = Regex("""\(clarify timed out after [0-9]+s(?: [^)]*)?\)""")
private val footerStart = Regex("""[0-9]+/[1-9][0-9]* answered · (?:Space toggle · |↑/↓ select|Enter ).*""")
private const val SINGLE_FOOTER = "0/1 answered · ↑/↓ select · Enter confirm and continue · Tab/Shift+Tab switch question · Esc/Ctrl+C cancel"
private val optionRow = Regex("""(▸ )?([1-9][0-9]*)\. (\S.*)""")
private val statusRule = Regex("""─ .* │ .*─+.*""")
private const val OTHER = "Other (type your answer)"

internal data class HermesClarifyFrame(val card: Prompt? = null, val remainder: String = "")

/**
 * Ink's ClarifyPrompt (prompts.tsx at Hermes 3b421578) binds a digit directly to a preset
 * choice in single-select mode. The multi-select, custom editor and batch handlers differ.
 * Keep those and any incomplete native shape out of the generic numbered-menu parser.
 */
internal fun hermesClarifyFrame(plain: String): HermesClarifyFrame? {
    val lines = plain.lines().takeLast(80).map { it.trimEnd() }
    val rows = lines.map { it.trimStart() }
    var settled = -1
    var abandoned = false
    rows.forEachIndexed { i, row ->
        when {
            historyHead.matches(row) -> abandoned = true
            liveHead.matches(row) -> abandoned = false
            expiredNotice.matches(row) || (abandoned && row in setOf("(timed out)", "(cancelled)")) -> {
                settled = i
                abandoned = false
            }
        }
    }
    val head = rows.indexOfLast { liveHead.matches(it) }.takeIf { it > settled } ?: -1
    val footer = rows.indexOfLast { footerStart.matches(it) }.takeIf { it > maxOf(settled, head) } ?: -1
    if (head < 0 && footer < 0) {
        return if (settled < 0) null else HermesClarifyFrame(remainder = lines.drop(settled + 1).joinToString("\n"))
    }

    // PromptZone is above the status rule and the composer is suppressed while it owns input.
    // Accept a wrapped hint, but not a newer composer, approval or other content after it.
    val tailIndices = if (footer < 0) emptyList() else (footer + 1..rows.lastIndex).filter { rows[it].isNotBlank() }
    val tail = tailIndices.map { rows[it] }
    val hintRows = tail.takeWhile { it != "Esc/Ctrl+C cancel" && !it.endsWith(" Esc/Ctrl+C cancel") }
    val hintCount = when {
        footer < 0 || rows[footer].endsWith(" cancel") || rows[footer].endsWith(" Esc back") -> 0
        hintRows.size < tail.size -> hintRows.size + 1
        else -> 0
    }
    val after = tail.drop(hintCount)
    val statusCount = if (after.firstOrNull()?.let(statusRule::matches) == true) 1 else 0
    val newer = after.drop(statusCount)
    val chrome = newer.isEmpty()
    if (footer >= 0 && newer.firstOrNull()?.let {
            it.startsWith('❯') || it.startsWith('›') || it.startsWith('╭') || it.all { c -> c in "─━═" }
        } == true) {
        // New UI follows the old native footer and its optional status rule.
        return HermesClarifyFrame(remainder = lines.drop(tailIndices[hintCount + statusCount]).joinToString("\n"))
    }

    val lead = rows.getOrNull(head + 1)?.takeIf { head >= 0 && it.startsWith("▸ ") }?.substring(2)
    fun terminal() = HermesClarifyFrame(card = Prompt(lead ?: "Hermes needs clarification", emptyList(),
        region = listOf("Open Terminal to answer this Hermes question."), terminalReview = true, hermesClarify = true))
    if (head < 0 || footer <= head + 2 || !chrome || rows[head] != "ask 1 question" || lead.isNullOrBlank() ||
        (listOf(rows[footer]) + tail.take(hintCount)).joinToString(" ") != SINGLE_FOOTER) return terminal()

    // Ink can wrap the question before its indented option block. Option numbering and the
    // final Other row still have to prove the complete single-select menu.
    val body = (head + 2 until footer)
    val questionIndent = lines[head + 1].length - rows[head + 1].length
    fun indentedOption(i: Int): MatchResult? =
        if (lines[i].length - rows[i].length > questionIndent) optionRow.matchEntire(rows[i]) else null
    val firstOption = body.firstOrNull { indentedOption(it) != null } ?: return terminal()
    val continuation = (body.first until firstOption).map { rows[it] }
    if (continuation.any { it.isBlank() || it.first() in "▸·✓>" }) return terminal()
    val question = (listOf(lead) + continuation).joinToString(" ")
    val options = (firstOption until footer).map { indentedOption(it) ?: return terminal() }
    if (options.size !in 2..10 || options.withIndex().any { (i, row) -> row.groupValues[2] != "${i + 1}" } ||
        options.last().groupValues[3] != OTHER || options.dropLast(1).any { it.groupValues[3] == OTHER }) return terminal()
    val focus = options.singleOrNull { it.groupValues[1].isNotEmpty() } ?: return terminal()
    val choices = options.dropLast(1).map { Choice(it.groupValues[3], it.groupValues[2], pressEnter = false) }
    return HermesClarifyFrame(card = Prompt(question, choices, selected = focus.groupValues[2],
        numberKeys = true, hermesClarify = true))
}

/*
 * 2.2.8 (the user, 2026-11-24: "Hermes will ask a question occasionally that does not render in chat for
 * you, so please fix that"): the clarify panel of Hermes's classic CLI, the one its pane runs. Read
 * from hermes_cli/cli_tui_mixin.py (_get_clarify_display_fragments, _tui_hint_text,
 * _tui_make_clarify_number_handler), cli_modal_mixin.py (_clarify_callback, _clarify_batch_lock) and
 * locales/en.yaml. The parser above reads the Ink TUI's "ask N questions" frame only; the classic
 * panel has no such head, so its question fell through to the generic menu parser, which never
 * proved the frame (its hint row and "? ❯" input row under the box read as newer chat).
 *
 *     ╭─ Hermes needs your input ────────╮
 *     │ 2 questions                      │    header: how many questions
 *     │ ✓ Which branch?                  │    answered (its answer on the row under it)
 *     │     main                         │
 *     │ ▸ Run the tests first?           │    the active question (· marks one still to come)
 *     │   ❯ 1. Yes                       │    its choices: a digit locks one at once
 *     │     2. No                        │
 *     │     3. Other (type your answer)  │    a digit here opens typing in the composer
 *     ╰──────────────────────────────────╯
 *       ↑/↓ to select, Enter to lock, Tab next question  (88s)    hint row, countdown optional
 *     ? ❯                                                          input row ("✎ ❯" while typing)
 *
 * Only single-select choices are answered from the card, by their digit, as the Ink card is. A
 * question with no choices, the "Other" text box, multi-select checkboxes (digits only toggle them)
 * or a panel the parser can't prove whole (clipped, wrapped choices out of order) make a card that
 * shows the question and leaves the answer to Terminal: in those states a digit would be typed into
 * the composer or toggle a box rather than answer.
 */
private val CLASSIC_CHOICE_HINT = Regex("""^↑/↓ to select, Enter to lock, Tab next question(?:\s+\([0-9]+s\))?$""")
private val CLASSIC_NARROW_CHOICE_HINT = Regex("""^↑/↓ to select, Enter to lock, Tab next question(?:\s+\([0-9]+(?:s\)?)?)?$""")
private val CLASSIC_TYPING_HINT = Regex("""^type your answer and press Enter(?:\s+\([0-9]+s\))?$""")
private val CLASSIC_EMPTY_EDITOR = Regex("""^✎\s+(?:[❯›]\s+)?type your answer here and press Enter$""")
private val CLASSIC_INPUT = Regex("""^[?✎]\s*[❯›](?:\s.*)?$""")
private val CLASSIC_EDIT_STATUS = Regex("""^──+\s+(?:[\u2800-\u28FF]\s+)?(?:❓|Clarify)(?:\s+.*)?$""")
private val CLASSIC_NARROW_FOOTER = Regex("""^☤(?:\s+.*)?$""")
/** The only input row under which a digit picks a choice: the waiting "? ❯", with nothing typed. */
private val CLASSIC_CHOOSING = Regex("""^\?\s*[❯›]$""")
private val CLASSIC_TOP = Regex("""^╭─ (.+ needs your input) ─+╮$""")
private val CLASSIC_HEADER = Regex("""^([1-9][0-9]*) questions?$""")
private val CLASSIC_MARKER = Regex("""^([✓▸·]) (\S.*)$""")
private val CLASSIC_CHOICE = Regex("""^  ([❯ ]) (\[[ x]\] )?([0-9])\. (\S.*)$""")
/** A wrapped choice's next row: indented past the choice's own "  ❯ N. " lead, not a choice itself. */
private val CLASSIC_CHOICE_WRAP = Regex("""^ {6,}\S.*$""")
private const val CLASSIC_OTHER = "Other (type your answer)"
private const val CLASSIC_OTHER_TYPING = "Other (type below)"
private const val CLASSIC_GUIDANCE = "Type your answer in the prompt below, then press Enter."

private fun classicNarrowInput(lines: List<String>, last: Int): Int? {
    if (last < 0) return null
    val foot = CLASSIC_NARROW_FOOTER.matches(lines[last].trim())
    val input = if (foot) (last - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null else last
    val editor = lines[input].trim()
    if (CLASSIC_EMPTY_EDITOR.matches(editor)) return input
    if (editor != "?") return null
    val chrome = (input - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    return input.takeIf { foot || CLASSIC_EDIT_STATUS.matches(lines[chrome].trim()) }
}

/**
 * Hermes's classic clarify panel at the bottom of [plain] (the screen already cut at the composer by
 * [hermesWaitingScreen], so only its input row is under the hint), or null when it isn't there.
 */
internal fun hermesClassicClarify(plain: String, verifiedCompactInput: Boolean = false): Prompt? {
    val lines = plain.lines().takeLast(80).map { it.trimEnd() }
    val last = lines.indexOfLast { it.isNotBlank() }
    val narrow = classicNarrowInput(lines, last)
    val input = narrow ?: last
    val inputRow = lines.getOrNull(input)?.trim() ?: return null
    val emptyEditor = CLASSIC_EMPTY_EDITOR.matches(inputRow)
    val narrowChoosing = inputRow == "?" && (narrow != null || verifiedCompactInput)
    if (input < 2 || !CLASSIC_INPUT.matches(inputRow) && !emptyEditor && !narrowChoosing) return null
    val nearInput = (input - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    val hint = if ((emptyEditor || narrowChoosing) && CLASSIC_EDIT_STATUS.matches(lines[nearInput].trim()))
        (nearInput - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    else nearInput
    val hintRow = lines[hint].trim()
    // Review 3 (Codex): the input row, not the hint alone, decides. The editing marker "✎", or any text in
    // the input row, means the composer takes text (a frame drawn mid-change can pair it with the older
    // choice hint), so a digit would be typed, not picked: that card is Terminal only.
    // Review 4 (Codex): Hermes's own hint sentence must sit right above the input row, whatever the input
    // row shows; any other row there (a stale panel above other output) is no card at all.
    val typingHint = CLASSIC_TYPING_HINT.matches(hintRow)
    // 2.2.15 (the user: "It still doesn't render all questions"): a pane narrower than the hint cuts it at its
    // right edge ("↑/↓ to select, Enter to lock, Tab next q"); a long enough start of Hermes's own hint is it.
    val cutHint = narrowChoosing && hintRow.length >= 30 && CLASSIC_HINT_TEXT.startsWith(hintRow)
    if (!typingHint && !CLASSIC_CHOICE_HINT.matches(hintRow) &&
        !(narrowChoosing && CLASSIC_NARROW_CHOICE_HINT.matches(hintRow)) && !cutHint) return null
    val typing = typingHint || !narrowChoosing && !CLASSIC_CHOOSING.matches(inputRow)
    val bottom = (hint - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    if (!lines[bottom].trim().let { it.startsWith("╰") && it.endsWith("╯") && it.drop(1).dropLast(1).all { c -> c == '─' } }) return null
    val top = (bottom - 1 downTo 0).firstOrNull { lines[it].trimStart().startsWith("╭") }
    // 2.2.15: a panel taller than the pane, its top (title, question start) above the screen: the rows it shows,
    // to read, with no keys (the rows above could hold a second question).
    if (top == null) return classicClippedReview(lines.subList(0, bottom))
    if (!CLASSIC_TOP.matches(lines[top].trim())) return null
    val framed = lines.subList(top + 1, bottom).map { it.trim() }
    if (framed.any { !it.startsWith("│") || !it.endsWith("│") }) return null
    // "│ " + text + padding + " │": the text keeps its own indent.
    val body = framed.map { it.removePrefix("│").removeSuffix("│").removePrefix(" ").trimEnd() }
    val count = body.firstOrNull()?.let(CLASSIC_HEADER::matchEntire)?.groupValues?.get(1)?.toIntOrNull() ?: return null
    // The free-text panel appends its own guidance, which can wrap at the same indent as a question.
    val guidanceRows = if (typingHint) (1..minOf(3, body.size - 1)).firstOrNull { size ->
        body.takeLast(size).joinToString(" ") { it.trim() } == CLASSIC_GUIDANCE
    } ?: 0 else 0

    data class Q(val marker: String, val text: MutableList<String>, val rows: MutableList<String> = mutableListOf())
    val questions = mutableListOf<Q>()
    for (row in body.drop(1).dropLast(guidanceRows)) {
        val m = CLASSIC_MARKER.matchEntire(row)
        when {
            m != null -> questions += Q(m.groupValues[1], mutableListOf(m.groupValues[2]))
            // 2.2.15: the panel scrolled inside itself (its question start above the rows it shows): read only.
            questions.isEmpty() -> return classicClippedReview(lines.subList(top + 1, bottom)) ?: terminalClarify(null)
            // A wrapped question row ("  rest of it"), before any choice row.
            questions.last().rows.isEmpty() && row.startsWith("  ") && !row.startsWith("   ") && !CLASSIC_CHOICE.matches(row) &&
                row.trim() != CLASSIC_GUIDANCE ->
                questions.last().text += row.trim()
            else -> questions.last().rows += row
        }
    }
    val active = questions.singleOrNull { it.marker == "▸" }
    val question = active?.text?.joinToString(" ")
    fun terminalClarify(question: String?) = terminalClarify(question, active?.rows.orEmpty())
    // A clipped panel (the body scrolled to keep the choices in view) can't prove which question is live.
    if (active == null || questions.size != count || question.isNullOrBlank())
        return (if (active == null) classicClippedReview(lines.subList(top + 1, bottom)) else null) ?: terminalClarify(question)
    if (typing) {
        if (!typingHint || !emptyEditor) return terminalClarify(question)
        return Prompt(question, emptyList(), region = listOf(question), hermesClarify = true, hermesTypedClarify = true,
            approvalIdentity = body.joinToString("\n"))
    }
    if (active.rows.isEmpty()) return terminalClarify(question)

    // The choices: a strict run 1, 2, 3 … ending in Other. Join wrapped labels only on indented continuation rows.
    val options = mutableListOf<MatchResult>()
    val labels = mutableListOf<String>()
    for (row in active.rows) {
        val option = CLASSIC_CHOICE.matchEntire(row)
        if (option != null) {
            options += option
            labels += option.groupValues[4]
        } else if (options.isNotEmpty() && CLASSIC_CHOICE_WRAP.matches(row)) {
            labels[labels.lastIndex] += " " + row.trim()
        } else return terminalClarify(question)
    }
    if (options.size !in 2..10 || options.withIndex().any { (i, m) -> m.groupValues[3] != "${(i + 1) % 10}" }) return terminalClarify(question)
    if (options.any { it.groupValues[2].isNotEmpty() }) return terminalClarify(question) // multi-select checkboxes
    if (labels.last() != CLASSIC_OTHER || labels.dropLast(1).any { it in setOf(CLASSIC_OTHER, CLASSIC_OTHER_TYPING) }) {
        return terminalClarify(question)
    }
    val focus = options.singleOrNull { it.groupValues[1] == "❯" } ?: return terminalClarify(question)
    val choices = options.mapIndexed { i, option -> Choice(if (i == labels.lastIndex) "Other" else labels[i],
        option.groupValues[3], pressEnter = false) }
    return Prompt(question, choices, selected = focus.groupValues[3], numberKeys = true, hermesClarify = true)
}

/**
 * The Terminal-only card for a classic panel the app can't answer from. 2.2.15: with the choice rows the panel
 * shows ([rows]), so the whole question can be read in the chat even when it is answered in Terminal.
 */
private fun terminalClarify(question: String?, rows: List<String> = emptyList()) = Prompt(question ?: "Hermes needs your input", emptyList(),
    region = listOf("Open Terminal to answer this Hermes question."), terminalReview = true, hermesClarify = true,
    parts = rows.map { it.trim() }.filter(String::isNotEmpty).takeIf { it.isNotEmpty() }?.let { shown ->
        QuestionParts(emptyList(), listOfNotNull(question?.let { QBlock(QKind.TEXT, it) }) + shown.map { QBlock(QKind.TEXT, it.removePrefix("❯ ")) })
    })

private const val CLASSIC_HINT_TEXT = "↑/↓ to select, Enter to lock, Tab next question"
private const val CLASSIC_CLIPPED_TITLE = "The start of this question is above the screen and not in the pane's history yet. The app keeps reading it."

/** [rows] down to a classic panel's bottom border whose top is off screen: its framed rows, read only. */
private fun classicClippedReview(rows: List<String>): Prompt? {
    val framed = rows.map { it.trim() }.takeLastWhile { it.startsWith("│") && it.endsWith("│") && it.length >= 2 }
    if (framed.size < 3) return null
    val body = framed.map { it.removePrefix("│").removeSuffix("│").trim() }.filter(String::isNotEmpty)
    if (body.count { Regex("""^(?:❯ )?[0-9]\. \S""").containsMatchIn(it) } < 2) return null
    return Prompt(CLASSIC_CLIPPED_TITLE, emptyList(), region = framed, terminalReview = true, topOffScreen = true, hermesClarify = true,
        parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, CLASSIC_CLIPPED_TITLE)) + body.map { QBlock(QKind.TEXT, it.removePrefix("❯ ")) }))
}

/**
 * Review 4 (Codex): the classic clarify panel is the newest box on [plain] and Hermes's input row ends
 * the screen, but [hermesClassicClarify] could not prove the panel live (other output sits between the
 * panel and the input row, so it is an old panel). No parser may read its rows as a menu then: no card.
 */
internal fun hermesStaleClassicPanel(plain: String): Boolean {
    val lines = plain.lines().takeLast(80).map { it.trim() }
    val input = lines.indexOfLast { it.isNotBlank() }
    if (input < 0 || !CLASSIC_INPUT.matches(lines[input])) return false
    val top = lines.indexOfLast { CLASSIC_TOP.matches(it) }
    return top >= 0 && (top + 1 until input).none { lines[it].startsWith("╭") } && hermesClassicClarify(plain) == null
}

/*
 * 2.2.18 (the user, 2026-12-16: "Hermes had a message that herdrdroid couldnt parse please fix in 2.2.18"): a clarify
 * question and an approval can wait at the same time (a subagent's command needs approval while the main agent asks).
 * Hermes's classic CLI then stacks both panels, the approval box first and the clarify box right under it, with the
 * approval's own hint under both: the approval owns the arrows and Enter (cli_tui_mixin.py binds the approval's keys
 * after the clarify's, and Enter checks the approval first), while a digit would still lock a clarify choice.
 *
 *     ╭──────────────────────╮
 *     │ ⚠️  Dangerous Command │    the approval panel
 *     │ ❯ 1. Allow once       │
 *     ╰──────────────────────╯
 *     ╭─ Hermes needs your input ─╮
 *     │ 1 question                 │    the clarify panel, waiting its turn
 *     │ ▸ Which route?             │
 *     │   ❯ 1. This one            │
 *     ╰────────────────────────────╯
 *       ↑/↓ to select, Enter to confirm  (86286s)
 *     ⚠ ❯
 */
private val STACKED_APPROVAL_HINT = Regex("""^(?:type [0-9/]+, or )?↑/↓ to select, Enter to confirm(?:\s*\([0-9]+s\))?$""", RegexOption.IGNORE_CASE)
private fun isBoxBottom(row: String) = row.startsWith("╰") && row.endsWith("╯") && row.drop(1).dropLast(1).all { it == '─' }

/** A clarify panel drawn under a live approval panel on [plain]: the screen without it, and its rows to show. */
internal data class ClarifyUnderApproval(val approvalScreen: String, val waiting: List<String>)

internal fun hermesClarifyUnderApproval(plain: String): ClarifyUnderApproval? {
    val lines = plain.lines().map { it.trimEnd() }
    val hint = lines.indexOfLast { STACKED_APPROVAL_HINT.matches(it.trim()) }
    if (hint < 0) return null
    val bottom = (hint - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    if (!isBoxBottom(lines[bottom].trim())) return null
    val top = (bottom - 1 downTo 0).firstOrNull { lines[it].trimStart().startsWith("╭") } ?: return null
    if (!CLASSIC_TOP.matches(lines[top].trim())) return null
    // Only when the approval box sits right above it: a clarify box alone never has the approval's hint.
    val above = (top - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    if (!isBoxBottom(lines[above].trim())) return null
    val framed = lines.subList(top + 1, bottom).map { it.trim() }
    if (framed.any { !it.startsWith("│") || !it.endsWith("│") }) return null
    val body = framed.map { it.removePrefix("│").removeSuffix("│").removePrefix(" ").trimEnd() }.filter(String::isNotBlank)
    // Every row is kept: questions and choices are joined across their wrapped rows, anything else stays as drawn.
    val shown = mutableListOf<String>()
    var choiceOpen = false
    for (row in body.drop(if (body.firstOrNull()?.let(CLASSIC_HEADER::matches) == true) 1 else 0)) {
        val marker = CLASSIC_MARKER.matchEntire(row)
        val choice = CLASSIC_CHOICE.matchEntire(row)
        when {
            marker != null -> { shown += marker.groupValues[2]; choiceOpen = false }
            choice != null -> { shown += "${choice.groupValues[3]}. ${choice.groupValues[4]}"; choiceOpen = true }
            shown.isNotEmpty() && (choiceOpen && CLASSIC_CHOICE_WRAP.matches(row) || !choiceOpen && row.startsWith("  ")) ->
                shown[shown.lastIndex] += " " + row.trim()
            else -> { shown += row.trim(); choiceOpen = false }
        }
    }
    if (shown.isEmpty()) return null
    val rest = lines.subList(0, top) + lines.subList(bottom + 1, lines.size)
    return ClarifyUnderApproval(rest.joinToString("\n"), listOf(CLARIFY_WAITING_NOTE) + shown)
}

internal const val CLARIFY_WAITING_NOTE = "Hermes also asks this, to answer after the approval:"
