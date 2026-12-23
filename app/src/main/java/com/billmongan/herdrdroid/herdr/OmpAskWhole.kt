package com.billmongan.herdrdroid.herdr

import org.json.JSONObject

/*
 * 2.2.33: Oh My Pi's Ask taller than its box draws only some of its rows, with a scroll bar at its right side. The card is
 * made from the whole question all the same: from the agent's log (the "ask" call holds it), or from the views read while
 * the highlight moves over the options ([OmpAskScan]). The live screen must show a part of exactly that question, every
 * time, before the whole of it is used, and the highlighted row is always the live one.
 */
internal object OmpAskWhole {
    /** The rows inside a live Ask box, without its frame and scroll bar. [answered] is null when its head has no count. */
    data class Box(val rows: List<String>, val answered: Int?, val total: Int, val atTop: Boolean, val scrolled: Boolean)

    private class Known(val dialog: OmpAsk.Dialog, val fromLog: Boolean)

    private val known = ArrayDeque<Known>()
    private const val MAX = 12

    /** Keeps [d] for the boxes that show a part of it; true when it is new. */
    fun learn(d: OmpAsk.Dialog, fromLog: Boolean): Boolean {
        synchronized(known) {
            if (known.any { it.dialog == d }) return false
            // The same question read again has newer ticks.
            known.removeAll { it.fromLog == fromLog && it.dialog.lead == d.lead && texts(it.dialog) == texts(d) }
            known.addFirst(Known(d, fromLog))
            while (known.size > MAX) known.removeLast()
        }
        PromptMemo.clear()
        return true
    }

    fun clear() = synchronized(known) { known.clear() }

    private fun texts(d: OmpAsk.Dialog) = d.questions.map { q -> flat(q.text) to q.options.filterNot(::isTypedAnswerChoice).map(::flat) }

    private fun flat(s: String) = buildString { s.forEach { if (it.isLetterOrDigit()) append(it.lowercaseChar()) } }

    private val OPTION = Regex("""^(❯ |  )([◉○☑☐])\s+(.+)$""")

    /** An option row of the box and the rows its text goes on in. */
    data class Row(val at: Int, val focused: Boolean, val picked: Boolean, val box: Boolean, val text: String, val end: Int)

    fun options(rows: List<String>): List<Row> {
        val out = mutableListOf<Row>()
        for ((i, r) in rows.withIndex()) {
            val m = OPTION.matchEntire(r)
            if (m != null) out += Row(i, m.groupValues[1] == "❯ ", m.groupValues[2] in "◉☑", m.groupValues[2] in "☑☐", m.groupValues[3], i)
            else if (out.isNotEmpty() && out.last().end == i - 1 && r.startsWith("    ")) out[out.lastIndex] = out.last().let { it.copy(text = it.text + " " + r.trim(), end = i) }
        }
        return out
    }

    /** The whole dialog that [box] shows a part of, with the live highlight and ticks; null when none is proven, or two are. */
    fun of(box: Box): OmpAsk.Dialog? {
        val all = synchronized(known) { known.toList() }.sortedByDescending { it.fromLog }
        // The log's words are the agent's own; a view read off the screen says the same with the row ends cut.
        val fits = all.mapNotNull { k -> (onto(k, box) ?: folded(k, box))?.let { k to it } }.distinctBy { texts(it.second) }
        if (fits.isEmpty()) ofFolds(box)?.let { return it }
        val (from, live) = fits.singleOrNull() ?: return null
        if (!from.fromLog && live.questions.any { it.boxes } && from.dialog.questions.map { it.picks } != live.questions.map { it.picks }) synchronized(known) {
            known.remove(from)
            known.addFirst(Known(live, false))
        }.also { PromptMemo.clear() }
        return live
    }

    /** A question that the box shows folded, whole: its text and the shortened answers under it, the chosen ones after "✓". */
    private class Fold(val text: String, val answers: List<String>) {
        val picks get() = answers.indices.filter { answers[it].startsWith("✓") }
        val labels get() = answers.map { it.removePrefix("✓").trim() }

