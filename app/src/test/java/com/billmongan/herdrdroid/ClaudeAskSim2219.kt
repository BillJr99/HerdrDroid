package com.billmongan.herdrdroid

/**
 * 2.2.19 (the user, 2026-12-17: "The last multi question card didn't render fully in chat view and didn't respond to
 * arrow keys in terminal view and didn't show my answers in chat history afterward ... really test and make
 * robust"): a model of Claude Code 2.1.351's AskUserQuestion dialog as a state machine, and a renderer that draws
 * its screen the way the real captures in captures/hd2219/claude-ask show it. [ClaudeMultiAskReal2219Test]
 * checks the renderer against every capture row for row, so the random runs in that test exercise the app's
 * parser and key relay on screens shaped exactly like the real ones.
 *
 * Behaviour taken from the captures (and only from them):
 *  - Left and Right move between question tabs and the Submit tab without answering; the focus starts on row 1.
 *  - Single-select: Up and Down move; Enter or an option's digit picks it and moves to the next tab. The row
 *    after the options is "Type something else"; focusing it (arrows or its digit) opens the field in place.
 *  - Multi-select: Space toggles the focused box, a digit toggles its box without moving the focus, the field row
 *    has a box too (ticked once typed into), and the unnumbered Next row (Enter) moves to the next tab.
 *  - Submit tab: "Title:  answer" rows ("Not answered" for an untouched step), then Submit answers and Cancel.
 *  - After Submit, "● Answered Claude's questions:" lists each answered question with "→ answer"; an unanswered
 *    step is left out. A multi-select answer lists the boxes in the order they were ticked.
 */
internal data class SimQ(val header: String, val question: String, val multi: Boolean, val options: List<Pair<String, String>>) {
    val labels get() = options.map { it.first }
}

/** [questionBar]: Claude Code 2.1.351 draws "│ " before the question's rows; 2.1.352 draws them with no bar. */
internal class ClaudeAskSim(val qs: List<SimQ>, var width: Int = 60, val questionBar: Boolean = true) {
    var tab = 0
    var focus = 0
    val single = arrayOfNulls<String>(qs.size)
    val checked = List(qs.size) { mutableListOf<String>() }
    val typed = arrayOfNulls<String>(qs.size)
    var submitted: List<String?>? = null
    var cancelled = false
    val log = mutableListOf<String>()

    private val onSubmit get() = tab == qs.size
    private fun q() = qs[tab]
    private fun rows() = when {
        onSubmit -> 2
        q().multi -> q().options.size + 2
        else -> q().options.size + 1
    }
    val editing get() = !onSubmit && focus == q().options.size

    fun answer(i: Int): String? = if (qs[i].multi) checked[i].joinToString(", ").ifEmpty { null } else single[i]
    fun answered(i: Int) = answer(i) != null

    private fun next() { tab = minOf(tab + 1, qs.size); focus = 0 }

    /** One key as Herdr sends it ("down", "enter", "space", "3"), or typed text while the field is open. */
    fun press(key: String) {
        log += key
        check(submitted == null && !cancelled) { "key $key after the dialog closed" }
        when (key) {
            "left" -> { tab = maxOf(tab - 1, 0); focus = 0 }
            "right", "tab" -> { tab = minOf(tab + 1, qs.size); focus = 0 }
            "up" -> focus = maxOf(focus - 1, 0)
            "down" -> focus = minOf(focus + 1, rows() - 1)
            "enter" -> enter()
            "space" -> if (editing) type(" ") else {
                check(!onSubmit && q().multi && focus < q().options.size) { "space on row $focus of tab $tab" }
                toggle(q().labels[focus])
            }
            else -> if (!editing && key.length == 1 && key[0] in '1'..'9') digit(key[0] - '0')
                else { check(editing) { "text \"$key\" with no field open (tab $tab, row $focus)" }; type(key) }
        }
    }

    private fun toggle(label: String) { if (!checked[tab].remove(label)) checked[tab] += label }

    private fun digit(k: Int) {
        check(!onSubmit) { "digit on the Submit tab is not modelled" }
        val n = q().options.size
        check(k in 1..n + 1) { "digit $k out of range" }
        if (k == n + 1) { focus = n; return }
        if (q().multi) toggle(q().labels[k - 1]) else { single[tab] = q().labels[k - 1]; next() }
    }

    private fun type(text: String) {
        val old = typed[tab]
        val now = (old ?: "") + text
        typed[tab] = now
        if (q().multi) {
            old?.let { checked[tab].remove(it) }
            checked[tab] += now
        }
    }

    private fun enter() {
        if (onSubmit) {
            if (focus == 0) submitted = qs.indices.map { answer(it) } else cancelled = true
            return
        }
        val n = q().options.size
        when {
            q().multi && focus == n + 1 -> next()
            q().multi && focus < n -> toggle(q().labels[focus])
            q().multi -> focus = n + 1
            focus < n -> { single[tab] = q().labels[focus]; next() }
            else -> { typed[tab]?.takeIf { it.isNotBlank() }?.let { single[tab] = it; next() } }
        }
    }

    // ---- the screen ------------------------------------------------------------------------------------

    private val wide get() = width >= 80

