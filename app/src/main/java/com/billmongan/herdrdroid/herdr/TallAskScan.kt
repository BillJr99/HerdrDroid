package com.billmongan.herdrdroid.herdr

/**
 * 2.2.12 (the user, G8): Recover a tall Claude AskUserQuestion at narrow/short sizes (60x21) when deeper
 * history does not reach its top by gently scanning inside Claude's own frame with arrow keys only.
 *
 * Safety invariants:
 * - Only [ScanArrow.UP] and [ScanArrow.DOWN] are ever accepted or emitted (never Enter, Space, Tab, Esc, or text).
 * - Every read and every arrow step checks pane identity, occupant, session, `scrollOffset == 0`,
 *   exclusive Ask state (no draft or competing dialog), and prompt continuity against the anchored dialog.
 * - Any intermediate frame mismatch, wrap, or failed whole-frame restoration aborts and falls back to review-only.
 * - Intermediate focus markers are cleared and the exact pre-scan viewport & focus must be restored before offering answers.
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
    val finalFocus: String? = null,
)

internal data class TallAskScanResult(
    val verifiedText: String?,
    val restoredLiveRaw: String,
    val record: TallAskScanRecord,
    val styledVerifiedText: String? = null,
)

internal data class StitchedClaudeAsk(
    val plain: String,
    val styled: String,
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
private val CHECKBOX_ASK_ROW = Regex("""^(?:[❯›]|\s)\s*\d{1,2}\.\s+\[[ xX✓✔]]""")
private val BOUNDED_DRAFT_BOX_RULE = Regex("""^─{15,}\s*$""")
private val COMPETING_DIALOG_MARKERS = listOf(
    "Do you want to proceed?",
    "Do you trust the files in this folder?",
    "Quick safety check",
    "Ready to code?",
    "Would you like to proceed?",
    "Esc to close",
    "Select a session",
    "Resume session",
)

private fun sanitizedScanLines(raw: String): Pair<List<String>, List<String>> {
    val cleanRawInput = sanitizeStyledLivePaneText(raw)
    val rawAll = cleanRawInput.lines().map { it.replace("\r", "").trimEnd() }
    val plainRows = stripAnsi(cleanRawInput).lines()
        .map { it.replace("\r", "").trimEnd() }
        .dropLastWhile { it.isBlank() }
    val rawRows = if (rawAll.size >= plainRows.size) rawAll.take(plainRows.size) else plainRows
    return plainRows to rawRows
}

private fun hasBoundedDraftBox(rows: List<String>): Boolean {
    for (i in 1 until rows.lastIndex) {
        val trimmed = rows[i].trimStart()
        if (BOUNDED_DRAFT_BOX_RULE.matches(rows[i - 1].trimEnd()) &&
            (trimmed.startsWith("❯") || trimmed.startsWith("›")) &&
            rows.drop(i + 1).take(6).any { BOUNDED_DRAFT_BOX_RULE.matches(it.trimEnd()) }) {
            return true
        }
    }
    return false
}

/**
 * Positive exclusivity check before initiating or stepping a live tall-Ask arrow scan:
 * ensures the screen carries a single Claude Ask footer, no composer draft or non-option `❯` row
 * inside the active dialog region, and no competing permission/trust/plan/session dialog.
 */
