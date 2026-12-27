package com.billmongan.herdrdroid.herdr

/*
 * When a question card is trusted (2.2.2, the user: "sometimes it shows the text from the chat as the
 * question rather than the actual question itself and then it updates to be the actual question
 * ... my messages actually show up as answers in the question card ... it'd be nice if it just
 * rendered properly and ... took its time to render").
 *
 * herdr reports a pane as needing you as soon as the agent asks, often before its dialog has
 * finished drawing. A read taken then has the dialog's options (or the user's own numbered
 * message, echoed above the composer) under chat rows, and the parsers took those rows for the
 * question and even for the options. 2.2.0's settle gate shows any read with a question at once
 * ([urgentRead]), so the half-drawn card showed and then corrected itself on a later read.
 *
 * Now a question card's content shows only once it is confirmed:
 * - structure: the question and options come from a complete dialog: its top edge (a rule or a box
 *   corner the dialog draws, a tab bar, a bare frame row, the agent's own status row) or its header
 *   row, its question rows, its options inside
 *   that region, and its own footer or hint row under them. Re-reading the screen from that top edge
 *   down must give the same card, so nothing came from rows above it; and no echoed prompt row
 *   ("❯ my message") may sit between the edge and the options;
 * - data: two reads in a row give the same dialog ([QuestionConfirm]): the same question, option
 *   labels and tab titles, whatever the highlight, the ticks and the notes under options. The
 *   pattern [SettleGate] uses; no timer decides.
 * A dialog with a proven top but no footer (Claude's review step draws none) takes [FALLBACK_READS]
 * reads in a row. A dialog whose top can't be proven (no edge, or a card that changes when read from
 * its edge down) never shows its question: after [UNREAD_AFTER] reads its card says the app couldn't
 * read the question, with Show terminal ([unreadQuestionCard]). The user's own message, echoed at the
 * left edge ("❯ my message") as the first option of a menu with no footer, is never a card.
 * Once a dialog is confirmed, reads of the same dialog (the same tab titles, or the same question and
 * options) show at once: moving the highlight, ticking a box, a step or a pill tap never brings the
 * neutral card back. Complete reads that keep differing (a counter in the dialog) show the newest
 * after [GIVE_UP_READS].
 * Until then the card is [readingQuestionCard]: no options, no keys, only Show terminal. The
 * needs-you state and the alert are not held; the alert says only that a question is being asked
 * ([alertCard]) and is updated in place once the question is confirmed.
 */

/** The card shown while a question is on screen but not yet confirmed: no options and no keys. */
internal fun readingQuestionCard(agent: String): Prompt = Prompt(
    "$agent is asking a question. Reading it…", emptyList(), terminalReview = true, readingQuestion = true,
)

/** The alert's text until the question is confirmed: no question text from the screen. */
internal fun readingAlertText(agent: String): String = "$agent is asking a question. Open HerdrDroid to see it."

/**
 * 2.2.20: the one decision on when Junie's or Freehand's "open the terminal" card ([dialogForTerminal]) may show: after two
 * equal reads, in the card and before its alert, since one read can catch the dialog half drawn. Until then the app says it
 * is reading the question. The app's shared question states (reading, read,
 * failed) have to ask this too: while reading, such a card is the "reading it" card. Alerts come only through here.
 */
internal fun unreadDialogMayBeHalfDrawn(p: Prompt): Boolean = p.terminalReview && p.choices.isEmpty() && (p.junieDialog || p.freehandPicker)

/**
 * Whether [p]'s content must be confirmed before it shows: a card with options, or the fallback card
 * that shows part of the screen with keys. Cards that only lead to the terminal (and say so in the
 * app's own words, or show a command for review only) and Claude's sessions-list card are not.
 */
internal fun needsConfirmation(p: Prompt): Boolean = unreadDialogMayBeHalfDrawn(p) || !p.unreadQuestion && !p.readingQuestion && !p.claudeBackground && !p.historyReviewOnly &&
        (p.choices.isNotEmpty() || (!p.terminalReview && p.region.orEmpty().any { it.isNotBlank() } && p.region != listOf(UNREAD_SCREEN)))

/**
 * Parsers that prove their own frame before they return options: Hermes's clarify (its "ask N
 * questions" head and exact footer), OpenCode's native question and permission (an exact frame and a
 * styled live read), Oh My Pi's boxed Ask and its one-field form, Muse's quota dialog (a styled read) and Grok's privacy
 * dialog (its settings box).
 */
internal fun selfFramed(p: Prompt): Boolean =
    // 2.2.15: an agent's own update prompt is proven by its parser (Codex's: its exact "Update available · X → Y"
    // heading, the "enter continue · esc skip" footer as the screen's last row and a single highlight; Vibe's: its
    // exact box). Its heading is no top edge [dialogRead] knows, so before this the chat card never left "reading".
    // 2.2.15: a queued Codex question is proven by its parser (the queue title, count row and hint row, exactly).
    // 2.2.20: Junie's dialogs are proven by their parsers (exact rows, nothing under them). Junie indents its rules past
    // the two columns [topEdge] allows, so before this its cards said the app could not read the question.
    // 2.2.20: the same for Freehand's picker, whose heading has a blank row under it.
    // 2.2.17: Codex's resume-directory picker after an update is proven by its own heading, four options and footer.
    // 2.3.1: Oh My Pi's approval box is proven whole by [ompToolApproval]. Its card can hold the command from the log, or the
    // note that a part is hidden (2.2.33), which its screen alone never gives, so such a card never counted as read.
    p.ompApproval || p.piCall != null || p.updateAvailable || p.codexQueued || p.compactAsk != null || p.codexResumePicker || p.limitNotice ||
    p.ompAsk != null || p.ompForm != null || p.guardedShortcutApproval || p.hermesClarify || p.openCodeQuestionFrame != null || p.openCodePermission || p.numberKeys || p.museQuota || p.museTrust || p.museAsk && p.choices.isNotEmpty() || p.junieDialog || p.freehandPicker || p == GROK_PRIVACY_PROMPT

/**
 * One read's card: [topped] when its top is proven (an edge from which the same card reads, with no
 * echoed prompt under it), [complete] when its footer shows too, [refused] when the read shows the
 * chat, not a dialog (see the notes above).
 */
internal data class QuestionRead(val prompt: Prompt, val topped: Boolean, val complete: Boolean, val refused: Boolean = false)

/**
 * [p], read from [text], with what its structure proves (see the notes above). [framed]: a card a
 * parser already proved from a verified live read (pi's question).
 */
internal fun questionRead(text: String, p: Prompt, agent: String?, version: String?, blocked: Boolean, framed: Boolean = false): QuestionRead {
    // 2.2.33: OpenCode's form with no key hint row runs off the terminal, or is still being drawn: it counts as such.
    if (p.openCodeQuestionFrame != null && p.shownParts().blocks.any { it.text == OPENCODE_BELOW_SCREEN_NOTE })
        return QuestionRead(p, topped = true, complete = false)
    if (!needsConfirmation(p) || selfFramed(p) || framed) return QuestionRead(p, topped = true, complete = true)
    // 2.2.19: the rows [detectPrompt] drops or redraws (status notices, the agent list, the permission hint row).
    @Suppress("NAME_SHADOWING") val text = emptyBlankRows(text, agent).let { t -> if (!agent.equals("claude", true) || isVerifiedTallAsk(t)) t else claudeDialogText(t) }
    val plain = stripAnsi(text)
    if (p.claudeAsk && (claudeGutteredTabAsk(plain, styled = text) == p || claudeGutteredVisibleAsk(plain, styled = text) == p ||
            // 2.2.33: a typed answer stands where its row's label was, so [dialogRead] never found the row.
            claudeLiveCheckboxWriteIn(plain, styled = text) == p ||
            claudeVisibleCheckboxAsk(plain, styled = text) == p || claudeVisibleClippedSubmit(plain) == p ||
            (claudeVisibleSubmitReview(plain) == p &&
                (TAB_CURRENT_MARK in plain ||
                    claudeAskFooterStart(withoutClaudeChromeUnderDialog(plain).lines().dropLastWhile(String::isBlank)) >= 0)) ||
            claudeClippedAskReview(plain)?.takeIf { !it.terminalReview }?.let { claudeTailMatchesLiveOptions(it, p) } == true ||
            rebuiltClaudeAsk(plain, styled = text) == p ||
            (p.topOffScreen && !p.terminalReview &&
                claudeTailAskWithVisibleOptions(plain, text)?.let { claudeTailMatchesLiveOptions(it, p) } == true)))
        return QuestionRead(p, topped = true, complete = true)
    // 2.2.33: a card whose text came from the agent's log, or that says that its start is above, is not the card its screen
    // gives; the screen's own, with the same options, proves it. Before, such a card never came up.
    if (p.claudeAsk && !p.terminalReview && loggedAskFits(plain, p)) return QuestionRead(p, topped = true, complete = true)
    if (p.claudeAsk && !p.terminalReview) detectPrompt(text, blocked, agent, version)?.forCard()
        ?.takeIf { it != p && !it.terminalReview && claudeTailMatchesLiveOptions(it, p) }
        ?.let { return questionRead(text, it, agent, version, blocked).copy(prompt = p) }
    val rows = claudeDialogWindow(plain.lines(), agent)
    val styledRows = if (p.claudeAsk) alignStyledWindow(text, rows) else null
    return if (p.choices.isEmpty()) regionRead(rows, p, agent) else dialogRead(rows, p, agent, version, blocked, styledRows)
}

/**
 * 2.2.33: [p], completed from Claude's log ([claudeAskLogReview]: its question's end, every option and one highlight are
 * those on the screen), still has the screen's rows, and "↑ 8 more lines" over the footer says that they are all the dialog's.
 */
private fun loggedAskFits(plain: String, p: Prompt): Boolean {
    val rows = withoutClaudeChromeUnderDialog(stripUntrustedAnsi(sanitizeLivePaneText(plain))).lines().map { it.trimEnd() }.dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(rows)
    return footer > 0 && p.region == rows && CLAUDE_SINGLE_CLIP_COUNT.matches(rows[footer - 1].trim())
}

private fun claudeTailMatchesLiveOptions(tail: Prompt, p: Prompt): Boolean {
    val t = tail.forCard()
    val c = p.forCard()
    if (t == c) return true
    return t.multi == c.multi &&
        t.selected == c.selected &&
        t.claudeCheckboxAction == c.claudeCheckboxAction &&
        t.region == c.region &&
        t.choices.map { it.keys to it.label } == c.choices.map { it.keys to it.label }
}

internal fun letters(s: String) = s.filter(Char::isLetterOrDigit).lowercase()
private val CHECKBOX_PREFIX = Regex("""^\[[ xX✓✔]\]\s+|^[☐☒✔✓☑◉○●◯]\s+""")
/** A choice's label as it shows on its row: letters and digits only, the start of it. */
internal fun headOf(c: Choice) = letters(c.label.replace(CHECKBOX_PREFIX, "")).take(12)
private fun indentOf(row: String) = row.length - row.trimStart().length

/**
 * Where a dialog can start: a rule or a box's top corner drawn at the left of the screen (a dialog's
 * own frame, not a table in the chat, which has "┬" joints and sits indented in Claude's chat), a
 * rule across most of a frame, a bare frame row, a tab bar, the agent's own status row, or a short
 * header row ("Do you want to proceed?").
 */
internal fun topEdge(row: String, width: Int): Boolean {
    val t = row.trim()
    if (t.isEmpty()) return false
    val indent = indentOf(row)
    // A rule, alone or inside a frame ("│ ──────── │"), wide enough to be the dialog's own.
    val inner = t.trim('│', '┃', '║', ' ')
    if (inner.length >= 3 && inner.all { it in "─━═╌" }) return indent <= 2 && t.length * 10 >= width * 6
    if (t.first() in "╭┌┏╔") return indent <= 2 && t.none { it in "┬╦┳┼" } && t.length * 10 >= width * 6
    if (t.all { it in "│┃║ " }) return true
    if (t.first() in "│┃║" && t.drop(1).trimStart().firstOrNull()?.let { it in "╭┌" } == true) return t.none { it in "┬╦┳" }
    if (parseTabBar(t.trim('│', '┃', '|', ' ')) != null || isAgentStatusRow(row)) return true
    return isDialogHeaderRow(row) && indent <= 2 && t.length <= 90
}

/**
 * The user's own message echoed above the composer at the screen's left edge ("❯ text"), not an
 * option row. Only Claude's "❯" and Codex's "›" at column 0: a dialog's body is indented or framed,
 * and its "> " lines (a redirection, a quote) are not echoes.
 */
private val ECHO_ROW = Regex("""^[❯›]\s+(?!\d{1,2}[.)\s])\S""")
/** The same, numbered: the user's own numbered message echoed at the left edge ("❯ 1. text"). */
private val NUMBERED_ECHO_ROW = Regex("""^[❯›]\s+\d{1,2}[.)]\s""")

private val NUMBERED_ROW = Regex("""^[\s│┃]*[❯›>]?\s*(\d{1,2})[.)]\s""")

internal val CHECKBOX_LABEL = Regex("""^\[[ xX✓✔]]\s+""")

/**
 * 2.2.33: a Claude question without its whole footer, one of whose options would not be Claude's. A preview's border stands in
 * a label; or a label is on no row alone, so a description may be part of it; or no row is for a typed answer, as every
 * question has, so what was typed stands as an option. Then the keys, not a card. The review step has no such row either.
 */
private fun halfDrawnAsk(rows: List<String>, first: Int, p: Prompt): Boolean {
    val labels = p.choices.map { it.label.replace(CHECKBOX_LABEL, "") }
    if (labels.any { l -> l.any { it in "┌┐└┘│├┤" } }) return true
    if (rows.take(first).none(::claudeAskTab) || "Submit answers" in labels) return false
    return labels.none(::isClaudeTypeSomethingLabel) || labels.any { l -> rows.none { letters(l) in letters(it) } }
}

/** How many rows with text may sit between a dialog's last option and its footer. */
private const val FOOTER_WITHIN = 8
/** How far above its first option a dialog's top edge may be, and how many edges are tried. */
private const val TOP_WITHIN = 60
private const val EDGES_TRIED = 24

