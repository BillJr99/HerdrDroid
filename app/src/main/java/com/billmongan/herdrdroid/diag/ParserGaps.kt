package com.billmongan.herdrdroid.diag

import androidx.compose.runtime.mutableStateListOf

/** A question the parsers did not understand: the bottom of the screen as it was read, in plain text. */
internal data class ParserGap(val at: Long, val agent: String, val version: String?, val rows: List<String>)

/**
 * 2.2.20: every question that ended in "Answer from the terminal", for the parser self-check page, so that its parser
 * can be fixed. Only live reads of the open pane get here. In memory only, the newest [MAX], cleared when the app locks;
 * the rows never go into the diagnostic log or anything the app sends. Main thread.
 */
internal object ParserGaps {
    const val MAX = 20
    val kept = mutableStateListOf<ParserGap>()

    fun add(gap: ParserGap) {
        if (kept.any { it.agent == gap.agent && it.rows == gap.rows }) return
        kept.add(0, gap)
        while (kept.size > MAX) kept.removeAt(kept.lastIndex)
        DiagLog.log("prompt", "${gap.agent} ${gap.version ?: "(version unknown)"}: a question was not understood; kept on the parser self-check page")
    }
}
