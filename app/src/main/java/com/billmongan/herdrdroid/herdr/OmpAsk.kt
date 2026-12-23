package com.billmongan.herdrdroid.herdr

/**
 * 2.2.7 (the user: "fix herdrdroid 2.2.7 omp question parsing to not get stuck and to show the whole
 * question"): Oh My Pi's (and pi's) multi-question Ask dialog, a box headed "Ask · N of M answered".
 * Under a lead paragraph each question is numbered. The one being answered is drawn in full, its
 * options as "◉"/"○" rows ending with "Other:  type your own", the highlight "❯" on one of them;
 * an answered one ("✓ N.") is folded to one line of shortened options, its choice marked "✓". A
 * "Submit" row ends the box. On the card: the lead and every question in full as far as the
 * dialog shows it, the open question's options in full, "Other" as a typed answer (the highlight
 * moved there, the text typed, Enter), and, once every question is answered, Submit; Esc cancels.
 */
object OmpAsk {
    /** What identifies the dialog across reads, and where its highlight is. */
    data class State(val questions: List<String>, val answered: Int, val total: Int, val onSubmit: Boolean,
        /** Each question's chosen answer as the dialog shows it (a typed Other with its text); Submit is bound to these. */
        val answers: List<String?> = emptyList(),
        /** Where each chosen answer sits among its question's options (0-based), when the dialog shows it. */
        val answerAt: List<Int?> = emptyList(),
        /** Which question holds the highlight (0-based), when one does. */
        val openAt: Int? = null,
        /** 2.2.32: where every chosen answer of each question sits; a checkbox question can have several, its [answers] one per line. */
        val picksAt: List<List<Int>> = answerAt.map { listOfNotNull(it) },
        /** 2.2.33: the box is taller than its place on the screen; [part] while only the rows on it are known ([OmpAskWhole]). */
        val tall: Boolean = false, val part: Boolean = false) {
        val hasAllQuestions: Boolean get() = total > 0 && questions.size == total && answered in 0..total
        val allAnswered: Boolean get() = hasAllQuestions && answered == total
        /**
         * Codex's review: every answer can be told apart on screen: each question shows a chosen
         * option at a known place, and none is a typed Other (its text can change past the point
         * where the dialog cuts it off, unseen). Only then is Submit offered from the card.
         */
        val verifiable: Boolean get() = hasAllQuestions && answers.size == questions.size && answerAt.size == questions.size &&
            answers.all { it != null && it.lines().all { a -> a.removeSuffix("…").isNotBlank() && !isTypedAnswerChoice(a) } } && answerAt.all { it != null }
    }

    data class Question(val number: Int, val text: String, val answered: Boolean, val options: List<String>,
        val chosen: String?, val expanded: Boolean, val cursor: Int?, val chosenAt: Int? = null,
        /** 2.2.32: every ticked option, and whether the options are drawn as checkboxes ("☐"/"☑"). */
        val picks: List<Int> = listOfNotNull(chosenAt), val boxes: Boolean = false)

    data class Dialog(val lead: List<String>, val questions: List<Question>, val answered: Int, val total: Int, val onSubmit: Boolean,
        /** 2.2.12: text under the questions ("Reason: ..."), shown on the card after them. */
        val notes: List<String> = emptyList(),
        /** 2.2.12: false for the html-form layout, whose questions carry no "Q1:" or "1." number. */
        val numbered: Boolean = true,
        /** False when the screen does not show which row receives the next key. */
        val focusVisible: Boolean = true)

    /**
     * The same answers in two reads (Grok's review: strictly). Each question's choice must sit at
     * the same place among its options, and read the same: equal, both shortened the same way, or
     * one shortened ("Leave as CHECK-F…") from exactly the other's full text. Two different answers
     * that only share the shortened part's start never match when they sit at different places. A
     * typed Other that differs only after the point where the dialog cuts it can't be seen on the
     * screen; the place check is the most the screen can prove there.
     */
    fun sameAnswers(a: State, b: State): Boolean = a.verifiable && b.verifiable && a.answers.size == b.answers.size &&
        a.answers.indices.all { i ->
            val x = a.answers[i]!!; val y = b.answers[i]!!
            fun fits(short: String, full: String) = short.endsWith("…") && !full.endsWith("…") &&
                short.removeSuffix("…").trimEnd().isNotEmpty() && full.startsWith(short.removeSuffix("…").trimEnd())
            val xs = x.lines(); val ys = y.lines()
            a.answerAt[i] == b.answerAt[i] && a.picksAt.getOrNull(i) == b.picksAt.getOrNull(i) && xs.size == ys.size &&
                xs.indices.all { xs[it] == ys[it] || fits(xs[it], ys[it]) || fits(ys[it], xs[it]) }
        }