        /** [q] with the answers chosen here, or null when this is another question. */
        fun on(q: OmpAsk.Question): OmpAsk.Question? {
            fun same(a: String, b: String): Boolean {
                val x = flat(a); val y = flat(b)
                return x == y || x.isNotEmpty() && a.trimEnd().endsWith("…") && y.startsWith(x) || y.isNotEmpty() && b.trimEnd().endsWith("…") && x.startsWith(y)
            }
            val own = q.options.filterNot(::isTypedAnswerChoice)
            if (!same(text, q.text) && !same(text.replace(NUMBER, ""), q.text) || own.isEmpty() || labels.size !in own.size..own.size + 1 || !own.indices.all { same(labels[it], own[it]) }) return null
            // Text typed at "Other" stands after the options.
            val typed = labels.drop(own.size)
            if (typed.any { !isTypedAnswerChoice(it) }) return null
            val options = if (typed.isEmpty()) q.options else own + typed
            return q.copy(options = options, answered = picks.isNotEmpty(), cursor = null, picks = picks, chosenAt = picks.firstOrNull(),
                chosen = picks.joinToString("\n") { options[it] }.ifEmpty { null })
        }
    }

    private fun folds(rows: List<String>): List<Fold> {
        val out = mutableListOf<Fold>()
        var i = 0
        while (i < rows.size) {
            val head = FOLD.matchEntire(rows[i])?.takeIf { i == 0 || rows[i - 1].isBlank() }?.groupValues?.get(1)
            i++
            if (head == null) continue
            val text = StringBuilder(head)
            while (i < rows.size && rows[i].startsWith("  ") && !rows[i].startsWith("   ")) text.append(' ').append(rows[i++].trim())
            val answers = mutableListOf<String>()
            while (i < rows.size && rows[i].startsWith("   ")) answers += rows[i++].trim().split(Regex("""\s{3,}"""))
            // Without the blank row under it, the end of the box can hide more of it.
            if (answers.isNotEmpty() && i < rows.size && rows[i].isBlank()) out += Fold(text.toString(), answers)
        }
        return out
    }

    private fun onSubmit(box: Box) = box.rows.any { it.trim() == "❯ Submit" }

    /** The highlight is on Submit, and every question stands folded in the box with its answer. */
    private fun folded(k: Known, box: Box): OmpAsk.Dialog? {
        if (k.dialog.total != box.total || !onSubmit(box)) return null
        val seen = folds(box.rows)
        val questions = k.dialog.questions.map { q -> seen.mapNotNull { it.on(q) }.singleOrNull() ?: return null }
        return k.dialog.copy(questions = questions, answered = box.answered ?: questions.count { it.answered }, onSubmit = true)
    }

    /** The same with nothing known from before: the shortened words are all there is. */
    private fun ofFolds(box: Box): OmpAsk.Dialog? {
        if (!onSubmit(box)) return null
        val seen = folds(box.rows).takeIf { it.size == box.total } ?: return null
        val questions = seen.mapIndexed { i, f ->
            OmpAsk.Question(i + 1, f.text.replace(NUMBER, ""), f.picks.isNotEmpty(), f.labels, f.picks.joinToString("\n") { f.labels[it] }.ifEmpty { null },
                false, null, f.picks.firstOrNull(), f.picks)
        }
        return OmpAsk.Dialog(if (box.atTop) emptyList() else listOf(OmpAskScan.MORE_ABOVE), questions, box.answered ?: questions.count { it.answered }, box.total,
            true, numbered = seen.all { NUMBER.containsMatchIn(it.text) })
    }

