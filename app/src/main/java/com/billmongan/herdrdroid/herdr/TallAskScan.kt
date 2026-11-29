package com.billmongan.herdrdroid.herdr

/**
 * 2.2.12 (Bill, G8): Recover a tall Claude AskUserQuestion at narrow/short sizes (60x21) when deeper
 * history does not reach its top by gently scanning inside Claude's own frame with arrow keys only.
 *
 * Safety invariants:
 * - Only [ScanArrow.UP] and [ScanArrow.DOWN] are ever accepted or emitted (never Enter, Space, Tab, Esc, or text).
 * - Every read and every arrow step checks pane identity, occupant, session, and `scrollOffset == 0`.
 * - Any intermediate frame mismatch, wrap, or failed focus restoration aborts and falls back to review-only.
 * - Intermediate focus markers are cleared and focus is verified on the exact restored row before offering answers.
 */
internal enum class ScanArrow(val key: String) {
    UP("up"),
    DOWN("down"),
}

internal enum class TallAskScanSource {
    HISTORY,
    ARROW_SCAN,
    NONE,
}

internal data class TallAskScanRecord(
    val source: TallAskScanSource,
    val steps: List<String>,
    val framesScanned: Int,
    val restoredVerified: Boolean,
    val outcome: String,
    val reason: String? = null,
)

internal data class TallAskScanResult(
    val verifiedText: String?,
    val restoredLiveRaw: String,
    val record: TallAskScanRecord,
)

internal data class TallAskScanFrame(
    val raw: String,
    val occupantOk: Boolean,
    val scrollOffset: Int,
)

private val FOCUS_NUM_ROW = Regex("""^([❯›])\s+(\d{1,2})\.\s+\S.*$""")
private val FOCUS_ACTION_ROW = Regex("""^([❯›])\s+(Next|Submit)\s*$""")
private val FOCUS_CHAT_ROW = Regex("""^([❯›])\s+Chat about this$""")
private val LEADING_FOCUS_GLYPH = Regex("""^((?:\u001B\[[0-9;]*m)*)[❯›](?=(?:\u001B\[[0-9;]*m)*\s)""")
private val LEADING_ANSI_ONLY = Regex("""^((?:\u001B\[[0-9;]*m)*)""")
private val ANY_ASK_NUM_ROW = Regex("""^(?:[❯›]|\s)\s*(\d{1,2})\.\s+(\S.*)$""")

private fun sanitizedScanLines(raw: String): Pair<List<String>, List<String>> {
    val cleanRawInput = sanitizeLivePaneText(raw.replace(TAB_CURRENT_MARK.toString(), ""))
    val rawAll = cleanRawInput.lines().map { it.replace("\r", "").trimEnd() }
    val plainRows = stripUntrustedAnsi(cleanRawInput).lines()
        .map { it.replace("\r", "").trimEnd() }
        .dropLastWhile { it.isBlank() }
    val rawRows = if (rawAll.size >= plainRows.size) rawAll.take(plainRows.size) else plainRows
    return plainRows to rawRows
}

internal fun visibleClaudeFocusKey(plainRows: List<String>): String? {
    val cleaned = withoutClaudeChromeUnderDialog(plainRows.joinToString("\n")).lines().dropLastWhile { it.isBlank() }
    val footer = claudeAskFooterStart(cleaned)
    if (footer < 0) return null
    val tab = (footer - 1 downTo 0).firstOrNull { claudeAskTab(cleaned[it]) } ?: -1
    val focused = mutableListOf<String>()
    for (i in (tab + 1) until footer) {
        val line = cleaned[i].trimEnd()
        val numMatch = FOCUS_NUM_ROW.matchEntire(line)
        if (numMatch != null) { focused += numMatch.groupValues[2]; continue }
        if (FOCUS_ACTION_ROW.matches(line)) { focused += CLAUDE_CHECKBOX_ACTION; continue }
        if (FOCUS_CHAT_ROW.matches(line)) { focused += "chat"; continue }
    }
    val hasNotes = cleaned.subList(footer, cleaned.size).any { "n to add notes" in it }
    if (hasNotes && "chat" in focused && focused.count { it != "chat" } <= 1 && focused.count { it == "chat" } == 1) {
        return "chat"
    }
    return focused.singleOrNull()
}

