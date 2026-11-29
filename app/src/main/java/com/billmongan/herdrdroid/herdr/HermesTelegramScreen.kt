package com.billmongan.herdrdroid.herdr

/**
 * 2.2.12 (Bill, 2026-11-28: "make sure the Hermes tabs all render properly in chat and terminal
 * view"). The herdr "Hermes Telegram" pane (plugin herdrdroid.hermes-telegram) is a plain line
 * program with no agent herdr knows, so its chat view went through the generic reader: the phone
 * user's own Telegram messages ("user> ...") read as the agent's prose, a message's second line
 * joined the one before it, a word the terminal broke at the pane's edge came back with a space in
 * it ("three ch unks."), and the input prompt ("Phone chat> ") showed as text.
 *
 * This reader knows the pane's own lines (hermes_telegram.py): "user> " and "hermes> " messages,
 * whose later lines run to the next line the pane itself prints; "== approval #N ==" and
 * "== question #N ==" blocks, with the command kept as typed; the session list; its status lines;
 * and the prompt, "> " or the session title cut to 20 characters and "> ". Answers stay in the
 * pane: this only draws it.
 */
internal object HermesTelegramScreen {
    private val MESSAGE = Regex("""^(user|hermes)> ?(.*)$""")
    private val BLOCK = Regex("""^== (approval|question) #(\d+) ==$""")
    private val ATTACHED = Regex("""^--- (?:attached: \[[^\]]*] |reattached: )(.*) ---$""")
    private val LIST_ROW = Regex("""^\s?(\d{1,3})\. (\[[^\]]*] .*)$""")
    private val CHOICE = Regex("""^ {2}#(\d{1,3}) (.*)$""")
    private val COMMAND = Regex("""^ {2}\| ?(.*)$""")
    private val TOOL = Regex("""^ {2}\[tool] (.*)$""")
    /** A pane command typed while the pane printed, so its echo has no prompt in front of it. */
    private val ECHO = Regex("""^/(?:back|list|ls|open|pending|approve|deny|answer|skip|help|\?|quit|exit)\b.*""")

    /** Lines only the pane prints (never a message's own text): they end a message. */
    private val STATUS = listOf(
        Regex("""^--- .* ---$"""), Regex("""^\(.*\)$"""), Regex("""^! .*"""), Regex("""^Sent \(.*\)$"""),
        Regex("""^connected( \(.*\))?$"""), Regex("""^No (pending|messaging|such) .*"""), Regex("""^Not attached.*"""),
        Regex("""^Hermes Telegram\. /help for commands\.$"""), Regex("""^(approval|clarify) answered: .*"""),
        Regex("""^Unknown command; /help$"""), Regex("""^Usage: /.*"""),
    )

    /** True when [rows] (a screen of a pane with no agent) are the Hermes Telegram pane's. */
    fun looks(rows: List<String>): Boolean = rows.any { r ->
        r == "Hermes Telegram. /help for commands." || ATTACHED.matches(r) || BLOCK.matches(r) ||
            r == "--- detached ---" || (r.startsWith("hermes> ") || r.startsWith("user> "))
    } && rows.count { MESSAGE.matches(it) || BLOCK.matches(it) || ATTACHED.matches(it) || it == "--- detached ---" ||
        LIST_ROW.matches(it) } >= 2

    /**
     * The rows the terminal broke at the pane's edge joined back: a row exactly [cols] wide goes on
     * with the next one as it is; one a column short (the edge fell on a space, which the read trims)
     * goes on after a space. A blank next row, or one that starts a line of its own, is never joined.
     */
    fun unwrap(rows: List<String>, cols: Int, keep: (String) -> Boolean = { true }, next: (String) -> Boolean = keep): List<String> {
        if (cols < 20) return rows
        val out = mutableListOf<String>()
        var i = 0
        while (i < rows.size) {
            val sb = StringBuilder(rows[i])
            var last = rows[i]
            while (i + 1 < rows.size && keep(last) && next(rows[i + 1]) && rows[i + 1].isNotBlank()) {
                val row = rows[i + 1]
                when {
                    last.length >= cols -> sb.append(row)
                    last.length == cols - 1 && !row.first().isWhitespace() && !last.last().isWhitespace() -> sb.append(' ').append(row)
                    else -> break
                }
                last = row
                i++
            }
            out += sb.toString()
            i++
        }
        return out
    }

    private fun isStatus(t: String) = STATUS.any { it.matches(t) }

    /**
     * The pane's width read off its rows: the widest row's length, trusted when two rows reach it, or
     * when the row under the one that does goes on mid-word, in lower case (one row
     * at the edge may otherwise just be the longest line); 0 when it can't be told, so nothing is joined.
     */
    fun edge(rows: List<String>): Int {
        val cols = rows.maxOfOrNull { it.length } ?: 0
        if (cols < 20) return 0
        val at = rows.indices.filter { rows[it].length == cols }
        if (at.size >= 2) return cols
        val next = rows.getOrNull(at.single() + 1)?.firstOrNull() ?: return 0
        return if (next.isLowerCase()) cols else 0
    }

