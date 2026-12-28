package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback

/*
 * 2.2.20 (asked for: "The answer from the terminal card comes up while the question is rendering. I like the
 * fallback but it comes up when not needed just the card hasn't finished rendering yet rather than failed").
 * Up to 2.2.19 a waiting pane with no confirmed card got the fallback at once, so every question showed it for as long
 * as its dialog took to draw and to be read twice. Now a question is being read until it is read or proven unreadable.
 */

/** Where the app is with the question on a pane. Only [FAILED] offers "Answer from the terminal". */
internal enum class QuestionState {
    /** Nothing asks. */
    NONE,
    /** A question is there or may be, and its read or parse is not finished. */
    READING,
    /** A card answers it. */
    READ,
    /** A whole screen that stands still was parsed and is not understood. */
    FAILED,
}

/** A card that answers its question by itself, so no fallback belongs beside it. */
internal fun answersItself(p: Prompt?): Boolean =
    p != null && (ChatFallback.confident(p) || p.hermesTypedClarify || p.claudeBackground ||
        // Its form with every tab read (2.2.32): one the app could not read whole has no buttons, so it needs the keys.
        p.openCodeForm && !p.terminalReview)

/**
 * The state of each pane's question, from full reads only (each is the live screen with its scrollback, never an
 * opening preview). [FAILED][QuestionState.FAILED] needs the same question rows on reads in a row: two when the
 * dialog's own last row (its key hints) is drawn, since nothing more can come; more when it is not.
 * Memory only. Any agent's fallback card can use it.
 */
internal class QuestionReads(private val now: () -> Long = System::currentTimeMillis) {
    /** [reads]: every read since this question came up, however its rows changed. */
    private class Seen(var rows: List<String>, var reads: Int = 0) { var same = 1; var failed = false; var gaveUp = false }
    private val panes = HashMap<String, Seen>()
    /** 2.3.0: since when herdr has said a pane waits with no card parsed. */
    private val silent = HashMap<String, Long>()

    /**
     * One read of the pane [key]: its [screen], the [card] parsed from it and whether that card is [confirmed].
     * [waits]: herdr says that the agent waits. [logged]: the agent's own log has the question open. [whole]: nothing
     * more of the dialog is to come; a caller that knows this in another way says so. [mayWait]: herdr does
     * not call the agent working.
     */
    fun onRead(key: String, screen: String, agent: String?, card: Prompt?, confirmed: Boolean,
        waits: Boolean, logged: Boolean = false, whole: Boolean? = null,
        mayWait: Boolean = false): QuestionState {
        if (confirmed && answersItself(card)) { forget(key); return QuestionState.READ }
        // 2.3.0: a screen that keeps changing under a blocked pane (another Grok session at work) still fails in time.
        val silentFor = if (waits && card == null) now() - silent.getOrPut(key) { now() } else { silent.remove(key); 0L }
        val sign = card != null || ChatFallback.promptLike(screen, agent)
        // An agent at work draws "esc to cancel" in its own working row: such a hint alone proves no question, so it
        // can't have failed either. A dialog's own marks do.
        if (!waits && !logged && card == null && !(sign && (mayWait || hasRealDialogSignal(screen, agent))) && !showsOpenMenu(screen, agent)) { forget(key); return QuestionState.NONE }
        // speed-f4b3903ab1: one stripped line list serves both the whole-dialog check and the
        // comparison rows, instead of two full stripAnsi().lines() passes over the scrollback.
        val plain = stripAnsi(screen).replace("\r", "").lines().filter { it.isNotBlank() }
        val wholeDialog = whole ?: wholeDialogRows(plain, agent)
        val rows = questionRowsOf(plain)
        val seen = panes[key]
        when {
            seen == null -> panes[key] = Seen(rows)
            seen.rows == rows -> seen.same++
            seen.gaveUp -> if (nearly(dialogRows(seen.rows), dialogRows(rows))) seen.rows = rows else panes[key] = Seen(rows)
            // Keys pressed in the fallback move the highlight or type text: it is still that question, still unread.
            seen.failed -> if (nearly(seen.rows, rows)) seen.rows = rows else panes[key] = Seen(rows)
            else -> panes[key] = Seen(rows, seen.reads)
        }
        val s = panes.getValue(key)
        if (++s.reads >= if (sign || wholeDialog) SIGN_CAP else CAP) { s.failed = true; s.gaveUp = true }
        val need = when {
            wholeDialog -> WHOLE_READS
            sign -> SIGN_READS
            !logged && paneBoxEmpty(screen, agent) -> STALE_READS
            else -> STATUS_READS
        }
        if (s.same >= need || !sign && silentFor >= UNREAD_AFTER_MS) s.failed = true
        return if (s.failed) QuestionState.FAILED else QuestionState.READING
    }