internal fun isExclusiveClaudeAskScreen(raw: String, requireClipped: Boolean = false): Boolean {
    if ('\u0000' in raw) return false
    val sanitized = sanitizeLivePaneText(raw.replace(TAB_CURRENT_MARK.toString(), ""))
    if (composerDraftOf(sanitized, "claude")?.bounded == true) return false
    val plain = withoutClaudeChromeUnderDialog(stripUntrustedAnsi(sanitized)).lines()
        .map { it.replace("\r", "").trimEnd() }
        .dropLastWhile { it.isBlank() }
    if (hasBoundedDraftBox(plain)) return false
    val footer = claudeAskFooterStart(plain)
    if (footer <= 0) return false
    if ((0 until footer).any { claudeAskFooterAt(plain, it) }) return false
    val joined = plain.joinToString("\n")
    if (COMPETING_DIALOG_MARKERS.any { it in joined }) return false
    val tabIdx = (footer - 1 downTo 0).firstOrNull { claudeAskTab(plain[it]) } ?: -1
    val dialogStart = if (tabIdx >= 0) tabIdx else 0
    for (i in dialogStart until footer) {
        val trimmed = plain[i].trimStart()
        if (!trimmed.startsWith("❯") && !trimmed.startsWith("›")) continue
        val line = plain[i].trimEnd()
        if (!FOCUS_NUM_ROW.matches(line) && !FOCUS_ACTION_ROW.matches(line) && !FOCUS_CHAT_ROW.matches(line)) {
            return false
        }
    }
    if (requireClipped && claudeClippedAskReview(raw) == null) return false
    return true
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
    val askFooter: List<String>,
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
        askFooter = plainAll.subList(footer, plainAll.size).map { it.trim() },
    )
}

private data class DialogSnapshot(
    val askFooter: List<String>,
    val tabBar: String?,
    val questionDigest: String?,
    val options: Map<String, String>,
    val hasCheckboxes: Boolean?,
    val checkboxAction: String?,
)

private fun extractDialogSnapshot(slice: ParsedScanSlice): DialogSnapshot? {
    val tabIndices = slice.plainBody.indices.filter { claudeAskTab(slice.plainBody[it]) }
    if (tabIndices.size > 1) return null
    val tabIdx = tabIndices.singleOrNull() ?: -1
    val tabBar = tabIndices.singleOrNull()?.let { slice.plainBody[it].trim() }
    val scanStart = if (tabIdx >= 0) tabIdx + 1 else 0
    val options = linkedMapOf<String, String>()
    var firstOptIdx = -1
    var hasCheckboxes: Boolean? = null
    var checkboxAction: String? = null
    for (i in scanStart until slice.plainBody.size) {
        val row = slice.plainBody[i]
        val m = ANY_ASK_NUM_ROW.matchEntire(row.trimEnd())
        if (m != null) {
            if (firstOptIdx < 0) firstOptIdx = i
            val num = m.groupValues[1]
            val neutralized = focusNeutralLine(row).trim()
            val prev = options[num]
            if (prev != null && prev != neutralized) return null
            options[num] = neutralized
            if (CHECKBOX_ASK_ROW.matches(row.trimEnd())) {
                hasCheckboxes = true
            } else {
                val label = m.groupValues[2].trimEnd()
                if (label != "Chat about this" && !isClaudeTypeSomethingLabel(label)) {
                    hasCheckboxes = false
                }
            }
        }
        CLAUDE_CLIPPED_ACTION.matchEntire(clearRowFocus(row))?.groupValues?.get(2)?.let { act ->
            checkboxAction = act
        }
    }
    val questionDigest = if (tabIdx >= 0 && firstOptIdx > tabIdx) {
        val qRows = slice.plainBody.subList(tabIdx + 1, firstOptIdx)
            .map(::focusNeutralLine)
            .filter { it.isNotBlank() }
        if (qRows.isNotEmpty()) sha256Hex(qRows.joinToString("\n").toByteArray(Charsets.UTF_8)) else null
    } else null
    return DialogSnapshot(
        askFooter = slice.askFooter,
        tabBar = tabBar,
        questionDigest = questionDigest,
        options = options,
        hasCheckboxes = hasCheckboxes,
        checkboxAction = checkboxAction,
    )
}