    /** The card's action that moves the highlight to Submit, checking each step, and presses Enter there. */
    const val SUBMIT = "omp-ask:submit"
    const val SUBMIT_LABEL = "Submit all answers"
    const val CANCEL_LABEL = "Cancel the questions (Esc)"
    /** A typed answer (or one the app can't place) is never submitted from the card. */
    const val TERMINAL_SUBMIT = "Submit these answers in the terminal: one of them is typed text, or can't be checked in full from here."

    /**
     * 2.2.12: "Ask · N of M answered" over several questions; a single question's box is headed
     * "Ask" alone (omp 19.1.1's html-form dialog), either with a "(30s)" countdown when it has a
     * timeout. The finished tool's own box ("╭─── ? Ask ───") is history and never matches.
     */
    private val HEADER = Regex("""^\s*╭─+\s*Ask(?:\s*·\s*(\d+)\s+of\s+(\d+)\s+answered)?(?:\s*\(\d+s\))?\s*─*╮\s*$""")
    /** 2.2.12, the html-form layout: an option row, its "❯" focus or two spaces, then "◉"/"○". */
    private val FORM_OPTION = Regex("""^(❯ |  )([◉○☑☐])\s+(.+)$""")
    /** 2.2.12, the html-form layout: a folded question at the margin, "✓" answered or "○" not yet. */
    private val FORM_FOLDED = Regex("""^([✓○])\s+(.+)$""")
    /** 2.2.18: the 19.4 single-question Ask option row at the margin, "○"/"◉" with no "❯" marker. */
    private val RECOMMEND_OPTION = Regex("""^([◉○])\s+(.+)$""")
    /** 2.2.18: the 19.4 box's own "▲ ..." hint under the options, ignored (not part of the question). */
    private val RECOMMEND_FOOTER = Regex("""^▲\s.*$""")
    private val QUESTION = Regex("""^([✓○]\s+)?(?:Q(\d+):|(\d+)\.)\s+(.+)$""")
    private val OPTION = Regex("""^(❯\s+)?([◉○])\s+(.+)$""")
    private val SUBMIT_ROW = Regex("""^(❯\s+)?Submit$""")

    private fun MatchResult.questionNumber(): Int? =
        groupValues[2].ifEmpty { groupValues[3] }.toIntOrNull()

    private fun clean(s: String) = s.replace(Regex("""\s{2,}"""), " ").trim()

    /**
     * 2.2.12: the Other row with its field empty: its placeholder shows ("Other: type your own", drawn
     * "Other:  type your own" with the field's cursor while focused). Text typed there goes in whole.
     */
    fun isEmptyOther(label: String): Boolean = unticked(label).equals("Other: type your own", ignoreCase = true)

    /** 2.2.15: the Other row with its field opened by Space and still empty (Oh My Pi 19.3.0: "Other:"). */
    fun isOpenEmptyOther(label: String): Boolean = unticked(label).equals("Other:", ignoreCase = true)

    /** 2.2.15: an Other row text can go into: its placeholder showing, or its field open and empty. */
    fun isFreeOther(label: String): Boolean = isEmptyOther(label) || isOpenEmptyOther(label)

    /** [label] without the card's tick ("[x] "), its spaces single (2.2.32). */
    fun unticked(label: String): String = clean(label).replace(Regex("""^\[[x ]\] """), "")

    /** 2.2.32: whether row [row] of the open question in [state] is chosen and holds exactly [label], a typed answer read back. */
    fun holds(state: State, row: Int, label: String): Boolean {
        val at = state.openAt ?: return false
        val pick = state.picksAt.getOrNull(at)?.indexOf(row)?.takeIf { it >= 0 } ?: return false
        return state.answers.getOrNull(at)?.lines()?.getOrNull(pick)?.let(::clean) == clean(label)
    }

    /**
     * The rows Oh My Pi and pi draw under a live dialog, by their exact shapes (Grok's review):
     * the dialog's own "⎋ <what it asks>" row; Oh My Pi's status row (a glyph, then " > " segments
     * with the "📁 <folder>" one, then the "▶───" gauge to the row's end); its "╰─" editor corner;
     * and pi's pair of a folder row directly over its token row ("0.0%/128k …"). Anything else
     * under the box (a lone path, other text with a gauge in it) makes the box history.
     */
    private val DIALOG_ROW = Regex("""^⎋ \S.*$""")
    // 2.2.12: the gauge shows a decimal while the context is nearly empty ("▶─0.0%───").
    private val OMP_STATUS = Regex("""^\S{1,2}( \S+)? > (?:.* > )?📁 \S+ (?:> .* )?▶─[─0-9.%kKmM╎┃]*$""")
    private val OMP_CORNER = Regex("""^╰─$""")
    // pi's token row, with its optional ↑/↓/R/CH stats first: "↑2.5M ↓94k R10M CH0.0% 36.4%/128k (auto) …".
    private val PI_TOKENS = Regex("""^(?:(?:↑|↓|R|CH)[0-9.]+[kKMG%]?\s+)*\d+(\.\d+)?%/\d+k\b.*$""")
    private val PI_FOLDER = Regex("""^~?/\S*$""")

