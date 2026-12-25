package com.billmongan.herdrdroid.diag

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The app's diagnostic log: the last [MAX] lines, in memory only, available under Settings with Copy,
 * Save and Clear. Nothing secret goes in: no addresses of WebSocket servers, no keys, no
 * passwords, no file contents. Nor does anything a pane or the user wrote (a question, a choice, an answer, a
 * message, a name): a line names the pane, the question's or choice's number, the step and the result. Byte previews
 * are limited to the protocol's opening lines (an SSH identification string), and everything after that is counted,
 * not shown.
 */
object DiagLog {
    const val MAX = 1500
    /** Each line, with the server it is about when whoever wrote it said so. */
    private val lines = ArrayDeque<Pair<String, String?>>()

    private val clock = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    /** [server] is the id of the server the message is about: a pane's id is not unique across servers, and nothing guesses it. */
    fun log(tag: String, message: String, server: String? = null) {
        val line = "${clock.get()!!.format(Date())} [$tag] $message"
        synchronized(lines) {
            lines.addLast(line to server)
            while (lines.size > MAX) lines.removeFirst()
        }
    }

    fun text(): String {
        val log = synchronized(lines) { lines.joinToString("\n") { it.first } }
        if (log.isEmpty()) return log
        val counts = com.billmongan.herdrdroid.ssh.SshCounts.summary()
        return if (counts.isEmpty()) log else "$log\n[link] connections $counts"
    }

    /** The lines that are said to be about [server]. */
    fun about(server: String): List<String> = synchronized(lines) { lines.filter { it.second == server }.map { it.first } }

    /**
     * 2.2.7 (the user pasted a copy that stopped mid-line): what Copy puts on the clipboard. At most
     * [COPY_MAX_CHARS] characters, of the NEWEST whole lines; when lines are left out it starts
     * with a note saying how many of the oldest were omitted. Save always writes the whole log.
     */
    fun forClipboard(text: String = text(), max: Int = COPY_MAX_CHARS): String {
        if (text.length <= max) return text
        val all = text.split("\n")
        val kept = ArrayDeque<String>()
        var size = 0
        // Room for the note, then whole lines from the newest back.
        val budget = max - 80
        for (i in all.indices.reversed()) {
            val add = all[i].length + 1
            if (size + add > budget) break
            kept.addFirst(all[i]); size += add
        }
        // Pre-review L6: never an empty copy. A newest line longer than the room keeps its end.
        if (kept.isEmpty()) {
            val note = "(trimmed: only the end of the newest line fits; ${all.size - 1} older lines omitted; use Save for the full log)\n…"
            return note + all.last().takeLast(max - note.length)
        }
        return "(trimmed: oldest ${all.size - kept.size} lines omitted; use Save for the full log)\n" + kept.joinToString("\n")
    }

    /**
     * 2.2.7: a clipboard copy larger than this is trimmed to its newest lines (Save has no limit).
     * the user's two pastes of a 55,710-character log both ended at character 19,888, so the paste
     * target held about 20,000; a copy stays under that and keeps the newest lines.
     */
    const val COPY_MAX_CHARS = 18_000

    fun size(): Int = synchronized(lines) { lines.size }

    fun clear() = synchronized(lines) { lines.clear() }

    /** A WebSocket address as it may appear in the log: the scheme only. */
    fun hideUrl(url: String): String = url.substringBefore("://", "?") + "://<address hidden>"
    private val URL_IN_TEXT = Regex("""\b(?:wss?|https?)://\S+""", RegexOption.IGNORE_CASE)

    /** Up to [max] bytes as text, with \r, \n and anything unprintable escaped. */
    fun preview(bytes: ByteArray, max: Int = 64): String = buildString {
        for (b in bytes.take(max)) {
            val c = b.toInt() and 0xff
            when {
                c == 0x0d -> append("\\r")
                c == 0x0a -> append("\\n")
                c in 0x20..0x7e -> append(c.toChar())
                else -> append("\\x%02x".format(c))
            }
        }
        if (bytes.size > max) append("…")
    }

    /** Throwable class and message, with the causes, for one log line. */
    fun describe(t: Throwable?): String {
        if (t == null) return "none"
        val parts = mutableListOf<String>()
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth < 4) {
            // Any web address in a message is hidden, as [hideUrl] does for the bridge's own address
            // (1.3.0, from a code review: an OkHttp failure message carried the WebSocket address).
            parts += e.javaClass.name + ": " + URL_IN_TEXT.replace(e.message ?: "") { m -> hideUrl(m.value) }
            e = e.cause.takeIf { it !== e }
            depth++
        }
        return parts.joinToString(" <- caused by ")
    }
}