private data class DialogAnchor(
    val askFooter: List<String>,
    val tabBar: String?,
    val questionDigest: String?,
    val options: Map<String, String>,
    val hasCheckboxes: Boolean?,
    val checkboxAction: String?,
) {
    fun verifyAndExtend(
        nextSlice: ParsedScanSlice,
        seenSlices: List<ParsedScanSlice>,
        allowDisjointWrap: Boolean,
    ): DialogAnchor? {
        val next = extractDialogSnapshot(nextSlice) ?: return null
        if (next.askFooter != askFooter) return null
        if (tabBar != null && next.tabBar != null && next.tabBar != tabBar) return null
        if (questionDigest != null && next.questionDigest != null && next.questionDigest != questionDigest) return null
        if (hasCheckboxes != null && next.hasCheckboxes != null && next.hasCheckboxes != hasCheckboxes) return null
        if (checkboxAction != null && next.checkboxAction != null && next.checkboxAction != checkboxAction) return null
        for ((num, rowText) in next.options) {
            val prevText = options[num]
            if (prevText != null && prevText != rowText) return null
        }
        val nextNeutral = nextSlice.plainBody.map(::focusNeutralLine)
        val hasContinuity = seenSlices.any { seen ->
            val seenNeutral = seen.plainBody.map(::focusNeutralLine)
            nextNeutral == seenNeutral ||
                maxBodyOverlap(nextSlice.plainBody, seen.plainBody) > 0 ||
                maxBodyOverlap(seen.plainBody, nextSlice.plainBody) > 0
        }
        if (!hasContinuity && !allowDisjointWrap) return null
        return DialogAnchor(
            askFooter = askFooter,
            tabBar = tabBar ?: next.tabBar,
            questionDigest = questionDigest ?: next.questionDigest,
            options = options + next.options,
            hasCheckboxes = hasCheckboxes ?: next.hasCheckboxes,
            checkboxAction = checkboxAction ?: next.checkboxAction,
        )
    }
}

private fun maxBodyOverlap(upper: List<String>, lower: List<String>): Int {
    val maxK = minOf(upper.size, lower.size)
    return (maxK downTo 1).firstOrNull { k ->
        hasMeaningfulOverlap(upper.subList(upper.size - k, upper.size), lower.subList(0, k))
    } ?: 0
}

private fun initialAnchor(slice: ParsedScanSlice): DialogAnchor? {
    val s = extractDialogSnapshot(slice) ?: return null
    return DialogAnchor(s.askFooter, s.tabBar, s.questionDigest, s.options, s.hasCheckboxes, s.checkboxAction)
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
): String? = stitchClaudeAskFramesStyled(topToBottomRaw, restoredFocusKey, restoredLiveRaw)?.plain

internal fun stitchClaudeAskFramesStyled(
    topToBottomRaw: List<String>,
    restoredFocusKey: String,
    restoredLiveRaw: String,
): StitchedClaudeAsk? {
    if (topToBottomRaw.isEmpty()) return null
    val slices = topToBottomRaw.map { parseScanSlice(it) ?: return null }
    val restoredSlice = parseScanSlice(restoredLiveRaw) ?: return null
    val anchorFooter = slices.first().askFooter
    if (restoredSlice.askFooter != anchorFooter || slices.any { it.askFooter != anchorFooter }) return null
    if (restoredSlice.plainBody != slices.last().plainBody) return null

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
    val styledVerified = (listOf(VERIFIED_SCANNED_ASK_MARK) + normalizedRaw + restoredSlice.rawFooter).joinToString("\n")
    val parsed = detectPrompt(styledVerified, blocked = true, agent = "claude") ?: return null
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
    return StitchedClaudeAsk(plainVerified, styledVerified)
}

private fun hasTabRow(raw: String): Boolean {
    val (plain, _) = sanitizedScanLines(raw)
    val footer = claudeAskFooterStart(plain)
    return footer > 0 && (0 until footer).any { claudeAskTab(plain[it]) }
}