/** Reads in a row of the same dialog that confirm it when its top is proven but it draws no footer. */
internal const val FALLBACK_READS = 4
/** The same for OpenCode's form that runs off the terminal: its own parser proved its frame and its options. */
internal const val CUT_FORM_READS = 3
/** Complete reads that keep differing (a counter in the dialog) before the newest one shows. */
internal const val GIVE_UP_READS = 6
/** Reads that never prove a dialog before its card says the app couldn't read the question. */
internal const val UNREAD_AFTER = 8

internal fun widthOf(rows: List<String>) = rows.maxOfOrNull { it.trimEnd().length } ?: 0

/**
 * What [p]'s dialog proves on this read: its top (the nearest edge above the options, or the title
 * row just over it, as Kiro draws its tool, from which the same card reads, with no echoed prompt
 * between it and the options) and its footer (the dialog's own hint row under its options).
 */
internal fun dialogRead(
    rows: List<String>,
    p: Prompt,
    agent: String?,
    version: String?,
    blocked: Boolean,
    styledRows: List<String>? = null,
): QuestionRead {
    val unproven = QuestionRead(p, topped = false, complete = false)
    // 2.2.8: the card's own "Type to deny and steer" is not a row of the dialog; its hint row is.
    val heads = p.choices.filter { it.keys != OMP_STEER }.map(::headOf)
    if (heads.any { it.isEmpty() }) return unproven
    // Each option's row, from the last one up, each at or above the one after it.
    var at = rows.indexOfLast { letters(it).contains(heads.last()) && !isDialogFooterRow(it, agent) }
    if (at < 0) return unproven
    val last = at
    // 2.2.33: the row with the option's own number first. A description that names the option ("Continue fixing lane-a")
    // stood in for it, and the real first row above then read as an echoed prompt.
    // Only over the dialog's own footer: a screen that lost it proves nothing new.
    val keys = p.choices.filter { it.keys != OMP_STEER }.map { it.keys }
    val footed = (last + 1..rows.lastIndex).filter { rows[it].isNotBlank() }.take(FOOTER_WITHIN)
        .any { isDialogFooterRow(rows[it], agent) || claudeAskFooterAt(rows, it) }
    for ((i, h) in heads.withIndex().toList().dropLast(1).asReversed()) {
        val from = if (p.horizontal) at else at - 1
        val near = (from downTo maxOf(0, at - 12)).filter { letters(rows[it]).contains(h) }
        at = near.firstOrNull { footed && NUMBERED_ROW.find(rows[it])?.groupValues?.get(1) == keys[i] } ?: near.firstOrNull() ?: return unproven
    }
    val first = at
    val footer = (last + (if (p.horizontal) 0 else 1)..rows.lastIndex).filter { rows[it].isNotBlank() }
        .take(FOOTER_WITHIN).firstOrNull { isDialogFooterRow(rows[it], agent) || claudeAskFooterAt(rows, it) }
    // The user's echoed message (numbered or not) as a menu with nothing of a dialog above or under it: the chat, never a card.
    val echoed = footer == null && (ECHO_ROW.containsMatchIn(rows[first]) || NUMBERED_ECHO_ROW.containsMatchIn(rows[first]))
    if (agent.equals("claude", true) && (last + 1..rows.lastIndex).none { claudeAskFooterAt(rows, it) } && halfDrawnAsk(rows, first, p)) return unproven
    val width = widthOf(rows)
    val edges = (first - 1 downTo maxOf(0, first - TOP_WITHIN)).filter { topEdge(rows[it], width) }.take(EDGES_TRIED)
        // The title row over an edge (Kiro's tool), but not over a header row, which may be the chat's own prose.
        .flatMap { e -> listOfNotNull(e, (e - 1 downTo maxOf(0, e - 2)).firstOrNull { rows[it].isNotBlank() }
            ?.takeIf { !topEdge(rows[it], width) && !isDialogHeaderRow(rows[e]) }) } +
        // 2.2.4: a Claude dialog taller than the screen, read from its frame: its top is the screen's top row.
        listOfNotNull(0.takeIf { p.topOffScreen && first > 0 }) +
        // 2.2.7: the whole of such a dialog, read back from the pane's history: its top rule is the first row.
        listOfNotNull(0.takeIf { !p.topOffScreen && first > TOP_WITHIN && isRebuiltDialog(rows) && claudeFramedDialog(rows, first)?.top == 1 })
    for (top in edges) {
        if ((top + 1 until first).any { ECHO_ROW.containsMatchIn(rows[it]) || NUMBERED_ECHO_ROW.containsMatchIn(rows[it]) }) break
        // A header row that only starts like one ("Do you want to …") opens a dialog only with the dialog
        // right under it: a blank row between it and the options is the chat's paragraph break. An
        // agent's exact heading (Codex's, with blank rows in its dialog) is the dialog's own.
        if (isDialogHeaderRow(rows[top]) && !isNamedDialogHeading(rows[top]) && parseTabBar(rows[top].trim()) == null &&
            (top + 1 until first).any { rows[it].isBlank() }) continue
        val checkRows = styledRows ?: rows
        if (detectPrompt(checkRows.drop(top).joinToString("\n"), blocked, agent, version)?.forCard() == p ||
            (top == 0 && p.topOffScreen && footer != null &&
                (clippedDialogReview(checkRows.joinToString("\n"), agent)?.forCard() == p ||
                    agyClippedQuestion(checkRows.joinToString("\n"))?.forCard() == p)))
            return QuestionRead(p, topped = true, complete = footer != null)
    }
    return unproven.copy(refused = echoed)
}

/**
 * The screen-and-keys card's structure (2.2.2): its rows are the bottom of the screen, so the
 * dialog they show must have a proven top (an edge with no echoed prompt between it and the
 * bottom) and, to be complete, its footer near the bottom.
 */
private fun regionRead(rows: List<String>, p: Prompt, agent: String?): QuestionRead {
    val text = rows.withIndex().filter { it.value.isNotBlank() }
    val footer = text.takeLast(FOOTER_WITHIN).lastOrNull { isDialogFooterRow(it.value, agent) }?.index
    val bottom = footer ?: text.lastOrNull()?.index ?: return QuestionRead(p, topped = false, complete = false)
    val width = widthOf(rows)
    val top = (bottom - 1 downTo maxOf(0, bottom - 40)).firstOrNull { topEdge(rows[it], width) }
        ?: return QuestionRead(p, topped = false, complete = false)
    if ((top + 1 until bottom).any { ECHO_ROW.containsMatchIn(rows[it]) || NUMBERED_ECHO_ROW.containsMatchIn(rows[it]) }) return QuestionRead(p, topped = false, complete = false)
    return QuestionRead(p, topped = true, complete = footer != null)
}

/** A dialog's identity: its question, its options' labels (ticks aside) and its tab titles; the highlight is not part of it. */
// 2.2.18: rows that move by themselves (a timer, a spinner, an agent's status row) are not part of it either
// ([volatileFree]), so reads that differ only there confirm the card on the second complete read.
private fun identityOf(p: Prompt): Any = if (p.claudeExitControl) p.copy(selected = null) else Triple(
    volatileFree(p.question).trim(),
    p.choices.map { it.keys to it.label.replace(CHECKBOX_PREFIX, "").trim() } + listOfNotNull(p.claudeCheckboxAction?.label),
    p.shownParts().tabs.map { it.title } to p.region?.map { r -> volatileFreeRow(r).filterNot { it in MOVING_MARKS }.replace(Regex("""\d+"""), "#").replace(Regex("""\s+"""), " ").trim() },
)

/** The dialog a card belongs to: a multi-question dialog by its tab titles (its steps change the question), else its identity. */
private fun familyOf(p: Prompt): Any = p.shownParts().tabs.map { it.title }.takeIf { it.size >= 2 }?.let { "tabs" to it } ?: identityOf(p)

/**
 * 2.2.19: whether [a] and [b] are the same dialog apart from its highlight, its ticks and its current step
 * (a multi-question dialog by its tab titles): what an arrow, Space or Tab may change. Both null is the same.
 */
internal fun sameDialogFamily(a: Prompt?, b: Prompt?): Boolean =
    if (a == null || b == null) a == b else familyOf(a.forCard()) == familyOf(b.forCard())

/** Marks that move while you choose (the highlight, a filled radio, the current tab), left out of the comparison. */
private val MOVING_MARKS = "❯›>▶➤⟩→●◉○◯▸$TAB_CURRENT_MARK"

/**
 * What a pane's card shows after a read (2.2.2): [CARD] the read's own card, [READING] the neutral
 * card, [UNREAD] the card that says the question couldn't be read, [NONE] no card.
 */
internal enum class CardShows { CARD, READING, UNREAD, NONE }
internal data class Verdict(val shows: CardShows, val gaveUp: Boolean = false)

/**
 * Confirms question cards from consecutive reads, per pane (2.2.2); see the notes at the top of
 * this file. Memory only.
 */
internal class QuestionConfirm {
    private class State {
        var lastId: Any? = null
        var lastOmp: Prompt? = null
        var run = 0
        var family: Any? = null
        var confirmedId: Any? = null
        var differing = 0
        var waiting = 0
    }
    private val states = HashMap<String, State>()
    private val seen = HashSet<String>()

    /** Whether any read of [key] has been offered. */
    fun seen(key: String): Boolean = key in seen

    fun decide(key: String, read: QuestionRead?): Verdict {
        seen += key
        if (read == null) { forget(key); return Verdict(CardShows.NONE) }
        val p = read.prompt
        if (!needsConfirmation(p)) { forget(key); return Verdict(CardShows.CARD) }
        val s = states.getOrPut(key) { State() }
        if (!read.refused && read.topped) {
            val display = p.keepOmpCommand(s.lastOmp)
            val sameBox = s.lastOmp?.let { sameOmpBox(it, display) } == true
            s.lastOmp = display.takeIf { it.ompApproval }
            val id = identityOf(display)
            val family = familyOf(display)
            fun shown(gaveUp: Boolean = false): Verdict {
                s.family = family; s.confirmedId = id; s.differing = 0; s.waiting = 0
                return Verdict(CardShows.CARD, gaveUp)
            }
            // A confirmed dialog stays up through its own changes: the highlight, ticks, steps, and a
            // step with no footer of its own (Claude's review step) whose top is proven.
            if (s.family != null && (if (p.ompApproval) sameBox else family == s.family)) { s.lastId = id; return shown() }
            val repeated = if (p.ompApproval) sameBox else s.lastId == id
            s.run = if (repeated) s.run + 1 else 1
            s.lastId = id
            if (s.run >= (if (read.complete) 2 else if (p.openCodeQuestionFrame != null) CUT_FORM_READS else FALLBACK_READS)) return shown()
            if (read.complete && ++s.differing >= GIVE_UP_READS) return shown(gaveUp = true)
            if (!read.complete) s.differing = 0
        } else {
            s.lastOmp = null; s.lastId = null; s.run = 0; s.differing = 0
        }
        s.family = null; s.confirmedId = null
        return Verdict(if (++s.waiting >= UNREAD_AFTER) CardShows.UNREAD else CardShows.READING)
    }

    /** True when [read]'s card may show: confirmed now, or a card that needs no confirming. */
    fun offer(key: String, read: QuestionRead?): Boolean = decide(key, read).shows == CardShows.CARD

    /**
     * A background preview of [key]: primes [seen] and answers what a first read would, without
     * counting towards confirmation (2.2.20: the preview is not one of the two reads that confirm).
     */
    fun preview(key: String, read: QuestionRead?): Verdict {
        seen += key
        if (read == null) { forget(key); return Verdict(CardShows.NONE) }
        if (!needsConfirmation(read.prompt)) { forget(key); return Verdict(CardShows.CARD) }
        return Verdict(CardShows.READING)
    }

    fun forget(key: String) { states.remove(key) }
}

/** The last read's verdict for a pane, with the card it was made for. */
internal data class CardDecision(val parsed: Prompt?, val verdict: Verdict)

/**
 * The card the app shows for [parsed] (2.2.2): [parsed] when it needs no confirming or the last
 * read's verdict for exactly this card says it shows; the neutral or the unread card otherwise.
 */
internal fun shownCard(parsed: Prompt?, decision: CardDecision?, agent: String): Prompt? {
    if (parsed == null || !needsConfirmation(parsed)) return parsed
    // 2.2.18: the confirmed read and this one may differ only in rows that move by themselves (a timer ticked).
    val d = decision?.takeIf { it.parsed == parsed || it.parsed != null && it.parsed.selected == parsed.selected &&
        (sameOmpBox(it.parsed, parsed) || withoutVolatileRows(it.parsed) == withoutVolatileRows(parsed)) } ?: return readingQuestionCard(agent)
    return when (d.verdict.shows) {
        CardShows.CARD -> parsed.keepOmpCommand(d.parsed)
        CardShows.UNREAD -> unreadQuestionCard(agent).copy(
            region = parsed.region?.takeIf { r -> r.any { it.isNotBlank() } && r != listOf(UNREAD_SCREEN) }
                ?: listOf(UNREAD_SCREEN),
        )
        else -> readingQuestionCard(agent)
    }
}

/** The card a needs-you alert is made from (2.2.2): [prompt] once confirmed, else neutral words with no options. */
internal fun alertCard(prompt: Prompt?, confirmed: Boolean, agent: String): Prompt? =
    if (prompt != null && needsConfirmation(prompt) && !confirmed)
        Prompt(readingAlertText(agent), emptyList(), terminalReview = true, readingQuestion = true)
    else if (prompt?.historyReviewOnly == true) prompt.forCard() else prompt

/** How many more reads an alert may take to confirm its question, and the pause between them. */
internal const val ALERT_CONFIRM_READS = 10
internal const val ALERT_CONFIRM_PAUSE_MS = 700L

/**
 * Confirms an alert's question from [first], its first read, and up to [maxReads] more from [read]:
 * null stops (the pane stopped waiting); a blank read or one with no card is skipped. The confirmed
 * card and its screen, or null.
 */
internal suspend fun confirmByReads(first: String, firstPrompt: Prompt, agent: String?, version: String?,
                                    maxReads: Int = ALERT_CONFIRM_READS, read: suspend () -> String?): Pair<Prompt, String>? {
    val gate = QuestionConfirm()
    var text = first
    var p: Prompt? = firstPrompt
    var n = 0
    while (true) {
        val verdict = gate.decide("alert", p?.let { questionRead(text, it, agent, version, true) })
        if (verdict.shows == CardShows.CARD && p != null) return p to text
        if (verdict.shows == CardShows.UNREAD || n++ >= maxReads) return null
        text = read() ?: return null
        p = if (text.isBlank()) null else detectPrompt(text, true, agent, version)
    }
}

