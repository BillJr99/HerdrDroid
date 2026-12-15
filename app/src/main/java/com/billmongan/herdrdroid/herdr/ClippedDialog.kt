package com.billmongan.herdrdroid.herdr

private val nativeNumber = Regex("""^[❯›>]?\s*(?:\[[ xX✓✔]]\s*)?(\d{1,2})(?:[.)]|\s+\([○●◯◉]\))\s+\S""")
private val bottomBorder = Regex("""^[╰└┗╚][─━═]+[╯┘┛╝]$""")
private val boxedGutter = Regex("""^[│┃║]\s*(.*?)\s*[│┃║]?$""")
private val openCodeButtons = Regex("""Allow once\s{3,}(?:Always allow\s{3,})?Reject""")
private val openCodeHint = Regex("""(?:⇆|←→)\s+select\s+enter\s+confirm$""")
private val openCodeQuestionHint = Regex("""(?:⇆\s+tab\s+)?(?:↑↓\s+select\s+)?enter\s+(?:submit|confirm|toggle)\s+esc\s+dismiss""")
private val copilotModeHint = Regex("""1[-–]3 to select\s*·\s*↑/↓ to navigate\s*·\s*enter to confirm\s*·\s*esc to cancel""", RegexOption.IGNORE_CASE)
private val agyShellHint = Regex("""↑/↓ Navigate · tab Amend · ctrl\+g edit/expand command""", RegexOption.IGNORE_CASE)
private val agyCancel = Regex("""esc to cancel(?:\s{2,}\S.*)?""", RegexOption.IGNORE_CASE)
private val hermesMenu = Regex("""[0-9]+/[1-9][0-9]* answered · .+ cancel""", RegexOption.IGNORE_CASE)
private val hermesClassic = Regex("""↑/↓ to select, Enter to (?:lock, Tab next question|confirm)(?:\s+\(\d+s\))?""")
private val hermesInput = Regex("""[?✎] ❯.*""")
private val grokNumberedHint = Regex("""^([1-9]\d*)/([1-9]\d*):select(?:\s+│.*)?$""")
private val grokApprovalTitle = Regex("""^› {2,}\S.*$""")
private val grokPlanTitle = Regex("""^# {1,3}\S.*$""")
private val grokQuestionTitle = Regex("""^(?:\?\s+\S.*|[A-Z][^|]{3,150}\?)$""")
private val musePermissionHeading = Regex("""^Permission for the \S+ tool(?:\s*\(.*\))?$""")
private val musePermissionFooter = Regex("""Change approval defaults in /permissions""", RegexOption.IGNORE_CASE)
private val kiroApprovalHint = Regex("""y allow once · n deny once · t create allow rule · d create deny rule""")

private fun clippedBody(row: String): String = row.trim().let {
    boxedGutter.matchEntire(it)?.groupValues?.get(1)?.trim() ?: it
}

/** Only native headings that identify the pane's active dialog can start a history recovery. */
internal fun clippedDialogHeading(row: String, agent: String?): Boolean {
    val body = clippedBody(stripAnsi(row))
    return when (ruleAgent(agent)) {
        "claude" -> claudeAskTab(body) || isClaudeDialogTitle(body)
        "codex" -> body in setOf("Hooks", "Hooks need review", "Would you like to run the following command?",
            "Do you want to make these changes?") || body.startsWith("Update available · ")
        "copilot" -> body == "Select Permission Mode" || isDialogHeaderRow(body)
        "kiro", "kiro-cli" -> body == "shell requires approval" || body.startsWith("Kiro CLI 3.0 is here")
        "vibe" -> body.startsWith("A new Vibe release is available") || body.startsWith("Permission for the ")
        "opencode" -> body in setOf("△ Permission required", "Permission required", "Reject permission") ||
            body == "Question"
        "agy" -> body in setOf("File access", "Requesting permission for:", "⚠ Approval Required", "Question")
        "grok" -> body == "Run this command?" || body.startsWith("Run this command:") ||
            body.startsWith("Approve this action") || isDialogHeaderRow(body) ||
            grokApprovalTitle.matches(body) || grokPlanTitle.matches(body) || grokQuestionTitle.matches(body)
        "muse" -> body == "You're using your quota fast" || musePermissionHeading.matches(body) ||
            isDialogHeaderRow(body)
        "freehand" -> body.endsWith("?")
        // Junie 26.12.1: its permission question ends in "?".
        "junie" -> body.endsWith("?")
        "hermes" -> body == "Hermes needs your input" || body.startsWith("ask ") && body.endsWith(" question") ||
            body.startsWith("Dangerous command") || body.startsWith("⚠ Approval")
        "omp", "pi" -> body.startsWith("Ask · ") || body.startsWith("Allow tool:")
        else -> false
    }
}

