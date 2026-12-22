package com.billmongan.herdrdroid.diag

import androidx.compose.runtime.mutableStateListOf

/** A question the parsers did not understand: the bottom of the screen as it was read, in plain text. */
internal data class ParserGap(val at: Long, val agent: String, val version: String?, val rows: List<String>,
    /** 2.2.33: which server ([LinkDiag.serverTag], never its name) and the size of the screen read. */
    val server: String = LinkDiag.serverTag(null), val columns: Int = rows.maxOfOrNull { it.trimEnd().length } ?: 0, val height: Int = rows.size,
) {
    /**
     * The rows with every word but the agents' own menu words masked, so that the log can show what the menu looked
     * like and nothing of what it said: letters become x and digits 0, except an option's number.
     */
    fun shape(): List<String> = rows.map { row ->
        val number = OPTION.find(row)?.groupValues?.get(1).orEmpty()
        number + WORD.replace(row.drop(number.length)) { w ->
            if (w.value.lowercase() in MENU_WORDS) w.value else w.value.map { if (it.isDigit()) '0' else 'x' }.joinToString("")
        }.map { if (it.isSurrogate() || it.isISOControl()) 'x' else it }.joinToString("")
    }

    private companion object {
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
            "server=${gap.server} size=${gap.columns}x${gap.height}, its rows with the words masked:\n" + gap.shape().joinToString("\n"))
    }
}