internal val CLAUDE_SINGLE_TAB = Regex("""^☐\s+(\S.{0,24})$""")
internal val CLAUDE_ASK_SINGLE_HEADER = Regex("""^Ask · (\S.{0,24})$""")
private val CLAUDE_TYPE_SOMETHING_LABEL = Regex("""^type something(?:\.| else)?$""", RegexOption.IGNORE_CASE)
internal fun isClaudeTypeSomethingLabel(label: String): Boolean = CLAUDE_TYPE_SOMETHING_LABEL.matches(label.trim())
private val CLAUDE_PREVIEW_OPTION = Regex("""^\s*[❯›]?\s*\d{1,2}[.)]\s+(\S.*)$""")

// Opens a Claude Ask footer. 2.1.341 lowercases these hints. A narrow pane can drop "to navigate"
// and can open the row with "←/→ to switch". "Enter to submit" is only the write-in row, and only
// when "to navigate" is still there, so Copilot's "enter to confirm" and a prose "esc to cancel" stay out.
// 2.2.19 (captured from Claude Code 2.1.351): a multi-select step has no "enter to select" at all,
// only "←/→ to switch · space to toggle · esc to cancel" (with "↑/↓ to navigate · " in front when wide),
// its Next button "↑/↓ to navigate · enter to confirm · esc to cancel", and an open write-in row
// "enter to submit · ctrl+g to edit in Vim · esc to cancel" (single-select) or "enter to confirm · ctrl+g
// to edit in Vim · esc to cancel" (multi-select), with no "to navigate". None was a footer, so the
// multi-select step, its Next button and a typed "Other" answer had no card.
private val CLAUDE_ASK_FOOTER_OPEN = Regex(
    """^(?:enter to select|↑/↓ to navigate|tab/arrow keys to navigate|←/→ to switch|space to toggle|enter to (?:submit|confirm) · ctrl\+g to edit[^·]*) · """,
    RegexOption.IGNORE_CASE,
)

private val CLAUDE_EDIT_FOOTER_OPEN = Regex("""^enter to (?:submit|confirm) · ctrl\+g to edit[^·]*$""", RegexOption.IGNORE_CASE)

internal fun claudeAskFooter(row: String): Boolean = row.trim().let { it ->
    if (it.length > 180 || !CLAUDE_ASK_FOOTER_OPEN.containsMatchIn(it)) return false
    val lower = it.lowercase()
    if (!lower.endsWith(" · esc to cancel")) return false
    val select = "enter to select" in lower
    val submit = "enter to submit" in lower && ("to navigate" in lower || "ctrl+g to edit" in lower)
    // 2.2.20: a lone multi-select question has no other tab to switch to: "↑/↓ to navigate · space to toggle · esc to cancel".
    val toggle = "space to toggle" in lower && ("←/→ to switch" in lower || "to navigate" in lower || lower.startsWith("space to toggle"))
    val confirm = "enter to confirm" in lower && ("to navigate" in lower || "ctrl+g to edit" in lower)
    select || submit || toggle || confirm
}

internal fun claudeAskFooterSpan(rows: List<String>, index: Int): Int {
    if (index !in rows.indices) return 0
    // 2.2.33: at about 40 columns the row ends inside "ctrl+g to edit in Vim" or at the dot behind it, whose space was
    // trimmed. The joined rows are still checked whole.
    val first = rows[index].trim().let { if (it.endsWith("·")) "$it " else it }
    if (!CLAUDE_ASK_FOOTER_OPEN.containsMatchIn(first) && !CLAUDE_EDIT_FOOTER_OPEN.containsMatchIn(first)) return 0
    if (claudeAskFooter(first)) return 1
    var joined = first
    for (span in 2..3) {
        val next = rows.getOrNull(index + span - 1)?.trim() ?: break
        if (next.isEmpty()) break
        joined = "${joined.trimEnd()} $next"
        if (claudeAskFooter(joined)) return span
    }
    return 0
}

internal fun claudeAskFooterAt(rows: List<String>, index: Int): Boolean = claudeAskFooterSpan(rows, index) > 0

private fun claudeAskHasAskCue(rows: List<String>, before: Int): Boolean {
    for (i in before - 1 downTo 0) {
        val r = rows[i]
        if (CLAUDE_DIALOG_TOP_RULE.matches(r)) break
        if (claudeAskTab(r) ||
            CLAUDE_COMPACT_ASK_INDICATOR.matches(r.trim()) ||
            CLAUDE_TABBED_CHECKBOX.containsMatchIn(r) ||
            CLAUDE_CARD_UNNUMBERED_CHAT.matches(r.trim()) ||
            CLAUDE_PREVIEW_OPTION.matchEntire(r)?.groupValues?.get(1)?.let {
                isClaudeTypeSomethingLabel(it) || it.equals("Chat about this", ignoreCase = true)
            } == true
        ) return true
    }
    return false
}

internal fun claudeAskFooterStart(rows: List<String>): Int {
    val last = rows.indexOfLast { it.isNotBlank() }
    if (last < 0) return -1
    // 2.2.33: the longest one first. "enter to select · esc to cancel" is a whole footer by itself, so at 40 columns the row
    // above it ("↑/↓ to navigate · ←/→ to switch ·") was read as part of the last option.
    for (start in maxOf(0, last - 2)..last) {
        val span = claudeAskFooterSpan(rows, start)
        if (span > 0 && start + span - 1 == last) {
            val footer = rows.subList(start, last + 1).joinToString(" ").lowercase()
            // Narrow Ask footers drop "to navigate" and look like a plain permission footer
            // ("Enter to select · Esc to cancel"); require an Ask structural cue in that case.
            // 2.2.19: "enter to confirm" is also the footer of Claude's other pickers, so it needs the Ask's own cue.
            // 2.2.20: so does the lone multi-select's, which Claude's own lists share.
            val confirm = "enter to confirm" in footer || "space to toggle" in footer && "←/→ to switch" !in footer
            if (!confirm && ("to navigate" in footer || "←/→ to switch" in footer) || claudeAskHasAskCue(rows, start)) {
                return start
            }
            return -1
        }
    }
    return -1
}

internal fun claudeAskTab(row: String): Boolean =
    parseTabBar(row) != null || CLAUDE_SINGLE_TAB.matches(row.trim()) || CLAUDE_ASK_SINGLE_HEADER.matches(row.trim())

internal val CLAUDE_TABBED_CHOICE = Regex("""^(❯ |› |  )(\d{1,2})\. (\S.*)$""")
internal val CLAUDE_TABBED_CHECKBOX = Regex("""^\s*[❯›]?\s*\d{1,2}\. \[[ xX✓✔]]""")
private val CLAUDE_UNNUMBERED_CHAT = Regex("""^(❯ |› |  )Chat about this$""")
internal val CLAUDE_CARD_UNNUMBERED_CHAT = Regex("""^(?:[❯›]\s+)?Chat about this$""")

/** Align [plainWindow] lines with the last matching slice of ANSI-styled lines in [styled], or null if plain. */
internal fun alignStyledWindow(styled: String?, plainWindow: List<String>): List<String>? {
    if (styled == null || '\u001B' !in styled || plainWindow.isEmpty()) return null
    val raw = styled.lines()
    val stripped = stripAnsi(styled).lines()
    if (raw.size != stripped.size || raw.size < plainWindow.size) return null
    val n = plainWindow.size
    for (start in raw.size - n downTo 0) {
        if ((0 until n).all { i -> stripped[start + i] == plainWindow[i] }) return raw.subList(start, start + n)
    }
    return null
}

/** True when every non-whitespace glyph on a styled terminal row is drawn faint or grey (description text). */
internal fun isClaudeGreyStyledRow(styledRow: String): Boolean {
    val visible = styledChars(styledRow).filter { !it.ch.isWhitespace() }
    return visible.isNotEmpty() && visible.all { it.grey || it.faint }
}

/** Width of Claude's dialog rules in [rows] (falls back to max row width). */
internal fun claudeAskWrapWidth(rows: List<String>): Int =
    rows.filter { CLAUDE_DIALOG_TOP_RULE.matches(it) }.maxOfOrNull { it.trimEnd().length } ?: widthOf(rows)

/** True when a 5+-space indented row continues the option's label rather than starting/continuing a description. */
internal fun isClaudeLabelContinuation(
    plainRow: String,
    styledRow: String?,
    hasAnsi: Boolean,
    currentLabel: String,
    inDescription: Boolean,
    prevRowLen: Int = 0,
    wrapWidth: Int = 0,
): Boolean {
    if (inDescription) return false
    val t = plainRow.trim()
    val firstWord = t.substringBefore(' ')
    // 2.2.15 (the user: a long question "didn't render in chat view"): a row with no style at all in a styled read is
    // either a wrapped label (drawn in the default colour) or a row the plain history read added above the styled
    // screen ([mergeHistoryReads]), whose grey is lost. A label wraps only when its next word did not fit on the
    // row above, so such a row continues the label only then; a description row taken for one swallowed half of
    // option 1's description into its label (captures/hd2215-long/claude/long-44x21).
    if (hasAnsi && styledRow != null && '\u001B' in styledRow) return !isClaudeGreyStyledRow(styledRow)
    if (hasAnsi && styledRow != null) return t.isNotEmpty() && wrapWidth >= 20 && prevRowLen > 0 &&
        (currentLabel.count { it == '(' } > currentLabel.count { it == ')' } || prevRowLen + 1 + firstWord.length >= wrapWidth)
    if (t.isEmpty()) return false
    if (currentLabel.count { it == '(' } > currentLabel.count { it == ')' }) return true
    // 2.2.17: a capitalised row is a description, not a wrap. A 52-col label already fills the row,
    // so the width check below cannot tell "Treat …" from the rest of the label.
    if (t.first().isUpperCase()) return false
    return wrapWidth >= 20 && prevRowLen > 0 && prevRowLen + 1 + firstWord.length >= wrapWidth - 2
}

internal data class ParsedAskOption(
    val rowIndex: Int,
    val key: String,
    val focused: Boolean,
    var label: String,
    var lastLabelRowLen: Int = 0,
    val descParts: MutableList<String> = mutableListOf(),
    var inDescription: Boolean = false,
)

internal fun hasClaudeGreyAnsi(styledWindow: List<String>?): Boolean =
    styledWindow != null && styledWindow.any { '\u001B' in it && isClaudeGreyStyledRow(it) }

internal fun parseClaudeAskOptions(
    beforeRule: List<IndexedValue<String>>,
    styledWindow: List<String>?,
    windowOffset: Int,
    wrapWidth: Int,
): List<ParsedAskOption>? {
    val out = mutableListOf<ParsedAskOption>()
    val hasAnsi = hasClaudeGreyAnsi(styledWindow)
    for (row in beforeRule) {
        val m = CLAUDE_TABBED_CHOICE.matchEntire(row.value)
        if (m != null) {
            out += ParsedAskOption(
                rowIndex = row.index,
                key = m.groupValues[2],
                focused = m.groupValues[1] != "  ",
                label = m.groupValues[3].trimEnd(),
                lastLabelRowLen = row.value.trimEnd().length,
            )
            continue
        }
        if (CLAUDE_SINGLE_DESCRIPTION.matches(row.value)) {
            val current = out.lastOrNull() ?: return null
            val styledRow = styledWindow?.getOrNull(windowOffset + row.index)
            if (isClaudeLabelContinuation(
                    plainRow = row.value,
                    styledRow = styledRow,
                    hasAnsi = hasAnsi,
                    currentLabel = current.label,
                    inDescription = current.inDescription,
                    prevRowLen = current.lastLabelRowLen,
                    wrapWidth = wrapWidth,
                )) {
                current.label = current.label + " " + row.value.trim()
                current.lastLabelRowLen = row.value.trimEnd().length
            } else {
                current.inDescription = true
                current.descParts += row.value.trim()
            }
            continue
        }
        return null
    }
    return out
}

/** Join consecutive wrapped Ask question rows into paragraphs so embedded colons do not scramble text. */
internal fun claudeAskQuestionLines(question: List<IndexedValue<String>>): List<QLine> {
    val paras = mutableListOf<String>()
    val gaps = mutableListOf<Boolean>()
    var prevIndex = Int.MIN_VALUE
    for (row in question) {
        val line = row.value.removePrefix("│").trim()
        if (line.isEmpty()) continue
        val bullet = line.first() in "●•◆"
        val gap = row.index > prevIndex + 1
        if (paras.isEmpty() || gap || bullet) {
            paras += line
            gaps += gap
        } else {
            paras[paras.lastIndex] = paras.last() + " " + line
        }
        prevIndex = row.index
    }
    return paras.zip(gaps) { text, gap -> QLine(text, gapBefore = gap) }
}