    internal fun onlyStatusRows(rows: List<String>): Boolean {
        val r = rows.map { it.trim() }.filter { it.isNotEmpty() }
        return r.indices.all { i ->
            val t = r[i]
            DIALOG_ROW.matches(t) || OMP_STATUS.matches(t) || OMP_CORNER.matches(t) || PI_TOKENS.matches(t) ||
                (PI_FOLDER.matches(t) && r.getOrNull(i + 1)?.let(PI_TOKENS::matches) == true)
        }
    }

    fun parse(plain: String): Dialog? {
        val lines = plain.lines()
        val top = lines.indexOfLast { HEADER.matches(it) }
        if (top < 0) return null
        val h = HEADER.matchEntire(lines[top])!!
        val counted = h.groupValues[1].isNotEmpty()
        val answeredCount = if (counted) h.groupValues[1].toIntOrNull() ?: return null else -1
        val total = if (counted) h.groupValues[2].toIntOrNull() ?: return null else 1
        val bottom = (top + 1 until lines.size).firstOrNull { lines[it].trimStart().startsWith("╰") } ?: return null
        // Grok's review: only a live dialog, the bottom-most thing on screen: under it only blank
        // rows and the agent's own status rows. An old box above newer output is history.
        if (!onlyStatusRows(lines.drop(bottom + 1))) return null
        val rows = lines.subList(top + 1, bottom).map { r ->
            val t = r.trim()
            if (!t.startsWith("│") || !t.endsWith("│") || t.length < 2) return null
            t.removePrefix("│").removeSuffix("│").removePrefix(" ").trimEnd()
        }
        return parseNumbered(rows, answeredCount, total) ?: parseForm(rows, answeredCount, total) ?: parseRecommend(rows)
    }

    /** The dialog whose questions are numbered ("Q1:", "1."), as 2.2.7 and 2.2.8 read it. */
    private fun parseNumbered(rows: List<String>, answeredCount: Int, total: Int): Dialog? {
        if (answeredCount < 0) return null
        val lead = mutableListOf<String>()
        var para = StringBuilder()
        val questions = mutableListOf<Question>()
        var onSubmit = false
        var submitSeen = false
        // The question being read: its text, and what follows it.
        var num = 0; var text = StringBuilder(); var answered = false; var foldedPending = false
        var options = mutableListOf<String>(); var chosen: String? = null; var cursor: Int? = null; var chosenAt: Int? = null
        var radios = false; var folded = false; var open = false
        fun close() {
            if (!open) return
            val chosenText = chosenAt?.let(options::getOrNull) ?: chosen
            questions += Question(num, clean(text.toString()), answered, options.map(::clean), chosenText?.let(::clean), radios, cursor, chosenAt)
            open = false
        }
        // 2.2.8 (the user: "make sure all the question text is visible and well formatted especially
        // code"): a fenced block in the lead keeps its rows, indentation and blank rows, joined by
        // newlines, so the card shows it as code instead of one line of words.
        var fence: StringBuilder? = null
        var fenceCol = 0
        // 2.2.8: rows indented four or more columns past the lead's margin right after a blank row
        // (code drawn as Markdown, without fences) as a fenced block of their own.
        var code: StringBuilder? = null
        var codeCol = 0
        var lastBlank = false
        for (row in rows) {
            val t = row.trim()
            val pad = row.takeWhile { it == ' ' }.length
            if (code != null) {
                if (t.isNotEmpty() && pad >= 4) { code.append('\n').append(row.drop(minOf(codeCol, pad)).trimEnd()); continue }
                lead += "```\n$code\n```"; code = null
            }
            if (questions.isEmpty() && !open && fence == null && lastBlank && t.isNotEmpty() && pad >= 4 && para.isEmpty() &&
                lead.isNotEmpty() && !isFenceRow(t)) {
                code = StringBuilder(row.drop(pad).trimEnd()); codeCol = pad; lastBlank = false; continue
            }
            lastBlank = t.isEmpty()
            // An unclosed fence ends at the first question, which is never code.
            if (fence != null && !row.startsWith(" ") && QUESTION.matchEntire(t)?.questionNumber() == 1) { lead += fence.toString(); fence = null }
            if (questions.isEmpty() && !open && (fence != null || isFenceRow(t))) {
                val f = fence
                if (f == null) {
                    if (para.isNotEmpty()) { lead += clean(para.toString()); para = StringBuilder() }
                    fenceCol = row.indexOfFirst { it != ' ' }
                    fence = StringBuilder(t)
                } else {
                    f.append('\n').append(row.drop(minOf(fenceCol, row.takeWhile { it == ' ' }.length)).trimEnd())
                    if (isFenceRow(t)) { lead += f.toString(); fence = null }
                }
                continue
            }
            if (t.isEmpty()) {
                if (questions.isEmpty() && !open && para.isNotEmpty()) { lead += clean(para.toString()); para = StringBuilder() }
                continue
            }
            val submit = SUBMIT_ROW.matchEntire(t)
            if (submit != null) { close(); submitSeen = true; onSubmit = submit.groupValues[1].isNotEmpty(); continue }
            val q = if (!row.startsWith(" ")) QUESTION.matchEntire(t) else null
            val number = q?.let { it.questionNumber() ?: return null }
            if (q != null && number != null && number == (if (open) num else questions.lastOrNull()?.number ?: 0) + 1) {
                close()
                if (para.isNotEmpty()) { lead += clean(para.toString()); para = StringBuilder() }
                num = number
                text = StringBuilder(q.groupValues[4])
                answered = q.groupValues[1].startsWith("✓")
                foldedPending = q.groupValues[1].startsWith("○")
                options = mutableListOf(); chosen = null; cursor = null; chosenAt = null; radios = false; folded = false; open = true
                continue
            }
            if (!open) {
                if (questions.isNotEmpty() || submitSeen) return null
                if (para.isNotEmpty()) para.append(' ')
                para.append(t)
                continue
            }
            val o = OPTION.matchEntire(t)
            if (o != null && !folded) {
                if (o.groupValues[1].isNotEmpty()) cursor = options.size
                if (o.groupValues[2] == "◉") { chosen = o.groupValues[3]; chosenAt = options.size }
                options += o.groupValues[3]
                radios = true
                continue
            }
            val parts = t.split(Regex("""\s{3,}"""))
            if ((answered || foldedPending) && !radios && options.isEmpty() &&
                (parts.size >= 2 || t.startsWith("✓ ") || t.contains('…'))) {
                // A folded question shows its shortened options on one line and marks a chosen option.
                parts.forEach { p ->
                    val c = p.removePrefix("✓").trim()
                    if (p.startsWith("✓")) { chosen = c; chosenAt = options.size }
                    options += c
                }
                folded = true
                continue
            }
            // A wrapped line: the question's text, or the last option's.
            if (options.isEmpty()) text.append(' ').append(t)
            else if (radios) options[options.size - 1] = options.last() + " " + t
            else return null
        }
        close()
        fence?.let { lead += it.toString() }
        code?.let { lead += "```\n$it\n```" }
        if (questions.isEmpty() || !submitSeen) return null
        if (questions.map { it.number } != (1..questions.size).toList()) return null
        return Dialog(lead, questions, answeredCount, total, onSubmit)
    }

