package com.billmongan.herdrdroid.herdr

/**
 * 2.2.12 (the user, 2026-11-28: "make sure the Hermes tabs all render properly in chat and terminal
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
    private val ECHO = Regex("""^/(?:back|list|ls|open|pending|approve|deny|answer|skip|reconnect|help|\?|quit|exit)\b.*""")

    /** Lines only the pane prints (never a message's own text): they end a message. */
    private val STATUS = listOf(
        Regex("""^--- .* ---$"""), Regex("""^\(.*\)$"""), Regex("""^! .*"""), Regex("""^Sent \(.*\)$"""),
        Regex("""^connected( \(.*\))?$"""), Regex("""^No (pending|messaging|such) .*"""), Regex("""^Not attached.*"""),
        Regex("""^Hermes Telegram\. /help for commands\.$"""), Regex("""^(approval|clarify)( #\d+)? (answered: .*|skipped)$"""),
        Regex("""^Unknown command; /help$"""), Regex("""^Usage: /.*"""),
    )

    /** True when [rows] (a screen of a pane with no agent) are the Hermes Telegram pane's. */
    fun looks(rows: List<String>): Boolean = rows.any { r ->
        r == "Hermes Telegram. /help for commands." || ATTACHED.matches(r) || BLOCK.matches(r) ||
            r == "--- detached ---" || (r.startsWith("hermes> ") || r.startsWith("user> "))
    } && rows.count { MESSAGE.matches(it) || BLOCK.matches(it) || ATTACHED.matches(it) || it == "--- detached ---" ||
        LIST_ROW.matches(it) } >= 2

    private fun isStatus(t: String) = STATUS.any { it.matches(t) }

    private const val TITLE = "Hermes Telegram"
    private val CLIPPED_PROMPT = Regex("""^([^>]{1,20})>(?:$| (.*)$)""")

    /** The plug-in launches under this title; this only picks the renderer. */
    fun identified(pane: Pane) = pane.agent.isNullOrBlank() && (pane.title == TITLE || pane.tabLabel == TITLE)

    fun screenRows(text: String): List<String> = text.lines().map { it.replace("\r", "").trimEnd() }

    fun parse(rawRows: List<String>): List<Seg> {
        // Herdr supplies logical rows when available. Keep physical rows as-is on older servers:
        // a line ending on the right edge cannot prove the next row was a soft wrap.
        val rows = rawRows.map { it.trimEnd() }
        val lastAt = rows.indexOfLast { it.isNotBlank() }
        var title: String? = null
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
            val attached = ATTACHED.matchEntire(r)
            if (attached != null) title = attached.groupValues[1].take(20)
            if (r == "--- detached ---") title = ""
            // "Title> " then the pane's own output on the same row: the prompt was empty.
            // A capture may have lost the attachment header. Don't infer a session from prose.
            val known = title.orEmpty()
            // title == null: the header scrolled off, so a "> " row may be a Markdown quote in a clipped
            // message, also as its last row. Only a bare ">" (or a slash command) with no open message, or after
            // "--- detached ---", is the detached prompt.
            // title == "": detached, where the pane rejects plain text, so "> text" is just text.
            val typed = r.takeIf {
                when {
                    title.isNullOrEmpty() -> (it == ">" && (title == "" || msg == null)) ||
                        (msg == null && it.startsWith("> /"))
                    else -> it == "$known>" || it.startsWith("$known> ")
                }
            }?.removePrefix("$known>")?.removePrefix(" ")
            val clipped = if (title == null && typed == null && !MESSAGE.matches(r)) {
                CLIPPED_PROMPT.matchEntire(r)?.takeIf {
                    // A title may have been clipped at a space in column 20. A shorter
                    // prefix ending in a space is prose such as "value > threshold".
                    val prefix = it.groupValues[1]
                    (prefix.length == 20 || !prefix.last().isWhitespace()) &&
                        (prefix.length == 20 || (prefix.last() !in "-=|" && '<' !in prefix))
                }
            } else null
            val suffix = typed ?: clipped?.groupValues?.get(2)
            if (suffix != null) {
                if (MESSAGE.matches(suffix) || BLOCK.matches(suffix) || isStatus(suffix) || TOOL.matches(suffix)) r = suffix
                else if (typed != null || i == lastAt) {
                    flushMsg(); flushCommand(); block = null
                    when {
                        i == lastAt && clipped != null -> out += Seg.Footer(listOf(r.trim(), "Scroll up to see which session."))
                        i == lastAt -> out += Seg.Footer(listOf(r.trim()))
                        typed.isNullOrBlank() -> {}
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
            // With physical rows only, the displayed approval shortcut can wrap onto
            // a row beginning "/deny". It is still a hint, not a command someone typed.
            val wrappedHint = rows.getOrNull(i - 1)?.let {
                it.startsWith("choices: ") && '(' in it && !it.endsWith(')') && r.endsWith(')')
            } == true
            if (wrappedHint) { out += detail(r); continue }
            if (block == null && ECHO.matches(r)) { flushMsg(); flushCommand(); out += detail("> $r"); continue }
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