internal fun buildClaudeAskPrompt(
    title: String,
    parts: QuestionParts,
    window: List<String>,
    bar: Int,
    footer: Int,
    options: List<IndexedValue<String>>,
    rule: Int,
    regionStart: Int,
    optionRowOffset: Int,
    bodyOffset: Int,
    styledWindow: List<String>?,
    preview: String?,
    previewMalformed: Boolean = false,
    wrapWidth: Int = claudeAskWrapWidth(window),
): Prompt {
    val region = window.subList(regionStart, window.size)
    fun review() = Prompt(
        title.ifBlank { "Claude question" }, emptyList(), region = region,
        terminalReview = true, parts = parts, claudeAsk = true,
    )
    if (title.isBlank() || previewMalformed) return review()
    if (rule >= 0 && rule != options.lastIndex - 1) return review()
    val beforeRule = if (rule >= 0) options.take(rule) else options
    val parsedBefore = parseClaudeAskOptions(beforeRule, styledWindow, bodyOffset, wrapWidth) ?: return review()
    val footerText = (footer until window.size).joinToString(" ") { window[it].trim() }
    val previewMode = preview != null || "n to add notes" in footerText
    if (previewMode && rule < 0) return review()
    if ("n to add notes" in footerText && preview == null) return review()
    val focused: ParsedAskOption
    var writeIn: String? = null
    var writeInFocused = false
    var writeInMax = 0
    val combined = if (previewMode) {
        val afterRow = options.last()
        if (parsedBefore.size !in 2..5) return review()
        val nums = parsedBefore.mapNotNull { it.key.toIntOrNull() }
        if (nums != (1..parsedBefore.size).toList() || parsedBefore.any { isTypedAnswerChoice(it.label) }) return review()
        val chatNumMatch = CLAUDE_TABBED_CHOICE.matchEntire(afterRow.value)
        val chatUnnumbered = CLAUDE_UNNUMBERED_CHAT.matchEntire(afterRow.value)
        val chatOpt = when {
            chatUnnumbered != null -> ParsedAskOption(
                rowIndex = afterRow.index,
                key = (parsedBefore.size + 1).toString(),
                focused = chatUnnumbered.groupValues[1] != "  ",
                label = "Chat about this",
            )
            chatNumMatch != null && chatNumMatch.groupValues[3].trimEnd() == "Chat about this" &&
                chatNumMatch.groupValues[2].toIntOrNull() == parsedBefore.size + 1 -> ParsedAskOption(
                rowIndex = afterRow.index,
                key = chatNumMatch.groupValues[2],
                focused = chatNumMatch.groupValues[1] != "  ",
                label = "Chat about this",
            )
            else -> return review()
        }
        // In preview mode when focus moves to Chat about this, Claude keeps ❯ on the last-previewed numbered option.
        focused = if (chatOpt.focused && parsedBefore.count { it.focused } <= 1) {
            chatOpt
        } else if (!chatOpt.focused) {
            parsedBefore.filter { it.focused }.singleOrNull() ?: return review()
        } else {
            return review()
        }
        parsedBefore + chatOpt
    } else {
        val all = if (rule >= 0) {
            val afterRow = options.last()
            val afterMatch = CLAUDE_TABBED_CHOICE.matchEntire(afterRow.value) ?: return review()
            val chatOpt = ParsedAskOption(
                rowIndex = afterRow.index,
                key = afterMatch.groupValues[2],
                focused = afterMatch.groupValues[1] != "  ",
                label = afterMatch.groupValues[3].trimEnd(),
            )
            val joined = parsedBefore + chatOpt
            val nums = joined.mapNotNull { it.key.toIntOrNull() }
            if (joined.size !in 4..6 || nums != (1..joined.size).toList() || joined.last().label != "Chat about this") return review()
            joined
        } else {
            val nums = parsedBefore.mapNotNull { it.key.toIntOrNull() }
            if (parsedBefore.size !in 3..5 || nums != (1..parsedBefore.size).toList()) return review()
            parsedBefore
        }
        val custom = parsedBefore.last()
        val nativeEditor = custom.focused && "ctrl+g to edit" in footerText
        writeInFocused = nativeEditor
        if (nativeEditor) writeInMax = (wrapWidth - 9).coerceAtLeast(1)
        if (!isClaudeTypeSomethingLabel(custom.label)) {
            // 2.2.32: a long answer wraps, and Claude's tick stays at the end of its first row.
            val first = CLAUDE_TABBED_CHOICE.matchEntire(beforeRule.first { it.index == custom.rowIndex }.value)!!.groupValues[3].trimEnd()
            val checked = parts.tabs.any { it.current && it.done } && first.endsWith(" ✔")
            if (!checked && !nativeEditor) return review()
            val value = (listOf(if (checked) first.removeSuffix(" ✔").trimEnd() else first) +
                beforeRule.filter { it.index > custom.rowIndex }.map { it.value.trim() }).joinToString(" ")
            if (value.isBlank() || value.any(Char::isISOControl) || beforeRule.last().value.trimEnd().length >= wrapWidth - 1) return review()
            writeIn = value.takeUnless { isClaudeTypeSomethingLabel(it) && nativeEditor }
            writeInMax = (wrapWidth - 9).coerceAtLeast(1)
            custom.label = "Type something."
        }
        focused = all.filter { it.focused }.singleOrNull() ?: return review()
        all
    }
    val choices = combined.map { opt ->
        val desc = if (isTypedAnswerChoice(opt.label)) null
        else opt.descParts.joinToString(" ").trim().takeIf { it.isNotEmpty() }
        Choice(opt.label, opt.key, false, description = desc)
    }
    return Prompt(
        title,
        choices,
        selected = focused.key,
        parts = parts,
        claudeAsk = true,
        preview = preview,
        claudeWriteIn = writeIn,
        claudeWriteInFocused = writeInFocused,
        claudeWriteInMax = writeInMax,
    ).also {
        it.dialogRows = DialogRows(region.map(::cardRegionRow), combined.map { opt -> opt.rowIndex + optionRowOffset })
    }
}

/** The native tabbed Ask layout with a guttered question and the separate Chat action. */
internal fun claudeGutteredTabAsk(
    text: String,
    recovered: Boolean = false,
    styled: String? = null,
    allowUnclippedFooter: Boolean = false,
): Prompt? {
    val input = withoutClaudeChromeUnderDialog(text).lines()
    val window = (if (recovered) input.takeLast(TALL_DIALOG_MAX_LINES) else claudeDialogWindow(input, "claude"))
        .dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(window)
    if (footer < 0) return null
    val bar = (footer - 1 downTo 0).firstOrNull { claudeAskTab(window[it]) } ?: return null
    val parsedBar = parseTabBar(window[bar])
    val singleHeaderMatch = if (parsedBar == null) CLAUDE_ASK_SINGLE_HEADER.matchEntire(window[bar].trim()) else null
    val singleTitle = if (parsedBar == null) {
        CLAUDE_SINGLE_TAB.matchEntire(window[bar].trim())?.groupValues?.get(1)?.trim()
            ?: singleHeaderMatch?.groupValues?.get(1)?.trim() ?: return null
    } else null
    val (parsedTabs, inlineQuestion) = parsedBar ?: (emptyList<QTab>() to "")
    if (parsedTabs.isNotEmpty() && (inlineQuestion.isNotEmpty() || parsedTabs.count { it.submit } != 1 || !parsedTabs.last().submit ||
        !(window[bar].trim().startsWith("←") && window[bar].trim().endsWith("→") || plainAskBar(window[bar])))) return null
    if (!recovered && (parsedTabs.isEmpty() || plainAskBar(window[bar])) && bar > 0 && !CLAUDE_DIALOG_TOP_RULE.matches(window[bar - 1])) return null
    val hasScrollIndicator = footer > 0 && CLAUDE_SCROLL_INDICATOR.matches(window[footer - 1].trim())
    val hasBottomScrollIndicator = footer > 0 && "↓" in window[footer - 1]
    // 2.2.19: Claude Code 2.1.352 in a 28-row pane scrolls only the top rule off a tall question and draws "↑ 1 more
    // line" over the footer, with the plain tab bar on the screen's top row: that row is chrome, not an option.
    val hasClipUpOnly = !recovered && footer > 0 && CLAUDE_SMALL_CLIP_COUNT.matches(window[footer - 1].trim()) &&
        (parsedTabs.isEmpty() || bar == 0 && plainAskBar(window[bar]))
    if (recovered && (bar != 0 || (!allowUnclippedFooter && !CLAUDE_SINGLE_CLIP_COUNT.matches(window[footer - 1].trim())) ||
            parsedTabs.isNotEmpty() && window[bar].count { it == TAB_CURRENT_MARK } != 1)) return null
    val hasAskMargin = (singleHeaderMatch != null || plainAskBar(window[bar])) && window[bar].startsWith("  ")
    val extracted = extractClaudeAskPreview(window)
    val rows = extracted.rows
    val bodyEnd = footer - if ((recovered && (if (allowUnclippedFooter) hasScrollIndicator else true)) || hasClipUpOnly) 1 else 0
    val body = rows.subList(bar + 1, bodyEnd).withIndex()
        .map { IndexedValue(it.index, if (hasAskMargin) it.value.removePrefix("  ") else it.value) }
        .filter { it.value.isNotBlank() }
    if (!recovered && parsedTabs.isEmpty() && body.firstOrNull()?.value?.startsWith("│ ") == true) {
        val gutterRows = body.takeWhile { it.value.startsWith("│") }
        if (gutterRows.any {
                // 2.2.13: a bare "│" row is a blank line inside the question (a paragraph break), not a
                // reason to refuse the dialog: only a code fence or an indented block still is.
                it.value.removePrefix("│ ").trimStart().startsWith("```") ||
                    it.value.startsWith("│     ")
            }) return null
    }
    val question = if (body.firstOrNull()?.value?.startsWith("│ ") == true) {
        body.takeWhile { it.value.startsWith("│ ") || it.value.trimEnd() == "│" }
    } else {
        body.takeWhile {
            !CLAUDE_TABBED_CHOICE.matches(it.value) && !CLAUDE_DIALOG_TOP_RULE.matches(it.value) &&
                !CLAUDE_TABBED_CHECKBOX.containsMatchIn(it.value) && !CLAUDE_CLIPPED_ACTION.matches(it.value) &&
                !CLAUDE_SINGLE_DESCRIPTION.matches(it.value)
        }
    }
    if (question.isEmpty()) return null
    val options = body.drop(question.size)
    val rule = options.indexOfLast { CLAUDE_DIALOG_TOP_RULE.matches(it.value) }
    // Other native forms, especially the checkbox dialog and its unnumbered Next button,
    // still use the existing parser.
    // 2.2.17: the plain tab bar's dialog has no rule or Chat row below its options.
    if ((rule < 0 && (recovered || parsedTabs.isNotEmpty() && !plainAskBar(window[bar]))) ||
        options.let { if (rule >= 0) it.take(rule) else it }.any {
            CLAUDE_TABBED_CHECKBOX.containsMatchIn(it.value) || CLAUDE_CLIPPED_ACTION.matches(it.value)
        }) {
        // 2.2.20: a lone multi-select ("Ask · Title") has no tab bar for that parser; it is read, and answered in the terminal.
        if (recovered || singleHeaderMatch == null) return null
        val asked = claudeAskQuestionLines(question)
        return Prompt(asked.joinToString(" ") { it.text }.trim(), emptyList(), region = window.subList(bar, window.size), terminalReview = true,
            parts = questionParts(asked).copy(tabs = listOf(QTab(singleTitle!!, done = false, current = true))), claudeAsk = true)
    }

    val lines = claudeAskQuestionLines(question)
    val title = lines.joinToString(" ") { it.text }.trim()
    val tabs = if (parsedTabs.isNotEmpty()) parsedTabs else listOf(QTab(singleTitle!!, done = false, current = true))
    val parts = questionParts(lines).copy(tabs = tabs)
    val styledWindow = alignStyledWindow(styled, window)
    if (tabs.none { it.current && !it.submit } || (rule < 0 && parsedTabs.isEmpty() && !recovered && hasBottomScrollIndicator)) {
        return Prompt(
            title.ifBlank { "Claude question" }, emptyList(), region = window.subList(bar, window.size),
            terminalReview = true, parts = parts, claudeAsk = true,
        )
    }
    return buildClaudeAskPrompt(
        title = title,
        parts = parts,
        window = window,
        bar = bar,
        footer = footer,
        options = options,
        rule = rule,
        regionStart = bar,
        optionRowOffset = 1,
        bodyOffset = bar + 1,
        styledWindow = styledWindow,
        preview = extracted.preview,
        previewMalformed = extracted.malformed,
        wrapWidth = (claudeAskWrapWidth(window) - if (hasAskMargin) 2 else 0).coerceAtLeast(20),
    )
}

private val CLAUDE_PREVIEW_TOP = Regex("""┌─+┐\s*""")
private val CLAUDE_PREVIEW_BOTTOM = Regex("""└─+┘\s*""")

internal data class ClaudeAskPreview(val rows: List<String>, val preview: String?, val malformed: Boolean = false)

/** Remove a complete right-hand preview in a live Claude AskUserQuestion frame and keep its text. */
internal fun extractClaudeAskPreview(rows: List<String>): ClaudeAskPreview {
    val footer = claudeAskFooterStart(rows)
    if (footer < 0) return ClaudeAskPreview(rows, null)
    val tab = (footer - 1 downTo 0).firstOrNull { claudeAskTab(rows[it]) }
    val searchFrom = when {
        tab != null -> tab + 1
        footer >= 2 && CLAUDE_SMALL_CLIP_COUNT.matches(rows[footer - 1].trim()) -> 0
        else -> return ClaudeAskPreview(rows, null)
    }
    val start = (searchFrom until footer).firstOrNull { i ->
        val row = rows[i]
        val col = row.indexOf('┌')
        col > 0 && CLAUDE_PREVIEW_OPTION.matches(row.take(col)) && CLAUDE_PREVIEW_TOP.matches(row.substring(col))
    } ?: return ClaudeAskPreview(rows, null)
    val col = rows[start].indexOf('┌')
    val previewLines = mutableListOf<String>()
    var end = -1
    for (i in start + 1 until footer) {
        val sub = rows[i].drop(col)
        val ch = sub.firstOrNull() ?: return ClaudeAskPreview(rows, null, malformed = true)
        when (ch) {
            '└' -> if (CLAUDE_PREVIEW_BOTTOM.matches(sub)) { end = i; break } else return ClaudeAskPreview(rows, null, malformed = true)
            '│' -> {
                val trimmed = sub.trimEnd()
                val inner = if (trimmed.length >= 2 && trimmed.last() == '│') trimmed.substring(1, trimmed.lastIndex) else trimmed.drop(1)
                previewLines += inner.removePrefix(" ").trimEnd()
            }
            '├' -> {
                val note = sub.trim('├', '┤', '─', ' ').trim()
                if (note.isNotEmpty()) previewLines += note
            }
            '┤' -> if (sub.trim() != "┤") return ClaudeAskPreview(rows, null, malformed = true)
            else -> return ClaudeAskPreview(rows, null, malformed = true)
        }
    }
    if (end < 0 || previewLines.isEmpty()) return ClaudeAskPreview(rows, null, malformed = true)
    val noteIndices = mutableSetOf<Int>()
    var inNotes = false
    for (i in end + 1 until footer) {
        if (CLAUDE_DIALOG_TOP_RULE.matches(rows[i])) break
        val tail = if (rows[i].length > col) rows[i].substring(col).trim() else ""
        val startsNote = tail.startsWith("Notes:") && rows[i].indexOfFirst { it != ' ' }.let {
            it < 0 || it >= col || rows[i].take(col).matches(Regex("""^\s*(?:[❯›]?\s*\d{1,2}[.)]\s+.*|\s*)$"""))
        }
        if (startsNote) {
            noteIndices += i
            inNotes = true
        } else if (inNotes && tail.isNotEmpty() && rows[i].length > col && rows[i].take(col).isBlank()) {
            noteIndices += i
        } else if (rows[i].isNotBlank()) {
            inNotes = false
        }
    }
    val cleanedRows = rows.mapIndexed { i, row ->
        if (i in start..end || i in noteIndices) row.take(col).trimEnd() else row
    }
    val cleanedPreview = previewLines
        .dropWhile { it.isBlank() }
        .dropLastWhile { it.isBlank() }
        .joinToString("\n")
        .takeIf { it.isNotBlank() }
    return ClaudeAskPreview(cleanedRows, cleanedPreview)
}