    fun parse(rawRows: List<String>): List<Seg> {
        val trimmed = rawRows.map { it.trimEnd() }
        // A row that starts one of the pane's own lines is never the rest of the row above.
        val rows = unwrap(trimmed, edge(trimmed), next = { r -> !(COMMAND.matches(r) || CHOICE.matches(r) || BLOCK.matches(r) || LIST_ROW.matches(r)) && !r.startsWith("user> ") && !r.startsWith("hermes> ") })
        // The prompt's prefix: "" (no session) or the attached session's title cut to 20 characters.
        val titles = mutableSetOf("")
        rows.forEach { r -> ATTACHED.matchEntire(r)?.let { titles += it.groupValues[1].take(20) } }
        fun promptOf(r: String): String? {
            for (t in titles.sortedByDescending { it.length }) {
                if (r == "$t>" || r.startsWith("$t> ")) return r.removePrefix("$t>").removePrefix(" ")
            }
            return null
        }
        // The last row with text: the input line, unless the pane printed something after it.
        val lastAt = rows.indexOfLast { it.isNotBlank() }
        val out = mutableListOf<Seg>()
        var msg: Pair<String, StringBuilder>? = null
        var block: String? = null
        val command = mutableListOf<String>()
        fun flushCommand() {
            if (command.isNotEmpty()) out += Seg.Code(command.toList())
            command.clear()
        }
        fun flushMsg() {
            val m = msg ?: return
            msg = null
            val text = m.second.toString().trimEnd()
            if (text.isEmpty()) return
            if (m.first == "user") { out += Seg.You(text); return }
            // Hermes's reply: its own lines, blank lines as gaps; wide rows (tables) as code.
            val code = mutableListOf<String>()
            fun flushCode() { if (code.isNotEmpty()) out += Seg.Code(code.toList()); code.clear() }
            for (line in text.split('\n')) {
                if (line.isBlank()) { flushCode(); if (out.lastOrNull() != Seg.Gap) out += Seg.Gap; continue }
                if (Reflow.isWide(line)) { code += line; continue }
                flushCode()
                val lead = line.length - line.trimStart().length
                out += Seg.Para(lead.coerceAtMost(16), null, line.trim())
            }
            flushCode()
        }
        fun detail(t: String) = Seg.Para(0, null, t, detail = true)
        for ((i, row) in rows.withIndex()) {
            var r = row
            // "Title> " then the pane's own output on the same row: the prompt was empty.
            val typed = promptOf(r)
            if (typed != null) {
                if (MESSAGE.matches(typed) || BLOCK.matches(typed) || isStatus(typed) || TOOL.matches(typed)) r = typed
                else {
                    flushMsg(); flushCommand(); block = null
                    when {
                        i == lastAt -> out += Seg.Footer(listOf(r.trim()))
                        typed.isBlank() -> {}
                        typed.startsWith("/") -> out += detail("> $typed")
                        else -> out += Seg.You(typed)
                    }
                    continue
                }
            }
            val m = MESSAGE.matchEntire(r)
            if (m != null) {
                flushMsg(); flushCommand(); block = null
                msg = m.groupValues[1] to StringBuilder(m.groupValues[2])
                continue
            }
            val b = BLOCK.matchEntire(r)
            if (b != null) {
                flushMsg(); flushCommand()
                block = b.groupValues[1]
                out += Seg.Para(0, null, (if (block == "approval") "Approval #" else "Question #") + b.groupValues[2])
                continue
            }
            if (block == null && ECHO.matches(r)) { flushMsg(); flushCommand(); block = null; out += detail("> $r"); continue }
            if (block == null && msg != null && !isStatus(r) && LIST_ROW.matchEntire(r) == null && TOOL.matchEntire(r) == null) {
                msg!!.second.append('\n').append(r)
                continue
            }
            flushMsg()
            if (r.isBlank()) { flushCommand(); if (out.isNotEmpty() && out.last() != Seg.Gap) out += Seg.Gap; continue }
            if (block != null) {
                val c = COMMAND.matchEntire(r)
                if (block == "approval" && c != null) { command += c.groupValues[1]; continue }
                flushCommand()
                val ch = CHOICE.matchEntire(r)
                when {
                    ch != null -> out += Seg.Para(2, "#" + ch.groupValues[1], ch.groupValues[2])
                    r.startsWith("choices: ") || (r.startsWith("(") && r.endsWith(")")) -> { out += detail(r); if (r.startsWith("choices: ") || r.startsWith("(/answer")) block = null }
                    r.startsWith("command") -> out += detail(r)
                    else -> out += Seg.Para(0, null, r)
                }
                continue
            }
            val tool = TOOL.matchEntire(r)
            val list = LIST_ROW.matchEntire(r)
            when {
                tool != null -> out += detail("[tool] " + tool.groupValues[1])
                list != null -> out += Seg.Para(0, list.groupValues[1] + ".", list.groupValues[2], detail = true)
                isStatus(r) -> out += detail(r)
                else -> out += Seg.Para(0, null, r.trim())
            }
        }
        flushMsg(); flushCommand()
        while (out.firstOrNull() == Seg.Gap) out.removeAt(0)
        while (out.lastOrNull() == Seg.Gap) out.removeAt(out.size - 1)
        return out
    }
}