private fun isClaudeDialogTitle(body: String): Boolean =
    body in setOf("Bash command", "Edit file", "Create file", "WebFetch", "Exit plan mode") || isDialogHeaderRow(body)

/** A terminal-tail witness for a question whose header may be outside the captured rows. */
internal fun clippedDialogFooter(screen: String, agent: String?): Boolean {
    val plain = stripAnsi(screen)
    val harness = ruleAgent(agent)
    val relevant = if (harness == "claude") withoutClaudeChromeUnderDialog(plain) else plain
    val rows = relevant.lines().takeLast(32).filterNot(String::isBlank)
    val bottom = rows.lastOrNull()?.trim() ?: return false
    val raw = if (bottomBorder.matches(bottom)) rows.dropLast(1) else rows
    val tail = raw.map(::clippedBody)
    val footer = tail.lastOrNull() ?: return false
    val numbered = tail.dropLast(1).takeLast(10).mapNotNull { nativeNumber.find(it)?.groupValues?.get(1)?.toIntOrNull() }
    val hasOptions = numbered.size >= 2 && numbered.zipWithNext().all { (a, b) -> b == a + 1 }
    return when (harness) {
        // Claude has stricter native proofs for clipped Ask views and framed permissions.
        // A footer plus arbitrary numbered chat rows can be an orphaned redraw.
        "claude" -> claudeClippedAskReview(plain) != null
        "codex" -> hasOptions && footer.lowercase() in setOf("press enter to confirm or esc to cancel",
            "press enter to confirm or esc to go back", "enter continue · esc skip", "enter confirm · esc skip")
        "copilot" -> hasOptions && (copilotModeHint.matches(footer) ||
            footer.contains("enter", true) && isDialogFooterRow(footer))
        "kiro", "kiro-cli" -> (hasOptions || tail.takeLast(8).any { it.startsWith("❯ ") }) &&
            (kiroApprovalHint.matches(footer) || footer.contains("enter", true) && isDialogFooterRow(footer))
        "vibe" -> hasOptions && footer.contains("navigate", true) && isDialogFooterRow(footer) ||
            raw.size >= 2 && bottomBorder.matches(bottom) && boxedGutter.matches(raw.last().trim()) &&
            footer.matches(Regex("""←→\s+navigate\s+Enter\s+select""", RegexOption.IGNORE_CASE))
        "opencode" -> {
            // A narrow panel can put its controls on the preceding row. Chrome below the dialog is
            // admitted only when it is the normal command footer and is outside its gutter.
            val trimmedTail = tail.dropLastWhile(String::isBlank)
            val last = trimmedTail.lastOrNull().orEmpty()
            val controls = if (last.contains("ctrl+p commands", true) &&
                !raw[trimmedTail.lastIndex].trim().startsWith("┃")) trimmedTail.dropLast(1).dropLastWhile(String::isBlank)
                else trimmedTail
            val hint = controls.lastOrNull().orEmpty()
            openCodeHint.containsMatchIn(hint) && controls.takeLast(3).any(openCodeButtons::containsMatchIn) ||
                hasOptions && openCodeQuestionHint.matches(hint)
        }
        "agy" -> hasOptions && agyCancel.matches(footer) &&
            tail.getOrNull(tail.lastIndex - 1)?.let { it == "↑/↓ Navigate" || agyShellHint.matches(it) } == true ||
            hasOptions && footer in setOf("↑/↓ Navigate · enter Select · esc Skip",
                "↑/↓ navigate · / select · enter confirm · esc cancel")
        "grok" -> grokNumberedHint.matchEntire(footer)?.let {
            val selected = it.groupValues[1].toIntOrNull()
            val count = it.groupValues[2].toIntOrNull()
            hasOptions && selected != null && count != null && selected <= count && numbered.last() <= count
        } == true || GROK_PLAN_FOOTER_ROW.matches(raw.last())
        "muse" -> hasOptions && musePermissionFooter.matches(footer) || museQuotaTail(raw)
        "freehand" -> footer.contains("↑↓ move") && footer.contains("enter select")
        // Junie 26.12.1: the dialog's last row is its free-text reject row.
        "junie" -> footer.contains("Or reject with a reason")
        "hermes" -> hermesMenu.matches(footer) && hasOptions ||
            hermesInput.matches(footer) && tail.getOrNull(tail.lastIndex - 1)?.let(hermesClassic::matches) == true
        "omp", "pi" -> hasOptions && (OMP_APPROVAL_FOOTER.containsMatchIn(footer) || isDialogFooterRow(footer))
        else -> false
    }
}

