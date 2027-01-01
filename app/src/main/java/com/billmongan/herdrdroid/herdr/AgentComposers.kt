package com.billmongan.herdrdroid.herdr

/**
 * 2.2.2 (the user, 2026-11-22: "make sure that I can switch sessions for any agent that supports it"): the
 * input boxes of agents that draw no prompt glyph, found by their shape from live captures, so a menu
 * write (and a normal send) can see that nothing is typed there. Each reader returns "" only for a box
 * it positively finds empty, the text when it finds the box with text in it, and null when the bottom
 * of the screen isn't that box (a list, a dialog, a layout it doesn't know), which counts as not empty.
 */
internal object AgentComposers {
    /**
     * What is typed in [agent]'s box, "" when it is empty, or null when this reader doesn't know the agent or can't find the box.
     * [display] (2.2.13, Codex review: a theme may draw typed text in a suggestion's exact colour): true only for what the
     * chat SHOWS, where Oh My Pi's muted suggestion is left out; every send, hold and clear decision reads with the default
     * false, where all visible text is the draft, because style alone can't prove a box empty and herdr 0.9.5 gives no
     * cursor position (the cursor at the start of the input would be the second proof).
     */
    fun line(screen: String, agent: String?, display: Boolean = false): String? = when (agent?.lowercase()) {
        "pi" -> pi(screen)
        "omp" -> omp(screen, display)
        "copilot" -> copilot(screen)
        else -> null
    }

    /** The agents this reader owns: for them a layout it doesn't know is no input line at all (2.2.2, from review). */
    fun handles(agent: String?): Boolean = agent?.lowercase() in setOf("pi", "omp", "copilot")

    /**
     * The key that empties a box holding only typed spaces, which a screen read can't tell from an
     * empty one (no cursor cell is drawn): Oh My Pi 19.0.1's "tui.editor.deleteToLineStart" (ctrl+u,
     * "Delete to line start") and Copilot 1.0.114's ctrl+u ("delete from cursor to beginning of line").
     * pi draws its cursor, so a blank pi box is judged by it instead.
     */
    /** What [inputLineOf] reads in a blank Oh My Pi or Copilot box for a normal send: maybe typed spaces, so not empty. */
    const val UNSURE_BLANK = " "

    fun clearKey(agent: String?): String? = when (agent?.lowercase()) { "omp", "copilot" -> "ctrl+u"; else -> null }

    private fun rawRows(screen: String): List<String> =
        screen.lines().map { it.replace("\r", "").trimEnd() }.dropLastWhile { stripAnsi(it).isBlank() }.takeLast(40)

    private fun rows(screen: String): List<String> = rawRows(screen).map { stripAnsi(it).trimEnd() }

    private val PLAIN_RULE = Regex("""^[─━]{20,}$""")

    /**
     * pi's top border: a plain rule, or one carrying a status, "── ⠴ Working ───…" while a turn runs (2.2.17
     * hd2217-draft-false-alarm) and "── ⠧ Compacting context... ───…", "Retrying …" or "Summarizing branch …" (2.2.19
     * hd2219-pi-phantom-draft). The nearest such row over the bottom rule is the box's top, so an older rule higher
     * up is never taken for it.
     */
    private val PI_BORDER = Regex("""^[─━]{2,}.*[─━]$""")

    /** pi's "↑ 3 more" or "↓ 3 more" in a border: the box holds rows the screen doesn't show. */
    private val PI_HIDDEN_ROWS = Regex("""[↑↓] \d+ more\b""")
    private val PI_HIDDEN_BORDER = Regex("""^[─━]{2,} [↑↓] \d+ more [─━]{2,}$""")

    /** A row whose first cell is drawn in reverse video (SGR 7) after any resets: pi's cursor at column 0. */
    private val CURSOR_AT_START = Regex("""^(?:\u001B\[0?m)*\u001B\[7m """)