    fun forget(key: String) { panes.remove(key); silent.remove(key) }

    /** A reconnect: every pane is read afresh. */
    fun clear() { panes.clear(); silent.clear() }

    companion object {
        /** About a quarter of a second apart on the fast reads, so a whole unreadable dialog has its fallback after one gap. */
        const val WHOLE_READS = 2
        /** A dialog that has not drawn its last row: about 2 s without a change. */
        const val SIGN_READS = 8
        /** Nothing on the screen looks like a question yet: the status or the log may be ahead of the rows. About 4 s. */
        const val STATUS_READS = 16
        /** And the agent's input box stands empty: most likely a status left from the last question. About 20 s. */
        const val STALE_READS = 40
        /**
         * Rows that change on every read (running output over the dialog) never give equal reads. After this many the
         * question has failed all the same, and stays so until it is answered or gone. Reads, not time: some callers
         * read every half minute.
         */
        const val SIGN_CAP = 16
        const val CAP = 48
        private const val ROWS = 14
        private val MOVES = Regex("""[❯›>▶➤●◉○◯▸☐☒✔✓]|\[[ xX✓✔]]""")
        private val BOX_END = setOf('╰', '└', '┗', '╚')

        /** The rows at the bottom of [screen], without what moves by itself or with the highlight. */
        internal fun questionRows(screen: String): List<String> =
            questionRowsOf(stripAnsi(screen).replace("\r", "").lines().filter { it.isNotBlank() })

        /** [questionRows] from rows already stripped (speed-f4b3903ab1). */
        internal fun questionRowsOf(rows: List<String>): List<String> = rows.takeLast(ROWS)
            .map { volatileFreeRow(it).replace(MOVES, "").replace(Regex("""\d+"""), "#").replace(Regex("""\s+"""), " ").trim() }

        private val EDGE = Regex("""^[─━═╌╭┌┏]""")

        /** The dialog's own rows among [rows]: from the last line over it, or with none its last three. Not the output above. */
        private fun dialogRows(rows: List<String>): List<String> {
            val top = (rows.size - 4 downTo 0).firstOrNull { EDGE.containsMatchIn(rows[it]) }
            return if (top == null) rows.takeLast(3) else rows.drop(top)
        }

        /** At most one row differs. */
        private fun nearly(a: List<String>, b: List<String>): Boolean = a.count { it !in b } <= 1 && b.count { it !in a } <= 1

        /**
         * Whether the dialog's own key hints are drawn near the bottom: a dialog draws them last. Not Copilot's, which
         * draws the box for a typed answer under them, and not Muse's review, whose hints stand over its rows (2.2.32).
         */
        internal fun wholeDialog(screen: String, agent: String?): Boolean =
            wholeDialogRows(stripAnsi(screen).replace("\r", "").lines().filter { it.isNotBlank() }, agent)

        /** [wholeDialog] from rows already stripped, for a caller that reads them once (speed-f4b3903ab1). */
        internal fun wholeDialogRows(rows: List<String>, agent: String?): Boolean {
            if (agent.equals("copilot", true)) return false
            if (rows.takeLast(FOOTER_ROWS + 1).any { MUSE_REVIEW in it }) return false
            // Muse's hints wrap in a narrow pane and end with the way out.
            val tail = rows.takeLast(FOOTER_ROWS + 4)
            if (agent.equals("muse", true) && tail.any { "↑/↓ to move" in it } && tail.none { "interrupt" in it }) return false
            // 2.3.0: so do pi's, and a half-drawn one is not the whole dialog.
            if (agent.equals("pi", true) && tail.any { it.trimStart().startsWith("↑↓") } && tail.none { "cancel" in it }) return false
            return rows.takeLast(FOOTER_ROWS).any { it.trim().first() !in BOX_END && isDialogFooterRow(it, agent) }
        }

        private const val FOOTER_ROWS = 4
    }
}

/**
 * The card to draw for [p] in [state]: until the question is proven unreadable, a card that says it can't be read is
 * the quiet "reading it" card; once proven, a card still "reading it" says so.
 */
internal fun cardFor(state: QuestionState, p: Prompt?, agent: String, screen: String?): Prompt? = when {
    p == null || answersItself(p) -> p
    state == QuestionState.READING && (p.unreadQuestion || unreadDialogMayBeHalfDrawn(p) || !p.terminalReview && p.choices.isEmpty()) -> readingQuestionCard(agent)
    state == QuestionState.FAILED && p.readingQuestion -> terminalReviewFallback(agent, screen)
    else -> p
}