    private fun onto(k: Known, box: Box): OmpAsk.Dialog? {
        val d = k.dialog
        if (d.total != box.total) return null
        val rows = options(box.rows)
        val focus = rows.indexOfFirst { it.focused }
        if (focus < 0 || rows.count { it.focused } != 1) return null
        val above = box.rows.subList(0, rows.first().at)
        val legend = above.takeLastWhile { it.isNotBlank() }.joinToString(" ")
        fun above(q: OmpAsk.Question, first: Int): Boolean {
            if (first > 0) return above.all { it.isBlank() || it.startsWith("    ") } && flat(q.options[first - 1]).endsWith(flat(above.joinToString(" ")))
            if (d.total == 1 && !d.numbered) return (flat(d.lead.joinToString(" ")) + flat(q.text)).endsWith(flat(above.joinToString(" ")))
            return flat(q.text).endsWith(flat(legend)) || flat(q.text).endsWith(flat(legend.replace(NUMBER, "")))
        }
        fun at(q: OmpAsk.Question, first: Int): Boolean = rows.withIndex().all { (i, r) ->
            val whole = q.options.getOrNull(first + i) ?: return@all false
            if (r.box != q.boxes) return@all false
            if (isTypedAnswerChoice(r.text)) return@all isTypedAnswerChoice(whole) && first + i == q.options.lastIndex
            // The last row can be cut by the end of the box.
            if (r.end == box.rows.lastIndex) flat(whole).startsWith(flat(r.text)) else flat(whole) == flat(r.text)
        } && above(q, first)
        val (at, first) = d.questions.indices.flatMap { q -> d.questions[q].options.indices.filter { at(d.questions[q], it) }.map { q to it } }.singleOrNull() ?: return null
        // Enough words of it on the screen: "Yes" and "No" alone could be another question's.
        if (flat(above.joinToString(" ")).length + rows.sumOf { flat(it.text).length } < MIN_WORDS) return null
        val q = d.questions[at]
        // What stands ticked out of sight is known only from the views that were read.
        if (q.boxes && k.fromLog && rows.size < q.options.size) return null
        val seen = rows.indices.map { first + it }.toSet()
        val livePicks = rows.indices.filter { rows[it].picked }.map { first + it }
        // One answer at most, and it is out of sight: the log says only which one the question came with.
        val picks = if (!q.boxes && (livePicks.isNotEmpty() || k.fromLog)) livePicks else (q.picks.filter { it !in seen } + livePicks).sorted()
        val labels = q.options.mapIndexed { i, o -> rows.getOrNull(i - first)?.text?.takeIf(::isTypedAnswerChoice)?.replace(Regex("""\s{2,}"""), " ") ?: o }
        val open = q.copy(options = labels, cursor = first + focus, picks = picks, chosenAt = picks.firstOrNull(),
            chosen = picks.joinToString("\n") { labels[it] }.ifEmpty { null }, answered = picks.isNotEmpty(), expanded = true)
        // The other questions' answers are those the box shows. One out of sight is not said to be chosen, so the card then
        // offers no Submit.
        val seenFolds = folds(box.rows)
        return d.copy(questions = d.questions.mapIndexed { i, o ->
            if (i == at) open else seenFolds.mapNotNull { it.on(o) }.singleOrNull()
                ?: o.copy(cursor = null, picks = emptyList(), chosenAt = null, chosen = null, answered = box.answered == d.total)
        },
            answered = box.answered ?: open.picks.size.coerceAtMost(1), onSubmit = false)
    }

    private const val MIN_WORDS = 20
    private val FOLD = Regex("""^[✓○]\s+(.+)$""")
    private val NUMBER = Regex("""^(?:[✓○]\s+)?(?:Q\d+:|\d+\.)\s+""")

    // ---- The agent's log.

