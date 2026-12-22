package com.billmongan.herdrdroid.diag

import androidx.compose.runtime.mutableStateListOf
import com.billmongan.herdrdroid.herdr.claudeAskFooter
import com.billmongan.herdrdroid.herdr.claudeAskTab
import com.billmongan.herdrdroid.herdr.isDialogFooterRow

/** A question the parsers did not understand: the bottom of the screen as it was read, in plain text. */
internal data class ParserGap(val at: Long, val agent: String, val version: String?, val rows: List<String>,
    /** 2.2.33: which server ([LinkDiag.serverTag], never its name) and the size of the screen read. */
    val server: String = LinkDiag.serverTag(null), val columns: Int = rows.maxOfOrNull { it.trimEnd().length } ?: 0, val height: Int = rows.size,
) {
    /**
     * The dialog's own rows, never the chat above them, with every word masked so that the log can show what the menu
     * looked like and nothing of what it said: letters become x and digits 0. Only the key hints, the agents' own fixed
     * rows ("Type something else"), the ends of a tab bar and an option's number stay.
     */
    fun shape(): List<String> = dialogRows().map { row ->
        val number = OPTION.find(row)?.groupValues?.get(1).orEmpty()
        val rest = row.drop(number.length)
        val keep: (String) -> Boolean = when {
            isDialogFooterRow(row, agent) || claudeAskFooter(row) || FIXED.matches(rest.trim()) -> { w -> w.lowercase() in MENU_WORDS }
            claudeAskTab(row) -> { w -> w == "Ask" || w == "Submit" }
            else -> { _ -> false }
        }
        number + WORD.replace(rest) { w ->
            if (keep(w.value)) w.value else w.value.map { if (it.isDigit()) '0' else 'x' }.joinToString("")
        }.map { if (it.isSurrogate() || it.isISOControl()) 'x' else it }.joinToString("")
    }

    /** From the tab bar, else the last edge with a menu's worth of rows under it, else the last [DIALOG_ROWS]. */
    private fun dialogRows(): List<String> {
        val bar = rows.indexOfLast(::claudeAskTab)
        val top = if (bar >= 0) bar else rows.indices.lastOrNull { i -> EDGE.containsMatchIn(rows[i]) && rows.drop(i + 1).count(String::isNotBlank) >= 4 } ?: 0
        return if (bar >= 0) rows.drop(top) else rows.drop(maxOf(top, rows.size - DIALOG_ROWS))
    }

    private companion object {
        const val DIALOG_ROWS = 24
        val EDGE = Regex("""^\s*[╭┌┏]?[─━═╌]{8}""")
        val FIXED = Regex("""(?:\[[ xX✓✔]]\s+)?(?:type something(?: else)?\.?|chat about this|submit(?: answers)?|next|[↑↓] \d+ more lines?.*)""", RegexOption.IGNORE_CASE)
        val OPTION = Regex("""^([\s│❯›>↑↓]*\d{1,2}[.)])\s""")
        val WORD = Regex("""[\p{L}\p{M}\p{N}]+""")
        val MENU_WORDS = ("ask to select enter esc escape cancel navigate switch submit confirm toggle space tab shift arrow arrows key keys " +
            "type something else chat about this more line lines option options selected next review your answers answer yes no and don t").split(' ').toSet()
    }
}

/**
 * 2.2.20: every question that ended in "Answer from the terminal", for the parser self-check page, so that its parser
 * can be fixed. Only live reads of the open pane get here. In memory only, the newest [MAX], cleared when the app locks;
 * the rows never go into the diagnostic log or anything the app sends, only their masked [ParserGap.shape] does (2.2.33).
 * Main thread.
 */
internal object ParserGaps {
    const val MAX = 20
    val kept = mutableStateListOf<ParserGap>()

    fun add(gap: ParserGap) {
        if (kept.any { it.agent == gap.agent && it.rows == gap.rows }) return
        kept.add(0, gap)
        while (kept.size > MAX) kept.removeAt(kept.lastIndex)
        DiagLog.log("prompt", "${gap.agent} ${gap.version ?: "(version unknown)"}: a question was not understood; kept on the parser self-check page. " +
            "server=${gap.server} size=${gap.columns}x${gap.height}, the dialog with its words masked:\n" + gap.shape().joinToString("\n"))
    }
}