private fun focusNeutralLine(line: String): String =
    LEADING_FOCUS_GLYPH.replaceFirst(line, "$1 ").trimEnd()

private data class ParsedScanSlice(
    val plainBody: List<String>,
    val rawBody: List<String>,
    val plainFooter: List<String>,
    val rawFooter: List<String>,
)

private fun parseScanSlice(raw: String): ParsedScanSlice? {
    val (plainAll, rawAll) = sanitizedScanLines(raw)
    val footer = claudeAskFooterStart(plainAll)
    if (footer < 0) return null
    val hasScroll = footer > 0 && CLAUDE_SCROLL_INDICATOR.matches(plainAll[footer - 1].trim())
    val bodyEnd = if (hasScroll) footer - 1 else footer
    if (bodyEnd <= 0) return null
    return ParsedScanSlice(
        plainBody = plainAll.subList(0, bodyEnd),
        rawBody = rawAll.subList(0, bodyEnd),
        plainFooter = plainAll.subList(bodyEnd, plainAll.size),
        rawFooter = rawAll.subList(bodyEnd, rawAll.size),
    )
}

private fun clearRowFocus(row: String): String =
    LEADING_FOCUS_GLYPH.replaceFirst(row, "$1 ")

private fun setRowFocus(row: String): String {
    val cleared = clearRowFocus(row)
    val ansiPrefix = LEADING_ANSI_ONLY.find(cleared)?.value.orEmpty()
    val afterAnsi = cleared.substring(ansiPrefix.length)
    return if (afterAnsi.startsWith(" ")) ansiPrefix + "❯" + afterAnsi.substring(1)
    else ansiPrefix + "❯ " + afterAnsi
}

private fun rowMatchesFocusKey(plainRow: String, focusKey: String, checkboxActionLabel: String?): Boolean {
    val neutralized = clearRowFocus(plainRow).trimStart()
    return when {
        focusKey == CLAUDE_CHECKBOX_ACTION -> checkboxActionLabel != null && neutralized == checkboxActionLabel
        focusKey == "chat" -> neutralized == "Chat about this"
        focusKey.all { it.isDigit() } -> neutralized.startsWith("$focusKey. ")
        else -> false
    }
}

private fun hasMeaningfulOverlap(upperSlice: List<String>, lowerSlice: List<String>): Boolean {
    if (upperSlice.size != lowerSlice.size || upperSlice.isEmpty()) return false
    if (upperSlice.map(::focusNeutralLine) != lowerSlice.map(::focusNeutralLine)) return false
    return upperSlice.any { line ->
        val t = line.trim()
        t.isNotEmpty() && !CLAUDE_DIALOG_TOP_RULE.matches(t)
    }
}

