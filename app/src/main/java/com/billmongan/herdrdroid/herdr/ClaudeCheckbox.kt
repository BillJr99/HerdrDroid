package com.billmongan.herdrdroid.herdr

/** Options are indexed from the row below the header. Only tabbed forms have a Chat row. */
internal fun checkboxBody(
    window: List<String>, styled: String?, question: List<IndexedValue<String>>, options: List<IndexedValue<String>>,
    tabs: List<QTab>, visibleWriteIn: Boolean, lone: Boolean = false, recoveredText: String? = null,
): Prompt? {
    val rule = options.indexOfLast { CLAUDE_DIALOG_TOP_RULE.matches(it.value) }
    if (!lone && (rule < 3 || rule != options.lastIndex - 1)) return null
    val actionIndex = if (lone) options.lastIndex else rule - 1
    val actionRow = options.getOrNull(actionIndex) ?: return null
    val actionMatch = CLAUDE_CLIPPED_ACTION.matchEntire(actionRow.value) ?: return null
    val chatMatch = if (lone) null else CLAUDE_TABBED_CHOICE.matchEntire(options.last().value) ?: return null
    if (chatMatch != null && chatMatch.groupValues[3].trimEnd() != "Chat about this") return null
    if (lone && actionMatch.groupValues[2] != "Submit") return null
    val styledWindow = alignStyledWindow(styled, window)
    val wrapWidth = claudeAskWrapWidth(window)
    val hasAnsi = hasClaudeGreyAnsi(styledWindow)
    val parsed = mutableListOf<ParsedAskOption>()
    for (row in options.take(actionIndex)) {
        val m = CLAUDE_CLIPPED_CHECKBOX.matchEntire(row.value)
        if (lone && (CLAUDE_CLIPPED_ACTION.matches(row.value) ||
                m != null && !CLAUDE_TABBED_CHOICE.matches(row.value))) return null
        if (m != null) {
            val number = m.groupValues[2]
            val focused = m.groupValues[1].isNotEmpty()
            val afterNum = row.value.substringAfter("$number. ").trimEnd()
            parsed += ParsedAskOption(
                rowIndex = row.index,
                key = number,
                focused = focused,
                label = afterNum,
                lastLabelRowLen = row.value.trimEnd().length,
            )
            continue
        }
        val indent = row.value.indexOfFirst { !it.isWhitespace() }
        if (indent >= 5) {
            val current = parsed.lastOrNull() ?: return null
            val styledRow = styledWindow?.getOrNull(1 + row.index)
            if (isClaudeLabelContinuation(
                    plainRow = row.value,
                    styledRow = styledRow,
                    hasAnsi = hasAnsi,
                    currentLabel = current.label,
                    inDescription = current.inDescription,
                    prevRowLen = current.lastLabelRowLen,
                    wrapWidth = wrapWidth,
                )) {
                current.label = current.label + " " + row.value.trim()
                current.lastLabelRowLen = row.value.trimEnd().length
            } else {
                current.inDescription = true
                current.descParts += row.value.trim()
            }
            continue
        }
        return null
    }
    if (lone && parsed.size > 5) return null
    if (parsed.size < 3 || parsed.count { isCheckbox(it.label) } < 2) return null
    val numbers = parsed.mapNotNull { it.key.toIntOrNull() }
    val chatNum = chatMatch?.groupValues?.get(2)?.toIntOrNull()
    if (numbers != (1..parsed.size).toList() || !lone && chatNum != parsed.size + 1) return null
    val actionFocused = actionMatch.groupValues[1].isNotEmpty()
    val chatFocused = chatMatch != null && chatMatch.groupValues[1] != "  "
    val focusedCount = parsed.count { it.focused } + (if (actionFocused) 1 else 0) + (if (chatFocused) 1 else 0)
    if (focusedCount != 1) return null
    val selectedKey = when {
        actionFocused -> CLAUDE_CHECKBOX_ACTION
        chatFocused -> chatNum.toString()
        else -> parsed.single { it.focused }.key
    }
    val lines = claudeAskQuestionLines(question)
    val title = lines.joinToString(" ") { it.text }.trim()
    if (title.isBlank()) return null
    val parts = questionParts(lines).copy(tabs = tabs)
    val region = window
    val other = parsed.last()
    val footer = claudeAskFooterStart(window)
    if (footer < 0) return null
    val footerText = window.drop(footer).joinToString(" ") { it.trim() }
    val focusedWriteIn = other.focused && "ctrl+g to edit" in footerText
    val label = other.label.drop(3).trimStart()
    val placeholder = isClaudeTypeSomethingLabel(label)
    // After typing, moving to Submit keeps the checked text but drops the editor hint.
    if (lone) {
        // The hint names the editor set on that computer (Vim, nano, ...), or none.
        val hint = when {
            actionFocused -> "enter to confirm"
            other.focused -> """enter to confirm · ctrl\+g to edit(?: in [^·]{1,40})?"""
            else -> "space to toggle"
        }
        if (!Regex("↑/↓ to navigate · $hint · esc to cancel").matches(footerText) ||
            other.label.startsWith("[ ]") != placeholder ||
            parsed.dropLast(1).any { isClaudeTypeSomethingLabel(it.label.drop(3).trimStart()) }) return null
    }
    if (visibleWriteIn && (other.descParts.isNotEmpty() ||
            (!lone && !placeholder && !focusedWriteIn) || !isCheckbox(other.label))) return null
    val writeIn = label.takeIf { visibleWriteIn && !placeholder }
    val checkboxChoices = parsed.map { opt ->
        val desc = if (isTypedAnswerChoice(opt.label) || (visibleWriteIn && opt === other)) null
        else opt.descParts.joinToString(" ").trim().takeIf { it.isNotEmpty() }
        val option = if (visibleWriteIn && opt === other) opt.label.take(3) + " Type something" else opt.label
        Choice(option, opt.key, false, description = desc)
    }
    val chatChoice = chatNum?.let { Choice("Chat about this", it.toString(), false) }
    return Prompt(
        title,
        checkboxChoices + listOfNotNull(chatChoice),
        selected = selectedKey,
        parts = parts,
        multi = true,
        claudeCheckboxAction = Choice(actionMatch.groupValues[2], CLAUDE_CHECKBOX_ACTION, false),
        claudeAsk = true,
        recoveredClaudeAsk = !visibleWriteIn,
        approvalIdentity = if (visibleWriteIn) null else recoveredText?.let(::stripAnsi),
        claudeWriteIn = writeIn,
        claudeWriteInFocused = visibleWriteIn && focusedWriteIn,
        claudeWriteInMax = if (visibleWriteIn) (wrapWidth - 13).coerceAtLeast(1) else 0,
    ).also {
        it.dialogRows = DialogRows(region.map(::cardRegionRow), parsed.map { opt -> opt.rowIndex + 1 } + listOfNotNull(chatNum?.let { options.last().index + 1 }))
    }
}