    /** The dialog from its top rule to its footer, as Claude Code 2.1.351 draws it; the current tab in reverse video. */
    fun dialog(ansi: Boolean = true): List<String> {
        val out = mutableListOf("─".repeat(width))
        out += bar(ansi)
        out += ""
        if (onSubmit) {
            val pad = qs.maxOf { it.header.length + 1 } + 2
            qs.forEachIndexed { i, q ->
                val head = "  " + "${q.header}:".padEnd(pad)
                wrap(answer(i) ?: "Not answered", width - 2 - head.length).forEachIndexed { k, line ->
                    out += (if (k == 0) head else " ".repeat(head.length)) + line
                }
            }
            out += ""
            out += (if (focus == 0) "  ❯ " else "    ") + "1. Submit answers"
            out += (if (focus == 1) "  ❯ " else "    ") + "2. Cancel"
            out += ""
            out += "  " + (if (wide) "↑/↓ to navigate · " else "") + "←/→ to switch · enter to select · esc to cancel"
            return out
        }
        val q = q()
        if (questionBar) wrap(q.question, width - 6).forEach { out += "  │ $it" }
        else wrap(q.question, width - 4).forEach { out += "  $it" }
        val n = q.options.size
        q.options.forEachIndexed { i, (label, description) ->
            val box = if (q.multi) (if (label in checked[tab]) "[✔] " else "[ ] ") else ""
            out += (if (focus == i) "  ❯ " else "    ") + "${i + 1}. " + box + label
            val indent = if (q.multi) 11 else 7
            if (description.isNotBlank()) wrap(description, width - indent - 2).forEach { out += " ".repeat(indent) + it }
        }
        val field = typed[tab]?.takeIf { it.isNotEmpty() } ?: "Type something else"
        val fieldBox = if (q.multi) (if (typed[tab].isNullOrEmpty()) "[ ] " else "[✔] ") else ""
        out += (if (focus == n) "  ❯ " else "    ") + "${n + 1}. " + fieldBox + field
        if (q.multi) out += (if (focus == n + 1) "  ❯    " else "       ") + "Next"
        out += ""
        out += "  " + when {
            editing && q.multi -> "enter to confirm · ctrl+g to edit in Vim · esc to cancel"
            editing -> "enter to submit · ctrl+g to edit in Vim · esc to cancel"
            q.multi && focus == n + 1 -> "↑/↓ to navigate · enter to confirm · esc to cancel"
            q.multi -> (if (wide) "↑/↓ to navigate · " else "") + "←/→ to switch · space to toggle · esc to cancel"
            else -> (if (wide) "↑/↓ to navigate · " else "") + "←/→ to switch · enter to select · esc to cancel"
        }
        return out
    }

    /** "  Ask  A ✔   B   Submit", wrapped item by item onto a row of its own that starts with three spaces. */
    private fun bar(ansi: Boolean): List<String> {
        val items = qs.mapIndexed { i, q -> q.header + if (answered(i)) " ✔" else "" } + "Submit"
        val rows = mutableListOf("  Ask  " + items[0])
        val starts = mutableListOf(0 to 7)
        for (k in 1 until items.size) {
            if (rows.last().length + 3 + items[k].length > width - 2) { rows += "   " + items[k]; starts += rows.lastIndex to 3 }
            else { starts += rows.lastIndex to rows.last().length + 3; rows[rows.lastIndex] = rows.last() + "   " + items[k] }
        }
        if (!ansi) return rows
        val (row, at) = starts[tab]
        val plain = rows[row]
        val end = at + items[tab].length
        rows[row] = plain.substring(0, at - 1) + "\u001B[1;7m" + (plain.substring(at - 1, end) + " ") + "\u001B[0m" +
            (if (end < plain.length) plain.substring(end + 1) else "")
        return rows
    }

    /** The whole screen: some transcript, a blank row, then the dialog. */
    fun screen(ansi: Boolean = true): String = (listOf("● Working on the plan.", "") + dialog(ansi)).joinToString("\n")

    /** The transcript after Submit, as Claude Code prints it. */
    fun receipt(): String {
        val out = mutableListOf("● Answered Claude's questions:")
        var first = true
        qs.forEachIndexed { i, q ->
            val a = submitted?.get(i) ?: return@forEachIndexed
            wrap("· ${q.question} → $a", width - 7).forEachIndexed { k, line ->
                out += (if (k == 0 && first) "  ⎿  " else "     ") + line
            }
            first = false
        }
        out += ""
        out += "● done"
        return out.joinToString("\n")
    }

    /** The result Claude's log records for the call: every answered question, quoted as given, in order. */
    fun toolResult(): String = "Your questions have been answered: " + qs.indices.mapNotNull { i ->
        submitted?.get(i)?.let { "\"${qs[i].question}\"=\"$it\"" }
    }.joinToString(", ") + ". You can now continue with these answers in mind."

    companion object {
        fun wrap(text: String, limit: Int): List<String> {
            val out = mutableListOf<String>()
            var line = ""
            for (w in text.split(" ").filter { it.isNotEmpty() }) {
                line = when {
                    line.isEmpty() -> w
                    line.length + 1 + w.length <= limit -> "$line $w"
                    else -> { out += line; w }
                }
            }
            if (line.isNotEmpty()) out += line
            return out
        }
    }
}
