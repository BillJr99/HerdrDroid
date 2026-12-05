package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15 (Bill, 2026-12-05: "Make sure hermes pane questions and approvals render right both regular and telegram in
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
 * The newest block on the screen is the card when nothing but the pane's empty input line ("> " or the session
 * title cut to 20 characters and "> ") follows it, or nothing at all (a block printed in the background lands after
 * the prompt, on the prompt's own row). Each button types that block's own command, naming the block's number
 * ("/approve 3 once", "/deny 3", "/answer @2 #1", "/skip @2"), then Enter, through the same screen check as every
 * card. The pane never gives a settled number to another prompt, so a late tap can only reach the prompt it names.
 * "session" and "always" ask for a typed confirmation in the pane, and a block the pane marks as Telegram-only or
 * as not answerable from the pane offers no buttons.
 */
internal object HermesTelegramPrompt {
    private val HEADER = Regex("""^(?:([^>]{0,20})> )?== (approval|question) #(\d+) ==$""")
    private val COMMAND = Regex("""^ {2}\| ?(.*)$""")
    private val CHOICE = Regex("""^ {2}#(\d{1,3}) (.*)$""")
    private val ALTERED = "   (altered for display: type your answer, or use Telegram)"
    private val APPROVAL_END = Regex("""^choices: ([a-z, ]+?) {3}\(/approve (\d+) CHOICE, /deny (\d+)\)$""")
    private val ANSWER_END = Regex("""^\(/answer @(\d+) TEXT or #K, /skip @(\d+)\)$""")
    private const val MULTI = "(several choices allowed: #1,#3 picks more than one)"
    private val PROMPT_ROW = Regex("""^[^>]{0,20}>$""")

    /** The card for [text], the pane's screen (styles allowed), or null when no live prompt block ends it. */
    fun detect(text: String): Prompt? {
        val rows = stripAnsi(text).lines().map { it.replace("\r", "").trimEnd() }
        // No other screen has this block: a header, then the pane's exact hint naming the same number ([APPROVAL_END],
        // [ANSWER_END]), checked below.
        val header = rows.indexOfLast { HEADER.matches(it) }
        if (header < 0) return null
        val h = HEADER.matchEntire(rows[header])!!
        val kind = h.groupValues[2]
        val number = h.groupValues[3]
        // The block's rows, then its end row (a hint wrapped at the pane's edge joined back), then what follows it.
        var endStart = -1
        var end = -1
        var endRow = ""
        for (i in header + 1 until rows.size) {
            val r = rows[i]
            if (HEADER.matches(r)) return null
            val wrapped = kind == "approval" && r.startsWith("choices: ") && !r.endsWith(")") && i + 1 < rows.size
            val joined = if (wrapped) r + " " + rows[i + 1] else r
            val endMatch = if (kind == "approval") APPROVAL_END.matchEntire(joined) else ANSWER_END.matchEntire(r)
            if (endMatch != null) {
                if (endMatch.groupValues.drop(if (kind == "approval") 2 else 1).any { it != number }) return null
                endStart = i
                end = if (wrapped) i + 1 else i
                endRow = joined
                break
            }
        }
        if (end < 0) return null
        val body = rows.subList(header + 1, endStart)
        var after = rows.drop(end + 1).dropLastWhile { it.isBlank() }
        // The pane's own notes under a block: Telegram only, or why it can't answer now.
        val notes = after.takeWhile { it.startsWith("(") && it.endsWith(")") }
        after = after.drop(notes.size)
        // Only the empty input line may follow. Any other row (an answer's receipt, a message, a command or typed
        // text on the input line) means the block is no longer the newest thing on the screen, or the input line
        // holds text: no card.
        if (after.any { it.isNotBlank() && !PROMPT_ROW.matches(it) }) return null
        val note = notes.firstOrNull()
        val heading = (if (kind == "approval") "Hermes Telegram approval #" else "Hermes Telegram question #") + number
        return if (kind == "approval") approval(heading, number, body, endRow, note) else question(heading, number, body, note)
    }

    private fun approval(heading: String, n: String, body: List<String>, endRow: String, note: String?): Prompt? {
        val m = APPROVAL_END.matchEntire(endRow) ?: return null
        if (m.groupValues[2] != n || m.groupValues[3] != n) return null
        val offered = m.groupValues[1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val command = mutableListOf<String>()
        val text = mutableListOf<String>()
        var whole = false
        for (r in body) {
            val c = COMMAND.matchEntire(r)
            when {
                r == "command (redacted by Hermes, shown in full):" -> whole = true
                c != null -> command += c.groupValues[1]
                r.startsWith("command: ") -> text += r
                r.startsWith("reason: ") -> text += r.removePrefix("reason: ")
                // A command row wider than the pane, wrapped onto a row without its "  | " mark.
                command.isNotEmpty() && text.isEmpty() && r.isNotBlank() -> command[command.lastIndex] = command.last() + r
                r.isNotBlank() -> text += r
            }
        }
        val choices = buildList {
            if (whole && "once" in offered) add(Choice("Allow once", "/approve $n once", pressEnter = true))
            if ("deny" in offered) add(Choice("Deny", "/deny $n", pressEnter = true))
        }
        val extra = buildList {
            if (offered.any { it == "session" || it == "always" })
                add("Allow for this session and Always ask for a typed confirmation: use Terminal (/approve $n session or always).")
            if (!whole) add("The whole command is not shown, so it can only be denied.")
            note?.let { add(it.removePrefix("(").removeSuffix(")")) }
        }
        val blocks = listOf(QBlock(QKind.HEADING, heading)) +
            listOfNotNull(command.takeIf { it.isNotEmpty() }?.let { QBlock(QKind.COMMAND, it.joinToString("\n")) }) +
            (text + extra).map { QBlock(QKind.TEXT, it) }
        val question = (listOf(heading) + command + text).joinToString(" ")
        return finish(question, choices, blocks, note)
    }

    private fun question(heading: String, n: String, body: List<String>, note: String?): Prompt {
        val asked = mutableListOf<String>()
        val choices = mutableListOf<Choice>()
        val text = mutableListOf<String>()
        var multi = false
        for (r in body) {
            val c = CHOICE.matchEntire(r)
            when {
                c != null && c.groupValues[2].endsWith(ALTERED) ->
                    text += "Choice #${c.groupValues[1]} (${c.groupValues[2].removeSuffix(ALTERED)}) was altered for display: answer it in Terminal or Telegram."
                c != null -> choices += Choice(c.groupValues[2], "/answer @$n #${c.groupValues[1]}", pressEnter = true)
                r == MULTI -> multi = true
                choices.isEmpty() && text.isEmpty() -> asked += r
                // A choice wider than the pane, wrapped onto the next row.
                choices.isNotEmpty() && r.isNotBlank() && !r.startsWith("(") ->
                    choices[choices.lastIndex] = choices.last().copy(label = choices.last().label + r)
                r.isNotBlank() -> text += r
            }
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
