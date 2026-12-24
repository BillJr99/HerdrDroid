package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.ApprovalScope
import com.billmongan.herdrdroid.herdr.CLIPPED_TOP_UNAVAILABLE_NOTE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QUESTION_CONTINUES_ABOVE_NOTE
import com.billmongan.herdrdroid.herdr.approvalScope
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.volatileFree
import com.billmongan.herdrdroid.herdr.volatileFreeRow
import com.billmongan.herdrdroid.herdr.withoutVolatileRows

/*
 * 2.3.4 (the user: "when answering an approval I sometimes get the question has changed if so it should refresh and then
 * send it automatically whenever possible, only re ask if it changes"): the card's own check compares a question with its
 * layout, so options in another order or a text wrapped at another width stopped the answer. Here only the meaning
 * counts. [HeldAnswer] then goes on with the question as it is drawn now, through all of its usual checks.
 */

private val SPACES = Regex("""\s+""")
private fun words(text: String?): String = text.orEmpty().replace(SPACES, " ").trim()

/** Where a label ends and its description starts depends on the width, so an option counts with both. */
private fun said(c: Choice): Choice = c.copy(label = words("${c.label} ${c.description.orEmpty()}"), description = null, keys = "")

/** Everything a question is, without where its options stand, which one is highlighted and how wide the pane is. */
private fun meaning(p: Prompt): Prompt = withoutVolatileRows(p).let { q ->
    q.copy(question = words(q.question), choices = q.choices.map(::said).sortedBy { it.label }, selected = null, selectedAssumed = false,
        parts = null, approvalIdentity = null, openCodeQuestionFrame = null, claudeWriteInFocused = false, claudeWriteInMax = 0, freeTextMax = 0)
}

private fun commands(p: Prompt): List<String> = p.shownParts().blocks.filter { it.kind == QKind.COMMAND }.map { it.text }
private fun texts(p: Prompt): String = withoutVolatileRows(p).shownParts().blocks.filter { it.kind != QKind.COMMAND }.joinToString(" ") { words(it.text) }

/** A row's highlight mark and option number. */
private val ROW_START = Regex("""^[\s❯›▶>●○◉◯]*(?:[1-9]\d?[.)]\s+)?""")
private val HASH = Regex("[0-9a-f]{64}")

/**
 * Whether two copies of the rows that a card was read from say the same. It only adds to the comparison of the question,
 * its command and its options: two hashes can't be compared, and leave it to those.
 */
private fun sameRows(a: String?, b: String?): Boolean {
    if (a == b) return true
    // A copy without these rows adds nothing to the comparison.
    if (a == null || b == null) return true
    if (HASH.matches(a) && HASH.matches(b)) return true
    fun rows(t: String) = t.lines().map { row -> words(volatileFreeRow(row).filterNot { it in '\u2500'..'\u257f' }.replace(ROW_START, "")) }.filter { it.isNotEmpty() }
    val (x, y) = rows(a) to rows(b)
    return x.joinToString(" ") == y.joinToString(" ") || x.sorted() == y.sorted()
}

/** A card that shows a part of its question, because the rest was off the screen or cut by the agent. */
internal fun partlyRead(p: Prompt): Boolean = p.terminalReview || p.readingQuestion || p.unreadQuestion || p.clipped || p.topOffScreen || p.choices.isEmpty()

/** Read whole, but put together from more than the screen. The same question can be whole on a taller screen. */
private fun rebuilt(p: Prompt): Boolean = p.rebuiltTallDialog || p.recoveredClaudeAsk || p.recoveredClippedApproval

private fun solid(text: String): String = volatileFree(text).filterNot { it.isWhitespace() || it in '\u2500'..'\u257f' || it in "❯›" }
private val NOTES = setOf(CLIPPED_TOP_UNAVAILABLE_NOTE, QUESTION_CONTINUES_ABOVE_NOTE).map(::solid)
private const val WORDS_NEEDED = 40
private val OPTION_ROW = Regex("""^[\s❯›▶>]*1[.)]\s+\S.*""")

/** What stands above the options, row by row where the dialog was read that way, without the "$ " of a command. */
internal fun askRows(p: Prompt): List<String> = p.shownParts().blocks.takeWhile { it.kind == QKind.COMMAND || !OPTION_ROW.matches(it.text) }
    .map { it.text.trim().removePrefix("$ ") }

