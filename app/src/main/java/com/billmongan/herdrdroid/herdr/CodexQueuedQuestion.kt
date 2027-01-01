package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.lookBackoff

/**
 * 2.2.15 (the user, 2026-12-05: "Herdrdroid thinks there is a question on codex but there is not", then "Please fix
 * herdrdroid so it renders those hidden questions"): Codex 0.174 asks a question while a task keeps running by
 * queueing it. The question text sits in the transcript as a "? ..." block with bullet options (also the
 * `request_user_input_async` call in the session JSONL), and the only trace under the working line is
 *
 *     • Queued follow-up inputs
 *       ? 1 question · 8s
 *         shift+← to answer
 *
 * shift+Left opens the real picker in place of that entry:
 *
 *     • Queued follow-up inputs
 *
 *       <question, wrapped>
 *
 *       › 1. Rotate the Ferrite cache (Recommended)
 *         2. Keep the cache ...
 *         3. Other
 *
 *       enter submit   ^] skip   shift+→ main prompt
 *
 * Captures: screens/codex/derived-2.2.15-queued-question. The card uses the "? " block or a complete open picker.
 * Before answering, read the live picker again and check the question and options.
 */
internal object CodexQueuedQuestion {
    const val SKIP_KEYS = "queued-skip"
    const val SKIP_LABEL = "Skip"
    const val OTHER_KEYS = "queued-other"
    const val OTHER_LABEL = "Other"
    private const val LOOKS = 9
    const val USAGE = "Not sent. Choose one of the listed answers, or type one line for Other."
    const val STALE = "Not sent. Codex's picker did not show this same question and row. Send it again, or use the agent's keys in the chat."
    const val TYPED = "Not sent. The typed answer did not show on Codex's Other row. Check the terminal."
    const val TERMINAL_NOTE = "Codex has a question queued that the app could not read whole. Open the terminal and press shift+Left."

    private const val SINGLE = "Codex has a question queued"

    private val PLURAL = Regex("""Codex has ([1-9][0-9]*) questions queued""")

