package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (the user, 2026-12-05: "Make sure hermes pane questions and approvals render right both regular and telegram in
 * 2.2.15 they don't now"). The herdr "Hermes Telegram" pane (hermes_telegram.py) prints each pending prompt as a
 * block and answers it only by a typed command at its own input line:
 *
 *     == approval #3 ==
 *     command (redacted by Hermes, shown in full):
 *       | rm -rf build/ && make
 *     reason: pushes to a remote
 *     choices: once, session, always, deny   (/approve 3 CHOICE, /deny 3)
 *
 *     == question #2 ==
 *     Which branch?
 *       #1 main
 *       #2 dev
 *     (/answer @2 TEXT or #K, /skip @2)
 *
 * The newest unanswered block stays open across ordinary output. A legacy receipt without a number
 * retires every earlier block. Each button types that block's own command, naming the block's number
 * ("/approve 3 once", "/deny 3", "/answer @2 #1", "/skip @2"), then Enter, through the same screen check as every
 * card. The pane never gives a settled number to another prompt, so a late tap can only reach the prompt it names.
 * "session" and "always" ask for a typed confirmation in the pane, and a block the pane marks as Telegram-only or
 * as not answerable from the pane offers no buttons.
 */
internal object HermesTelegramPrompt {
    private val HEADER = Regex("""^(?:([^>]{0,20})> )?== (approval|question) #(\d+) ==$""")
    /** Spaces the screen read may have trimmed at a hard wrap before a row that opens like a reason or command row. */
    private const val WRAP_SLACK = 3
    private val COMMAND = Regex("""^ {2}\| ?(.*)$""")
    private val CHOICE = Regex("""^ {2}#(\d{1,3}) (.*)$""")
    private val ALTERED = "   (altered for display: type your answer, or use Telegram)"
    private val APPROVAL_END = Regex("""^choices: ([a-z, ]+?) {3}\(/approve (\d+) CHOICE, /deny (\d+)\)$""")
    private val ANSWER_END = Regex("""^\(/answer @(\d+) TEXT or #K, /skip @(\d+)\)$""")
    private const val MULTI = "(several choices allowed: #1,#3 picks more than one)"
    private val PROMPT_ROW = Regex("""^[^>]{0,20}>$""")
    private val BOT_HEADERS = setOf("user>", "hermes>")
    private const val WHOLE = "command (redacted by Hermes, shown in full):"

    /** Empty input prompt row (never a bare "user>" or "hermes>" message header). */
    private fun isInputPromptRow(row: String): Boolean =
        PROMPT_ROW.matches(row) && !isBotHeader(row)

    /** Message headers cannot introduce an actionable prompt. */
    private fun isBotHeader(row: String): Boolean = row.trimEnd() in BOT_HEADERS

    /** Known notes withhold answers. An unknown note ends note collection and leaves the card open.
     * Only a matching receipt or an older unnumbered receipt settles the request. */
    private fun isLivePromptNote(note: String): Boolean {
        val s = squash(note).lowercase()
        return "onlybeansweredintelegram" in s ||
            "noexecutiongeneration" in s ||
            "realterminal" in s ||
            "herdr-bridge" in s ||
            "readandreplyonly" in s
    }

    /** The two `_gate` reasons, printed without parentheses when a typed answer is refused before it is sent. */
    private const val GATE_REAL_TERMINAL = "approve and answer need a real terminal on stdin and stdout; refused"
    private const val GATE_NO_PLUGIN =
        "the herdr-bridge Hermes plugin is not installed and enabled on this gateway; this pane is read and reply only"

    /**
     * Cheap review of 130dd9b55eb1: the plugin's unparenthesised live rows. A refused `/approve`, `/deny` or
     * `/answer` prints the no-generation row for the block's own number, and a refused action prints a `_gate`
     * reason; the prompt itself is still pending, so the card must stay (the block is read-only, with no buttons).
     */
    private fun isLiveRefusal(row: String, number: String): Boolean = when (row) {
        "approval #$number carries no execution generation; answer it in Telegram",
        "question #$number carries no execution generation; answer it in Telegram",
        GATE_REAL_TERMINAL,
        GATE_NO_PLUGIN -> true
        else -> false
    }

    /**
     * The row the plugin prints after the last row of a shown-in-full command (plain ASCII). It starts with neither the
     * command mark nor "reason:", so no command row can be it, and it names the prompt's number.
     */
    private fun endMarker(n: String) = "-- end of command #$n --"

    /** The first row of the several-choices note, however the pane wrapped it. */
    private fun isMultiStart(r: String) = r.startsWith("(") && squash(MULTI).startsWith(squash(r))

    /**
     * Final review of 2.2.15 (agy finding 6): [p], unless it is a Hermes Telegram card on a pane that is not the Hermes
     * Telegram pane ([HermesTelegramScreen.identified]); a plain shell showing such a block (a log, a cat) is no card,
     * so no button types /approve into it. [detectPrompt] reads any agentless screen; this binds it to the pane.
     */
    fun forPane(p: Prompt?, pane: Pane): Prompt? = p?.takeIf { !it.hermesTelegram || HermesTelegramScreen.identified(pane) }

    private val INPUT_PREFIX = Regex("""^[^>]{0,20}> """)
    private val RECEIPT = Regex("""^\(?(?:(?:prompt|approval|clarify|question) )?#(\d+) (?:was )?(?:already )?(?:settled|answered|skipped|replaced)\b""")
    private val LEGACY = Regex("""^(?:\(a pending prompt was settled\)|\(already answered elsewhere|(?:approval|clarify) answered:|No pending approvals or questions\.|--- (?:attached|detached)\b|connected$)""")
    private val END_COMMAND = Regex("""^-- end of command #(\d+) --$""")

    /** Search backwards so a receipt for a newer card can uncover an older pending request. */
    fun detect(text: String): Prompt? {
        val rows = stripAnsi(text).lines().map { it.replace("\r", "").trimEnd() }
        val settled = mutableSetOf<String>()
        var limit = rows.size
        var clipped: String? = null
        for (i in rows.indices.reversed()) {
            val r = rows[i]
            val header = HEADER.matchEntire(r)
            if (header != null) {
                val number = header.groupValues[3]
                if (number !in settled && !isBotHeader(header.groupValues[1].trim() + ">")) {
                    return block(rows.subList(0, limit), i)
                }
                limit = i
                clipped = null
                continue
            }
            if (r.startsWith("hermes>") || r.startsWith("user>")) continue
            val line = r.replaceFirst(INPUT_PREFIX, "")
            if (LEGACY.containsMatchIn(line) || line == "(a pending prompt" && rows.getOrNull(i + 1) == "was settled)") break
            RECEIPT.find(line)?.let { settled += it.groupValues[1] }
            if (line != r && line.startsWith("/") && i == rows.indexOfLast { it.isNotBlank() }) return null
            // A clipped approval needs two independent matching marks. A transcript's escaped
            // header must never turn into a card, even when it prints a copy of the hints.
            if (r.startsWith("choices:")) {
                val hint = joinWrapped(rows, i, APPROVAL_END)?.first ?: continue
                val n = hint.groupValues[2]
                if (n == hint.groupValues[3] && n !in settled) clipped = n
            }
            if (clipped != null && END_COMMAND.matchEntire(r)?.groupValues?.get(1) == clipped) {
                if (rows.subList(0, i).none { HEADER.matches(it) || "== approval No. " in it }) return clippedApproval(clipped)
            }
        }
        return null
    }

    private fun clippedApproval(number: String): Prompt {
        val heading = "Hermes Telegram approval #$number"
        val why = "Scroll up or open Terminal to review the full approval."
        return finish("$heading. $why", emptyList(), listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.TEXT, why)), why)
    }

    private fun block(rows: List<String>, header: Int): Prompt? {
        val h = HEADER.matchEntire(rows[header])!!
        // The pane also prints transcript turns as "user> " and "hermes> ".
        if (h.groupValues[1].trim() + ">" in BOT_HEADERS) return null
        val kind = h.groupValues[2]
        val number = h.groupValues[3]
        // The block's rows, then its end row (a hint hard-wrapped at the pane's edge joined back: [joinWrapped]), then
        // what follows it.
        var endStart = -1
        var end = -1
        var endRow = ""
        for (i in header + 1 until rows.size) {
            val r = rows[i]
            if (HEADER.matches(r)) return null
            val starts = if (kind == "approval") r.startsWith("choices:") else r.startsWith("(/")
            if (!starts) continue
            val (endMatch, last) = joinWrapped(rows, i, if (kind == "approval") APPROVAL_END else ANSWER_END) ?: continue
            if (endMatch.groupValues.drop(if (kind == "approval") 2 else 1).any { it != number }) return null
            endStart = i
            end = last
            endRow = endMatch.value
            break
        }
        if (end < 0) return null
        val width = rows.maxOf { it.length }
        val commandWidth = rows.subList(0, end + 1).maxOf { it.length }
        val body = rows.subList(header + 1, endStart)
        var after = rows.drop(end + 1).dropLastWhile { it.isBlank() }
        // The pane's own read-only notes under a live block (Telegram only, or why it can't answer now);
        // settled or already-answered status lines are not live notes and end the card below.
        val notes = mutableListOf<String>()
        while (after.isNotEmpty()) {
            val first = after[0]
            if (first.startsWith("(")) {
                val n = after.indexOfFirst { it.endsWith(")") }
                if (n < 0 || after.subList(1, n + 1).any { it.isBlank() || isInputPromptRow(it) }) break
                val noteText = glue(after.subList(0, n + 1), width)
                if (!isLivePromptNote(noteText)) break
                notes += noteText
                after = after.drop(n + 1)
            } else {
                // An unparenthesised live note: the refused action left the prompt waiting. Muse review L1
                // of ffc2bb45cfd2: the row is hard-wrapped at the pane's edge, so a single row does not
                // match; the whole logical row is joined back before it is matched.
                val refusal = joinRefusal(after, number, width)
                if (refusal == null) break
                notes += refusal.first
                after = after.drop(refusal.second)
            }
        }
        if (kind == "approval" && body.none { it.startsWith("command: ") } &&
            (1..minOf(2, body.size)).none { squash(body.take(it).joinToString("")) == squash(WHOLE) }) {
            return clippedApproval(number)
        }
        val note = notes.firstOrNull()
        val heading = (if (kind == "approval") "Hermes Telegram approval #" else "Hermes Telegram question #") + number
        return if (kind == "approval") approval(heading, number, body, endRow, note, commandWidth) else question(heading, number, body, note, width)
    }

    /**
     * Final review of 2.2.15 (codex finding 6): the pane hard-wraps a row at its edge, mid-word or at spaces it then
     * trims from the row's end. The rows from [from] (up to four) joined as such a wrap, each cut closed with 0 to 3
     * spaces, to the first join [re] matches exactly, with the last row it used. The patterns are exact, so a join
     * that put a space inside a word ("/approv e") or lost one is never taken.
     */
    private fun joinWrapped(rows: List<String>, from: Int, re: Regex): Pair<MatchResult, Int>? {
        fun go(acc: String, next: Int, left: Int): Pair<MatchResult, Int>? {
            re.matchEntire(acc)?.let { return it to next - 1 }
            if (left == 0 || next >= rows.size || rows[next].isBlank()) return null
            for (gap in 0..3) go(acc + " ".repeat(gap) + rows[next], next + 1, left - 1)?.let { return it }
            return null
        }
        return go(rows[from], from + 1, 3)
    }

    /** Wrapped rows as one, for display: a full row ([width]) was cut mid-word, a shorter one at a space it trimmed. */
    private fun glue(parts: List<String>, width: Int): String =
        parts.drop(1).fold(parts[0] to parts[0]) { (acc, prev), r -> (if (prev.length >= width) acc + r else "$acc $r") to r }.first

    /**
     * Muse review L1: the whole logical refusal row, however the pane wrapped it. Tries one to four rows joined
     * as [glue] joins a wrapped row and takes the first that is a live refusal for this prompt's number; null
     * when none is, or when a blank row ends the note first.
     */
    private fun joinRefusal(rows: List<String>, number: String, width: Int): Pair<String, Int>? {
        // Four rows is the no-generation refusal on a 40-column pane; a longer wrap ends the card.
        for (used in 1..minOf(4, rows.size)) {
            val parts = rows.take(used)
            if (parts.drop(1).any { it.isBlank() }) return null
            val whole = glue(parts, width)
            if (isLiveRefusal(whole, number)) return whole to used
        }
        return null
    }

    /** [s] without any whitespace, to compare text however the pane wrapped it. */
    private fun squash(s: String) = s.filterNot { it.isWhitespace() }

    private fun approval(heading: String, n: String, body0: List<String>, endRow: String, note: String?, width: Int): Prompt? {
        val m = APPROVAL_END.matchEntire(endRow) ?: return null
        if (m.groupValues[2] != n || m.groupValues[3] != n) return null
        val offered = m.groupValues[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val command = mutableListOf<String>()
        // Preserve row boundaries separately for mirror matching. The displayed text and choices
        // still follow the conservative wrap rules below.
        val matchRows = mutableListOf<String>()
        fun addRow(row: String) {
            command += row
            matchRows += row
        }
        val text = mutableListOf<String>()
        // The "shown in full" line opens the block; at a narrow pane it wraps onto a second row.
        var body = body0
        var whole = false
        for (k in 1..minOf(2, body.size)) if (squash(body.take(k).joinToString("")) == squash(WHOLE)) {
            whole = true
            body = body.drop(k)
            break
        }
        var prev = ""
        fun continuation(row: String) {
            matchRows += row
            command[command.lastIndex] = command.last() + (if (prev.length >= width) "" else " ") + row
        }
        // Final review round 2 (codex new P1 1): a command row wider than the pane is hard-wrapped, and the screen read
        // trims the spaces at each cut, so how many spaces stood at the wrap (one, several, none) cannot be known. The
        // card shows the command joined as well as it can, but offers no approval for it: only Deny, or Terminal.
        var wrapped = false
        // Final review round 4 (agy P2): the plugin ends the command block with an end-marker row (plain ASCII, [endMarker]),
        // so where the command stops is read from the rows, not guessed from the pane's width. A row before the marker
        // that has no "  | " mark continues the row above it (the pane cut it), and only then is Allow once withheld; a
        // command row that fits keeps it. Rows after the marker are never part of the command. A screen from an older
        // plugin has no marker and keeps the width guess below, which fails closed.
        // Final review round 5 (agy, three findings): Allow once is offered only when the command shown is certainly exact,
        // and any doubt withholds it (the screen text is still shown unchanged, no row is dropped or glued away).
        //  1. The marker is the exact whole row for this approval's own number, the LAST such row before "reason:". A
        //     marker row seen more than once, or its text inside any command row (a command that prints it), is a doubt.
        //  2. Any command row at least (width - WRAP_SLACK) long may have been cut by the pane, even with the marker
        //     present. Accepted trade-off (agy round 4): a command that is itself the widest row on the screen is
        //     refused, because a cut row and a row that merely fills the pane cannot be told apart. Safety wins.
        //  3. A row inside the command block that is not a "  | " row (including a row equal to the "shown in full" line)
        //     is kept as a continuation of the command row above and withholds Allow once; it is never dropped.
        val marker = endMarker(n)
        val reasonAt = body.indexOfLast { it.startsWith("reason: ") }
        val markerAt = body.indices.lastOrNull { body[it] == marker && (reasonAt < 0 || it < reasonAt) } ?: -1
        if (markerAt >= 0) {
            if (body.count { it == marker } > 1) wrapped = true
            for ((i, r) in body.withIndex()) {
                val c = COMMAND.matchEntire(r)
                when {
                    i == markerAt -> {}
                    i < markerAt -> {
                        if (r.length >= width - WRAP_SLACK || marker in r) wrapped = true
                        when {
                            c != null -> addRow(c.groupValues[1])
                            command.isNotEmpty() && r.isNotBlank() -> {
                                continuation(r)
                                wrapped = true
                            }
                            else -> {
                                // A blank row, or a row before any command row: unexpected, shown as text, no approval.
                                wrapped = true
                                if (r.isNotBlank()) text += r
                            }
                        }
                    }
                    r.startsWith("reason: ") -> text += r.removePrefix("reason: ")
                    r.isNotBlank() -> text += r
                }
                prev = r
            }
            body = emptyList()
        }
        for (r in body) {
            val c = COMMAND.matchEntire(r)
            // Final review round 3 (codex P1): whether a row continues a wrapped command row is decided from the row
            // geometry before the row is classified. When the command row before it filled the pane (the read trims up
            // to a few spaces at the cut), a row that opens with "reason: ", "command: " or the command mark can be
            // the rest of that command, so it is taken as its continuation and Allow once is withheld.
            val continues = command.isNotEmpty() && text.isEmpty() && r != WHOLE && prev.length >= width - WRAP_SLACK &&
                (c != null || r.startsWith("reason: ") || r.startsWith("command: "))
            when {
                continues -> {
                    continuation(r)
                    wrapped = true
                }
                r == WHOLE -> whole = true
                c != null -> addRow(c.groupValues[1])
                r.startsWith("command: ") -> text += r
                r.startsWith("reason: ") -> text += r.removePrefix("reason: ")
                // A command row wider than the pane, wrapped onto a row without its "  | " mark.
                command.isNotEmpty() && text.isEmpty() && r.isNotBlank() -> {
                    continuation(r)
                    wrapped = true
                }
                r.isNotBlank() -> text += r
            }
            prev = r
        }
        val choices = buildList {
            if (whole && !wrapped && "once" in offered) add(Choice("Allow once", "/approve $n once", pressEnter = true))
            if ("deny" in offered) add(Choice("Deny", "/deny $n", pressEnter = true))
        }
        val extra = buildList {
            if (offered.any { it == "session" || it == "always" })
                add("Allow for this session and Always ask for a typed confirmation: use Terminal (/approve $n session or always).")
            if (!whole) add("The whole command is not shown, so it can only be denied.")
            if (whole && wrapped && "once" in offered)
                add("The command wraps at the pane's edge, so its exact spacing can't be read: to allow it, use Terminal (/approve $n once) or Telegram.")
            note?.let { add(it.removePrefix("(").removeSuffix(")")) }
        }
        val blocks = listOf(QBlock(QKind.HEADING, heading)) +
            listOfNotNull(command.takeIf { it.isNotEmpty() }?.let { QBlock(QKind.COMMAND, it.joinToString("\n")) }) +
            (text + extra).map { QBlock(QKind.TEXT, it) }
        val question = (listOf(heading) + command + text).joinToString(" ")
        val result = finish(question, choices, blocks, note)
        return if (whole && wrapped && !result.terminalReview && matchRows.isNotEmpty())
            result.copy(hermesCommand = matchRows.joinToString("\n")) else result
    }

    private fun question(heading: String, n: String, body: List<String>, note: String?, width: Int): Prompt {
        val asked = mutableListOf<String>()
        val choices = mutableListOf<Choice>()
        val text = mutableListOf<String>()
        var multi = false
        var i = 0
        while (i < body.size) {
            val r = body[i]
            val c = CHOICE.matchEntire(r)
            // Final review of 2.2.15 (codex finding 6): a choice's whole logical row (its wrapped continuation rows
            // joined back) is read before its altered-for-display mark is checked, so a wrap inside that mark never
            // leaves a button for a choice the pane withholds.
            if (c != null) {
                var j = i + 1
                while (j < body.size && body[j].isNotBlank() && CHOICE.matchEntire(body[j]) == null && !isMultiStart(body[j])) j++
                val more = body.subList(i + 1, j)
                val altered = (0..more.size).firstOrNull { k -> squash(r + more.take(k).joinToString("")).endsWith(squash(ALTERED)) }
                if (altered != null) {
                    val whole = glue(listOf(r) + more.take(altered), width)
                    val label = CHOICE.matchEntire(whole)?.groupValues?.get(2)?.let { l ->
                        if (l.endsWith(ALTERED)) l.removeSuffix(ALTERED) else l.substringBeforeLast("(").trimEnd()
                    } ?: c.groupValues[2]
                    text += "Choice #${c.groupValues[1]} ($label) was altered for display: answer it in Terminal or Telegram."
                    more.drop(altered).forEach { if (it.isNotBlank()) text += it }
                } else {
                    // A choice wider than the pane, wrapped onto the next rows (a row opening with "(" is a note).
                    val cont = more.takeWhile { !it.startsWith("(") }
                    val label = CHOICE.matchEntire(glue(listOf(r) + cont, width))?.groupValues?.get(2) ?: c.groupValues[2]
                    choices += Choice(label, "/answer @$n #${c.groupValues[1]}", pressEnter = true)
                    more.drop(cont.size).forEach { if (it.isNotBlank()) text += it }
                }
                i = j
                continue
            }
            if (isMultiStart(r)) {
                val k = (i until body.size).firstOrNull { body[it].endsWith(")") } ?: (body.size - 1)
                val joined = body.subList(i, k + 1)
                if (squash(joined.joinToString("")) == squash(MULTI)) multi = true else text += glue(joined, width)
                i = k + 1
                continue
            }
            when {
                choices.isEmpty() && text.isEmpty() -> asked += r
                r.isNotBlank() -> text += r
            }
            i++
        }
        val all = choices + Choice("Skip", "/skip @$n", pressEnter = true)
        val extra = buildList {
            if (multi) add("Several choices are allowed: each button picks one. Pick several in Terminal (/answer @$n #1,#3).")
            add("To type your own answer, use Terminal: /answer @$n TEXT.")
            note?.let { add(it.removePrefix("(").removeSuffix(")")) }
        }
        val q = asked.joinToString("\n").trim()
        val blocks = listOf(QBlock(QKind.HEADING, heading)) + listOfNotNull(q.takeIf { it.isNotEmpty() }?.let { QBlock(QKind.TEXT, it) }) +
            (text + extra).map { QBlock(QKind.TEXT, it) }
        return finish(listOf(heading, q).filter { it.isNotEmpty() }.joinToString(" "), all, blocks, note)
    }

    private fun finish(question: String, choices: List<Choice>, blocks: List<QBlock>, note: String?): Prompt {
        val parts = QuestionParts(emptyList(), blocks)
        // The pane refuses an answer it can't send (Telegram only, not attached, no connection): read only.
        return if (note == null && choices.isNotEmpty()) Prompt(question, choices, parts = parts, hermesTelegram = true)
        else Prompt(question, emptyList(), parts = parts, terminalReview = true, hermesTelegram = true)
    }
}