/** Whether the card had all of [command]: as its command, or as rows of a dialog whose title was off the screen. */
private fun showedAll(shown: Prompt, command: List<String>): Boolean = command.any { it.isNotBlank() } && (commands(shown) == command ||
    commands(shown).isEmpty() && askRows(shown).joinToString("\n").contains(command.joinToString("\n") { c -> c.lines().joinToString("\n") { it.trim() } }))

/** Whether everything that [part] shows stands in [whole], in the same order, and its command is the end of the whole one. */
private fun fitsInside(part: Prompt, whole: Prompt): Boolean {
    val tail = commands(part).joinToString("", transform = ::solid)
    if (!commands(whole).joinToString("", transform = ::solid).endsWith(tail)) return false
    val (tabs, all) = part.shownParts().tabs.map { solid(it.title) to it.current } to whole.shownParts().tabs.map { solid(it.title) to it.current }
    if (tabs.isNotEmpty() && all.isNotEmpty() && tabs != all) return false
    val shown = askRows(part).map(::solid).filter { it.isNotEmpty() && it !in NOTES }
    // Every permission ends in the same few words, which prove nothing without some of its command or its reason.
    if (shown.isEmpty() || tail.isEmpty() && !isMenu(whole) && shown.sumOf { it.length } < WORDS_NEEDED) return false
    val text = whole.shownParts().blocks.joinToString("") { solid(it.text) }
    var at = 0
    for (block in shown) at = text.indexOf(block, at).also { if (it < 0) return false } + block.length
    return true
}

/** The same question with nothing cut off: every word, and what kind of dialog it is. */
internal fun sameWhole(shown: Prompt, live: Prompt): Boolean {
    fun bare(p: Prompt) = meaning(p).copy(region = null, preview = null, rebuiltTallDialog = false, recoveredClaudeAsk = false, recoveredClippedApproval = false)
    // A preview belongs to the highlighted option.
    if (shown.selected == live.selected && words(shown.preview) != words(live.preview) || (shown.preview == null) != (live.preview == null)) return false
    return bare(shown) == bare(live) && commands(shown) == commands(live) && texts(shown) == texts(live) &&
        shown.shownParts().tabs.map { it.copy(title = words(it.title)) } == live.shownParts().tabs.map { it.copy(title = words(it.title)) } &&
        (rebuilt(shown) || rebuilt(live) || sameRows(shown.approvalIdentity, live.approvalIdentity)) &&
        sameRows(shown.openCodeQuestionFrame, live.openCodeQuestionFrame)
}

/** A question where [was] approves nothing, also one of an agent whose menus have no mark of their own. */
private fun isPlain(p: Prompt, was: Choice?): Boolean = isMenu(p) || was != null && was.approvalScope() == ApprovalScope.UNKNOWN &&
    p.approvalIdentity == null && !p.openCodePermission && commands(p).isEmpty() && p.choices.none { it.approvalScope() == ApprovalScope.ONCE } && !changesFiles(p)

/** What an answer to one question is worth for the question on the screen now: [act] when it can go to it, else [why] not (for the log). */
internal class Follow(val act: AnswerAct?, val why: String)

/**
 * [act], an answer to [shown], as the same answer to [live]; null unless that is surely the same question, drawn or read in
 * another way. The option is found by its words. A yes needs the whole command on the card and in the pane, and never
 * goes to a change of a file that the card only names.
 */