    /**
     * pi 1.6.0: its editor sits between two full-width rules, with its folder and its token line under
     * the bottom rule. Only the last rule pair on screen with at most four rows under it counts; an
     * autocomplete list under it doesn't. The empty editor is one row whose first cell is pi's cursor
     * (reverse video): typed spaces put the cursor after them, and a plain read can't show the cursor,
     * so a blank row is empty only on a styled read with the cursor at column 0.
     */
    internal fun pi(screen: String): String? {
        val raw = rawRows(screen)
        val r = raw.map { stripAnsi(it).trimEnd() }
        val bottom = r.indices.lastOrNull { PLAIN_RULE.matches(r[it]) } ?: return null
        val under = r.drop(bottom + 1)
        if (under.count { it.isNotBlank() } !in 1..4 ||
            under.any { PLAIN_RULE.matches(it.trim()) || completionRow(it) }) return null
        val top = (bottom - 1 downTo maxOf(0, bottom - 31)).firstOrNull { PI_BORDER.matches(r[it]) } ?: return null
        if (kotlin.math.abs(r[top].length - r[bottom].length) > 2 || bottom - top < 2 || PI_HIDDEN_ROWS.containsMatchIn(r[top])) return null
        val text = r.subList(top + 1, bottom).joinToString("\n") { it.trim() }.trim()
        if (text.isNotEmpty()) return text
        if (bottom - top != 2) return null
        return if (CURSOR_AT_START.containsMatchIn(raw[top + 1])) "" else null
    }

    /**
     * 2.2.19 (hd2219-pi-tall-draft): what shows of a pi draft taller than its box, with pi's own "↑ 16 more" and
     * "↓ 16 more" as its first and last row. Null when the box shows its whole text ([pi]) or isn't found.
     */
    internal fun piPart(screen: String): String? {
        val r = rows(screen)
        val bottom = r.indices.lastOrNull { PLAIN_RULE.matches(r[it]) || PI_HIDDEN_BORDER.matches(r[it]) } ?: return null
        val under = r.drop(bottom + 1)
        if (under.count { it.isNotBlank() } !in 1..4 || under.any(::completionRow)) return null
        val top = (bottom - 1 downTo maxOf(0, bottom - 31)).firstOrNull { PI_BORDER.matches(r[it]) } ?: return null
        if (kotlin.math.abs(r[top].length - r[bottom].length) > 2 || bottom - top < 2) return null
        val above = PI_HIDDEN_ROWS.find(r[top])?.value
        val below = PI_HIDDEN_ROWS.find(r[bottom])?.value
        if (above == null && below == null) return null
        return (listOfNotNull(above) + r.subList(top + 1, bottom).map { it.trim() } + listOfNotNull(below)).joinToString("\n")
    }

    private val COPILOT_TOP = Regex("""^╻▄{20,}$""")
    private val COPILOT_BOTTOM = Regex("""^╹▀{20,}$""")

    /**
     * GitHub Copilot CLI: its input box is a half-block frame, "╻▄▄▄" over "┃" rows over "╹▀▀▀", with
     * one status row ("← open sidebar · Interactive · Manual Approval · …") under it. Empty when every
     * row inside is blank after the "┃".
     */
    internal fun copilot(screen: String): String? {
        val r = rows(screen)
        val bottom = r.indices.lastOrNull { COPILOT_BOTTOM.matches(r[it].trim()) } ?: return copilotRuled(r)
        val under = r.drop(bottom + 1)
        if (under.count { it.isNotBlank() } !in 1..3 || under.any(::completionRow)) return null
        val top = (bottom - 1 downTo maxOf(0, bottom - 31)).firstOrNull { COPILOT_TOP.matches(r[it].trim()) } ?: return null
        val inside = r.subList(top + 1, bottom)
        if (inside.isEmpty() || inside.any { !it.trimStart().startsWith("┃") }) return null
        return inside.joinToString("\n") { it.trimStart().removePrefix("┃").trim() }.trim()
    }

    /**
     * The Copilot CLI layout captured on 2026-11-30: a "❯" row between two full-width rules, with the one
     * status row ("⇠ open sidebar · Interactive · ...") under the bottom rule and the folder row above the top
     * one. The text after the "❯" (and any rows under it) is the draft; "" when none. Anything else is no box.
     */
    private fun copilotRuled(r: List<String>): String? {
        val status = r.indices.lastOrNull { r[it].contains("open sidebar") } ?: return null
        if (r.drop(status + 1).any { it.isNotBlank() } || status < 3) return null
        val bottom = status - 1
        if (!PLAIN_RULE.matches(r[bottom].trim())) return null
        val top = (bottom - 2 downTo maxOf(0, bottom - 31)).firstOrNull { PLAIN_RULE.matches(r[it].trim()) } ?: return null
        val inside = r.subList(top + 1, bottom)
        if (inside.isEmpty() || !inside.first().trimStart().startsWith("❯")) return null
        return (listOf(inside.first().trimStart().removePrefix("❯")) + inside.drop(1)).joinToString("\n") { it.trim() }.trim()
    }

    /** Oh My Pi's hints right-aligned in an empty box (its "learned" tips): "shift+tab to change thinking effort", "← to see 2 running agents". */
    private val COMPLETION_ROW = Regex("""^\s*(?:[›❯→>](?:\s|$)|[/@]\S+(?:\s{2,}|$))""")