    private val TOKEN = Regex("""<!--[\s\S]*?-->|<(/?)([a-zA-Z][a-zA-Z0-9]*)((?:"[^"]*"|'[^']*'|[^>"'])*)>|[^<]+|<""")
    private val BLOCKS = setOf("p", "div", "ul", "ol", "li", "h1", "h2", "h3", "h4", "h5", "h6", "legend", "label", "fieldset", "form", "pre", "br", "blockquote")
    private val ENTITY = Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z]+);""")
    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")

    private fun plain(s: String) = s.replace(ENTITY) { m ->
        val e = m.groupValues[1]
        if (!e.startsWith("#")) NAMED[e.lowercase()] ?: m.value
        else runCatching { String(Character.toChars(if (e[1] in "xX") e.drop(2).toInt(16) else e.drop(1).toInt())) }.getOrDefault(m.value)
    }

    /**
     * The dialog of an "ask" call's [input] in the agent's log: a form with one group of radio buttons or checkboxes for each
     * question. Null for a form of any other shape. A mistake here shows no wrong card: the screen must show the same words.
     */
    fun ofLog(input: String?): OmpAsk.Dialog? {
        val html = runCatching { JSONObject(input ?: return null) }.getOrNull()?.optString("html").orEmpty()
        if (html.isEmpty() || html.length > 60_000) return null
        val lead = mutableListOf<String>(); val notes = mutableListOf<String>()
        val questions = mutableListOf<OmpAsk.Question>()
        val text = StringBuilder()
        var item = false
        var group = false; var legend: String? = null; var types = mutableListOf<String>(); var options = mutableListOf<String>(); var picks = mutableListOf<Int>()
        fun flush(): String? = text.toString().replace(Regex("""\s+"""), " ").trim().also { text.clear() }.ifEmpty { null }
        fun para() { flush()?.let { t -> (if (questions.isEmpty()) lead else notes) += if (item) "• $t" else t } }
        for (m in TOKEN.findAll(html)) {
            val tag = m.groupValues[2].lowercase()
            if (tag.isEmpty()) { if (!m.value.startsWith("<!--")) text.append(plain(m.value)); continue }
            val end = m.groupValues[1] == "/"
            if (tag == "select" || tag == "textarea") return null
            if (!group && tag in BLOCKS) para()
            when {
                tag == "li" -> item = !end
                tag == "fieldset" && !end -> { if (group) return null; group = true; legend = null; types = mutableListOf(); options = mutableListOf(); picks = mutableListOf() }
                tag == "legend" && end && group -> legend = flush()
                tag == "input" -> {
                    val a = m.groupValues[3]
                    val type = Regex("""\btype\s*=\s*["']?(\w+)""").find(a)?.groupValues?.get(1)?.lowercase()
                    if (!group || type != "radio" && type != "checkbox") return null
                    if (Regex("""\schecked\b""").containsMatchIn(a)) picks += types.size
                    types += type
                }
                tag == "label" && end && group -> options += flush() ?: return null
                tag == "fieldset" -> {
                    if (!group || legend == null || options.size < 2 || options.size != types.size || types.distinct().size != 1 || flush() != null) return null
                    group = false
                    val all = options + "Other: type your own"
                    questions += OmpAsk.Question(questions.size + 1, legend!!, picks.isNotEmpty(), all, picks.joinToString("\n") { all[it] }.ifEmpty { null },
                        true, null, picks.firstOrNull(), picks, types[0] == "checkbox")
                }
            }
        }
        if (group) return null
        para()
        if (questions.isEmpty()) return null
        return OmpAsk.Dialog(lead, questions, 0, questions.size, false, notes, numbered = false)
    }
}

/**
 * Reads the choices of an Ask that its box does not all show, with Up and Down only, and puts the highlight back where it was.
 * It stays on the open question's own options, so it never reaches Submit or another question, and it never presses Enter.
 * A step the screen does not answer as expected ends it: somebody else is typing, or the question is gone.
 */
internal object OmpAskScan {
    private const val MAX_STEPS = 60

    /** The same row in two views: the highlight moves, and the empty field of "Other" is drawn wider with it. */
    private fun norm(r: String) = (if (r.startsWith("❯ ")) "  " + r.drop(2) else r).replace(Regex("""^(  [◉○☑☐] Other:)\s+"""), "$1 ")

    private class Views {
        val rows = java.util.TreeMap<Int, String>()
        var top = false
        /** Where [box]'s first row stands among the rows read, or null when it fits nowhere, or in two places. */
        fun add(box: OmpAskWhole.Box): Int? {
            val view = box.rows.map(::norm)
            val at = if (rows.isEmpty()) 0 else {
                val fits = (rows.firstKey() - view.size + 1..rows.lastKey()).map { s ->
                    val both = view.indices.filter { rows.containsKey(s + it) }
                    s to if (both.all { rows[s + it] == view[it] }) both.count { view[it].isNotBlank() } else -1
                }.filter { it.second >= 3 }
                val most = fits.maxOfOrNull { it.second } ?: return null
                fits.filter { it.second == most }.singleOrNull()?.first ?: return null
            }
            view.forEachIndexed { i, r -> rows[at + i] = r }
            if (box.atTop) top = true
            return at
        }
    }