internal fun follow(shown: Prompt, live: Prompt, act: AnswerAct): Follow {
    fun no(why: String) = Follow(null, why)
    val was = when (act) { is AnswerAct.Pick -> act.choice; is AnswerAct.Typed -> act.choice; is AnswerAct.Key -> return no("a key") }
    if (cardAnswerStillFits(shown, live)) return no("the same card")
    for (p in listOf(shown, live)) if (p.terminalReview || p.readingQuestion || p.unreadQuestion || p.clipped || p.choices.isEmpty()) return no("not readable")
    val partly = partlyRead(shown) || partlyRead(live)
    fun labels(p: Prompt) = p.choices.map { said(it).label }
    if (labels(shown).toSet().size != shown.choices.size || labels(live).toSet() != labels(shown).toSet() || live.choices.size != shown.choices.size ||
        shown.multi != live.multi) return no("options")
    if (if (partly) !fitsInside(shown, live) && !fitsInside(live, shown) else !sameWhole(shown, live)) return no(difference(shown, live) ?: "layout")
    val places = listOf(shown, live).map { p -> p.choices.associate { said(it).label to it.keys } }
    // Only a number is a place in the list. A letter or a typed command can belong to one request.
    if (places[0] != places[1] && places.any { p -> p.values.any { key -> key.isEmpty() || !key.all { it in '0'..'9' } } }) return no("option keys")
    // The copy that is whole says whether it lets the agent do something. Two parts need the mark of a question of its own.
    val menu = when {
        !partlyRead(live) -> isPlain(live, was) && (partlyRead(shown) || isPlain(shown, was))
        !partlyRead(shown) -> isPlain(shown, was)
        else -> isMenu(shown) && isMenu(live)
    }
    if (was == null) return if (menu) Follow(act, "") else no("typed answer")
    if (was !in shown.choices) return no("options")
    val same = live.choices.singleOrNull { said(it).label == said(was).label } ?: return no("options")
    if (!menu && was.approvalScope() != ApprovalScope.REFUSAL) {
        val command = commands(live)
        if (partly && (partlyRead(live) || !showedAll(shown, command))) return no("command not shown in full")
        // The name of a file says nothing about the change to it, unless the change is there too.
        if (changesFiles(shown) && command.none { '\n' in it.trim() }) return no("file change")
        // Some agents' commands are read as plain text, which was compared above. "Do you want to proceed?" alone names nothing.
        if (command.none { it.isNotBlank() } && solid(texts(live)).length < WORDS_NEEDED) return no("no command")
    }
    return Follow(if (act is AnswerAct.Typed) act.copy(choice = same) else AnswerAct.Pick(same), "")
}

internal fun followAnswer(shown: Prompt, live: Prompt, act: AnswerAct): AnswerAct? = follow(shown, live, act).act

/** What to call it: a permission's command can be part of its text, where nothing tells the two apart. */
private fun named(p: Prompt): String = if (asksPermission(p)) "request" else "question"

private fun difference(shown: Prompt, live: Prompt): String? {
    val (old, now) = commands(shown) to commands(live)
    fun labels(p: Prompt) = p.choices.map { said(it).label }.sorted()
    return when {
        old.isNotEmpty() && now.isNotEmpty() && old != now -> "command"
        words(shown.question) != words(live.question) || texts(shown) != texts(live) -> named(live)
        labels(shown) != labels(live) -> "options"
        else -> null
    }
}

/** What is different between two questions, in plain words; null when the app can't name it. */
internal fun whatChanged(shown: Prompt, live: Prompt): String? = when {
    // The card had only a part of it: not another question, but there is more to read.
    partlyRead(shown) && !live.terminalReview && live.choices.map { said(it).label } == shown.choices.map { said(it).label } && fitsInside(shown, live) ->
        if (commands(live).any { it.isNotBlank() }) "The command is longer than the card showed." else "The ${named(live)} is longer than the card showed."
    // Nothing can be said about what is not on the screen.
    partlyRead(live) && (live.choices.isEmpty() || fitsInside(live, shown)) -> null
    else -> difference(shown, live)?.let { "The $it ${if (it == "options") "are" else "is"} different now." }
}

/** For the log, and so for a report: what stopped an answer, without a word of the question. */
internal fun stopReason(shown: Prompt, live: Prompt?, act: AnswerAct): String {
    fun read(p: Prompt) = when { partlyRead(p) -> "partly read"; rebuilt(p) -> "whole, from the scrollback"; else -> "whole" }
    return if (live == null) "card ${read(shown)}; no question read in the pane"
        else "different: ${follow(shown, live, act).why}; card ${read(shown)}; pane ${read(live)}"
}

/** [note] with what [changed] in it, where it is about a question that changed. */
internal fun withChange(note: String, changed: String?): String = when {
    changed == null -> note
    note == CURRENT_CARD_NOTE -> "Not sent. $changed Choose an answer on the current card."
    note == ANSWER_MARKED -> "$changed $note"
    else -> note
}