    /**
     * 2.2.12 (the user: the omp Ask card showed only the last line of the question): omp 19.1.1's
     * html-form dialog. A question is its legend at the margin, wrapped over as many rows as it
     * takes, then its options ("❯ ◉ …" / "  ○ …", a wrapped option going on four columns in), the
     * last one "Other: type your own" (drawn "Other:  type your own", with its empty field's cursor,
     * while it has the focus). Another question is folded to "○ <question>" or "✓ <question>" over a
     * row of its shortened options. Text at the margin after a blank row is a note ("Reason: …").
     * "Submit" ends the box. Rows of any other shape (a text field) are refused. 2.2.32 (Oh My Pi 19.6.1): a question
     * with several answers draws its options "☐"/"☑", a folded question's wrapped text goes on two columns in, and its
     * row of shortened options can wrap too.
     */
    internal fun parseForm(rows: List<String>, answeredCount: Int, total: Int): Dialog? {
        // A numbered dialog the numbered reading refused is never read again without its numbers.
        if (rows.any { !it.startsWith(" ") && QUESTION.matches(it.trim()) }) return null
        val lead = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val questions = mutableListOf<Question>()
        val para = mutableListOf<String>()
        var onSubmit = false
        var submitSeen = false
        // The open question being read.
        var text: String? = null
        var options = mutableListOf<String>(); var cursor: Int? = null; var picks = mutableListOf<Int>(); var boxes = false
        var lastOption = false
        // A folded question waiting for its row of shortened options.
        var foldedText: StringBuilder? = null; var foldedDone = false; val summary = mutableListOf<String>()
        fun answer(opts: List<String>, at: List<Int>) = at.joinToString("\n") { clean(opts[it]) }.ifEmpty { null }
        fun flushPara() {
            if (para.isEmpty()) return
            (if (questions.isEmpty() && text == null && foldedText == null) lead else notes) += clean(para.joinToString(" "))
            para.clear()
        }
        fun closeOpen() {
            val q = text ?: return
            questions += Question(questions.size + 1, clean(q), picks.isNotEmpty(), options.map(::clean), answer(options, picks), true, cursor, picks.firstOrNull(), picks, boxes)
            text = null; options = mutableListOf(); cursor = null; picks = mutableListOf(); boxes = false; lastOption = false
        }
        fun closeFolded() {
            val q = foldedText ?: return
            val opts = summary.map { it.removePrefix("✓").trim() }
            val at = summary.indices.filter { summary[it].startsWith("✓") }
            questions += Question(questions.size + 1, clean(q.toString()), foldedDone, opts.map(::clean), answer(opts, at), false, null, at.firstOrNull(), at)
            foldedText = null; summary.clear()
        }
        for (row in rows) {
            val t = row.trim()
            if (submitSeen) { if (t.isEmpty()) continue else return null }
            if (t.isEmpty()) {
                if (foldedText != null) closeFolded()
                if (text != null && options.isNotEmpty()) closeOpen()
                flushPara()
                lastOption = false
                continue
            }
            val submit = SUBMIT_ROW.matchEntire(t)
            if (submit != null && (row.startsWith("  ") || row.startsWith("❯ "))) {
                if (foldedText != null) closeFolded()
                closeOpen(); flushPara()
                submitSeen = true; onSubmit = submit.groupValues[1].isNotEmpty()
                continue
            }
            val o = FORM_OPTION.matchEntire(row)
            if (o != null) {
                if (foldedText != null) return null
                if (text == null) {
                    if (para.isEmpty()) return null
                    text = para.joinToString(" "); para.clear()
                } else if (para.isNotEmpty()) return null
                if (o.groupValues[1] == "❯ ") { if (cursor != null) return null; cursor = options.size }
                val box = o.groupValues[2] in "☑☐"
                if (options.isEmpty()) boxes = box else if (boxes != box) return null
                if (o.groupValues[2] in "◉☑") { if (!box && picks.isNotEmpty()) return null; picks += options.size }
                options += o.groupValues[3]
                lastOption = true
                continue
            }
            if (row.startsWith("    ") && lastOption && options.isNotEmpty()) {
                // A wrapped option label (the chosen one included, by its place).
                options[options.size - 1] = options.last() + " " + t
                continue
            }
            if (foldedText != null && row.startsWith("  ") && !row.startsWith("    ")) {
                if (row.startsWith("   ")) summary += t.split(Regex("""\s{3,}""")) else if (summary.isEmpty()) foldedText!!.append(' ').append(t) else return null
                continue
            }
            // 2.2.33: a list in the text above the question; its wrapped rows go on two columns in.
            if (questions.isEmpty() && text == null && foldedText == null && (t.startsWith("• ") || row.startsWith(" ") && para.firstOrNull()?.startsWith("• ") == true)) {
                if (t.startsWith("• ")) flushPara()
                para += t
                continue
            }
            if (row.startsWith(" ")) return null
            val f = FORM_FOLDED.matchEntire(row)
            if (f != null) {
                if (foldedText != null) closeFolded()
                closeOpen(); flushPara()
                foldedText = StringBuilder(f.groupValues[2]); foldedDone = f.groupValues[1] == "✓"
                continue
            }
            if (foldedText != null) { if (summary.isNotEmpty()) return null; foldedText!!.append(' ').append(t); continue }
            if (text != null && options.isNotEmpty()) {
                // Text right under the options, with no blank row: refused rather than guessed at.
                return null
            }
            para += t
        }
        if (foldedText != null) closeFolded()
        closeOpen(); flushPara()
        if (questions.isEmpty() || !submitSeen || questions.count { it.expanded } > 1) return null
        val answered = if (answeredCount >= 0) answeredCount else questions.count { it.chosen != null }
        return Dialog(lead, questions, answered, total, onSubmit, notes, numbered = false)
    }

