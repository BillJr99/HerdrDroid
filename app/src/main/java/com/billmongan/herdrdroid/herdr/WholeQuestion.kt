package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.2.20: on a short pane Codex, Copilot and Grok draw one option at a time and may cut the question's text, and their
 * terminals keep no rows above. Their session logs hold the whole call. When the live card is provably that question,
 * the app shows the logged text and options beside it, to read only: the card, its buttons and what an answer sends
 * stay as the live screen gives them.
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

/**
 * The question of [ask] the live card [p] shows a part of, when the card shows less than all of it. Null unless every
 * option on the card is one of that question's, at its number and in its order, and the question's words are on
 * [screen]; null too when more than one question fits.
 */
internal fun wholeQuestion(p: Prompt, screen: String, ask: LoggedAsk): LoggedQuestion? {
    val live = p.choices.filterNot { isTypedAnswerChoice(it.label) || flat(it.label) in OWN_ROWS }
    if (live.size < 99) return null // red: not completed
    val seen = flat(stripAnsi(screen))
    val fit = ask.questions.filter { q ->
        val words = flat(q.question)
        val shown = words.length >= MIN_WORDS && (words.takeLast(TAIL) in seen || words.take(HEAD) in seen)
        val full = q.labels.indices.map { flat(q.labels[it]) to flat(q.labels[it] + q.descriptions.getOrElse(it) { "" }) }
        val at = live.map { c ->
            val v = flat(c.label)
            full.indices.filter { i -> v.length >= 2 && full[i].second.startsWith(v) && (v.startsWith(full[i].first) || full[i].first.startsWith(v)) }
                .singleOrNull()?.takeIf { i -> c.keys.toIntOrNull()?.let { it == i + 1 } != false }
        }
        shown && null !in at && at.filterNotNull().zipWithNext().all { (a, b) -> a < b }
    }.singleOrNull() ?: return null
    val card = flat(p.question + p.shownParts().blocks.joinToString(" ") { it.text })
    return fit.takeIf { live.size < it.labels.size || flat(it.question) !in card }
}

private const val MIN_WORDS = 15
private const val HEAD = 20
private const val TAIL = 40