/** Remove a complete right-hand preview only in a live Claude AskUserQuestion frame. */
internal fun withoutClaudeAskPreview(rows: List<String>): List<String> = extractClaudeAskPreview(rows).rows

private val CLAUDE_CLIPPED_OPTION = Regex("""^\s*([❯›]?)\s*(\d{1,2})[.)]\s+\S.*$""")

internal val CLAUDE_CLIPPED_CHECKBOX = Regex("""^\s*([❯›]?)\s*(\d{1,2})\. \[[ xX✓✔]\] \S.*$""")
internal val CLAUDE_CLIPPED_CHAT = Regex("""^\s*([❯›]?)\s*(\d{1,2})\. Chat about this$""")
internal val CLAUDE_CLIPPED_ACTION = Regex("""^\s*([❯›]?)\s*(Next|Submit)$""")
private val CLAUDE_SUBMIT_CHOICE = Regex("""^\s*([❯›]?)\s*1\. Submit answers$""")
private val CLAUDE_CANCEL_CHOICE = Regex("""^\s*([❯›]?)\s*2\. Cancel$""")
private val CLAUDE_SUBMIT_SUMMARY_LINE = Regex("""^(?:Review your answers|Ready to submit your answers\?|⚠\s+\S.*|\s*│.*|\s*●\s+\S.*|\s*→\s+\S.*)$""")

internal val CLAUDE_SINGLE_CLIP_COUNT = Regex("""^↑ ([1-9][0-9]*) more lines?$""")
internal val CLAUDE_SCROLL_INDICATOR = Regex("""^(?:↑ [1-9][0-9]* more lines?(?:\s*·\s*↓ [1-9][0-9]* more lines?)?|↓ [1-9][0-9]* more lines?)$""")
private val CLAUDE_SMALL_CLIP_COUNT = Regex("""^↑ [1-3] more lines?$""")
/**
 * 2.2.19: Claude Code 2.1.352's compact view of an Ask taller than its pane ("↑ 8 more lines · +4 more options"):
 * options are off screen, so the screen alone never makes an answerable card.
 */
internal val CLAUDE_COMPACT_ASK_INDICATOR = Regex("""^(?:[↑↓] ([1-9][0-9]*) more lines?\s*·\s*)?\+[1-9][0-9]* more options?(?:\s*·\s*Options? .+ selected)?$""")

/**
 * 2.2.19 (the user, 2026-12-17: "ClAude says it can't read the pane screen and isn't rendering the question"): an Ask in
 * Claude's compact view (or its list with "↓ 4 more"), as a review card with the rows shown and the question's top marked as off screen. Its
 * [Prompt.topOffScreen] sends it to the tall-question recovery and the session-log question; it is never misread as
 * a numbered list and never ends as "couldn't read". Null when the screen is not that view.
 */
internal fun claudeCompactAskReview(text: String): Prompt? {
    val h = ClaudeCompactAsk.hidden(text) ?: return null
    val note = QBlock(QKind.TEXT, QUESTION_CONTINUES_ABOVE_NOTE).takeUnless { h.whole }
    val blocks = listOfNotNull(note) + listOfNotNull(h.text.takeIf(String::isNotEmpty)?.let { QBlock(QKind.TEXT, it) })
    return Prompt(h.text.ifEmpty { QUESTION_CONTINUES_ABOVE_NOTE }, emptyList(), region = h.rows, terminalReview = true,
        topOffScreen = true, claudeAsk = true, parts = QuestionParts(tabs = emptyList(), blocks = blocks))
}
private val CLAUDE_CLIPPED_TYPE = Regex("""^  (\d{1,2})\. Type something(?:\.| else)?$""", RegexOption.IGNORE_CASE)
private val CLAUDE_CLIPPED_TYPE_FOCUSABLE = Regex("""^\s*([❯›]?)\s*(\d{1,2})\. Type something(?:\.| else)?$""", RegexOption.IGNORE_CASE)
private val CLAUDE_CLIPPED_CHAT_PLAIN = Regex("""^  (\d{1,2})\. Chat about this$""")
internal val CLAUDE_SINGLE_DESCRIPTION = Regex("""^ {5,}\S.*$""")

/**
 * Q-C2: When Claude scrolls only the tab bar and top rule off screen ("↑ 1 more line"),
 * the entire guttered question, all choices, focus marker, and footer stay visible on screen.
 * On tall screens (e.g., 60x47) where the entire option block and >= 10 guttered question lines
 * are visible, keep the question answerable with a quiet note of how many header/context lines are above.
 */
internal fun claudeGutteredVisibleAsk(text: String, styled: String? = null): Prompt? {
    val input = withoutClaudeChromeUnderDialog(text).lines()
    val window = claudeDialogWindow(input, "claude").dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(window)
    if (footer < 2 || window.take(footer).any { claudeAskTab(it) }) return null
    val clipCount = CLAUDE_SINGLE_CLIP_COUNT.matchEntire(window[footer - 1].trim())
        ?.groupValues?.get(1)?.toIntOrNull() ?: return null
    val extracted = extractClaudeAskPreview(window)
    val rows = extracted.rows
    val body = rows.subList(0, footer - 1).withIndex().filter { it.value.isNotBlank() }
    val question = body.takeWhile { it.value.startsWith("│ ") || it.value.trimEnd() == "│" }
    if (question.isEmpty()) return null
    val tallCompleteScreen = window.size >= 30 && question.size >= 10
    if (clipCount > 3 && !tallCompleteScreen) return null
    val options = body.drop(question.size)
    val rule = options.indexOfLast { CLAUDE_DIALOG_TOP_RULE.matches(it.value) }
    if (rule < 0 ||
        options.take(rule).any { CLAUDE_TABBED_CHECKBOX.containsMatchIn(it.value) ||
            CLAUDE_CLIPPED_ACTION.matches(it.value) }) return null
    val lines = claudeAskQuestionLines(question)
    val title = lines.joinToString(" ") { it.text }.trim()
    if (title.firstOrNull()?.isUpperCase() != true || title.lastOrNull() !in setOf('?', '.', ':', '!')) return null
    val styledWindow = alignStyledWindow(styled, window)
    val firstRegionIdx = body.first().index
    val baseParts = questionParts(lines).let { parts ->
        if (clipCount > 3) {
            parts.copy(blocks = listOf(QBlock(QKind.TEXT, "$clipCount lines above the top of this question are off screen.")) + parts.blocks)
        } else parts
    }
    val prompt = buildClaudeAskPrompt(
        title = title,
        parts = baseParts,
        window = window,
        bar = 0,
        footer = footer,
        options = options,
        rule = rule,
        regionStart = firstRegionIdx,
        optionRowOffset = -firstRegionIdx,
        bodyOffset = 0,
        styledWindow = styledWindow,
        preview = extracted.preview,
        previewMalformed = extracted.malformed,
    )
    return prompt.takeUnless { it.terminalReview }
}

/**
 * Single-question multiSelect dialog where only the top title line scrolled off ("↑ 1 more line" above
 * the footer, blank line above an un-guttered question row): every checkbox option, Submit/Next,
 * Chat about this, focus, and footer are visible on screen.
 */
internal fun claudeVisibleCheckboxAsk(text: String, styled: String? = null): Prompt? {
    val input = withoutClaudeChromeUnderDialog(text).lines()
    val window = claudeDialogWindow(input, "claude").dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(window)
    if (footer < 6 || window.take(footer).any { claudeAskTab(it) }) return null
    if (window.subList(footer, window.size).any { "Tab/Arrow keys" in it }) return null
    if (window.first().isNotBlank() || window[footer - 1].trim() != "↑ 1 more line") return null
    val body = window.subList(0, footer - 1).withIndex().filter { it.value.isNotBlank() }
    val question = body.takeWhile {
        !CLAUDE_CLIPPED_CHECKBOX.matches(it.value) && !CLAUDE_DIALOG_TOP_RULE.matches(it.value) &&
            !CLAUDE_TABBED_CHOICE.matches(it.value) && !CLAUDE_CLIPPED_ACTION.matches(it.value) &&
            !CLAUDE_SINGLE_DESCRIPTION.matches(it.value)
    }
    if (question.isEmpty()) return null
    val options = body.drop(question.size)
    val lines = claudeAskQuestionLines(question)
    val title = lines.joinToString(" ") { it.text }.trim()
    if (title.isBlank()) return null
    val styledWindow = alignStyledWindow(styled, window)
    return parseClaudeCheckboxPrompt(
        title = title,
        parts = questionParts(lines),
        window = window,
        options = options,
        styledWindow = styledWindow,
        approvalIdentityText = text,
        minParsed = 3,
    )
}

/**
 * Shared parser for Claude Code multi-select checkbox Ask sections (2..K `[ ]/[x]` choices, optional
 * `Type something.`, `Next`/`Submit` action, divider, and `Chat about this`).
 */
internal fun parseClaudeCheckboxPrompt(
    title: String,
    parts: QuestionParts,
    window: List<String>,
    options: List<IndexedValue<String>>,
    styledWindow: List<String>?,
    approvalIdentityText: String,
    regionStart: Int = 0,
    minParsed: Int = 2,
): Prompt? {
    val rule = options.indexOfLast { CLAUDE_DIALOG_TOP_RULE.matches(it.value) }
    if (rule < 3 || rule != options.lastIndex - 1) return null
    val actionRow = options[rule - 1]
    val actionMatch = CLAUDE_CLIPPED_ACTION.matchEntire(actionRow.value) ?: return null
    val chatRow = options.last()
    val chatMatch = CLAUDE_CLIPPED_CHAT.matchEntire(chatRow.value) ?: return null
    val wrapWidth = claudeAskWrapWidth(window)
    val hasAnsi = hasClaudeGreyAnsi(styledWindow)
    val parsed = mutableListOf<ParsedAskOption>()
    val beforeAction = options.take(rule - 1)
    val customWriteInIdx = beforeAction.indexOfLast { CLAUDE_CLIPPED_TYPE_FOCUSABLE.matches(it.value) }
    val hasTrailingWriteIn = customWriteInIdx >= 0 && customWriteInIdx == beforeAction.lastIndex
    val checkboxRows = if (hasTrailingWriteIn) beforeAction.dropLast(1) else beforeAction
    for (row in checkboxRows) {
        val m = CLAUDE_CLIPPED_CHECKBOX.matchEntire(row.value)
        if (m != null) {
            val number = m.groupValues[2]
            val focused = m.groupValues[1].isNotEmpty()
            val afterNum = row.value.substringAfter("$number. ").trimEnd()
            parsed += ParsedAskOption(
                rowIndex = row.index,
                key = number,
                focused = focused,
                label = afterNum,
                lastLabelRowLen = row.value.trimEnd().length,
            )
            continue
        }
        val indent = row.value.indexOfFirst { !it.isWhitespace() }
        if (indent >= 5) {
            val current = parsed.lastOrNull() ?: return null
            val styledRow = styledWindow?.getOrNull(row.index)
            if (isClaudeLabelContinuation(
                    plainRow = row.value,
                    styledRow = styledRow,
                    hasAnsi = hasAnsi,
                    currentLabel = current.label,
                    inDescription = current.inDescription,
                    prevRowLen = current.lastLabelRowLen,
                    wrapWidth = wrapWidth,
                )) {
                current.label = current.label + " " + row.value.trim()
                current.lastLabelRowLen = row.value.trimEnd().length
            } else {
                current.inDescription = true
                current.descParts += row.value.trim()
            }
            continue
        }
        return null
    }
    if (hasTrailingWriteIn) {
        val row = beforeAction.last()
        val m = CLAUDE_CLIPPED_TYPE_FOCUSABLE.matchEntire(row.value) ?: return null
        parsed += ParsedAskOption(
            rowIndex = row.index,
            key = m.groupValues[2],
            focused = m.groupValues[1].isNotEmpty(),
            label = "Type something.",
            lastLabelRowLen = row.value.trimEnd().length,
        )
    }
    if (parsed.size < minParsed || parsed.count { isCheckbox(it.label) } < 2) return null
    val numbers = parsed.mapNotNull { it.key.toIntOrNull() }
    val chatNum = chatMatch.groupValues[2].toIntOrNull() ?: return null
    if (numbers != (1..parsed.size).toList() || chatNum != parsed.size + 1) return null
    val actionFocused = actionMatch.groupValues[1].isNotEmpty()
    val chatFocused = chatMatch.groupValues[1] != "  " && chatMatch.groupValues[1].isNotEmpty()
    val focusedCount = parsed.count { it.focused } + (if (actionFocused) 1 else 0) + (if (chatFocused) 1 else 0)
    if (focusedCount != 1) return null
    val selectedKey = when {
        actionFocused -> CLAUDE_CHECKBOX_ACTION
        chatFocused -> chatNum.toString()
        else -> parsed.single { it.focused }.key
    }
    val checkboxChoices = parsed.map { opt ->
        val desc = if (isTypedAnswerChoice(opt.label)) null
        else opt.descParts.joinToString(" ").trim().takeIf { it.isNotEmpty() }
        Choice(opt.label, opt.key, false, description = desc)
    }
    val chatChoice = Choice("Chat about this", chatNum.toString(), false)
    val regionSlice = if (regionStart in 0 until window.size) window.subList(regionStart, window.size) else window
    return Prompt(
        title,
        checkboxChoices + chatChoice,
        selected = selectedKey,
        parts = parts,
        multi = true,
        claudeCheckboxAction = Choice(actionMatch.groupValues[2], CLAUDE_CHECKBOX_ACTION, false),
        claudeAsk = true,
        approvalIdentity = stripAnsi(approvalIdentityText),
    ).also {
        it.dialogRows = DialogRows(
            regionSlice.map(::cardRegionRow),
            parsed.map { opt -> opt.rowIndex - regionStart } + (chatRow.index - regionStart),
        )
    }
}