    /**
     * 2.2.18 (card hd2218-omp-ask-render, the user: "Omp still can't render the question in 2.2.17"):
     * oh-my-pi 19.4's single-question Ask box. Its question sits at the margin, then a blank row,
     * then margin-less "○"/"◉" option rows with no "❯" focus marker and no "Submit" row. The "◉"
     * row records the checked choice, but does not prove which row receives the next key; the
     * question therefore uses terminal review. Under the options a wrapped "Recommendation:"
     * paragraph is a note, and the box's "▲ ..." footer is ignored. The older 19.1.1/19.3.0 layouts
     * (a "❯" marker and a "Submit" row) are read by [parseForm]; this reading is only tried once
     * both of those have refused the box.
     */
    private fun parseRecommend(rows: List<String>): Dialog? {
        // A stray focus/fold marker means this is another or mixed layout; never guess its key target.
        if (rows.any { it.startsWith("❯") || it.startsWith("✓") || SUBMIT_ROW.matches(it.trim()) }) return null
        val firstOption = rows.indexOfFirst { RECOMMEND_OPTION.matches(it) }
        if (firstOption <= 0) return null
        val question = clean(rows.subList(0, firstOption).filter { it.isNotBlank() }.joinToString(" "))
        if (question.isEmpty()) return null
        val options = mutableListOf<String>()
        var chosen: String? = null
        var chosenAt: Int? = null
        var i = firstOption
        while (i < rows.size) {
            val o = RECOMMEND_OPTION.matchEntire(rows[i]) ?: break
            val label = o.groupValues[2].trim()
            if (o.groupValues[1] == "◉") {
                if (chosenAt != null) return null
                chosen = label
                chosenAt = options.size
            }
            options += label
            i++
        }
        if (options.isEmpty()) return null
        // The 19.4 box always ends with omp's own "▲ ..." hint under the options; without it this is
        // some other box, not the 19.4 Ask.
        val rest = rows.subList(i, rows.size)
        if (rest.none { RECOMMEND_FOOTER.matches(it.trim()) }) return null
        val notes = mutableListOf<String>()
        var para = StringBuilder()
        for (row in rest) {
            val t = row.trim()
            when {
                t.isEmpty() -> if (para.isNotEmpty()) { notes += clean(para.toString()); para = StringBuilder() }
                RECOMMEND_FOOTER.matches(t) -> if (para.isNotEmpty()) { notes += clean(para.toString()); para = StringBuilder() }
                else -> para.append(if (para.isEmpty()) t else " $t")
            }
        }
        if (para.isNotEmpty()) notes += clean(para.toString())
        return Dialog(emptyList(), listOf(Question(1, question, false, options, chosen, true,
            cursor = null, chosenAt = chosenAt)), 0, 1, false, notes, numbered = false, focusVisible = false)
    }