    fun collapsedCount(p: Prompt?): Int? {
        if (p?.codexQuestion != true || !p.terminalReview) return null
        if (p.question == SINGLE) return 1
        return PLURAL.matchEntire(p.question)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** Never attach live controls to text remembered from an earlier screen. */
    fun preview(p: Prompt): Prompt {
        val lines = listOf(QLine(p.question)) + p.choices.filter { it.keys != SKIP_KEYS && it.keys != OTHER_KEYS }
            .map { QLine(it.label) } + QLine("Last seen question. Waiting for Codex to confirm it.")
        val parts = questionParts(lines)
        val heading = p.codexQueuePosition?.let { QBlock(QKind.HEADING, "Question $it") }
        return Prompt(p.question, emptyList(), terminalReview = true, codexQuestion = true,
            codexQueuePosition = p.codexQueuePosition,
            parts = if (heading == null) parts else parts.copy(blocks = listOf(heading) + parts.blocks))
    }

    private const val EMPTY_FIELD = "Type your answer"
    private const val TITLE = "• Queued follow-up inputs"
    private val COUNT = Regex("""^ {2}\? ([1-9]\d*) questions?(?: · .+)?$""")
    private val HINT = Regex("""^\s+shift\+← to answer$""")
    private val PICKER_FOOTER = Regex("""^\s+enter\s+submit\s+\^]\s+skip\s+shift\+→\s+(main\s+prompt|prev\s+question)(\s+shift\+←\s+next\s+question)?\s*$""")
    private val POSITION = Regex("""([1-9]\d*) of ([1-9]\d*)""")
    private val PICKER_OPTION = Regex("""^ {2}([› ]) ?(\d{1,2})\. (\S.*)$""")

    data class Picker(val question: String, val options: List<String>, val cursor: Int, val position: String?)

    /** The question block the entry points at: text and bullet options, from the "? " row above the queue. */
    private data class Block(val text: String, val options: List<String>, val top: Int, val bottom: Int)

    private fun norm(s: String) = s.trim().replace(Regex("""\s+"""), " ")

    private fun blockAbove(rows: List<String>, title: Int): Block? {
        val start = (title - 1 downTo 0).firstOrNull { rows[it].startsWith("? ") } ?: return null
        // A reply marks the end of the previous question, even if its options remain visible.
        if ((start + 1 until title).any { rows[it].startsWith("↪ Re: ") }) return null
        val text = mutableListOf(rows[start].removePrefix("? ").trim())
        var i = start + 1
        while (i < rows.size && rows[i].isNotBlank() && rows[i].startsWith("  ") && !rows[i].trimStart().startsWith("•")) {
            text += rows[i].trim(); i++
        }
        while (i < rows.size && rows[i].isBlank()) i++
        val options = mutableListOf<String>()
        while (i < rows.size && i < title) {
            val r = rows[i]
            when {
                r.startsWith("  • ") -> options += r.removePrefix("  • ").trim()
                r.startsWith("    ") && options.isNotEmpty() && r.isNotBlank() && !r.trimStart().startsWith("▸") ->
                    options[options.lastIndex] = options.last() + " " + r.trim()
                else -> break
            }
            i++
        }
        return Block(norm(text.joinToString(" ")), options, start, i - 1)
    }

    /** Offer choices for a complete question and terminal review for an incomplete one. */
    fun detect(plain: String): Prompt? {
        val rows = plain.lines().map { it.trimEnd() }
        val title = rows.indexOfLast { it == TITLE }
        if (title < 0) return null
        // A complete picker can use the same guarded answer path without opening it again.
        pickerAt(rows, title)?.let { p ->
            if (p.options.last() == OTHER_LABEL && p.options.none { it.isBlank() }) {
                val choices = p.options.dropLast(1).mapIndexed { i, label -> Choice(label, "${i + 1}", false) } +
                    Choice(OTHER_LABEL, OTHER_KEYS, false) + Choice(SKIP_LABEL, SKIP_KEYS, false)
                val parts = questionParts(listOf(QLine(p.question)))
                val heading = p.position?.let { QBlock(QKind.HEADING, "Question $it") }
                return Prompt(p.question, choices, selected = choices[p.cursor - 1].keys,
                    parts = if (heading == null) parts else parts.copy(blocks = listOf(heading) + parts.blocks),
                    codexQuestion = true, codexQueuePosition = p.position,
                    codexQueued = true, codexPickerOpen = true)
            }
            return Prompt(p.question, emptyList(), terminalReview = true, codexQuestion = true,
                parts = questionParts(listOf(QLine(p.question))).let { q ->
                    q.copy(blocks = q.blocks + p.options.mapIndexed { n, o -> QBlock(QKind.TEXT, "${n + 1}. $o") })
                })
        }
        // Keep a live picker visible when a clipped row prevents a safe answer.
        val footer = pickerFooter(rows, title)
        if (footer != null && rows.drop(footer.last + 1).all { it.isBlank() }) {
            val q = "Codex has a question open"
            return Prompt(q, emptyList(), terminalReview = true, codexQuestion = true,
                parts = questionParts(listOf(QLine(q), QLine("Open the terminal to read the full question."))))
        }
        val count = (title + 1 until rows.size).firstOrNull { rows[it].isNotBlank() } ?: return null
        val m = COUNT.matchEntire(rows[count]) ?: return null
        if (count + 1 >= rows.size || !HINT.matches(rows[count + 1])) return null
        val n = m.groupValues[1].toIntOrNull() ?: return null
        val block = blockAbove(rows, title)
        if (n != 1 || block == null || block.text.isBlank() || block.options.isEmpty() || block.options.any { it.isBlank() }) {
            val q = if (n == 1 && block != null && block.text.isNotBlank()) block.text
                else if (n == 1) SINGLE else "Codex has $n questions queued"
            return Prompt(q, emptyList(), terminalReview = true, codexQuestion = true,
                parts = questionParts(listOf(QLine(q), QLine(TERMINAL_NOTE))))
        }
        val choices = block.options.mapIndexed { i, o -> Choice(o, "${i + 1}", false) } +
            Choice(OTHER_LABEL, OTHER_KEYS, false) + Choice(SKIP_LABEL, SKIP_KEYS, false)
        return Prompt(block.text, choices, selected = "1", selectedAssumed = true, parts = questionParts(listOf(QLine(block.text))),
            codexQuestion = true, codexQueued = true)
    }

    // A narrow terminal can wrap the footer. Include each physical row in the write guard.
    private fun pickerFooter(rows: List<String>, title: Int): IntRange? {
        for (start in title + 1..rows.lastIndex) {
            if (!rows[start].trimStart().startsWith("enter")) continue
            var candidates = listOf(rows[start])
            var matched: Int? = null
            for (end in start..minOf(start + 3, rows.lastIndex)) {
                val row = rows[end]
                if (row.isBlank()) break
                // A hard wrap can split a word or consume the space at the right edge.
                if (end > start) candidates = candidates.flatMap { listOf(it + row, it + " " + row) }
                // The first row alone may look complete when the next-question hint wraps.
                if (candidates.any(PICKER_FOOTER::matches)) matched = end
            }
            if (matched != null) return start..matched
        }
        return null
    }

    private fun pickerAt(rows: List<String>, title: Int): Picker? {
        val footer = pickerFooter(rows, title) ?: return null
        val body = rows.subList(title + 1, footer.first)
        val firstOpt = body.indexOfFirst { PICKER_OPTION.matches(it) }
        val field = body.indexOfLast { it.isNotBlank() }
        val writeOnly = firstOpt < 0 && field > 1 && body[field] == "  $EMPTY_FIELD" && body[field - 1].isBlank()
        if (firstOpt < 0 && !writeOnly) return null
        val lines = body.take(if (writeOnly) field else firstOpt).filter { it.isNotBlank() }
        val position = POSITION.matchEntire(lines.firstOrNull()?.trim() ?: return null)
        val hints = rows.slice(footer).joinToString("").filterNot(Char::isWhitespace)
        val index = (position?.groupValues?.get(1) ?: "1").toIntOrNull() ?: return null
        val total = (position?.groupValues?.get(2) ?: "1").toIntOrNull() ?: return null
        if (index > total || ("prevquestion" in hints) != (index > 1) ||
            ("nextquestion" in hints) != (index < total)) return null
        val question = norm(lines.drop(if (position == null) 0 else 1).joinToString(" "))
        if (question.isBlank()) return null
        if (writeOnly) {
            if (lines.any { !it.startsWith("  ") || it.trim() == EMPTY_FIELD }) return null
            return Picker(question, listOf(OTHER_LABEL), 1, position?.value)
        }
        val options = mutableListOf<String>()
        var cursor = 0
        for (r in body.drop(firstOpt)) {
            if (r.isBlank()) continue
            val m = PICKER_OPTION.matchEntire(r)
            if (m != null) {
                if (m.groupValues[2].toInt() != options.size + 1) return null
                if (m.groupValues[1] == "›") { if (cursor != 0) return null; cursor = options.size + 1 }
                options += m.groupValues[3].trim()
            } else if (r.startsWith("       ") && options.isNotEmpty()) {
                options[options.lastIndex] = options.last() + " " + r.trim()
            } else return null
        }
        if (cursor == 0 || options.size < 2) return null
        return Picker(question, options, cursor, position?.value)
    }

    /** The open picker in [plain] (the live screen), or null when it is not showing whole. */
    fun picker(plain: String): Picker? {
        val rows = plain.lines().map { it.trimEnd() }
        val title = rows.indexOfLast { it == TITLE }
        return if (title < 0) null else pickerAt(rows, title)
    }

    // A collapsed picker can lose its position without advancing to a new question.
    // A collapsed question can open while a reply is being composed. Only the live picker
    // supplies the cursor and send guard. Keep queue position, wording and all choices exact.
    fun answerFits(shown: Prompt, live: Prompt): Boolean {
        if (!shown.codexQueued || !live.codexQueued) return false
        val expected = if (!shown.codexPickerOpen && live.codexPickerOpen && shown.codexQueuePosition == null)
            shown.copy(codexPickerOpen = true, selectedAssumed = false)
        else shown
        return cardAnswerStillFits(expected, live)
    }

    fun questionChanged(shown: Prompt, next: Prompt?): Boolean =
        next != null && (next.question.trim() != shown.question.trim() ||
            shown.codexQueuePosition != null && next.codexQueuePosition != null &&
            next.codexQueuePosition != shown.codexQueuePosition)

    /**
     * Whether [p] is the question [shown] pointed at: the same text, and the options it listed first (in order),
     * then Other when Codex offers it. Anything else means the screen is another question: nothing more is sent.
     */
    fun matches(shown: Prompt, p: Picker): Boolean {
        val options = shown.choices.filter { it.keys != SKIP_KEYS && it.keys != OTHER_KEYS }.map { it.label }
        return shown.codexQueuePosition == p.position && norm(shown.question) == norm(p.question) &&
            (p.options == options + OTHER_LABEL || (!shown.codexPickerOpen && p.options == options))
    }

    private fun viewportRows(raw: String): List<String> =
        cardRows(raw).map { stripAnsi(stripUntrustedAnsi(it)).trimEnd() }

    /** Keep the transcript question and options in the guard; the working and queue rows are below them. */
    fun queuedRegion(raw: String): CardRegion? {
        val rows = viewportRows(raw)
        val title = rows.indexOfLast { it == TITLE }
        if (title < 0) return null
        val block = blockAbove(rows, title)?.takeIf { it.options.isNotEmpty() } ?: return null
        return CardRegion(rows.lastIndex - block.bottom, block.bottom - block.top + 1)
    }

    /**
     * 2.2.17 (the user: "Please fix herdrdroid so it renders those hidden questions"): the three-row
     * indicator when it is whole, no picker is open, and the question block above cannot be read
     * whole. That is the one screen where a single `shift+left` may reveal the picker. The guard is
     * these three rows only: the live working clock above them can tick without changing this digest,
     * and a whole block or the 2.2.8 edit-queue form is never this case.
     * 2.2.20 (the user: plural queues are unreachable on the phone): any real count reveals the current
     * picker, one question at a time; malformed screens (no count, no hint, open picker) stay silent.
     */
    fun revealRegion(raw: String): CardRegion? {
        val rows = viewportRows(raw)
        val title = rows.indexOfLast { it == TITLE }
        if (title < 0) return null
        val count = (title + 1 until rows.size).firstOrNull { rows[it].isNotBlank() } ?: return null
        val m = COUNT.matchEntire(rows[count]) ?: return null
        if (count + 1 >= rows.size || !HINT.matches(rows[count + 1])) return null
        val size = m.groupValues[1].toIntOrNull() ?: return null
        if (size < 1) return null
        if (pickerAt(rows, title) != null) return null
        val block = blockAbove(rows, title)
        // A visible block identifies a single question only. A plural queue needs the live picker.
        if (size == 1 && block != null && block.text.isNotBlank() && block.options.isNotEmpty() &&
            block.options.none { it.isBlank() }) return null
        return CardRegion(rows.lastIndex - (count + 1), count + 2 - title)
    }

    internal data class RevealFingerprint(val content: Int, val count: Int)

    /** Keep the queue length separate from the visible question and choices. Ignore the live age. */
    internal fun revealFingerprint(raw: String): RevealFingerprint {
        val rows = viewportRows(raw)
        // The last queue on the screen is the one this indicator points at.
        val count = rows.indexOfLast { COUNT.matches(it) }
        val above = if (count < 0) rows else rows.subList(0, count)
        val last = above.indexOfLast { it.startsWith("  • ") }
        val length = rows.getOrNull(count)?.let { COUNT.matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull() ?: 0
        if (last < 0) return RevealFingerprint(TITLE.hashCode(), length)
        var start = last
        while (start - 1 >= 0) {
            val r = above[start - 1]
            if (r.startsWith("  • ") || (r.startsWith("    ") && r.isNotBlank() && !r.trimStart().startsWith("▸"))) start--
            else break
        }
        var end = last
        while (end + 1 < above.size && above[end + 1].startsWith("    ") && above[end + 1].isNotBlank() &&
            !above[end + 1].trimStart().startsWith("▸")) end++
        var q = start - 1
        while (q >= 0 && above[q].isBlank()) q--
        val tail = q
        while (q >= 0) {
            val row = above[q]
            if (!row.startsWith("  ") || row.isBlank() || row.startsWith("  • ") || row.startsWith("    ")) break
            q--
        }
        // A clipped paragraph needs a blank boundary. At the viewport edge, indented tool
        // output is indistinguishable from a continuation, so an unbounded run hashes nothing.
        // Within a bounded run whose bottom row ends in '?' (a question), a row above it that
        // ends in '?' is a complete sentence (transcript noise), not a continuation, so the
        // block stops below it. A bounded run whose bottom row does not end in '?' is tool
        // noise, and the whole run above the blank hashes.
        val bounded = q >= 0 && (above[q].isBlank() || above[q].startsWith("? "))
        val questionEnding = bounded && tail > q && above[tail].last() in "?？؟"
        val first = when {
            q >= 0 && above[q].startsWith("? ") -> q
            questionEnding -> {
                var f = tail
                while (f - 1 > q && above[f - 1].last() !in "?？؟") f--
                f
            }
            bounded && tail > q -> q + 1
            else -> tail + 1
        }
        val question = above.subList(first, tail + 1).map { it.removePrefix("? ").trim() }
        val specific = question + above.subList(start, end + 1).map { it.trim() }
        return RevealFingerprint(specific.joinToString("\n").hashCode(), length)
    }

    /** The picker has its own static title-to-footer region, below the live working clock. */
    fun pickerRegion(raw: String, echo: String? = null): CardRegion? {
        val rows = viewportRows(raw)
        val title = rows.indexOfLast { it == TITLE }
        if (title < 0) return null
        val range = pickerFooter(rows, title) ?: return null
        if (pickerAt(rows, title) == null) {
            if (echo.isNullOrBlank()) return null
            val field = (range.first - 1 downTo title + 1).firstOrNull { rows[it].isNotBlank() } ?: return null
            if (rows[field] != "  $echo") return null
            val blank = rows.toMutableList().apply { this[field] = "  $EMPTY_FIELD" }
            if (pickerAt(blank, title)?.options?.size != 1) return null
        }
        val footer = range.last
        return CardRegion(rows.lastIndex - footer, footer - title + 1)
    }

    /** A fresh read of [pane]'s screen (text, and its check), or null when the pane or its occupant changed or is scrolled. */
    internal suspend fun look(h: Herdr, id: String, connection: Any, echo: String? = null, same: (Pane) -> Boolean): Pair<String, CardGuard>? {
        val (now, occ) = h.cardPaneGuarded(id, connection) ?: return null
        if (occ == null || !same(now) || now.scrollOffset != 0) return null
        val raw = h.readStyledViewport(id, connection).takeUnless { it.isBlank() } ?: return null
        val plain = sanitizeLivePaneText(stripUntrustedAnsi(raw))
        val region = pickerRegion(raw, echo) ?: return null
        val screen = cardGuardScreen(raw, region, now.agent) ?: return null
        return stripAnsi(plain) to CardGuard(occ, screen)
    }

    /** What the answer needs from the pane: keys sent under a screen check, and a fresh read (screen text and its check). */
    class Io(val send: suspend (CardInput, CardGuard) -> Unit, val look: suspend () -> Pair<String, CardGuard>?,
        /** 2.3.24: the wait before a retry, routed to the view model's [com.billmongan.herdrdroid.AppViewModel.submitReceiptPause]. */
        val pause: suspend (Long) -> Unit = {})

    fun io(send: suspend (CardInput, CardGuard) -> Unit, look: suspend () -> Pair<String, CardGuard>?,
        pause: suspend (Long) -> Unit = {}) = Io(send, look, pause)

    /**
     * The answer sequence, each step under the check of the read before it; the refusal text when it stopped
     * (the picker may then still be open in the terminal), null when Enter went:
     *  1. Open a collapsed picker with Shift+Left. Verify the same question and options as [fresh].
     *  2. down or up from the cursor's row to the chosen row; a fresh read must show the cursor on it;
     *  3. Enter; for Other the typed [text] first, a fresh read showing it on the Other row, then Enter; Skip is ctrl+].
     */
    suspend fun answer(fresh: Prompt, choice: Choice, text: String?, first: CardGuard, io: Io): String? {
        if (!fresh.codexPickerOpen) {
            io.send(CardInput.Keys(listOf("shift+left")), first)
            // 2.3.24: no fixed wait before the first look; [look] reads at once.
        }
        suspend fun look(accept: (Picker) -> Boolean): Pair<Picker, CardGuard>? {
            // 2.2.32: a slow redraw is read again before anything is refused; nothing is sent meanwhile.
            repeat(LOOKS) { n ->
                if (n > 0) io.pause(lookBackoff(n))
                io.look()?.let { (plain, g) -> picker(plain)?.takeIf(accept)?.let { return it to g } }
            }
            return null
        }
        var (pk, g) = look { matches(fresh, it) } ?: return STALE
        if (choice.keys == SKIP_KEYS) { io.send(CardInput.Keys(listOf("ctrl+]")), g); return null }
        val row = if (choice.keys == OTHER_KEYS) {
            if (pk.options.size != fresh.choices.size - 1 || pk.options.last() != OTHER_LABEL) return STALE
            pk.options.size
        } else choice.keys.toIntOrNull()?.takeIf { it in 1..pk.options.size } ?: return STALE
        val steps = row - pk.cursor
        if (steps != 0) {
            io.send(CardInput.Keys(List(kotlin.math.abs(steps)) { if (steps > 0) "down" else "up" }), g)
            look { matches(fresh, it) && it.cursor == row }?.let { pk = it.first; g = it.second } ?: return STALE
        }
        if (text != null && pk.options.size == 1) {
            if (text == EMPTY_FIELD || text != text.trim()) return USAGE
            io.send(CardInput.Text(text, enter = false), g)
            repeat(LOOKS) { n ->
                io.pause(lookBackoff(n))
                val (plain, guard) = io.look() ?: return@repeat
                val rows = plain.lines().map { it.trimEnd() }.toMutableList()
                val title = rows.indexOfLast { it == TITLE }
                if (title < 0) return@repeat
                val footer = pickerFooter(rows, title) ?: return@repeat
                val field = (footer.first - 1 downTo title + 1).firstOrNull { rows[it].isNotBlank() } ?: return@repeat
                if (rows[field] != "  $text") return@repeat
                rows[field] = "  $EMPTY_FIELD"
                if (pickerAt(rows, title) != pk) return@repeat
                io.send(CardInput.Keys(listOf("enter")), guard)
                return null
            }
            return TYPED
        }
        if (text != null) {
            io.send(CardInput.Text(text, enter = false), g)
            val before = pk
            g = look { it.position == before.position && it.cursor == row && it.options.size == before.options.size &&
                it.options.dropLast(1) == before.options.dropLast(1) && norm(it.question) == norm(before.question) &&
                norm(it.options.last()) == norm(text) }?.second ?: return TYPED
        }
        io.send(CardInput.Keys(listOf("enter")), g)
        return null
    }
}

private val CODEX_NOTES_FOOTER = Regex("""tab or esc to clear notes""", RegexOption.IGNORE_CASE)
private val CODEX_NOTES_HEAD = Regex("""^Question\s+\d+/\d+\b""")
private val CODEX_NOTES_OPTION = Regex("""^[› ]?\s*\d{1,2}\.\s+\S""")

/**
 * Verifies that after pressing Tab on a Codex request_user_input question, the live viewport still
 * shows the same question with its notes box open ("› Add notes" above "tab or esc to clear notes"),
 * so typed text never lands in a closed, replaced, or un-opened modal.
 */
internal fun codexNotesOpenFor(raw: String, shown: Prompt): Boolean {
    val plain = stripAnsi(stripUntrustedAnsi(raw))
    val rows = plain.lines().takeLast(80).map { it.trimEnd() }
    val head = rows.indexOfLast { CODEX_NOTES_HEAD.containsMatchIn(it.trim()) }
    if (head < 0) return false
    val footer = (head + 1..rows.lastIndex).lastOrNull { CODEX_NOTES_FOOTER.containsMatchIn(rows[it]) } ?: return false
    val firstOpt = (head + 1 until footer).firstOrNull { CODEX_NOTES_OPTION.containsMatchIn(rows[it].trim()) } ?: return false
    val q = rows.subList(head + 1, firstOpt).map { it.trim() }
        .takeWhile { it.isNotBlank() && !CODEX_NOTES_OPTION.containsMatchIn(it) }
        .joinToString(" ").replace(Regex("""\s+"""), " ").trim()
    val want = shown.question.trim().replace(Regex("""\s+"""), " ")
    if (q.isBlank() || q != want) return false
    val lastNonBlank = rows.subList(firstOpt, footer).map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return false
    return lastNonBlank == "› Add notes" || lastNonBlank.startsWith("› Add notes ")
}
