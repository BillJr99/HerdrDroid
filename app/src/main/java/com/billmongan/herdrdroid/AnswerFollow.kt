package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.ApprovalScope
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.approvalScope
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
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

private fun said(c: Choice): Choice = c.copy(label = words(c.label), description = words(c.description).ifEmpty { null }, keys = "")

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
    if (a == null || b == null) return false
    if (HASH.matches(a) && HASH.matches(b)) return true
    fun rows(t: String) = t.lines().map { row -> words(volatileFreeRow(row).filterNot { it in '\u2500'..'\u257f' }.replace(ROW_START, "")) }.filter { it.isNotEmpty() }
    val (x, y) = rows(a) to rows(b)
    return x.joinToString(" ") == y.joinToString(" ") || x.sorted() == y.sorted()
}

private fun partlyRead(p: Prompt): Boolean = p.terminalReview || p.historyReviewOnly || p.readingQuestion || p.unreadQuestion || p.clipped ||
    p.topOffScreen || p.rebuiltTallDialog || p.recoveredClippedApproval || p.preview != null || p.choices.isEmpty()

/**
 * [act], an answer to [shown], as the same answer to [live]; null unless that is surely the same question, drawn in another way.
 * The option is found by its words. A yes needs the whole command on both, and never one that lasts or that changes a
 * file which the card only names.
 */
internal fun followAnswer(shown: Prompt, live: Prompt, act: AnswerAct): AnswerAct? {
    val was = when (act) { is AnswerAct.Pick -> act.choice; is AnswerAct.Typed -> act.choice; is AnswerAct.Key -> return null }
    if (cardAnswerStillFits(shown, live) || partlyRead(shown) || partlyRead(live)) return null
    if (meaning(shown) != meaning(live) || commands(shown) != commands(live) || texts(shown) != texts(live) ||
        shown.shownParts().tabs.map { it.copy(title = words(it.title)) } != live.shownParts().tabs.map { it.copy(title = words(it.title)) } ||
        !sameRows(shown.approvalIdentity, live.approvalIdentity) || !sameRows(shown.openCodeQuestionFrame, live.openCodeQuestionFrame)) return null
    fun places(p: Prompt) = p.choices.associate { said(it).label to it.keys }
    val (old, now) = places(shown) to places(live)
    if (old.size != shown.choices.size || now.size != live.choices.size) return null
    // Only a number is a place in the list. A letter or a typed command can belong to one request.
    if (old != now && (old.values + now.values).any { key -> key.isEmpty() || !key.all { it in '0'..'9' } }) return null
    if (was == null) return act.takeIf { isMenu(shown) }
    if (was !in shown.choices) return null
    val same = live.choices.singleOrNull { said(it) == said(was) } ?: return null
    if (!isMenu(shown)) when (was.approvalScope()) {
        ApprovalScope.REFUSAL -> Unit
        ApprovalScope.ONCE -> if (commands(shown).none { it.isNotBlank() } || changesFiles(shown)) return null
        else -> return null
    }
    return if (act is AnswerAct.Typed) act.copy(choice = same) else AnswerAct.Pick(same)
}

/** What is different between two questions, in plain words; null when the app can't name it. */
internal fun whatChanged(shown: Prompt, live: Prompt): String? {
    val (old, now) = commands(shown) to commands(live)
    fun labels(p: Prompt) = p.choices.map { said(it).label }.sorted()
    return when {
        old.isNotEmpty() && now.isNotEmpty() && old != now -> "The command is different now."
        words(shown.question) != words(live.question) || texts(shown) != texts(live) -> "The question is different now."
        labels(shown) != labels(live) -> "The options are different now."
        else -> null
    }
}

/** [note] with what [changed] in it, where it is about a question that changed. */
internal fun withChange(note: String, changed: String?): String = when {
    changed == null -> note
    note == CURRENT_CARD_NOTE -> "Not sent. $changed Choose an answer on the current card."
    note == ANSWER_MARKED -> "$changed $note"
    else -> note
}