    /** The card for the dialog on [plain], or null when there is none (or it isn't all on screen). */
    fun prompt(plain: String): Prompt? = promptCore(plain)?.also { it.dialogRows = boxRows(plain) }

    /**
     * 2.2.12 (review of omp-ask2): the box's own rows under its header, as the approval box has them
     * ([Prompt.dialogRows]), so the send guard reads those and the rows under them, not the header's
     * "(30s)" countdown. The header's answered count shows again in the rows (the ticks on the questions).
     */
    private fun boxRows(plain: String): DialogRows? {
        val lines = plain.lines()
        val top = lines.indexOfLast { HEADER.matches(it) }
        if (top < 0) return null
        val bottom = (top + 1 until lines.size).firstOrNull { lines[it].trimStart().startsWith("╰") } ?: return null
        return DialogRows((top + 1..bottom).map { cardRegionRow(lines[it]) }, emptyList())
    }

    /** 2.2.33: the live Ask box on [plain], the bottom-most thing on the screen, or null. */
    internal fun box(plain: String): OmpAskWhole.Box? {
        val screen = plain.lines()
        val start = screen.indexOfLast { HEADER.matches(it) }
        if (start < 0) return null
        val end = (start + 1 until screen.size).firstOrNull { screen[it].trimStart().startsWith("╰") } ?: return null
        if (!onlyStatusRows(screen.drop(end + 1))) return null
        val box = screen.subList(start + 1, end).map { it.trim() }
        if (box.isEmpty() || box.any { it.length < 2 || !it.startsWith("│") || !it.endsWith("│") }) return null
        val scrolled = box.count { RAIL.containsMatchIn(it) } >= 2 && box.any(THUMB::containsMatchIn)
        val head = HEADER.matchEntire(screen[start])!!.groupValues
        return OmpAskWhole.Box(box.map { (if (scrolled) it.replace(RAIL, "") else it.removeSuffix("│")).removePrefix("│").removePrefix(" ").trimEnd() },
            head[1].toIntOrNull(), head[2].toIntOrNull() ?: 1, scrolled && THUMB.containsMatchIn(box[0]), scrolled)
    }

    private val RAIL = Regex("""[█│] ?│\s*$""")
    private val THUMB = Regex("""█ ?│\s*$""")

    private fun promptCore(plain: String): Prompt? {
        val box = box(plain)
        if (box?.scrolled == true) return OmpAskWhole.of(box)?.let(::promptOf)?.takeIf { it.selected != null }?.let { it.copy(ompAsk = it.ompAsk!!.copy(tall = true)) } ?: partOf(box)
        val d = parse(plain)
        val focusUnknown = d?.focusVisible == false
        val rows = box?.rows.orEmpty().filter(String::isNotBlank)
        // A checked answer without visible keyboard focus cannot prove which row gets Enter.
        // Keep this live 19.4 box in terminal review rather than guessing.
        if (box != null && (focusUnknown || d == null && rows.none { SUBMIT_ROW.matches(it.trim()) })) return Prompt(
            if (focusUnknown) "This Ask list has no visible focus. Open Terminal to choose safely."
            else "This Ask list is incomplete. Open Terminal to see all choices.", emptyList(), region = rows, terminalReview = true)
        return d?.let(::promptOf)
    }