    /** [first]: the screen now. [key] sends "up" or "down" to exactly the screen given, and says whether it went. */
    suspend fun read(first: String, key: suspend (String, String) -> Boolean, screen: suspend () -> String?): OmpAsk.Dialog? {
        var text = first
        var box = OmpAsk.box(first)?.takeIf { it.scrolled } ?: return null
        val views = Views()
        var at = views.add(box) ?: return null
        fun focus() = OmpAskWhole.options(box.rows).singleOrNull { it.focused }?.let { at + it.at }
        val onSubmit = focus() == null && box.rows.any { it.trim() == "❯ Submit" }
        val start = focus() ?: if (onSubmit) null else return null
        var steps = 0
        // A key that changed nothing: the list has ended there. The screen is still the one that was read.
        var stuck = false
        suspend fun step(k: String): Boolean {
            if (steps++ >= MAX_STEPS || !key(k, text)) return false
            val was = focus()
            val next = screen() ?: return false
            if (next == text) { stuck = true; return false }
            val b = OmpAsk.box(next)?.takeIf { it.scrolled && it.total == box.total } ?: return false
            text = next; box = b
            at = views.add(b) ?: return false
            val now = focus() ?: return false
            return was == null || if (k == "up") now < was else now > was
        }
        if (start == null && !step("up")) return null
        fun option(r: String?) = r != null && Regex("""^  [◉○☑☐]\s.*""").matches(r)
        fun part(r: String?) = option(r) || r != null && r.startsWith("    ") && r.isNotBlank()
        /** The first row of the open question's options, or null while it is above what was read. */
        fun head(): Int? { var i = focus() ?: return null; while (part(views.rows[i - 1])) i--; return i.takeIf { views.rows.containsKey(i - 1) } }
        fun last(): Int? { var i = focus() ?: return null; while (part(views.rows[i + 1])) i++; return i.takeIf { views.rows.containsKey(i + 1) || isOther(views.rows, i) } }
        suspend fun goBack(row: Int): Boolean {
            while (focus() != row) if (!step(if (focus()!! > row) "up" else "down")) return false
            return true
        }
        suspend fun gaveUp(): OmpAsk.Dialog? { if (stuck && start != null) goBack(start); return null }
        while (head() == null) if (!step("up")) return gaveUp()
        while (last() == null) if (!step("down")) return gaveUp()
        val back = start ?: (head()!!..last()!!).firstOrNull { views.rows[it]!!.startsWith("  ◉") } ?: head()!!
        if (!goBack(back)) return null
        val all = (views.rows.firstKey()..views.rows.lastKey()).map { views.rows[it] ?: return null }
            // Above the first view it can start in the middle of a list row.
            .let { r -> if (views.top) r else r.dropWhile { it.isBlank() || it.startsWith(" ") && !option(it) } }
        val closed = if (all.any { it.trim() == "Submit" }) all else all + listOf("", "  Submit")
        val d = (OmpAsk.parseNumbered(closed, box.answered ?: -1, box.total) ?: OmpAsk.parseForm(closed, box.answered ?: -1, box.total)) ?: return null
        // The questions that stand further off are only counted.
        val others = (d.questions.size + 1..d.total).map { OmpAsk.Question(it, "Another question, further down in the terminal", false, emptyList(), null, false, null) }
        return d.copy(questions = d.questions + others, lead = if (views.top) d.lead else listOf(MORE_ABOVE) + d.lead)
    }

    private fun isOther(rows: Map<Int, String>, i: Int) = rows[i]?.let { Regex("""^  [◉○☑☐] Other:.*""").matches(it) } == true

    const val MORE_ABOVE = "More of the question stands above this in the terminal."
}