private fun isWrapFromOptionOne(initialFocus: String?, raw: String, nextSlice: ParsedScanSlice): Boolean {
    val initNum = initialFocus?.toIntOrNull() ?: return false
    if (initNum != 1 || hasTabRow(raw)) return false
    val (plain, _) = sanitizedScanLines(raw)
    val nextFocus = visibleClaudeFocusKey(plain) ?: return false
    val nextNum = nextFocus.toIntOrNull()
    return (nextNum != null && nextNum > initNum) ||
        nextFocus == "chat" ||
        nextFocus == CLAUDE_CHECKBOX_ACTION ||
        nextSlice.plainBody.any { CLAUDE_CLIPPED_ACTION.matches(clearRowFocus(it)) }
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

    fun currentFocusKey(): String? =
        runCatching { visibleClaudeFocusKey(sanitizedScanLines(currentRaw).first) }.getOrNull()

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
            finalFocus = currentFocusKey(),
        ),
    )

    fun finished(
        verified: String?,
        restoredOk: Boolean,
        outcome: String,
        reason: String? = null,
        styledVerified: String? = null,
        finalFocusOverride: String? = null,
    ) = TallAskScanResult(
        verifiedText = verified,
        restoredLiveRaw = currentRaw,
        record = TallAskScanRecord(
            source = TallAskScanSource.ARROW_SCAN,
            steps = steps.toList(),
            framesScanned = collected.size.coerceAtLeast(1),
            restoredVerified = restoredOk,
            outcome = outcome,
            reason = reason,
            finalFocus = finalFocusOverride ?: currentFocusKey(),
        ),
        styledVerifiedText = styledVerified,
    )

    if (!isExclusiveClaudeAskScreen(initialRaw, requireClipped = false)) {
        return finished(null, restoredOk = false, outcome = "ineligible")
    }
    val initialSlice = parseScanSlice(initialRaw)
        ?: return finished(null, restoredOk = false, outcome = "no-footer")
    val (initialPlain, _) = sanitizedScanLines(initialRaw)
    val initialFocus = visibleClaudeFocusKey(initialPlain)
    var anchor = initialAnchor(initialSlice)
        ?: return finished(null, restoredOk = false, outcome = "no-footer")
    val seenSlices = mutableListOf(initialSlice)
    collected += initialRaw

    fun frameMatchesInitial(raw: String): Boolean =
        sanitizedScanLines(raw).first == initialPlain

    fun focusNeutralBody(raw: String): List<String>? =
        parseScanSlice(raw)?.plainBody?.map(::focusNeutralLine)

    suspend fun step(arrow: ScanArrow, prevFocusForWrap: String? = null): Pair<TallAskScanFrame, List<String>>? {
        require(arrow == ScanArrow.UP || arrow == ScanArrow.DOWN)
        if (!isExclusiveClaudeAskScreen(currentRaw, requireClipped = false)) return null
        if (!sendArrow(arrow, currentRaw)) return null
        steps += arrow.key
        pause()
        val frame = readFrame() ?: return null
        if (!frame.occupantOk || frame.scrollOffset != 0) return null
        if (!isExclusiveClaudeAskScreen(frame.raw, requireClipped = false)) return null
        val nextSlice = parseScanSlice(frame.raw) ?: return null
        val allowWrap = arrow == ScanArrow.UP && isWrapFromOptionOne(prevFocusForWrap, frame.raw, nextSlice)
        val nextAnchor = anchor.verifyAndExtend(nextSlice, seenSlices, allowWrap) ?: return null
        anchor = nextAnchor
        seenSlices += nextSlice
        currentRaw = frame.raw
        return frame to sanitizedScanLines(frame.raw).first
    }

    suspend fun restoreDown(
        expectedSteps: Int,
        targetFocus: String,
        requireFocusOnExact: Boolean,
        collectFrames: MutableList<String>? = null,
        checkCurrentFirst: Boolean = false,
        stepFailureReason: String,
    ): TallAskScanResult? {
        if (checkCurrentFirst) {
            val curFocus = currentFocusKey()
            if (frameMatchesInitial(currentRaw) && (!requireFocusOnExact || curFocus == targetFocus)) return null
            if (expectedSteps == 0 && curFocus == targetFocus) {
                return aborted("restore-mismatch", "restored-focus, frame-mismatch")
            }
        }
        var downs = 0
        while (downs < expectedSteps + 2) {
            val (frame, plain) = step(ScanArrow.DOWN) ?: return aborted("restore-failed", stepFailureReason)
            downs++
            collectFrames?.plusAssign(frame.raw)
            val focusNow = visibleClaudeFocusKey(plain)
            if (frameMatchesInitial(frame.raw) && (!requireFocusOnExact || focusNow == targetFocus)) {
                return null
            }
            if (downs == expectedSteps && focusNow == targetFocus) {
                return aborted("restore-mismatch", "restored-focus, frame-mismatch")
            }
        }
        return aborted("restore-mismatch", "expected-frame-$targetFocus")
    }

    // Claude 2.1.332 stops Down on the last row without wrapping; recover from an Up wrap via Up or Down by distance.
    suspend fun restoreAfterWrap(
        wrappedFocus: String?,
        targetFocus: String,
        requireFocusOnExact: Boolean,
        fallbackExpectedDowns: Int,
        stepFailureReason: String,
    ): TallAskScanResult? {
        val wrappedNum = wrappedFocus?.toIntOrNull()
        val targetNum = targetFocus.toIntOrNull()
        if (targetNum != null && wrappedNum != null && targetNum in 1 until wrappedNum) {
            val expectedUps = wrappedNum - targetNum
            var ups = 0
            while (ups < expectedUps + 2) {
                val (frame, plain) = step(ScanArrow.UP) ?: return aborted("restore-failed", stepFailureReason)
                ups++
                val focusNow = visibleClaudeFocusKey(plain)
                if (frameMatchesInitial(frame.raw) && (!requireFocusOnExact || focusNow == targetFocus)) {
                    return null
                }
                if (ups == expectedUps && focusNow == targetFocus) {
                    return aborted("restore-mismatch", "restored-focus, frame-mismatch")
                }
            }
            return aborted("restore-mismatch", "expected-frame-$targetFocus")
        }
        if (targetNum != null && wrappedNum != null && targetNum > wrappedNum) {
            val expectedDowns = targetNum - wrappedNum
            var downs = 0
            while (downs < expectedDowns + 2) {
                val (frame, plain) = step(ScanArrow.DOWN) ?: return aborted("restore-failed", stepFailureReason)
                downs++
                val focusNow = visibleClaudeFocusKey(plain)
                if (frameMatchesInitial(frame.raw) && (!requireFocusOnExact || focusNow == targetFocus)) {
                    return null
                }
                if (downs == expectedDowns && focusNow == targetFocus) {
                    return aborted("restore-mismatch", "restored-focus, frame-mismatch")
                }
            }
            return aborted("restore-mismatch", "expected-frame-$targetFocus")
        }
        if (targetNum != null && wrappedNum != null && targetNum == wrappedNum) {
            return if (frameMatchesInitial(currentRaw)) null
            else aborted("restore-mismatch", "restored-focus, frame-mismatch")
        }
        return restoreDown(
            expectedSteps = fallbackExpectedDowns,
            targetFocus = targetFocus,
            requireFocusOnExact = requireFocusOnExact,
            stepFailureReason = stepFailureReason,
        )
    }

    if (initialFocus != null) {
        val upperFrames = mutableListOf(initialRaw)
        var actualUps = 0
        var anyScrolled = hasTabRow(initialRaw)
        var prevFocus: String? = initialFocus
        var inferredNum: Int? = initialFocus.toIntOrNull()
        for (attempt in 1..maxSteps) {
            val prevRaw = currentRaw
            val wrapHint = prevFocus ?: inferredNum?.toString()
            val (_, nextPlain) = step(ScanArrow.UP, prevFocusForWrap = wrapHint)
                ?: return aborted("aborted", "up-failed")
            if (sanitizedScanLines(currentRaw).first == sanitizedScanLines(prevRaw).first) {
                if (attempt == 1) {
                    // races-e928feb96a: the first Up changed nothing, so this stale frame was never
                    // scrolled or restored; reporting it as a completed restoration is a lie.
                    return finished(null, restoredOk = false, outcome = "no-scroll")
                }
                break
            }
            actualUps++
            val sameNeutralBody = focusNeutralBody(currentRaw) == focusNeutralBody(prevRaw)
            if (!sameNeutralBody || hasTabRow(currentRaw)) anyScrolled = true
            val nextFocus = visibleClaudeFocusKey(nextPlain)
            val prevNum = prevFocus?.toIntOrNull() ?: inferredNum
            val nextNum = nextFocus?.toIntOrNull()
            val wrappedToBottom = !hasTabRow(currentRaw) && (
                (prevNum != null && nextNum != null && nextNum > prevNum) ||
                    (prevNum == 1 && (nextFocus == "chat" || nextFocus == CLAUDE_CHECKBOX_ACTION))
            )
            if (wrappedToBottom) {
                return restoreAfterWrap(
                    wrappedFocus = nextFocus,
                    targetFocus = initialFocus,
                    requireFocusOnExact = true,
                    fallbackExpectedDowns = actualUps,
                    stepFailureReason = "wrap-restore-failed",
                ) ?: finished(null, restoredOk = true, outcome = "wrapped")
            }
            // Claude 2.1.332 at 60x21 does not scroll to row 1: stop before a further Up wraps to row 5.
            if (nextFocus == null && prevNum == 2 && !hasTabRow(currentRaw) && sameNeutralBody) {
                inferredNum = 1
                break
            }
            upperFrames.add(0, currentRaw)
            prevFocus = nextFocus
            inferredNum = nextNum ?: inferredNum?.let { (it - 1).coerceAtLeast(1) }
            if (hasTabRow(currentRaw)) break
        }

        val downFrames = mutableListOf<String>()
        restoreDown(
            expectedSteps = actualUps,
            targetFocus = initialFocus,
            requireFocusOnExact = true,
            collectFrames = downFrames,
            checkCurrentFirst = true,
            stepFailureReason = "down-failed",
        )?.let { return it }

        if (!anyScrolled && !hasTabRow(currentRaw)) {
            // Focus can move without scrolling. restoreDown verified the original frame and focus.
            return finished(null, restoredOk = actualUps > 0, outcome = "no-scroll")
        }
        val ordered = dedupeAdjacentFrames(upperFrames.dropLast(1) + downFrames + listOf(initialRaw))
        val stitched = stitchClaudeAskFramesStyled(ordered, initialFocus, currentRaw)
            ?: return finished(null, restoredOk = true, outcome = "stitch-failed")
        collected.clear()
        collected += ordered
        val parsed = detectPrompt(stitched.styled, blocked, "claude", version)?.forCard()
        return if (parsed != null && !parsed.terminalReview && parsed.recoveredClaudeAsk) {
            finished(stitched.plain, restoredOk = true, outcome = "recovered", styledVerified = stitched.styled)
        } else {
            finished(null, restoredOk = true, outcome = "parse-failed")
        }
    }

    // Off-top focus case: probe 1 DOWN to identify the next option number, then move back UP.
    val (downFrame, downPlain) = step(ScanArrow.DOWN) ?: return aborted("aborted", "probe-down-failed")
    if (frameMatchesInitial(currentRaw)) {
        return finished(null, restoredOk = true, outcome = "no-scroll")
    }
    val downNum = visibleClaudeFocusKey(downPlain)?.toIntOrNull()
    if (downNum == null || downNum < 2) {
        val restoreUp = step(ScanArrow.UP) ?: return aborted("restore-failed", "unproven-restore-failed")
        val restoredOk = frameMatchesInitial(restoreUp.first.raw)
        return if (restoredOk) {
            finished(null, restoredOk = true, outcome = "unproven-focus")
        } else {
            aborted("restore-mismatch", "unproven-restore-mismatch")
        }
    }
    val originalFocus = (downNum - 1).toString()

    val upperFrames = mutableListOf<String>()
    step(ScanArrow.UP) ?: return aborted("restore-failed", "back-up-failed")
    if (!hasTabRow(currentRaw) && originalFocus == "1" &&
        focusNeutralBody(currentRaw) == focusNeutralBody(downFrame.raw) && frameMatchesInitial(currentRaw)
    ) {
        return finished(null, restoredOk = true, outcome = "no-scroll", finalFocusOverride = "1")
    }
    upperFrames.add(0, currentRaw)
    var extraUp = 0
    var anyExtraScroll = hasTabRow(currentRaw)
    var prevExtraFocus: String? = originalFocus
    var inferredExtraNum: Int? = originalFocus.toIntOrNull()
    if (!hasTabRow(currentRaw)) {
        for (attempt in 1..maxSteps) {
            val prevRaw = currentRaw
            val wrapHint = prevExtraFocus ?: inferredExtraNum?.toString()
            val (_, nextPlain) = step(ScanArrow.UP, prevFocusForWrap = wrapHint)
                ?: return aborted("aborted", "up-failed")
            if (sanitizedScanLines(currentRaw).first == sanitizedScanLines(prevRaw).first) break
            extraUp++
            val sameNeutralBody = focusNeutralBody(currentRaw) == focusNeutralBody(prevRaw)
            if (!sameNeutralBody || hasTabRow(currentRaw)) anyExtraScroll = true
            val nextFocus = visibleClaudeFocusKey(nextPlain)
            val prevNum = prevExtraFocus?.toIntOrNull() ?: inferredExtraNum
            val nextNum = nextFocus?.toIntOrNull()
            val wrappedToBottom = !hasTabRow(currentRaw) && (
                (prevNum != null && nextNum != null && nextNum > prevNum) ||
                    (prevNum == 1 && (nextFocus == "chat" || nextFocus == CLAUDE_CHECKBOX_ACTION))
            )
            if (wrappedToBottom) {
                return restoreAfterWrap(
                    wrappedFocus = nextFocus,
                    targetFocus = originalFocus,
                    requireFocusOnExact = false,
                    fallbackExpectedDowns = extraUp,
                    stepFailureReason = "wrap-restore-failed",
                ) ?: finished(null, restoredOk = true, outcome = "wrapped")
            }
            if (nextFocus == null && prevNum == 2 && !hasTabRow(currentRaw) && sameNeutralBody) {
                inferredExtraNum = 1
                break
            }
            upperFrames.add(0, currentRaw)
            prevExtraFocus = nextFocus
            inferredExtraNum = nextNum ?: inferredExtraNum?.let { (it - 1).coerceAtLeast(1) }
            if (hasTabRow(currentRaw)) break
        }
    }

    val downFrames = mutableListOf<String>()
    restoreDown(
        expectedSteps = extraUp,
        targetFocus = originalFocus,
        requireFocusOnExact = false,
        collectFrames = downFrames,
        checkCurrentFirst = extraUp == 0,
        stepFailureReason = "down-failed",
    )?.let { return it }

    if (!anyExtraScroll && !hasTabRow(currentRaw)) {
        return finished(null, restoredOk = true, outcome = "no-scroll")
    }

    val ordered = dedupeAdjacentFrames(upperFrames + downFrames + listOf(initialRaw))
    val stitched = stitchClaudeAskFramesStyled(ordered, originalFocus, currentRaw)
        ?: return finished(null, restoredOk = true, outcome = "stitch-failed")
    collected.clear()
    collected += ordered
    val parsed = detectPrompt(stitched.styled, blocked, "claude", version)?.forCard()
    return if (parsed != null && !parsed.terminalReview && parsed.recoveredClaudeAsk) {
        finished(stitched.plain, restoredOk = true, outcome = "recovered", styledVerified = stitched.styled)
    } else {
        finished(null, restoredOk = true, outcome = "parse-failed")
    }
}