    private fun completionRow(row: String): Boolean = COMPLETION_ROW.containsMatchIn(row)

    private val OMP_HINT = Regex("""^\s{2,}(?:\S+ to change thinking effort|\S+ to see \d+ running agents?)$""")

    // Write checks only recognize the previously observed lower-than context meter family.
    private val OMP_LEGACY_METER = Regex("""(🫨 Shake ❄ <\d+k)(?:\s+\1)*""")

    // Java 17 and older Android releases predate some symbols in the extended pictographs block.
    private const val OMP_ICON = """[\p{So}\x{1FA70}-\x{1FAFF}]\uFE0F?"""

    // The footer pairs an icon and short action label with a second icon and a numeric context meter.
    // 2.2.32: a busy pane can draw it more than once on the row; only the very same hint repeated counts.
    private val OMP_STATUS = Regex(
        """($OMP_ICON\s+\p{L}+(?:\s+\p{L}+){0,2}\s+$OMP_ICON\s*[<>≤≥~]?\s*\d+(?:,\d{3})*(?:\.\d+)?\s*[kKmM%])(?:\s+\1)*"""
    )

    /**
     * Oh My Pi 19.0.1's "band" composer: its status row (" π > ⬢ model > 📁 dir ▶───…") right above a
     * prompt row that starts "╰─ ", the text after the gutter, more rows indented under it, and nothing
     * under that. Empty when nothing follows the gutter but, on a plain read, one of its own hints far
     * to the right; on a styled read the hint is judged by its faint or italic style.
     */
    internal fun omp(screen: String, display: Boolean = false): String? {
        val raw = screen.lines().map { it.replace("\r", "") }
        val r = raw.map { stripAnsi(it).trimEnd() }
        val last = r.indexOfLast { it.isNotBlank() }
        val prompt = ompPromptRow(r) ?: return null
        // The model glyph before the name is "⬢" at rest and another symbol while a turn or a suggestion shows ("◒").
        if (prompt < 1 || !r[prompt - 1].contains(" > ") || !(r[prompt - 1].contains("⬢") || r[prompt - 1].contains("▶─"))) return null
        val more = r.subList(prompt + 1, last + 1)
        if (more.any { it.isNotBlank() && !it.startsWith("   ") }) return null
        val first = r[prompt].removePrefix("╰─")
        // A completion list can use the same indentation as editor continuations. Unknown
        // ownership of those rows leaves the composer unavailable to Send and Clear.
        if (more.any(::completionRow)) return null
        if (more.isEmpty()) {
            val status = OMP_STATUS.matches(first.trim())
            // Only display reads may infer a new status from shape alone. Never widen write permissions.
            if (display && status) return ""
            val knownHint = status && OMP_LEGACY_METER.matches(first.trim())
            if (knownHint || OMP_HINT.matches(first)) {
                if (!raw[prompt].contains('\u001B') || hintStyled(raw[prompt], knownHint)) return ""
            }
        }
        return draftText(raw.subList(prompt, last + 1), listOf(first) + more, display)
    }

    /** The row with Oh My Pi's "╰─" gutter among the last rows of [r], or null. */
    private fun ompPromptRow(r: List<String>): Int? {
        val last = r.indexOfLast { it.isNotBlank() }
        return if (last < 0) null else (last downTo maxOf(0, last - 30)).firstOrNull { r[it].startsWith("╰─") }
    }

    /**
     * 2.3.0: the text in Oh My Pi's box when all of it is drawn as its suggestion, else null. Only a reason to probe
     * the box ([Herdr.withoutProvenSuggestion]), never proof by itself that nothing is typed.
     */
    fun maybeSuggestion(screen: String, agent: String?): String? {
        if (!agent.equals("omp", true) || omp(screen, display = true) != "") return null
        return omp(screen)?.takeIf { it.isNotBlank() && !OMP_STATUS.matches(it) }
    }

    /** [screen] with Oh My Pi's box emptied, for the guards of a send whose probe proved the text a suggestion. */
    fun withoutSuggestion(screen: String): String {
        val rows = screen.lines()
        val prompt = ompPromptRow(rows.map { stripAnsi(it.replace("\r", "")).trimEnd() }) ?: return screen
        return (rows.take(prompt) + "╰─").joinToString("\n")
    }

    /** Oh My Pi's suggestion colour, 38;2;141;148;163 (typed text there is 229,229,231), as seen on its real panes. */
    private const val OMP_SUGGESTION_RGB = (141 shl 16) or (148 shl 8) or 163