/**
 * Multi-question Submit review at narrow/short sizes where the summary scrolled with `↑ N more lines`
 * right above `1. Submit answers` and `2. Cancel`: all answerable Submit/Cancel choices, focus,
 * and summary arrows remain visible on screen.
 */
internal fun claudeVisibleClippedSubmit(text: String): Prompt? {
    val cleaned = withoutClaudeChromeUnderDialog(text).lines().filter { it.isNotBlank() }.map { it.trimEnd() }
    if (cleaned.size < 4) return null
    if (cleaned.indices.any { claudeAskTab(cleaned[it]) || claudeAskFooterAt(cleaned, it) }) return null
    val submit = CLAUDE_SUBMIT_CHOICE.matchEntire(cleaned[cleaned.lastIndex - 1]) ?: return null
    val cancel = CLAUDE_CANCEL_CHOICE.matchEntire(cleaned.last()) ?: return null
    val focused = listOf("1" to submit.groupValues[1], "2" to cancel.groupValues[1])
        .singleOrNull { it.second.isNotEmpty() }?.first ?: return null
    val clipCount = CLAUDE_SINGLE_CLIP_COUNT.matchEntire(cleaned[cleaned.lastIndex - 2].trim())
        ?.groupValues?.get(1)?.toIntOrNull() ?: return null
    val summary = cleaned.dropLast(3)
    if (summary.isEmpty() || !summary.all { CLAUDE_SUBMIT_SUMMARY_LINE.matches(it) } ||
        summary.none { it.trimStart().startsWith("→") }) return null
    val clean = { s: String -> s.trim().trim('│', '┃', '|', '╭', '╰', '╮', '╯', '─', ' ').trim() }
    val lines = dialogQuestionLines(summary + listOf(cleaned[cleaned.lastIndex - 1]), clean)
    val baseParts = if (lines.isNotEmpty()) questionParts(lines) else questionParts(listOf(QLine("Review your answers")))
    val parts = baseParts.copy(
        blocks = listOf(QBlock(QKind.TEXT, "$clipCount lines above are off screen.")) + baseParts.blocks,
    )
    return Prompt(
        "Review your answers",
        listOf(Choice("Submit answers", "1", false), Choice("Cancel", "2", false)),
        selected = focused,
        parts = parts,
        claudeAsk = true,
        approvalIdentity = stripAnsi(text),
    ).also {
        it.dialogRows = DialogRows(cleaned.map(::cardRegionRow), listOf(cleaned.lastIndex - 1, cleaned.lastIndex))
    }
}

/** A clipped native single-select viewport can start inside its question or an option description. */
private fun claudeClippedSingleRows(frame: List<String>): List<String>? {
    val rows = frame.filter { it.isNotBlank() }.map { it.trimEnd() }
    if (rows.size < 5 || !CLAUDE_SINGLE_CLIP_COUNT.matches(rows.last().trim())) return null
    val chat = CLAUDE_CLIPPED_CHAT.matchEntire(rows[rows.lastIndex - 1]) ?: return null
    if (!CLAUDE_DIALOG_TOP_RULE.matches(rows[rows.lastIndex - 2])) return null
    val typed = CLAUDE_CLIPPED_TYPE_FOCUSABLE.matchEntire(rows[rows.lastIndex - 3]) ?: return null
    val typeNumber = typed.groupValues[2].toInt()
    if (typeNumber !in 3..5 || chat.groupValues[2].toInt() != typeNumber + 1) return null
    val body = rows.dropLast(4)
    val firstOption = body.indexOfFirst {
        !CLAUDE_SINGLE_DESCRIPTION.matches(it) && CLAUDE_CLIPPED_OPTION.matches(it)
    }
    // If all real options have scrolled off, the native footer still identifies the dialog.
    // Keep numbered descriptions readable without handing them to the generic option parser.
    if (firstOption < 0 && body.all(CLAUDE_SINGLE_DESCRIPTION::matches)) {
        return body + rows[rows.lastIndex - 3] + rows[rows.lastIndex - 1]
    }
    if (firstOption < 0) return null
    val leadingRows = body.take(firstOption)
    val options = body.drop(firstOption).mapNotNull { row ->
        if (CLAUDE_SINGLE_DESCRIPTION.matches(row)) null
        else CLAUDE_CLIPPED_OPTION.matchEntire(row) ?: return null
    }
    val numbers = options.map { it.groupValues[2].toInt() }
    val firstNumber = numbers.firstOrNull() ?: return null
    if (numbers != (firstNumber until typeNumber).toList()) return null
    val totalFocus = options.count { it.groupValues[1].isNotEmpty() } +
        listOf(typed, chat).count { it.groupValues[1].isNotEmpty() }
    if (firstNumber == 1) {
        // A wrapped question starts above the viewport (guttered on long text, un-guttered on short text).
        val hasGutter = leadingRows.any { it.startsWith("│ ") }
        val badLeading = if (hasGutter) {
            leadingRows.any { !it.startsWith("│ ") }
        } else {
            leadingRows.any {
                claudeAskTab(it) || CLAUDE_DIALOG_TOP_RULE.matches(it) ||
                    it.trimStart().firstOrNull()?.let { ch -> ch in "❯›>" } == true
            }
        }
        if (badLeading || totalFocus != 1) return null
    } else if (firstNumber < 2 || leadingRows.any { !CLAUDE_SINGLE_DESCRIPTION.matches(it) } || totalFocus !in 0..1) return null
    val visibleQuestion = leadingRows.map { it.removePrefix("│ ") }
    val visibleOptions = body.drop(firstOption).map { row ->
        if (!CLAUDE_SINGLE_DESCRIPTION.matches(row) && CLAUDE_CLIPPED_OPTION.matches(row)) {
            row.trimStart().trimStart('❯', '›', ' ')
        } else row
    }
    return visibleQuestion + visibleOptions + rows[rows.lastIndex - 3] + rows[rows.lastIndex - 1]
}

/** Checkbox dialogs end with their own Next or Submit, rule, and separately numbered chat action. */
internal fun claudeClippedCheckboxRows(frame: List<String>): List<String>? {
    val rows = frame.filter { it.isNotBlank() }.map { it.trimEnd() }
    val footer = claudeAskFooterStart(rows)
    if (footer < 5) return null
    if (rows.take(footer).indices.any { claudeAskTab(rows[it]) || claudeAskFooterAt(rows, it) }) return null
    val contentEnd = if (CLAUDE_SINGLE_CLIP_COUNT.matches(rows[footer - 1].trim())) footer - 1 else footer
    if (contentEnd < 5) return null
    val chat = CLAUDE_CLIPPED_CHAT.matchEntire(rows[contentEnd - 1]) ?: return null
    if (!CLAUDE_DIALOG_TOP_RULE.matches(rows[contentEnd - 2])) return null
    val action = CLAUDE_CLIPPED_ACTION.matchEntire(rows[contentEnd - 3]) ?: return null
    val body = rows.take(contentEnd - 3)
    val first = body.indexOfFirst { CLAUDE_CLIPPED_CHECKBOX.matches(it) }
    if (first < 0 || body.take(first).any {
            it.isNotBlank() && !it.startsWith("│ ") && !CLAUDE_SINGLE_DESCRIPTION.matches(it)
        }) return null
    val tail = body.drop(first)
    val lastIsTyped = CLAUDE_CLIPPED_TYPE.matches(tail.last())
    val optionRows = if (lastIsTyped) tail.dropLast(1) else tail
    val options = mutableListOf<MatchResult>()
    for (r in optionRows) {
        val m = CLAUDE_CLIPPED_CHECKBOX.matchEntire(r)
        if (m != null) options += m
        else if (!CLAUDE_SINGLE_DESCRIPTION.matches(r)) return null
    }
    val focused = (options + action + chat).count { it.groupValues[1].isNotEmpty() }
    if (options.size < 2) return null
    val firstNumber = options.first().groupValues[2].toInt()
    if (firstNumber == 1 && focused != 1) return null
    if (firstNumber >= 2 && focused !in 0..1) return null
    val nextNumber = firstNumber + options.size
    val typed = CLAUDE_CLIPPED_TYPE.matchEntire(tail.last())
    if (typed != null && typed.groupValues[1].toInt() != nextNumber) return null
    if (firstNumber < 1 || options.map { it.groupValues[2].toInt() } != (firstNumber until nextNumber).toList() ||
        chat.groupValues[2].toInt() != nextNumber + if (typed == null) 0 else 1) return null
    return tail
}

/**
 * A clipped viewport that still shows whole checkbox rows, their action, rule and chat builds
 * an answerable card from the visible tail (2.2.17): the title scrolled off, so [Prompt.question]
 * is intentionally `""` (`ChatTranscript` hides blank question headers while `PromptCard` shows
 * "Your answer"), and the rows on screen are exactly what the dialog shows, so the chat can render
 * its toggles and Submit/Next. Null when the tail is not a complete ask from option 1 or includes
 * a "Type something" free-text row (clipped free-text rows stay a terminal review; free-text entry
 * is only handled on the full, non-clipped path).
 */
internal fun claudeClippedCheckboxCard(frame: List<String>): Prompt? {
    if (claudeClippedCheckboxRows(frame) == null) return null
    val rows = frame.filter { it.isNotBlank() }.map { it.trimEnd() }
    val contentEnd = run {
        val footer = claudeAskFooterStart(rows)
        if (footer < 5) return null
        if (CLAUDE_SINGLE_CLIP_COUNT.matches(rows[footer - 1].trim())) footer - 1 else footer
    }
    val chatMatch = CLAUDE_CLIPPED_CHAT.matchEntire(rows[contentEnd - 1]) ?: return null
    if (!CLAUDE_DIALOG_TOP_RULE.matches(rows[contentEnd - 2])) return null
    val actionMatch = CLAUDE_CLIPPED_ACTION.matchEntire(rows[contentEnd - 3]) ?: return null
    if (CLAUDE_CLIPPED_TYPE.matches(rows[contentEnd - 4])) return null
    val options = mutableListOf<ParsedAskOption>()
    for ((index, row) in rows.withIndex()) {
        if (index >= contentEnd - 3) break
        val m = CLAUDE_CLIPPED_CHECKBOX.matchEntire(row)
        if (m != null) {
            val number = m.groupValues[2]
            options += ParsedAskOption(
                rowIndex = index, key = number, focused = m.groupValues[1].isNotEmpty(),
                label = row.substringAfter("$number. ").trimEnd(),
                lastLabelRowLen = row.trimEnd().length,
            )
            continue
        }
        val current = options.lastOrNull() ?: continue
        if (!CLAUDE_SINGLE_DESCRIPTION.matches(row)) return null
        if (isClaudeLabelContinuation(plainRow = row, styledRow = null, hasAnsi = false,
                currentLabel = current.label, inDescription = current.inDescription,
                prevRowLen = current.lastLabelRowLen, wrapWidth = claudeAskWrapWidth(rows))) {
            current.label = current.label + " " + row.trim()
            current.lastLabelRowLen = row.trimEnd().length
        } else {
            current.inDescription = true
            current.descParts += row.trim()
        }
    }
    if (options.size < 2 || options.count { isCheckbox(it.label) } < 2) return null
    if (options.any { isTypedAnswerChoice(it.label) }) return null
    val numbers = options.mapNotNull { it.key.toIntOrNull() }
    if (numbers != (1..options.size).toList()) return null
    val chatNum = chatMatch.groupValues[2].toIntOrNull() ?: return null
    if (chatNum != options.size + 1) return null
    val actionFocused = actionMatch.groupValues[1].isNotEmpty()
    val chatFocused = chatMatch.groupValues[1].isNotEmpty()
    // When a clipped question tail is still visible above option 1 and Submit/Next is focused,
    // let the live parser build the card so it keeps that live question tail and continues-above note.
    if (actionFocused && rows.take(options.first().rowIndex).any { it.isNotBlank() }) return null
    val focusedCount = options.count { it.focused } + (if (actionFocused) 1 else 0) + (if (chatFocused) 1 else 0)
    if (focusedCount != 1) return null
    val selectedKey = when {
        actionFocused -> CLAUDE_CHECKBOX_ACTION
        chatFocused -> chatNum.toString()
        else -> options.single { it.focused }.key
    }
    val checkboxChoices = options.map { opt ->
        Choice(opt.label, opt.key, false, description = opt.descParts.joinToString(" ").trim().takeIf { it.isNotEmpty() })
    }
    return Prompt("",
        checkboxChoices + Choice("Chat about this", chatNum.toString(), false),
        selected = selectedKey, multi = true,
        claudeCheckboxAction = Choice(actionMatch.groupValues[2], CLAUDE_CHECKBOX_ACTION, false),
        claudeAsk = true, topOffScreen = true, terminalReview = false)
}

/** Prove a focused native Next or Submit in a complete Ask whose generic parse has no selection. */
internal fun claudeAskHasFocusedAction(rows: List<String>): Boolean {
    val visible = rows.filter { it.isNotBlank() }
    val footer = claudeAskFooterStart(visible)
    if (footer < 4) return false
    val action = CLAUDE_CLIPPED_ACTION.matchEntire(visible[footer - 3]) ?: return false
    if (action.groupValues[1].isEmpty()) return false
    val tab = visible.indexOfLast(::claudeAskTab)
    return tab >= 0 && claudeClippedCheckboxRows(visible.drop(tab + 1)) != null
}