internal fun stitchClaudeAskFrames(
    topToBottomRaw: List<String>,
    restoredFocusKey: String,
    restoredLiveRaw: String,
): String? {
    if (topToBottomRaw.isEmpty()) return null
    val slices = topToBottomRaw.map { parseScanSlice(it) ?: return null }
    val restoredSlice = parseScanSlice(restoredLiveRaw) ?: return null

    val stitchedPlain = slices.first().plainBody.toMutableList()
    val stitchedRaw = slices.first().rawBody.toMutableList()
    val used = BooleanArray(slices.size).also { it[0] = true }

    while (true) {
        var bestIdx = -1
        var bestOverlap = 0
        for (i in 1 until slices.size) {
            if (used[i]) continue
            val next = slices[i]
            val maxK = minOf(stitchedPlain.size, next.plainBody.size)
            val overlap = (maxK downTo 1).firstOrNull { k ->
                next.plainBody.size > k && hasMeaningfulOverlap(
                    stitchedPlain.subList(stitchedPlain.size - k, stitchedPlain.size),
                    next.plainBody.subList(0, k),
                )
            } ?: 0
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                bestIdx = i
            }
        }
        if (bestIdx < 0) break
        val chosen = slices[bestIdx]
        used[bestIdx] = true
        stitchedPlain += chosen.plainBody.drop(bestOverlap)
        stitchedRaw += chosen.rawBody.drop(bestOverlap)
    }

    val lastNeutral = slices.last().plainBody.map(::focusNeutralLine)
    val stitchedNeutral = stitchedPlain.map(::focusNeutralLine)
    val coversLast = used[slices.lastIndex] || (
        stitchedNeutral.size >= lastNeutral.size &&
            stitchedNeutral.subList(stitchedNeutral.size - lastNeutral.size, stitchedNeutral.size) == lastNeutral
        )
    if (!coversLast) return null

    val startTab = stitchedPlain.indexOfLast { claudeAskTab(it) }
    if (startTab < 0) return null
    val dialogPlain = stitchedPlain.subList(startTab, stitchedPlain.size)
    val dialogRaw = stitchedRaw.subList(startTab, stitchedRaw.size)
    if (dialogPlain.size + restoredSlice.plainFooter.size > TALL_DIALOG_MAX_LINES) return null
    if ((1 until dialogPlain.size).any { claudeAskTab(dialogPlain[it]) || claudeAskFooterAt(dialogPlain, it) }) return null

    val checkboxActionLabel = dialogPlain.firstNotNullOfOrNull { line ->
        CLAUDE_CLIPPED_ACTION.matchEntire(clearRowFocus(line))?.groupValues?.get(2)
    }
    val matchingIndices = dialogPlain.indices.filter { i ->
        rowMatchesFocusKey(dialogPlain[i], restoredFocusKey, checkboxActionLabel)
    }
    val targetIdx = matchingIndices.singleOrNull() ?: return null

    val normalizedPlain = dialogPlain.mapIndexed { i, row ->
        if (i == targetIdx) setRowFocus(row) else clearRowFocus(row)
    }
    val normalizedRaw = dialogRaw.mapIndexed { i, row ->
        if (i == targetIdx) setRowFocus(row) else clearRowFocus(row)
    }

    val plainVerified = (listOf(VERIFIED_SCANNED_ASK_MARK) + normalizedPlain + restoredSlice.plainFooter).joinToString("\n")
    val parsed = detectPrompt(plainVerified, blocked = true, agent = "claude") ?: return null
    val card = parsed.forCard()
    if (card.terminalReview || !card.recoveredClaudeAsk) return null
    val expectedSelected = if (restoredFocusKey == "chat") {
        card.choices.firstOrNull { it.label == "Chat about this" }?.keys ?: return null
    } else restoredFocusKey
    if (card.selected != expectedSelected) return null

    // Every numbered option visible on the restored screen must match the parsed card choices.
    val visibleOptions = restoredSlice.plainBody.mapNotNull { row ->
        ANY_ASK_NUM_ROW.matchEntire(row.trimEnd())?.let { it.groupValues[1] to it.groupValues[2].trimEnd() }
    }
    if (visibleOptions.isEmpty() && card.choices.isEmpty()) return null
    for ((key, rowText) in visibleOptions) {
        val choice = card.choices.firstOrNull { it.keys == key } ?: return null
        val normalizedRow = rowText.replace(Regex("^\\[[ xX✓✔]]\\s+"), "").trim()
        val normalizedChoice = choice.label.replace(Regex("^\\[[ xX✓✔]]\\s+"), "").trim()
        val rowHead = rowText.take(24).trim()
        if (!choice.label.startsWith(rowHead) && !normalizedChoice.startsWith(normalizedRow.take(20))) return null
    }
    return plainVerified
}

private fun hasTabRow(raw: String): Boolean {
    val (plain, _) = sanitizedScanLines(raw)
    val footer = claudeAskFooterStart(plain)
    return footer > 0 && (0 until footer).any { claudeAskTab(plain[it]) }
}