    /** 2.2.33: the choice for a typed answer while the rest of the choices are not read yet; the app reads them, then types. */
    const val OTHER_UNREAD = "omp-ask:other"

    /**
     * 2.2.33: the card of an Ask taller than its box before the rest of it is known ([OmpAskWhole]): the rows that show, to
     * answer as they stand, and a typed answer.
     */
    private fun partOf(box: OmpAskWhole.Box): Prompt {
        val rows = OmpAskWhole.options(box.rows)
        val focus = rows.indexOfFirst { it.focused }.takeIf { it >= 0 && rows.count { r -> r.focused } == 1 }
        val above = box.rows.subList(0, rows.firstOrNull()?.at ?: box.rows.size)
        val paras = mutableListOf<MutableList<String>>(mutableListOf())
        above.forEach { if (it.isBlank()) paras += mutableListOf<String>() else paras.last() += it.trim() }
        val texts = paras.filter { it.isNotEmpty() }.map { clean(it.joinToString(" ")) }.filterNot { SUBMIT_ROW.matches(it) }
        val heading = texts.lastOrNull() ?: "Oh My Pi is asking a question."
        // The last row can be cut by the end of the box.
        fun label(r: OmpAskWhole.Row) = clean(r.text).let { t -> (if (!r.box) t else if (r.picked) "[x] $t" else "[ ] $t") }
        val choices = buildList {
            if (focus != null) rows.forEachIndexed { i, r -> add(Choice(label(r), (i + 1).toString(), false)) }
            if (none { isTypedAnswerChoice(it.label) }) add(Choice("Other: type your own", OTHER_UNREAD, false))
            add(Choice(CANCEL_LABEL, "esc", false))
        }
        val picks = rows.indices.filter { rows[it].picked }
        val state = State(listOf(heading), box.answered ?: 0, box.total, focus == null && box.rows.any { it.trim() == "❯ Submit" },
            listOf(picks.joinToString("\n") { clean(rows[it].text) }.ifEmpty { null }), listOf(picks.firstOrNull()), 0.takeIf { focus != null }, listOf(picks), tall = true, part = true)
        return Prompt(heading, choices, selected = focus?.let { (it + 1).toString() }, multi = rows.firstOrNull()?.box == true,
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, heading)) + texts.dropLast(1).map { QBlock(QKind.TEXT, it) }),
            ompAsk = state)
    }

    private fun promptOf(d: Dialog): Prompt {
        // The open question, when the highlight is on one of its options (only then can its keys be worked out).
        val current = d.questions.firstOrNull { it.expanded && it.cursor != null }
        val state = State(d.questions.map { "${it.number}. ${it.text}" }, d.answered, d.total, d.onSubmit,
            d.questions.map { it.chosen }, d.questions.map { it.chosenAt }, d.questions.indexOf(current).takeIf { it >= 0 },
            d.questions.map { it.picks })
        val tabs = d.questions.map { QTab(it.text, it.answered, current == it && !d.onSubmit) } +
            QTab("Submit", false, d.onSubmit, submit = true)
        fun title(q: Question) = if (d.numbered) "${q.number}. ${q.text}" else q.text
        val others = d.questions.filter { it != current }.map { q ->
            "${if (q.answered) "✓ " else ""}${title(q)}" + when {
                q.answered && q.chosen != null -> ": ${q.chosen.replace("\n", ", ")}"
                q.expanded -> " (" + q.options.joinToString(" / ") + ")"
                else -> ""
            }
        }
        val extra = buildList {
            if (state.allAnswered && state.verifiable) add(Choice(SUBMIT_LABEL, SUBMIT, false))
            add(Choice(CANCEL_LABEL, "esc", false))
        }
        // A clipped or inconsistent question count cannot prove which choice a key would answer.
        // Escape can still cancel an otherwise recognized box.
        if (!state.hasAllQuestions || current == null || d.onSubmit) {
            val heading = when {
                state.allAnswered && state.verifiable -> "Submit all answers?"
                state.allAnswered -> TERMINAL_SUBMIT
                else -> "Answer the remaining questions in the terminal, or cancel them."
            }
            return Prompt(heading, extra, parts = QuestionParts(tabs, listOf(QBlock(QKind.HEADING, heading)) +
                d.lead.map { QBlock(QKind.TEXT, it) } + others.map { QBlock(QKind.TEXT, it) } + d.notes.map { QBlock(QKind.TEXT, it) }), ompAsk = state)
        }
        val heading = title(current)
        val choices = current.options.mapIndexed { i, label ->
            Choice(if (!current.boxes) label else if (i in current.picks) "[x] $label" else "[ ] $label", (i + 1).toString(), false)
        } + extra
        return Prompt(heading, choices, selected = (current.cursor!! + 1).toString(), multi = current.boxes,
            parts = QuestionParts(tabs, listOf(QBlock(QKind.HEADING, heading)) + d.lead.map { QBlock(QKind.TEXT, it) } +
                others.map { QBlock(QKind.TEXT, it) } + d.notes.map { QBlock(QKind.TEXT, it) }), ompAsk = state)
    }

    // ---- 2.2.12 (the user: omp's form Ask showed as an odd card labelled "Ask"): a form with one text field.

    /**
     * Oh My Pi 19.1.1's html-form Ask with one single-line text field, as dialog.ts draws it: a title,
     * the field's name ("❯ message" while it has the focus), its value on the row under it ("  │ …"),
     * then Submit. Keys, from dialog.ts and its input: the field takes typed characters at its cursor,
     * which starts at the beginning of the value (so typing goes in front of it); Ctrl+E then Ctrl+U
     * empty it; Enter in the field submits (one field); Up and Down move between the field and Submit;
     * Esc hands the keys to the composer (it does not cancel), where a typed message and Enter skip the form.
     */
    data class FormState(val title: String, val field: String, val value: String,
        /** The value row is full to the box's edge: the value may go on past it. */
        val clipped: Boolean)

    const val FORM_SUBMIT = "omp-form:submit"
    const val FORM_EDIT = "omp-form:edit"
    const val FORM_SKIP = "omp-form:skip"
    const val FORM_SUBMIT_LABEL = "Submit as shown"
    const val FORM_SKIP_LABEL = "Skip (send a reply instead)"
    fun formEditLabel(field: String) = "Type a new $field"

    private val FORM_FIELD = Regex("""^(❯ |  )([^\s◉○✓].*)$""")
    private val FORM_VALUE = Regex("""^  │(?: (.*))?$""")

    /** The form on [plain], or null when the screen holds no such form whole and live. */
    fun form(plain: String): Prompt? = formCore(plain)?.also { it.dialogRows = boxRows(plain) }

    private fun formCore(plain: String): Prompt? {
        val lines = plain.lines()
        val top = lines.indexOfLast { HEADER.matches(it) }
        if (top < 0) return null
        if (HEADER.matchEntire(lines[top])!!.groupValues[1].isNotEmpty()) return null
        val bottom = (top + 1 until lines.size).firstOrNull { lines[it].trimStart().startsWith("╰") } ?: return null
        if (!onlyStatusRows(lines.drop(bottom + 1))) return null
        val raw = lines.subList(top + 1, bottom).map { it.trim() }
        if (raw.any { it.length < 2 || !it.startsWith("│") || !it.endsWith("│") }) return null
        val rows = raw.map { it.removePrefix("│").removeSuffix("│").removePrefix(" ").trimEnd() }
        val inner = raw.map { it.removePrefix("│").removeSuffix("│") }
        val fieldAt = rows.indexOfFirst { FORM_FIELD.matches(it) && !OPTION.matches(it.trim()) && !SUBMIT_ROW.matches(it.trim()) }
        if (fieldAt < 0 || fieldAt + 1 >= rows.size) return null
        val title = rows.take(fieldAt)
        if (title.any { it.startsWith(" ") || it.isBlank() }) return null
        val v = FORM_VALUE.matchEntire(rows[fieldAt + 1]) ?: return null
        val rest = rows.drop(fieldAt + 2)
        val submitAt = rest.indexOfFirst { SUBMIT_ROW.matches(it.trim()) && (it.startsWith("  ") || it.startsWith("❯ ")) }
        if (submitAt < 0 || rest.withIndex().any { (i, r) -> i != submitAt && r.isNotBlank() }) return null
        val f = FORM_FIELD.matchEntire(rows[fieldAt])!!
        val onField = f.groupValues[1] == "❯ "
        val onSubmit = rest[submitAt].startsWith("❯ ")
        if (onField && onSubmit) return null
        val field = f.groupValues[2].trim()
        val value = v.groupValues[1].trimEnd()
        // The value row's own width: fewer than two blank columns before the edge, and it may go on.
        val clipped = inner[fieldAt + 1].length - inner[fieldAt + 1].trimEnd().length < 2
        val state = FormState(clean(title.joinToString(" ")), field, value, clipped)
        val heading = state.title.ifEmpty { "Ask" }
        val choices = buildList {
            if (!clipped && (onField || onSubmit)) add(Choice(FORM_SUBMIT_LABEL, FORM_SUBMIT, false))
            if (onField || onSubmit) add(Choice(formEditLabel(field), FORM_EDIT, false))
            add(Choice(FORM_SKIP_LABEL, FORM_SKIP, false))
        }
        val shownValue = if (value.isEmpty()) "$field: (empty)" else "$field: $value" + if (clipped) " (may go on past the edge; open Terminal to see it all)" else ""
        return Prompt(heading, choices, selected = if (onField) FORM_EDIT else if (onSubmit) FORM_SUBMIT else null,
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.TEXT, shownValue))), ompForm = state)
    }
}