private fun claudeClippedSubmitRows(frame: List<String>): List<String>? {
    val cleaned = frame.filter { it.isNotBlank() }.map { it.trimEnd() }
    if (cleaned.size < 3 || cleaned.indices.any { claudeAskTab(cleaned[it]) || claudeAskFooterAt(cleaned, it) }) return null
    val rows = if (CLAUDE_SINGLE_CLIP_COUNT.matches(cleaned.last().trim())) cleaned.dropLast(1) else cleaned
    if (rows.size < 3) return null
    val submit = CLAUDE_SUBMIT_CHOICE.matchEntire(rows[rows.lastIndex - 1]) ?: return null
    val cancel = CLAUDE_CANCEL_CHOICE.matchEntire(rows.last()) ?: return null
    if ((submit.groupValues[1].isNotEmpty() && cancel.groupValues[1].isNotEmpty()) ||
        (submit.groupValues[1].isEmpty() && cancel.groupValues[1].isEmpty())) return null
    val above = rows.dropLast(2).let {
        if (it.lastOrNull()?.trim()?.let(CLAUDE_SINGLE_CLIP_COUNT::matches) == true) it.dropLast(1) else it
    }
    if (above.isEmpty() || !above.all { CLAUDE_SUBMIT_SUMMARY_LINE.matches(it) }) return null
    return cleaned
}

/** A live Submit tab with its full review, choices and uniquely styled tab visible. */
internal fun claudeVisibleSubmitReview(text: String): Prompt? {
    val rows = withoutClaudeChromeUnderDialog(text).lines().dropLastWhile(String::isBlank)
    val bar = rows.indexOfLast { parseTabBar(it.trim())?.first?.singleOrNull { tab -> tab.current }?.submit == true }
    if (bar < 1 || !CLAUDE_DIALOG_TOP_RULE.matches(rows[bar - 1])) return null
    if (rows.drop(bar).any { CLAUDE_SINGLE_CLIP_COUNT.matches(it.trim()) }) return null
    return claudeRecoveredSubmitReview(rows.drop(bar).joinToString("\n"), recovered = false)
}

/** "Offload A:  Yes, move them (Recommended)": a step's title, a colon, two or more spaces, its answer. The title may hold a colon ("Time: start"). */
private val CLAUDE_PLAIN_REVIEW_ROW = Regex("""^(\S.*?):\s{2,}(\S.*)$""")

/** What Claude's review step shows for a step left unanswered (an untouched multi-select); never in its result. */
internal const val CLAUDE_NOT_ANSWERED = "Not answered"

/**
 * 2.2.19 (the user, 2026-12-17: "The submit answers slide of a multi question card in Claude didn't render"):
 * the review step under the plain bar, as Claude Code 2.1.351 draws it (captured at 60 and 134 columns):
 *
 *     Ask  Offload A ✔   Disk v4 ✔   Tooling ✔   Submit
 *
 *     Offload A:  Yes, move them (Recommended)
 *     Tooling:    Stage approvals follow-ups, Start
 *                 protect-tooling phase 1, Stage rm-wrapper
 *                 lane check
 *
 *     ❯ 1. Submit answers
 *       2. Cancel
 *
 * The older parsers wanted the arrows of the box bar and a "Review your answers" heading, so this step had no
 * card. Every question tab must have its one summary row (continuation rows sit at the answer's column), then
 * exactly Submit answers and Cancel with one focused. The card's details are "Title: answer", which the
 * question history reads as each step's answer ("Not answered" stays a note, never an answer).
 */
internal fun claudePlainSubmitReview(text: String): Prompt? {
    val window = claudeDialogWindow(withoutClaudeChromeUnderDialog(text).lines(), "claude").dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(window)
    if (footer < 4) return null
    val bar = (footer - 1 downTo 1).firstOrNull { plainAskBar(window[it]) } ?: return null
    if (!CLAUDE_DIALOG_TOP_RULE.matches(window[bar - 1])) return null
    val barTabs = parseTabBar(window[bar])?.first ?: return null
    val questions = barTabs.filter { !it.submit }
    if (questions.isEmpty() || barTabs.count { it.submit } != 1 || !barTabs.last().submit) return null
    val body = (bar + 1 until footer).filter { window[it].isNotBlank() }
    if (body.size < questions.size + 2) return null
    val submitAt = body[body.lastIndex - 1]
    val cancelAt = body.last()
    val submit = CLAUDE_SUBMIT_CHOICE.matchEntire(window[submitAt].trimEnd()) ?: return null
    val cancel = CLAUDE_CANCEL_CHOICE.matchEntire(window[cancelAt].trimEnd()) ?: return null
    val focused = listOf("1" to submit.groupValues[1], "2" to cancel.groupValues[1])
        .singleOrNull { it.second.isNotEmpty() }?.first ?: return null
    val titles = questions.map { it.title }
    val answers = linkedMapOf<String, String>()
    var column = -1
    var last: String? = null
    for (i in body.dropLast(2)) {
        val row = window[i].trimEnd()
        val m = CLAUDE_PLAIN_REVIEW_ROW.matchEntire(row.trim())
        val title = m?.groupValues?.get(1)
        if (m != null && title in titles && title !in answers && titles.indexOf(title) == answers.size) {
            answers[title!!] = m.groupValues[2].trim()
            column = row.length - m.groupValues[2].length
            last = title
            continue
        }
        if (last == null || row.length - row.trimStart().length != column) return null
        answers[last] = answers.getValue(last) + " " + row.trim()
    }
    if (answers.keys.toList() != titles) return null
    val tabs = questions.map { it.copy(current = false) } + barTabs.last().copy(current = true)
    val blocks = listOf(QBlock(QKind.HEADING, "Review your answers")) + answers.map { (t, a) -> QBlock(QKind.TEXT, "$t: $a") }
    val region = window.subList(bar, footer)
    return Prompt(
        "Review your answers",
        listOf(Choice("Submit answers", "1", false), Choice("Cancel", "2", false)),
        selected = focused,
        parts = QuestionParts(tabs, blocks),
        claudeAsk = true,
        approvalIdentity = stripAnsi(region.joinToString("\n")),
    ).also {
        it.dialogRows = DialogRows(region.map(::cardRegionRow), listOf(submitAt - bar, cancelAt - bar))
    }
}

/** Match the submitted review against Claude's native result after an explicit Submit tap. */
internal fun claudeSubmitReceipt(review: Prompt, viewport: String): Boolean =
    claudeReviewAnswers(review)?.let { claudeAnswersReceipt(it, viewport) } == true

internal fun claudeReviewAnswers(review: Prompt): List<String>? {
    val expected = mutableListOf<String>()
    val question = mutableListOf<String>()
    for (row in review.approvalIdentity.orEmpty().lineSequence()) {
        val text = row.trim().removePrefix("│").trim()
        when {
            text.startsWith("● ") -> {
                if (question.isNotEmpty()) return null
                question += text.removePrefix("● ")
            }
            text.startsWith("→ ") && question.isNotEmpty() -> {
                expected += question.joinToString(" ") + " " + text
                question.clear()
            }
            question.isNotEmpty() && row.trimStart().startsWith("│") -> question += text
        }
    }
    // 2.2.19: the plain review ([claudePlainSubmitReview]) lists "Title: answer"; Claude's result names each
    // answered question with its answer and leaves an unanswered one out, so only the answers given are expected.
    if (expected.isEmpty() && question.isEmpty() && review.approvalIdentity.orEmpty().lineSequence().none { it.trim().startsWith("● ") }) {
        val tabs = review.shownParts().tabs.filter { !it.submit }
        val rows = review.shownParts().details
        if (tabs.isEmpty() || rows.size != tabs.size) return null
        return tabs.zip(rows).map { (t, row) -> row.removePrefix("${t.title}: ").takeIf { row.startsWith("${t.title}: ") } ?: return null }
            .filter { it != CLAUDE_NOT_ANSWERED }.map { "$CLAUDE_ANSWER_ONLY${claudeAnswerText(it)}" }
    }
    if (question.isNotEmpty() || expected.size != review.shownParts().tabs.count { !it.submit } || expected.isEmpty()) return null
    return expected.map(::claudeAnswerText)
}

/** Marks an expected receipt entry that knows only the answer, not the question's whole text (2.2.19). */
private const val CLAUDE_ANSWER_ONLY = "\u0000"

/** How many "Answered Claude's questions:" receipts a viewport shows (2.2.14: a newer one than before the keys). */
internal fun claudeAnswerReceiptCount(viewport: String): Int =
    stripUntrustedAnsi(viewport).lines().count { it.trim() in setOf("● Answered Claude's questions:", "⏺ Answered Claude's questions:") }

internal fun claudeWriteInReceipt(prompt: Prompt, value: String, viewport: String): Boolean =
    claudeAnswersReceipt(listOf("${prompt.question} → $value"), viewport)

private fun claudeAnswersReceipt(expected: List<String>, viewport: String): Boolean {
    val rows = stripUntrustedAnsi(viewport).lines()
    val header = rows.indexOfLast { it.trim() in setOf("● Answered Claude's questions:", "⏺ Answered Claude's questions:") }
    if (header < 0) return false
    val reported = mutableListOf<String>()
    for (row in rows.drop(header + 1)) {
        if (!row.startsWith("  ") || row.isBlank()) break
        val line = row.trim()
        val text = line.removePrefix("⎿").trim()
        if (reported.isNotEmpty() && line.startsWith("⎿") && !text.startsWith("· ")) break
        if (text.startsWith("· ")) reported += text.removePrefix("· ")
        else if (reported.isNotEmpty()) reported[reported.lastIndex] += " " + text
        else return false
    }
    fun folded(text: String) = text.replace(Regex("""[\s\u00A0]+"""), " ").trim()
    if (expected.size != reported.size) return false
    return expected.zip(reported).all { (want, got) ->
        if (want.startsWith(CLAUDE_ANSWER_ONLY)) folded(got).endsWith(" → " + folded(want.removePrefix(CLAUDE_ANSWER_ONLY)))
        else folded(want) == folded(got)
    }
}

internal fun claudeRecoveredSubmitReview(text: String, recovered: Boolean = true): Prompt? {
    val window = withoutClaudeChromeUnderDialog(text).lines()
        .takeLast(TALL_DIALOG_MAX_LINES)
        .dropLastWhile(String::isBlank)
    if (window.size < 4) return null
    val bodyEnd = if (CLAUDE_SINGLE_CLIP_COUNT.matches(window.last().trim())) window.lastIndex else window.size
    if (bodyEnd < 4) return null
    val (tabs, inlineQuestion) = parseTabBar(window[0]) ?: return null
    val currentMarkCount = window[0].count { it == TAB_CURRENT_MARK }
    val validCurrentMark = if (recovered) currentMarkCount == 1 else currentMarkCount <= 1
    if (inlineQuestion.isNotEmpty() || tabs.count { it.submit } != 1 || !tabs.last().submit ||
        !window[0].trim().startsWith("←") || !window[0].trim().endsWith("→") ||
        !validCurrentMark || tabs.singleOrNull { it.current }?.submit != true) return null
    val trailingFooter = if (!recovered) claudeAskFooterStart(window) else -1
    val effectiveEnd = if (trailingFooter >= 0) trailingFooter else bodyEnd
    if (effectiveEnd < 4) return null
    if ((0 until effectiveEnd).any { claudeAskFooterAt(window, it) }) return null
    val content = window.subList(1, effectiveEnd).withIndex().filter { it.value.isNotBlank() }
    if (content.size < 3) return null
    val submitRow = content[content.lastIndex - 1]
    val cancelRow = content.last()
    val submit = CLAUDE_SUBMIT_CHOICE.matchEntire(submitRow.value.trimEnd()) ?: return null
    val cancel = CLAUDE_CANCEL_CHOICE.matchEntire(cancelRow.value.trimEnd()) ?: return null
    val focused = listOf("1" to submit.groupValues[1], "2" to cancel.groupValues[1])
        .singleOrNull { it.second.isNotEmpty() }?.first ?: return null
    val summary = content.dropLast(2).let {
        if (it.lastOrNull()?.value?.trim()?.let(CLAUDE_SINGLE_CLIP_COUNT::matches) == true) it.dropLast(1) else it
    }
    if (summary.none { it.value.trim() in setOf("Review your answers", "Ready to submit your answers?") } ||
        summary.any { !CLAUDE_SUBMIT_SUMMARY_LINE.matches(it.value) }) return null
    val clean = { s: String -> s.trim().trim('│', '┃', '|', '╭', '╰', '╮', '╯', '─', ' ').trim() }
    val lines = dialogQuestionLines(window.subList(1, submitRow.index + 1), clean)
    if (lines.isEmpty()) return null
    val parts = questionParts(lines).copy(tabs = tabs)
    val heading = parts.heading?.takeIf { it.isNotBlank() } ?: "Review your answers"
    val region = window.take(effectiveEnd)
    return Prompt(
        heading,
        listOf(Choice("Submit answers", "1", false), Choice("Cancel", "2", false)),
        selected = focused,
        parts = parts,
        claudeAsk = true,
        recoveredClaudeAsk = recovered,
        approvalIdentity = text,
    ).also {
        it.dialogRows = DialogRows(region.map(::cardRegionRow), listOf(submitRow.index + 1, cancelRow.index + 1))
    }
}

/** The fully visible tabbed checkbox form uses the same rows as a recovered form. */
internal fun claudeLiveCheckboxWriteIn(text: String, styled: String): Prompt? {
    val window = withoutClaudeChromeUnderDialog(text).lines().takeLast(80).dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(window)
    if (footer < 5) return null
    val bar = (footer - 1 downTo 1).firstOrNull { claudeAskTab(window[it]) } ?: return null
    if (!CLAUDE_DIALOG_TOP_RULE.matches(window[bar - 1]) ||
        (bar + 1 until footer).any { CLAUDE_SCROLL_INDICATOR.matches(window[it].trim()) }) return null
    val body = window.drop(bar)
    val styles = alignStyledWindow(styled, body)?.joinToString("\n")
    return claudeRecoveredCheckboxAsk(body.joinToString("\n"), styles, allowUnclippedFooter = true, visibleWriteIn = true)
}