    /** Oh My Pi's accent colour, 38;2;0;180;255, which its empty-box status hint is drawn in. */
    private const val OMP_ACCENT_RGB = (0 shl 16) or (180 shl 8) or 255

    /**
     * 2.2.13 (the user, 2026-11-30: omp's "what are the 3 gaps and which can we fix without the radio?" is its own
     * prompt suggestion, drawn after the gutter in the muted blue-grey [OMP_SUGGESTION_RGB]): on a styled read
     * the draft is the text after the gutter, minus a suggestion. A character is suggestion-styled only when it
     * is faint (SGR 2) or in exactly that colour; no other grey is. The suggestion is either the whole content
     * (every visible character suggestion-styled, across the first row and its continuation rows) or the
     * TRAILING run after the typed text (omp's ghost completion). Suggestion-styled text before or between
     * normal text is typing and stays, and so does any other colour, however grey. A plain read, or a row whose
     * styles do not reproduce its plain text, keeps its text as it is.
     *
     * Only with [display] (what the chat shows). Without it, every visible character is the draft: the suggestion
     * colour can't be told from a theme's typed text (Codex's REREVIEW2213OS), the cursor isn't readable, and so a box
     * showing a suggestion is held (a send never types over it, Clear never targets it) unless a probe right before the
     * send proves that nothing is typed ([Herdr.withoutProvenSuggestion], 2.3.0).
     */
    private fun draftText(raw: List<String>, plain: List<String>, display: Boolean): String {
        class Cell(val ch: Char, val muted: Boolean, val accent: Boolean)
        val rows = plain.indices.map { i ->
            val gutter = if (i == 0) 2 else 0
            val chars = if (raw[i].contains('\u001B')) styledChars(raw[i]) else null
            val text = chars?.joinToString("") { it.ch.toString() }
            if (chars != null && text!!.trimEnd() == (if (i == 0) "╰─" else "") + plain[i])
                chars.drop(gutter).map {
                    Cell(it.ch, display && (it.faint || it.rgb == OMP_SUGGESTION_RGB), it.rgb == OMP_ACCENT_RGB)
                }
            else plain[i].map { Cell(it, false, false) }
        }
        // 2.3.24 (hd-kiro-draft-copy-0101): omp 19.6.1's idle box draws its shake/context meter ("🫨 Shake ❄
        // <64k") in its accent colour and its suggestion after it in the suggestion colour. The meter is omp's own
        // hint, not typing, so a display read leaves it out and the suggestion after it can then be taken whole.
        // A plain read cannot see the colour, so it keeps the meter (the send gate and Clear still hold, and a
        // probe right before a send proves the suggestion, as for a box that shows one alone).
        val shown: List<List<Cell>> = if (display && rows.isNotEmpty()) {
            val first = rows[0]
            var from = 0
            while (from < first.size && first[from].ch.isWhitespace()) from++
            var at = from
            while (at < first.size && first[at].accent) at++
            if (at > from && OMP_STATUS.matches(first.subList(from, at).joinToString("") { it.ch.toString() }.trim()))
                listOf(first.take(from) + first.subList(at, first.size).dropWhile { it.ch == ' ' }) + rows.drop(1)
            else rows
        } else rows
        // The last visible character that is not suggestion-styled ends the typed part.
        var endRow = -1; var endCol = -1
        shown.forEachIndexed { r, cells -> cells.forEachIndexed { c, cell -> if (!cell.ch.isWhitespace() && !cell.muted) { endRow = r; endCol = c } } }
        return shown.mapIndexed { r, cells ->
            when {
                r < endRow -> cells.joinToString("") { it.ch.toString() }
                r == endRow -> cells.take(endCol + 1).joinToString("") { it.ch.toString() }
                else -> ""
            }.trim()
        }.joinToString("\n").trim()
    }

    /** The hint's label is faint or italic; the key before it can use another style. */
    private fun hintStyled(row: String, status: Boolean): Boolean {
        val chars = styledChars(row)
        val plain = chars.joinToString("") { it.ch.toString() }
        if (status) {
            // The shake/context hint is drawn in omp's accent colour, not faint or italic like its other hints.
            val label = chars.drop(2).filterNot { it.ch.isWhitespace() }
            return label.isNotEmpty() && label.all { it.rgb == OMP_ACCENT_RGB }
        }
        val labelStart = plain.indexOf(" to ") + 1
        val label = chars.drop(labelStart).filterNot { it.ch.isWhitespace() }
        return label.isNotEmpty() && label.all { it.faint || it.italic }
    }
}