private val visibleChoiceRow = Regex("""^([❯›>])?\s*(\d{1,2})(?:[.)]|\s+\(([○●◯◉])\))\s+(.+)$""")
private val bottomHintRow = Regex("""^(?:esc|enter|←→|↑/↓|↑↓|\d+\/\d+:select|ctrl\+|tab\s+amend)""", RegexOption.IGNORE_CASE)

/** Parses sequential numbered choices and any single focus marker from the bottom of a visible dialog. */
internal fun parseVisibleBottomChoices(rows: List<String>): Pair<List<Choice>, String?> {
    val clean = rows.map { rowBody(stripAnsi(it)).second.trimEnd() }.dropLastWhile(String::isBlank)
    val lastIdx = clean.indexOfLast { visibleChoiceRow.matches(it.trim()) }
    if (lastIdx < 0) return emptyList<Choice>() to null
    val tailStart = (lastIdx + 1 until clean.size)
    if (tailStart.any { i ->
            val t = clean[i].trim()
            t.isNotEmpty() && !bottomBorder.matches(t) && !bottomHintRow.containsMatchIn(t) && !t.startsWith("  ")
        }) return emptyList<Choice>() to null
    var first = lastIdx
    while (first > 0) {
        val prev = clean[first - 1].trim()
        if (visibleChoiceRow.matches(prev) || (prev.isNotEmpty() && clean[first - 1].startsWith("   "))) first--
        else break
    }
    val matches = (first..lastIdx).mapNotNull { i -> visibleChoiceRow.matchEntire(clean[i].trim()) }
    if (matches.size < 2) return emptyList<Choice>() to null
    val nums = matches.mapNotNull { it.groupValues[2].toIntOrNull() }
    if (nums.size != matches.size || nums.zipWithNext().any { (a, b) -> b != a + 1 }) return emptyList<Choice>() to null
    val focused = matches.mapNotNull { m ->
        val mark = m.groupValues[1].isNotEmpty() || m.groupValues[3] in setOf("●", "◉")
        m.groupValues[2].takeIf { mark }
    }
    if (focused.size > 1) return emptyList<Choice>() to null
    val choices = matches.map { m ->
        val rawLabel = m.groupValues[4].trim().split(Regex("""\s{2,}"""), limit = 2)
        Choice(rawLabel[0].trim(), m.groupValues[2], true, description = rawLabel.getOrNull(1)?.trim()?.takeIf(String::isNotEmpty))
    }
    return choices to focused.singleOrNull()
}

/** A clipped dialog keeps its visible text and sequential bottom choices so the user can answer from chat. */
internal fun clippedDialogReview(screen: String, agent: String?): Prompt? {
    if (!clippedDialogFooter(screen, agent)) return null
    val rows = stripAnsi(screen).lines().dropLastWhile(String::isBlank).takeLast(80)
    val (choices, selected) = parseVisibleBottomChoices(rows)
    val note = CLIPPED_TOP_UNAVAILABLE_NOTE
    return Prompt(
        note,
        choices,
        selected = selected,
        region = rows,
        terminalReview = choices.isEmpty(),
        topOffScreen = true,
        parts = QuestionParts(
            emptyList(),
            listOf(QBlock(QKind.TEXT, note)) +
                rows.mapNotNull { row ->
                    val body = clippedBody(row).takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val text = if (nativeNumber.containsMatchIn(body)) body.removePrefix("› ").removePrefix("❯ ").removePrefix("> ")
                    else body
                    QBlock(QKind.TEXT, text)
                },
        ),
    )
}