internal val Prompt.loneCheckbox: Boolean
    get() = claudeAsk && multi && claudeCheckboxAction?.label == "Submit" &&
        shownParts().tabs.singleOrNull()?.let { it.current && !it.submit } == true && claudeWriteInMax > 0

/** Claude reports selections in tap order, which the screen does not record. */
internal fun Prompt.matchesCheckboxReceipt(line: String): Boolean {
    val prefix = claudeAnswerText(question) + " → "
    if (!line.startsWith(prefix)) return false
    val labels = choices.filterNot { it.label.startsWith("[ ]") }.map {
        if (isClaudeWriteInChoice(it)) claudeWriteIn ?: return false else claudeAnswerText(it.label.drop(3))
    }
    fun matches(rest: String, left: List<String>): Boolean = left.any { label ->
        if (left.size == 1) rest == label
        else rest.startsWith("$label, ") && matches(rest.drop(label.length + 2), left - label)
    }
    return matches(line.removePrefix(prefix), labels)
}

internal fun Prompt.checkboxChanged(after: Prompt, choice: Choice): Boolean {
    val row = after.choices.singleOrNull { it.keys == choice.keys } ?: return false
    if (!isCheckbox(row.label) || row.label.substringAfter("] ") != choice.label.substringAfter("] ") ||
        row.label.startsWith("[ ]") == choice.label.startsWith("[ ]")) return false
    if (!loneCheckbox) return true
    val restored = after.copy(choices = after.choices.map { if (it == row) it.copy(label = choice.label) else it })
    return claudeChatAnswerFits(this, restored.withSpanOf(after))
}
