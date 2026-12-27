package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.diag.Redact
import org.json.JSONObject

/**
 * 2.2.19: an agent's message to an agent on another server is delivered without a Yes/No question
 * unless "Ask before delivering agent messages" is on. What is in this file keeps that safe: the
 * text can't act as a command, and a message that may hold a secret, or one of too many, waits.
 */
internal object RelayText {
    private val UNPRINTED = setOf(CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)
    private val BREAK = Regex("[\\n\\r\\u000B\\u000C\\u0085\\u2028\\u2029]")

    /**
     * What is typed at the destination: one line that starts with "[Relay from <source>] ". An
     * agent's box reads "/" or "!" at the start of a line as a command, and a line break can be
     * Enter, so neither ever reaches it; a line break shows as "\u23CE".
     */
    fun framed(source: String, text: String): String {
        val from = plain(source).replace('[', '(').replace(']', ')').trim().take(80).trim().ifEmpty { "another agent" }
        return "[Relay from $from] " + text.split(BREAK).map { plain(it).trim() }.filter { it.isNotEmpty() }.joinToString(" \u23CE ")
    }

    /** Whether [text] has anything to show once framed: a body of only invisible characters has none. */
    fun hasBody(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (shows(cp)) return true
        }
        return false
    }

    /** A code point that draws something: not a space, control, format, tag or combining mark, and not one of the blank fillers. */
    private fun shows(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(),
        Character.SPACE_SEPARATOR.toInt(), Character.SURROGATE.toInt(), Character.NON_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt() -> false
        else -> cp !in BLANK_FILLERS
    }

    private val BLANK_FILLERS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800)

    private fun plain(s: String) = s.map { c -> if (c.isISOControl() || c.category in UNPRINTED) ' ' else c }.joinToString("")
}

/**
 * Whether a message may hold a key, token, password or private key. It catches a secret sent by
 * mistake; an agent that means to hide one can always write it in a way no pattern knows.
 */
internal object RelaySecretScan {
    private val RUN = Regex("""(?<![A-Za-z0-9+/_-])[A-Za-z0-9+/_-]{32,}={0,2}""")
    private val COMMIT = Regex("""(?<![A-Za-z0-9])[0-9a-f]{7,40}(?![A-Za-z0-9])""")
    private val WORD = Regex("""[A-Z]?[a-z]+|[A-Z]+|[0-9]+""")

    /** [text] without its long random runs: keys with no label, as in the path of a web address. */
    fun withoutRandom(text: String): String = RUN.replace(text) { if (!HEX.matches(it.value) && random(it.value)) "[long value redacted]" else it.value }
    private val HEX = Regex("[0-9a-fA-F]+")

    fun found(text: String): Boolean = Redact.holdsSecret(text) || bare(text) || split(text)

    /** [text] for the screen, with what looks like a secret taken out; nothing of it when the secret is in pieces. */
    fun hidden(text: String): String =
        RUN.replace(Redact.text(text)) { if (random(it.value)) "[long value redacted]" else it.value }
            .let { if (found(it)) "[message hidden: it looks like it holds a secret]" else it }

    /** A long run of letters and digits with no label. */
    private fun bare(text: String) = RUN.findAll(text).any { random(it.value) }

    /**
     * A key or token reads as random: cut at each change between capitals, small letters and digits,
     * its pieces are short (under 3 characters on average), where a path, a branch or a name has
     * words. A 40-digit hex run is a git commit, which agents send all the time, and passes.
     */
    private fun random(run: String): Boolean {
        if (run.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return run.length != 40
        val pieces = WORD.findAll(COMMIT.replace(run.trimEnd('='), "")).map { it.value.length }.toList()
        return pieces.sum() >= 24 && pieces.sum() < 3 * pieces.size
    }

    /**
     * A key or token broken over lines, or one with a known prefix broken by spaces.
     * speed-f79e585824: every offset is searched in one concatenation with a matcher region,
     * instead of rebuilding the suffix as a new string each time (quadratic on a large paste).
     */
    internal fun split(text: String): Boolean {
        val lines = text.lines().map(String::trim)
        if (lines.size > 1) {
            val all = lines.joinToString("")
            val at = offsets(lines)
            for (i in 0 until lines.size - 1) if (suffixBare(all, at[i])) return true
        }
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size > 1) {
            val all = words.joinToString("")
            val at = offsets(words)
            for (i in 0 until words.size - 1) if (suffixTokenHit(all, at[i], words[i].length)) return true
        }
        return false
    }

    private fun offsets(parts: List<String>): IntArray {
        val at = IntArray(parts.size)
        var p = 0
        for (i in parts.indices) { at[i] = p; p += parts[i].length }
        return at
    }

    private fun suffixBare(all: String, start: Int): Boolean {
        val m = RUN.toPattern().matcher(all)
        m.region(start, all.length)
        while (m.find()) if (random(m.group())) return true
        return false
    }

    private fun suffixTokenHit(all: String, start: Int, firstLen: Int): Boolean {
        for ((re, _) in Redact.TOKENS) {
            val m = re.toPattern().matcher(all)
            m.region(start, all.length)
            if (m.find() && m.start() < start + firstLen) return true
        }
        return false
    }
}

/**
 * At most [MAX] proposals from one source pane are taken without asking in any [WINDOW_MS], whether
 * or not the destination could accept them, so a looping agent can't flood another. A message over
 * the limit stays on its card. Saved with each proposal's code and its last try, so leaving or
 * restarting the app neither resets the count, counts a proposal twice, nor skips [RETRY_MS].
 */
internal class RelayFloodLimit(private val load: () -> String = { "" }, private val save: (String) -> Unit = {}) {
    private class Taken(val at: Long, var tried: Long = 0)

    /** By source pane, then by code. */
    private val taken: MutableMap<String, MutableMap<String, Taken>> = runCatching {
        val o = JSONObject(load().ifBlank { "{}" })
        o.keys().asSequence().associateWith { source ->
            val codes = o.getJSONObject(source)
            codes.keys().asSequence().associateWith { c -> codes.getJSONObject(c).let { Taken(it.getLong("at"), it.getLong("tried")) } }.toMutableMap()
        }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    /** True, and counted once, when proposal [code] from [source] may go now. */
    fun take(source: String, code: String, now: Long): Boolean {
        taken.values.forEach { codes -> codes.values.removeAll { now - it.at >= WINDOW_MS } }
        taken.values.removeAll { it.isEmpty() }
        val codes = taken.getOrPut(source) { mutableMapOf() }
        if (code in codes) return true
        if (codes.size >= MAX) return false
        codes[code] = Taken(now)
        persist()
        return true
    }

    /** When the app last tried [code] by itself (0: never). */
    fun lastTry(source: String, code: String): Long = taken[source]?.get(code)?.tried ?: 0

    fun tried(source: String, code: String, now: Long) {
        taken[source]?.get(code)?.let { it.tried = now; persist() }
    }

    private fun persist() = save(JSONObject().apply {
        taken.forEach { (source, codes) -> put(source, JSONObject().apply {
            codes.forEach { (code, t) -> put(code, JSONObject().put("at", t.at).put("tried", t.tried)) }
        }) }
    }.toString())

    companion object {
        const val MAX = 5
        const val WINDOW_MS = 10L * 60_000
        /** A message refused for a passing reason (the destination busy) is tried again this often. */
        const val RETRY_MS = 30_000L
    }
}