/** Recover a tall Claude multi-select checkbox Ask dialog complete from its top tab bar through its footer. */
internal fun claudeRecoveredCheckboxAsk(
    text: String,
    styled: String? = null,
    allowUnclippedFooter: Boolean = false,
    visibleWriteIn: Boolean = false,
): Prompt? {
    val input = withoutClaudeChromeUnderDialog(text).lines()
    val window = input.takeLast(TALL_DIALOG_MAX_LINES).dropLastWhile(String::isBlank)
    val footer = claudeAskFooterStart(window)
    if (footer < 5) return null
    val hasScrollIndicator = CLAUDE_SCROLL_INDICATOR.matches(window[footer - 1].trim())
    if (!allowUnclippedFooter && !CLAUDE_SINGLE_CLIP_COUNT.matches(window[footer - 1].trim())) return null
    val parsedBar = parseTabBar(window[0])
    val singleTitle = if (parsedBar == null) {
        CLAUDE_SINGLE_TAB.matchEntire(window[0].trim())?.groupValues?.get(1)?.trim() ?: return null
    } else null
    val (parsedTabs, inlineQuestion) = parsedBar ?: (emptyList<QTab>() to "")
    if (parsedTabs.isNotEmpty() && (inlineQuestion.isNotEmpty() || parsedTabs.count { it.submit } != 1 || !parsedTabs.last().submit ||
            !window[0].trim().startsWith("←") || !window[0].trim().endsWith("→") ||
            window[0].count { it == TAB_CURRENT_MARK } != 1)) return null
    val tabs = if (parsedTabs.isNotEmpty()) parsedTabs else listOf(QTab(singleTitle!!, done = false, current = true))
    if (tabs.none { it.current && !it.submit }) return null
    val bodyEnd = footer - if (allowUnclippedFooter && !hasScrollIndicator) 0 else 1
    if ((1 until bodyEnd).any { claudeAskTab(window[it]) || claudeAskFooterAt(window, it) }) return null
    val body = window.subList(1, bodyEnd).withIndex().filter { it.value.isNotBlank() }
    val question = if (body.firstOrNull()?.value?.startsWith("│ ") == true) {
        body.takeWhile { it.value.startsWith("│ ") }
    } else {
        body.takeWhile {
            !CLAUDE_CLIPPED_CHECKBOX.matches(it.value) && !CLAUDE_DIALOG_TOP_RULE.matches(it.value) &&
                !CLAUDE_TABBED_CHOICE.matches(it.value) && !CLAUDE_CLIPPED_ACTION.matches(it.value) &&
                !CLAUDE_SINGLE_DESCRIPTION.matches(it.value)
        }
    }
    if (question.isEmpty()) return null
    val options = body.drop(question.size)
    val rule = options.indexOfLast { CLAUDE_DIALOG_TOP_RULE.matches(it.value) }
    if (rule < 3 || rule != options.lastIndex - 1) return null
    val actionRow = options[rule - 1]
    val actionMatch = CLAUDE_CLIPPED_ACTION.matchEntire(actionRow.value) ?: return null
    val chatRow = options.last()
    val chatMatch = CLAUDE_TABBED_CHOICE.matchEntire(chatRow.value) ?: return null
    if (chatMatch.groupValues[3].trimEnd() != "Chat about this") return null
    val styledWindow = alignStyledWindow(styled, window)
    val wrapWidth = claudeAskWrapWidth(window)
    val hasAnsi = hasClaudeGreyAnsi(styledWindow)
    val parsed = mutableListOf<ParsedAskOption>()
    for (row in options.take(rule - 1)) {
        val m = CLAUDE_CLIPPED_CHECKBOX.matchEntire(row.value)
        if (m != null) {
            val number = m.groupValues[2]
            val focused = m.groupValues[1].isNotEmpty()
            val afterNum = row.value.substringAfter("$number. ").trimEnd()
            parsed += ParsedAskOption(
                rowIndex = row.index,
                key = number,
                focused = focused,
                label = afterNum,
                lastLabelRowLen = row.value.trimEnd().length,
            )
            continue
        }
        val indent = row.value.indexOfFirst { !it.isWhitespace() }
        if (indent >= 5) {
            val current = parsed.lastOrNull() ?: return null
            val styledRow = styledWindow?.getOrNull(1 + row.index)
            if (isClaudeLabelContinuation(
                    plainRow = row.value,
                    styledRow = styledRow,
                    hasAnsi = hasAnsi,
                    currentLabel = current.label,
                    inDescription = current.inDescription,
                    prevRowLen = current.lastLabelRowLen,
                    wrapWidth = wrapWidth,
                )) {
                current.label = current.label + " " + row.value.trim()
                current.lastLabelRowLen = row.value.trimEnd().length
            } else {
                current.inDescription = true
                current.descParts += row.value.trim()
            }
            continue
        }
        return null
    }
    if (parsed.size < 3 || parsed.count { isCheckbox(it.label) } < 2) return null
    val numbers = parsed.mapNotNull { it.key.toIntOrNull() }
    val chatNum = chatMatch.groupValues[2].toIntOrNull() ?: return null
    if (numbers != (1..parsed.size).toList() || chatNum != parsed.size + 1) return null
    val actionFocused = actionMatch.groupValues[1].isNotEmpty()
    val chatFocused = chatMatch.groupValues[1] != "  "
    val focusedCount = parsed.count { it.focused } + (if (actionFocused) 1 else 0) + (if (chatFocused) 1 else 0)
    if (focusedCount != 1) return null
    val selectedKey = when {
        actionFocused -> CLAUDE_CHECKBOX_ACTION
        chatFocused -> chatNum.toString()
        else -> parsed.single { it.focused }.key
    }
    val lines = claudeAskQuestionLines(question)
    val title = lines.joinToString(" ") { it.text }.trim()
    if (title.isBlank()) return null
    val parts = questionParts(lines).copy(tabs = tabs)
    val region = window.take(window.size)
    val other = parsed.last()
    val footerText = window.drop(footer).joinToString(" ")
    val focusedWriteIn = other.focused && "ctrl+g to edit" in footerText
    val label = other.label.drop(3).trimStart()
    val placeholder = isClaudeTypeSomethingLabel(label)
    if (visibleWriteIn && (other.descParts.isNotEmpty() ||
            (!placeholder && !focusedWriteIn) || !isCheckbox(other.label))) return null
    val writeIn = label.takeIf { visibleWriteIn && !placeholder }
    val checkboxChoices = parsed.map { opt ->
        val desc = if (isTypedAnswerChoice(opt.label) || (visibleWriteIn && opt === other)) null
        else opt.descParts.joinToString(" ").trim().takeIf { it.isNotEmpty() }
        val option = if (visibleWriteIn && opt === other) opt.label.take(3) + " Type something" else opt.label
        Choice(option, opt.key, false, description = desc)
    }
    val chatChoice = Choice("Chat about this", chatNum.toString(), false)
    return Prompt(
        title,
        checkboxChoices + chatChoice,
        selected = selectedKey,
        parts = parts,
        multi = true,
        claudeCheckboxAction = Choice(actionMatch.groupValues[2], CLAUDE_CHECKBOX_ACTION, false),
        claudeAsk = true,
        recoveredClaudeAsk = !visibleWriteIn,
        approvalIdentity = if (visibleWriteIn) null else stripAnsi(text),
        claudeWriteIn = writeIn,
        claudeWriteInFocused = visibleWriteIn && focusedWriteIn,
        claudeWriteInMax = if (visibleWriteIn) (wrapWidth - 13).coerceAtLeast(1) else 0,
    ).also {
        it.dialogRows = DialogRows(region.map(::cardRegionRow), parsed.map { opt -> opt.rowIndex + 1 } + (chatRow.index + 1))
    }
}

/** A viewport can start partway through the option list, after its question and tab have scrolled off. */
internal fun claudeClippedAskReview(text: String): Prompt? {
    val rows = withoutClaudeChromeUnderDialog(stripAnsi(text)).lines()
    val footer = claudeAskFooterStart(rows)
    if (footer < 0) {
        val submit = claudeClippedSubmitRows(rows) ?: return null
        val heading = "Claude question (top off screen)"
        val parts = questionParts(listOf(QLine(heading)))
        val details = submit.filter { it.isNotBlank() }.map { QBlock(QKind.TEXT, it.trim()) }
        return Prompt(heading, emptyList(), region = submit, terminalReview = true, topOffScreen = true,
            parts = parts.copy(blocks = details))
    }
    val footerRows = rows.subList(footer, rows.size).dropLastWhile(String::isBlank)
    val above = rows.take(footer).dropWhile { it.isBlank() }
    claudeClippedCheckboxCard(above + footerRows)?.let { return it }
    val body = claudeClippedCheckboxRows(above + footerRows) ?: claudeClippedSingleRows(above) ?: run {
        val first = CLAUDE_CLIPPED_OPTION.matchEntire(above.firstOrNull() ?: return null) ?: return null
        // An ordinary numbered message starts at one. A real tab or an older Ask footer
        // proves this is a mixed viewport, so leave it to the regular dialog parser.
        val firstNumber = first.groupValues[2].toInt()
        if (firstNumber < 2 || above.indices.any { claudeAskTab(above[it]) || claudeAskFooterAt(above, it) }) return null
        val options = above.mapNotNull(CLAUDE_CLIPPED_OPTION::matchEntire)
        if (options.size < 2 || options.count { it.groupValues[1].isNotEmpty() } != 1) return null
        if (options.map { it.groupValues[2].toInt() } != (firstNumber until firstNumber + options.size).toList()) return null
        above
    }
    val heading = "Claude question (top off screen)"
    val parts = questionParts(listOf(QLine(heading)))
    val details = body.filter { it.isNotBlank() }.map { QBlock(QKind.TEXT, it.trim()) }
    return Prompt(heading, emptyList(), region = body + footerRows,
        terminalReview = true, topOffScreen = true, parts = parts.copy(blocks = details))
}

/** Keep an identifiable Claude dialog readable without making unconfirmed choices actionable. */
/**
 * [claudeReviewPreviewDrawn], and 2.2.15 (the user: "It still doesn't render all questions"): a review with no options of
 * its own lists the numbered rows Claude draws under the question, so the question reads whole in the chat.
 */
internal fun claudeReviewPreview(text: String, parsed: Prompt?, maxRows: Int = 80): Prompt? =
    claudeReviewPreviewDrawn(text, parsed, maxRows)?.let { p -> if (p.shownParts().details.size > 1) p else withDrawnOptions(p, text, maxRows) }

/** 2.2.15: [p], a review with no options of its own, listing the numbered rows drawn under its question's last row. */
internal fun withDrawnOptions(p: Prompt, text: String, maxRows: Int = 80): Prompt {
    if (!p.terminalReview || p.choices.isNotEmpty() || p.topOffScreen) return p
    val rows = withoutClaudeChromeUnderDialog(stripAnsi(text)).lines().takeLast(maxRows)
    // Only the rows under the question's own last row: never a numbered list in the chat above it.
    val tail = p.question.trim().takeLast(24)
    val from = if (tail.length < 8) -1 else rows.indexOfLast { tail in it.replace(Regex("\\s+"), " ") || it.trimEnd().endsWith(tail.takeLast(12)) }
    return if (from >= 0) p.reviewKeepingOptions(rows.drop(from + 1)) else p
}

internal fun claudeReviewPreviewDrawn(text: String, parsed: Prompt?, maxRows: Int = 80): Prompt? {
    val rows = withoutClaudeChromeUnderDialog(stripAnsi(text)).lines().takeLast(maxRows)
    val last = rows.indexOfLast { it.isNotBlank() }
    if (last < 0) return null
    val askFooter = claudeAskFooterStart(rows)
    val ask = askFooter >= 0
    val footer = if (ask) askFooter else last
    val top = if (ask) {
        (footer - 1 downTo 0).firstOrNull { claudeAskTab(rows[it]) }
    } else if (claudePermissionFooterAtBottom(text)) {
        (footer - 1 downTo 0).firstOrNull { isDialogHeaderRow(rows[it]) }
    } else null
    if (top == null) return if (ask) claudeClippedAskReview(text) else null
    val body = rows.subList(if (ask) top + 1 else top, footer)
    val visible = if (ask) withoutClaudeAskPreview(rows).subList(top + 1, footer) else body
    val labels = visible.mapNotNull { row ->
        CLAUDE_PREVIEW_OPTION.matchEntire(row)?.groupValues?.get(1)?.trim()
    }
    val heading = visible.firstOrNull { it.isNotBlank() }?.trim() ?: return null
    val shownLabels = (parsed?.choices?.map { it.label }.orEmpty() + labels).distinct()
    val parts = parsed?.shownParts() ?: questionParts(listOf(QLine(heading)))
    val knownDetails = parts.blocks.map { it.text }.toSet()
    val blocks = parts.blocks + visible.asSequence()
        .map { row -> CLAUDE_PREVIEW_OPTION.matchEntire(row)?.groupValues?.get(1)?.trim() ?: row.trim() }
        .filter { it.isNotBlank() && it !in knownDetails && it !in shownLabels }
        .map { QBlock(QKind.TEXT, it) }.toList() +
        shownLabels.filterNot(knownDetails::contains).map { QBlock(QKind.TEXT, it) }
    return Prompt(parsed?.question ?: heading, emptyList(), region = body,
        terminalReview = true, parts = parts.copy(blocks = blocks))
}

/**
 * Terminal columns a one-line string occupies: East Asian wide and fullwidth forms and emoji take 2,
 * combining marks and zero-width format characters 0, everything else 1. Used to refuse a Claude write-in
 * edit whose replacement could wrap or clip and so not be read back (2.2.13).
 */
internal fun terminalColumns(text: String): Int {
    var cols = 0
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        i += Character.charCount(cp)
        val type = Character.getType(cp)
        cols += when {
            type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
                type == Character.FORMAT.toInt() -> 0
            cp in 0x1100..0x115F || cp in 0x2E80..0x303E || cp in 0x3041..0x33FF || cp in 0x3400..0x4DBF ||
                cp in 0x4E00..0x9FFF || cp in 0xA000..0xA4CF || cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF ||
                cp in 0xFE30..0xFE6F || cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 || cp >= 0x1F000 ||
                cp in 0x20000..0x3FFFD || cp in 0x2600..0x27BF -> 2
            else -> 1
        }
    }
    return cols
}

/**
 * The row budget a Claude write-in edit spends: the larger of the UTF-16 units the parser counts and the
 * terminal columns (marks and format characters, which some renderers widen, charged one more each).
 */
internal fun claudeWriteInUnits(text: String): Int {
    val marks = text.codePoints().filter {
        val t = Character.getType(it)
        t == Character.NON_SPACING_MARK.toInt() || t == Character.ENCLOSING_MARK.toInt() || t == Character.FORMAT.toInt()
    }.count().toInt()
    return maxOf(text.length, terminalColumns(text) + marks)
}