private fun dedupeAdjacentFrames(frames: List<String>): List<String> {
    val out = mutableListOf<String>()
    for (f in frames) {
        val last = out.lastOrNull()
        if (last != null && sanitizedScanLines(last).first == sanitizedScanLines(f).first) {
            out[out.lastIndex] = f
        } else {
            out += f
        }
    }
    return out
}

internal suspend fun scanTallClaudeAsk(
    initialRaw: String,
    blocked: Boolean,
    version: String?,
    readFrame: suspend () -> TallAskScanFrame?,
    sendArrow: suspend (ScanArrow, String) -> Boolean,
    pause: suspend () -> Unit = { kotlinx.coroutines.delay(180) },
    maxSteps: Int = 12,
): TallAskScanResult {
    val steps = mutableListOf<String>()
    var currentRaw = initialRaw
    val collected = mutableListOf<String>()

    fun aborted(outcome: String, reason: String? = null) = TallAskScanResult(
        verifiedText = null,
        restoredLiveRaw = currentRaw,
        record = TallAskScanRecord(
            source = TallAskScanSource.ARROW_SCAN,
            steps = steps.toList(),
            framesScanned = collected.size.coerceAtLeast(1),
            restoredVerified = false,
            outcome = outcome,
            reason = reason,
        ),
    )

    fun finished(verified: String?, restoredOk: Boolean, outcome: String, reason: String? = null) = TallAskScanResult(
        verifiedText = verified,
        restoredLiveRaw = currentRaw,
        record = TallAskScanRecord(
            source = TallAskScanSource.ARROW_SCAN,
            steps = steps.toList(),
            framesScanned = collected.size.coerceAtLeast(1),
            restoredVerified = restoredOk,
            outcome = outcome,
            reason = reason,
        ),
    )

    suspend fun step(arrow: ScanArrow): Pair<TallAskScanFrame, List<String>>? {
        require(arrow == ScanArrow.UP || arrow == ScanArrow.DOWN)
        if (!sendArrow(arrow, currentRaw)) return null
        steps += arrow.key
        pause()
        val frame = readFrame() ?: return null
        if (!frame.occupantOk || frame.scrollOffset != 0) return null
        val (plain, _) = sanitizedScanLines(frame.raw)
        if (claudeAskFooterStart(plain) < 0) return null
        currentRaw = frame.raw
        return frame to plain
    }

    val (initialPlain, _) = sanitizedScanLines(initialRaw)
    if (claudeAskFooterStart(initialPlain) < 0) {
        return finished(null, restoredOk = false, outcome = "no-footer")
    }
    val initialFocus = visibleClaudeFocusKey(initialPlain)
    collected += initialRaw

    if (initialFocus != null) {
        val upperFrames = mutableListOf(initialRaw)
        var actualUps = 0
        for (attempt in 1..maxSteps) {
            val prevRaw = currentRaw
            val (_, nextPlain) = step(ScanArrow.UP) ?: return aborted("aborted", "up-failed")
            if (currentRaw == prevRaw) {
                if (attempt == 1) {
                    return finished(null, restoredOk = true, outcome = "no-scroll")
                }
                break
            }
            actualUps++
            val nextFocus = visibleClaudeFocusKey(nextPlain)
            val initNum = initialFocus.toIntOrNull()
            val nextNum = nextFocus?.toIntOrNull()
            val wrappedToBottom = attempt == 1 && initNum != null && !hasTabRow(currentRaw) && (
                (nextNum != null && nextNum > initNum) || nextFocus == "chat" || nextFocus == CLAUDE_CHECKBOX_ACTION
            )
            if (wrappedToBottom) {
                val restore = step(ScanArrow.DOWN) ?: return aborted("restore-failed", "wrap-restore-failed")
                val restoredOk = restore.first.raw == initialRaw || visibleClaudeFocusKey(restore.second) == initialFocus
                return finished(null, restoredOk = restoredOk, outcome = "wrapped")
            }
            upperFrames.add(0, currentRaw)
            if (hasTabRow(currentRaw)) break
        }

        var downs = 0
        var restoredOk = currentRaw == initialRaw
        val downFrames = mutableListOf<String>()
        while (!restoredOk && downs < actualUps + 2) {
            val (frame, plain) = step(ScanArrow.DOWN) ?: return aborted("restore-failed", "down-failed")
            downs++
            downFrames += frame.raw
            if (frame.raw == initialRaw) {
                restoredOk = true
                break
            }
            if (downs >= actualUps && visibleClaudeFocusKey(plain) == initialFocus) {
                restoredOk = true
                break
            }
        }
        if (!restoredOk) {
            return aborted("restore-mismatch", "expected-focus-$initialFocus")
        }

        val ordered = dedupeAdjacentFrames(upperFrames.dropLast(1) + downFrames + listOf(initialRaw))
        val stitched = stitchClaudeAskFrames(ordered, initialFocus, currentRaw)
            ?: return finished(null, restoredOk = true, outcome = "stitch-failed")
        collected.clear()
        collected += ordered
        val parsed = detectPrompt(stitched, blocked, "claude", version)?.forCard()
        return if (parsed != null && !parsed.terminalReview && parsed.recoveredClaudeAsk) {
            finished(stitched, restoredOk = true, outcome = "recovered")
        } else {
            finished(null, restoredOk = true, outcome = "parse-failed")
        }
    }

    // Off-top focus case: probe 1 DOWN to identify the next option number, then move back UP.
    val (_, downPlain) = step(ScanArrow.DOWN) ?: return aborted("aborted", "probe-down-failed")
    if (currentRaw == initialRaw) {
        return finished(null, restoredOk = true, outcome = "no-scroll")
    }
    val downNum = visibleClaudeFocusKey(downPlain)?.toIntOrNull()
    if (downNum == null || downNum < 2) {
        val restoreUp = step(ScanArrow.UP) ?: return aborted("restore-failed", "unproven-restore-failed")
        val restoredOk = restoreUp.first.raw == initialRaw
        return finished(null, restoredOk = restoredOk, outcome = "unproven-focus")
    }
    val originalFocus = (downNum - 1).toString()

    val upperFrames = mutableListOf<String>()
    val (_, backUpPlain) = step(ScanArrow.UP) ?: return aborted("restore-failed", "back-up-failed")
    upperFrames.add(0, currentRaw)
    var extraUp = 0
    if (!hasTabRow(currentRaw)) {
        for (attempt in 1..maxSteps) {
            val prevRaw = currentRaw
            step(ScanArrow.UP) ?: return aborted("aborted", "up-failed")
            if (currentRaw == prevRaw) break
            extraUp++
            upperFrames.add(0, currentRaw)
            if (hasTabRow(currentRaw)) break
        }
    }

    var downs = 0
    var restoredOk = (extraUp == 0) && (currentRaw == initialRaw || visibleClaudeFocusKey(backUpPlain) == originalFocus)
    val downFrames = mutableListOf<String>()
    while (!restoredOk && downs < extraUp + 2) {
        val (frame, plain) = step(ScanArrow.DOWN) ?: return aborted("restore-failed", "down-failed")
        downs++
        downFrames += frame.raw
        if (frame.raw == initialRaw) {
            restoredOk = true
            break
        }
        if (downs >= extraUp && visibleClaudeFocusKey(plain) == originalFocus) {
            restoredOk = true
            break
        }
    }
    if (!restoredOk) {
        return aborted("restore-mismatch", "expected-focus-$originalFocus")
    }

    val ordered = dedupeAdjacentFrames(upperFrames + downFrames + listOf(initialRaw))
    val stitched = stitchClaudeAskFrames(ordered, originalFocus, currentRaw)
        ?: return finished(null, restoredOk = true, outcome = "stitch-failed")
    collected.clear()
    collected += ordered
    val parsed = detectPrompt(stitched, blocked, "claude", version)?.forCard()
    return if (parsed != null && !parsed.terminalReview && parsed.recoveredClaudeAsk) {
        finished(stitched, restoredOk = true, outcome = "recovered")
    } else {
        finished(null, restoredOk = true, outcome = "parse-failed")
    }
}
