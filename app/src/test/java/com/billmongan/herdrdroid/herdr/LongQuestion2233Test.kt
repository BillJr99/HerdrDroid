package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.CardFormat
import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33 (reported: "had a long question and the full text didn't render in the question card"). Claude's question menu
 * drawn as its own captures show it, old and new, for questions of 500 to 3,000 characters. A menu taller than its pane
 * loses its top: the new layout never draws it and says "↑ 8 more lines · +2 more options", the old one leaves it in the
 * scrollback. The card has every word, or says that the start is missing.
 */
class LongQuestion2233Test {
    private val words = ("the sample garden plan needs one clear answer before the work can start so please read every part of it " +
        "and then choose the path that suits the river side best because the other two take longer").split(' ')

    /** About [n] characters in sentences, each numbered so that a lost row is seen; paragraphs when [blank]. */
    private fun text(n: Int, blank: Boolean): String {
        val out = StringBuilder()
        var k = 0
        while (out.length < n) {
            if (out.isNotEmpty()) out.append(if (blank && k % 4 == 0) "\n\n" else " ")
            out.append("Part ${++k}: ").append(List(14) { words[(k * 5 + it) % words.size] }.joinToString(" ")).append('.')
        }
        return "$out Which one?"
    }

    private fun wrap(s: String, w: Int): List<String> = s.split('\n').flatMap { line ->
        val rows = mutableListOf("")
        for (x in line.split(' ')) if (rows.last().isEmpty()) rows[rows.lastIndex] = x
            else if (rows.last().length + 1 + x.length <= w) rows[rows.lastIndex] += " $x" else rows += x
        rows
    }

    private val labels = listOf("Stay by the river", "Take the hill path", "Wait for spring")
    private val notes = labels.mapIndexed { i, _ -> "Note ${i + 1}: " + words.drop(i * 3).take(24).joinToString(" ") + "." }

    private fun ask(q: String, tabs: Boolean, multi: Boolean) = LoggedAsk(listOf(LoggedQuestion("Garden 1.4", q, multi, labels, notes)) +
        if (tabs) listOf(LoggedQuestion("Tools", "Which tools?", false, listOf("Spade", "Rake"))) else emptyList())

    /** The new layout at [w] by [h]: what does not fit goes from the top, options after the highlighted one first. */
    private fun new(q: String, w: Int, h: Int, tabs: Boolean, multi: Boolean, hideOptions: Boolean): String {
        val head = listOf("─".repeat(w)) + (if (tabs) listOf("  Ask  Garden 1.4   Tools   Submit") else listOf("  Ask · Garden 1.4")) + "" +
            wrap(q, w - 6).map { "  │ $it".trimEnd() }
        fun option(i: Int, mark: String) = wrap(labels[i], w - 9).mapIndexed { n, r -> if (n == 0) "  $mark ${i + 1}. ${if (multi) "[ ] " else ""}$r" else "       $r" } +
            wrap(notes[i], w - if (multi) 13 else 9).map { (if (multi) "           " else "       ") + it }
        val all = option(0, "❯") + option(1, " ") + option(2, " ") + "    4. ${if (multi) "[ ] " else ""}Type something else"
        val action = if (multi) listOf("       ${if (tabs) "Next" else "Submit"}") else emptyList()
        val hints = (if (w > 60) "↑/↓ to navigate · " else "") + (if (tabs) "←/→ to switch · " else "") + (if (multi) "space to toggle" else "enter to select") + " · esc to cancel"
        val foot = wrap(hints, w - 4).map { "  $it" }
        val whole = head + all + action
        if (whole.size + 1 + foot.size <= h) return (List(h - whole.size - 1 - foot.size) { "" } + whole + "" + foot).joinToString("\n")
        val few = head + option(0, "❯") + action
        val body = if (hideOptions) few else whole
        val off = (body.size + 1 + foot.size - h).coerceAtLeast(0)
        val more = listOfNotNull("↑ $off more line${if (off == 1) "" else "s"}".takeIf { off > 0 }, "+3 more options".takeIf { hideOptions }).joinToString(" · ")
        return (body.drop(off) + " $more" + foot).joinToString("\n")
    }

    /** The old layout in full; its pane shows the last rows and the rest is scrollback. */
    private fun old(q: String, w: Int, tabs: Boolean): String {
        val all = labels.flatMapIndexed { i, l -> listOf("${if (i == 0) "❯" else " "} ${i + 1}. $l") + wrap(notes[i], w - 6).map { "     $it" } }
        return (listOf("● Earlier words of the chat.", "", "─".repeat(w), if (tabs) "← \u001B[48;5;153m ☐ Garden 1.4 \u001B[49m ☐ Tools  ✔ Submit  →" else " ☐ Garden 1.4 ", "") + wrap(q, w - 2) + "" + all +
            "  4. Type something." + "─".repeat(w) + "  5. Chat about this" + "" + wrap("Enter to select · " + (if (tabs) "Tab/Arrow keys to navigate" else "↑/↓ to navigate") + " · Esc to cancel", w - 2)).joinToString("\n")
    }

