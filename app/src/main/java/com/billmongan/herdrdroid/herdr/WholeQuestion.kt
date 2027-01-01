package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.QuestionText
import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.2.20: on a short pane Codex, Copilot and Grok draw one option at a time and may cut the question's text, and their
 * terminals keep no rows above. Their session logs hold the whole call. When the live screen provably shows that
 * question, the app shows the logged text and options too, to read only: the card, its buttons and what an answer
 * sends stay as the live screen gives them.
 */

private fun JSONArray.items(): List<Any?> = List(length()) { opt(it) }

/** A question call's input in any agent's shape, or null when it is not one. */
internal fun loggedAskOf(input: String?): LoggedAsk? {
    LoggedAsk.parse(input)?.let { return it }
    val o = runCatching { JSONObject(input ?: return null) }.getOrNull() ?: return null
    fun option(v: Any?): Pair<String, String>? = when (v) {
        is String -> v to ""
        is JSONObject -> listOf("label", "title", "const").firstNotNullOfOrNull { k -> v.optString(k).takeIf(String::isNotBlank) }
            ?.let { it to v.optString("description") }
        else -> null
    }?.takeIf { it.first.isNotBlank() }
    fun question(text: String, header: String?, multi: Boolean, options: JSONArray?): LoggedQuestion? {
        val opts = options?.items()?.map { option(it) ?: return null }.orEmpty()
        if (text.isBlank() || opts.size < 2) return null
        return LoggedQuestion(header, text, multi, opts.map { it.first }, opts.map { it.second })
    }
    // Codex: {"questions":[{"title","options":["..."]}]}
    o.optJSONArray("questions")?.let { qs ->
        return qs.items().map { q ->
            (q as? JSONObject)?.let { question(it.optString("question").ifBlank { it.optString("title") }, null, it.optBoolean("multiSelect"), it.optJSONArray("options")) } ?: return null
        }.takeIf { it.isNotEmpty() }?.let(::LoggedAsk)
    }
    // Copilot: {"message", "requestedSchema":{"properties":{name:{"title","oneOf":[{"const","title"}]}}}}
    val fields = o.optJSONObject("requestedSchema")?.optJSONObject("properties") ?: return null
    val message = o.optString("message")
    val list = fields.keys().asSequence().toList().mapNotNull { k ->
        val f = fields.optJSONObject(k) ?: return@mapNotNull null
        question(message, f.optString("title").takeIf(String::isNotBlank), false, f.optJSONArray("oneOf") ?: f.optJSONArray("enum"))
    }
    return list.takeIf { it.isNotEmpty() }?.let(::LoggedAsk)
}

private fun flat(s: String) = buildString { s.forEach { if (it.isLetterOrDigit()) append(it.lowercaseChar()) } }

private val OWN_ROWS = setOf("noneoftheabove", "chataboutthis")
private val NUMBERED = Regex("""^[\s┃│]*[❯›>]?\s*(\d{1,2})\s?(?:[.)]|[(\[][^)\]]{0,2}[)\]])\s+(\S.*)$""")
private val POINTED = Regex("""^[\s┃│]*[❯›]\s+(\S.*)$""")

/**
 * The question of [ask] that the live [screen] shows a part of, or null when it is all there already or nothing proves
 * it is that one. Proof: the question's words are on the screen, and below them every option row (numbered, or with
 * the pointer) is that question's option, at its number and in order, at least one of them. Two that fit are none.
 */
internal fun wholeQuestion(screen: String, ask: LoggedAsk): LoggedQuestion? {
    val rows = stripAnsi(screen).lines().takeLastWhile { it != PANE_ROWS_GAP }
    val fit = ask.questions.filter { showsPartOf(rows, it) }.singleOrNull() ?: return null
    val text = flat(rows.joinToString("\n"))
    return fit.takeUnless { q -> flat(q.question) in text && q.labels.indices.all { flat(q.labels[it] + q.descriptions.getOrElse(it) { "" }) in text } }
}

/** Whether [rows] are proven to show [q], or a part of it. */
private fun showsPartOf(rows: List<String>, q: LoggedQuestion): Boolean {
    val words = flat(q.question)
    if (words.length < MIN_WORDS) return false
    val text = StringBuilder()
    val ends = rows.map { text.append(flat(it)); text.length }
    val end = listOf(words.takeLast(TAIL), words.take(HEAD)).firstNotNullOfOrNull { w ->
        text.lastIndexOf(w).takeIf { it >= 0 }?.let { it + w.length }
    } ?: return false
    val below = rows.drop(ends.indexOfFirst { it >= end } + 1)
    val options = q.labels.indices.map { flat(q.labels[it]) to flat(q.labels[it] + q.descriptions.getOrElse(it) { "" }) }
    fun fits(i: Int, row: String): Boolean {
        val (label, whole) = options.getOrNull(i) ?: return false
        val v = flat(row)
        return v.length >= 2 && (whole.startsWith(v) || v.startsWith(whole)) && (label.startsWith(v) || v.startsWith(label))
    }
    val at = below.mapNotNull { row ->
        val n = NUMBERED.find(row)
        val label = n?.groupValues?.get(2) ?: POINTED.find(row)?.groupValues?.get(1) ?: return@mapNotNull null
        if (isTypedAnswerChoice(label) || OWN_ROWS.any { flat(label).startsWith(it) }) return@mapNotNull null
        if (n != null) (n.groupValues[1].toInt() - 1).takeIf { fits(it, label) } ?: return false
        else options.indices.filter { fits(it, label) }.singleOrNull() ?: return false
    }
    return at.isNotEmpty() && at.zipWithNext().all { (a, b) -> a < b }
}

private const val MIN_WORDS = 15
private const val HEAD = 20
private const val TAIL = 40

/**
 * The text the card really draws for [this] prompt: its question (the log's wording when the card carries it), the step
 * titles, every block, and each choice's label and note ([PromptQuestion] and [PromptCard]). White space and line wraps
 * are ignored by [drawsWholeQuestion], so only words that never appear count as missing.
 */
private fun Prompt.drawnText(): String = buildString {
    append(displayQuestion())
    val parts = displayParts()
    parts.tabs.forEach { append('\n').append(QuestionText.title(it.title)) }
    parts.blocks.forEach { append('\n').append(it.text) }
    choices.forEach { c ->
        append('\n').append(displayChoiceLabel(c))
        displayChoiceNote(c)?.let { append('\n').append(it) }
    }
}

/**
 * hd-question-twice-0101: whether the card already draws all of [q]: its question, every label and every non-blank
 * description. The whole-question box is only needed when something is missing or clipped.
 */
/**
 * hd-question-twice-0101: the logged question the card does not already draw, or null when it has all of it. Used where
 * no screen proof is wanted (the entry card and the chat both draw this one card).
 */
internal fun wholeMissingFrom(card: Prompt?, ask: LoggedAsk): LoggedQuestion? {
    val q = ask.questions.singleOrNull() ?: return null
    return q.takeUnless { card?.drawsWholeQuestion(q) == true }
}

internal fun Prompt.drawsWholeQuestion(q: LoggedQuestion): Boolean {
    val text = flat(drawnText())
    if (flat(q.question) !in text) return false
    q.labels.indices.forEach { i ->
        if (flat(q.labels[i]) !in text) return false
        q.descriptions.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { if (flat(it) !in text) return false }
    }
    return true
}