    /** Every word of [q] is in [shown], as often as asked: a card puts the question itself first and what led to it under it. */
    private fun allWords(q: String, shown: String): Boolean {
        fun count(s: String) = Regex("""[\p{L}\p{N}]+""").findAll(s).groupingBy { it.value }.eachCount()
        val has = count(shown)
        return count(q).all { (w, n) -> (has[w] ?: 0) >= n }
    }

    private fun letters(s: String) = s.filter(Char::isLetterOrDigit)
    private val said = listOf(QUESTION_CONTINUES_ABOVE_NOTE, CLIPPED_TOP_UNAVAILABLE_NOTE, QuestionCaptures.CLIPPED_TITLE)

    @Test fun everyWordOfALongQuestionIsOnItsCardOrTheCardSaysThatItsStartIsMissing() {
        val bad = mutableListOf<String>()
        for (n in listOf(200, 500, 1000, 3000)) for (w in listOf(94, 40)) for (blank in listOf(false, true)) for (tabs in listOf(true, false)) {
            val q = text(n, blank)
            data class Case(val name: String, val raw: String, val log: LoggedAsk?, val history: String?, val multi: Boolean = false)
            val cases = mutableListOf<Case>()
            for (multi in listOf(false, true)) for (hide in listOf(false, true)) {
                val raw = new(q, w, 29, tabs, multi, hide)
                cases += Case("new multi=$multi hide=$hide log", raw, ask(q, tabs, multi), raw, multi)
                cases += Case("new multi=$multi hide=$hide no log", raw, null, raw, multi)
                cases += Case("new multi=$multi tall pane", new(q, w, 200, tabs, multi, false).trimStart('\n'), null, null, multi)
            }
            val full = old(q, w, tabs)
            cases += Case("old in a tall pane", full, null, full)
            cases += Case("old, scrollback", full.lines().takeLast(29).joinToString("\n"), null, full)
            cases += Case("old, scrollback and log", full.lines().takeLast(29).joinToString("\n"), ask(q, tabs, false), full)
            cases += Case("old, neither", full.lines().takeLast(29).joinToString("\n"), null, null)
            for (c in cases.distinctBy { it.name }) {
                val (p, text) = runBlocking { QuestionCaptures.pipelineRead(c.raw, "claude", true, "2.1.354", c.log) { c.history } }
                val card = p?.let { questionRead(text, it, "claude", "2.1.354", true) }?.let { r ->
                    val confirm = QuestionConfirm(); var up = false; repeat(6) { up = confirm.decide("m", r).shows == CardShows.CARD }; up } ?: false
                val shown = p?.shownParts()?.let { CardFormat.format(it, c.raw) }?.joinToString("\n") { CardFormat.plain(it) }.orEmpty()
                val whole = allWords(q, shown)
                val cut = p != null && said.any { it in shown || it in p.question }
                val confident = card && ChatFallback.confident(p)
                val notesWhole = p != null && notes.all { d -> p.choices.any { letters(it.description.orEmpty()) == letters(d) } }
                // What the app has to read: the screen, the scrollback, or the log. "+3 more options" with neither can't be answered.
                fun holds(t: String) = letters(t.lines().joinToString("") { it.replace("│", "") }).let { l -> letters(q) in l && (labels + notes).all { letters(it) in l } }
                val tall = c.raw.lines().count { it.isNotBlank() } > 80
                // With its top cut and no log the menu is read, and answered with the terminal's keys, in Chat.
                val top = "↑" in c.raw.lines().takeLast(6).joinToString("").substringBefore("↑/↓")
                val need = !tall && !(top && c.log == null) && (holds(c.raw) || c.log != null || c.history != null && holds(c.history))
                // A list to tick that stands alone, or whose top is cut, is read in Chat and answered with the terminal's keys there.
                val keys = c.multi && (!tabs || top)
                val state = "$n $w blank=$blank tabs=$tabs ${c.name}: confident=$confident whole=$whole saysCut=$cut notes=$notesWhole need=$need"
                println("LONG $state")
                if (confident && !whole && !cut || need && !(whole && (confident || keys)) || !need && p == null || confident && whole && !notesWhole) bad += state +
                    "\n    review=${p?.terminalReview} off=${p?.topOffScreen} choices=${p?.choices?.size} title=${p?.question?.take(80)} | ${shown.take(120).replace("\n", " / ")}"
            }
        }
        assertTrue("${bad.size} long questions without their whole text:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
