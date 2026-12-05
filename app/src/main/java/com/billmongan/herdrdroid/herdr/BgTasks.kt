package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.UserItem

/*
 * 2.2.15 (Bill, 2026-12-04: "for the background shells and subagents list show the command of each shell and let
 * me click on them to see a terminal output view of them and same for subagents let me click and see their
 * transcript when possible"). The rules behind the Work screen's shell and subagent rows, kept apart from the
 * Compose code so they can be tested: which command a row shows, which file its output view may read, how a
 * finished task's end is described, when a subagent's transcript can be shown, and the secret masking applied
 * to output and transcript text on the phone (the computer masks the same patterns first, in transcript.py).
 */

/**
 * Secret-looking tokens. Kept in step with SECRET_TEXT in transcript.py. A quoted value's closing quote is optional,
 * so a value cut at the line end (password="hunter2 with no closing quote) is masked too; still one linear scan.
 */
private val SECRET_TEXT: List<Pair<Regex, String>> = listOf(
    Regex("""\b(sk-(?:ant-|proj-)?[A-Za-z0-9_-]{8,})""") to "sk-•••",
    Regex("""\b(gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,})""") to "gh•••",
    Regex("""\b(xox[abposr]-[A-Za-z0-9-]{8,})""") to "xox•••",
    Regex("""\b((?:AKIA|ASIA)[0-9A-Z]{16})\b""") to "AKIA•••",
    Regex("""(?i)\b(bearer\s+)[A-Za-z0-9._~+/=-]{8,}""") to "$1•••",
    Regex("""(?i)(?<![\w.-])([\w.-]{0,80}?(?:token|secret|passw(?:or)?d|api[_-]?key|apikey|credential|private[_-]?key|cookie|session[_-]?key)[\w.-]{0,80})(["']?\s*[=:]\s*)(?![•\s]|\d+(?![^\s,;&"']))("[^"\r\n]*"?|'[^'\r\n]*'?|[^\s,;&"']+)""") to "$1$2•••",
    Regex("""://[^/\s:@]+:[^/\s@]+@""") to "://•••@",
)

/** [text] with secret-looking tokens (sk-, ghp_, xox, AKIA, Bearer, key=value with a secret-ish key) masked. */
fun redactSecrets(text: String): String {
    if (text.isEmpty()) return text
    var out = text
    for ((rx, rep) in SECRET_TEXT) out = rx.replace(out, rep)
    return out
}

/** One transcript item with its text masked by [redactSecrets]; attachments are left as they are. */
fun redactItem(item: Item): Item = when (item) {
    is UserItem -> item.copy(text = redactSecrets(item.text))
    is TextItem -> item.copy(text = redactSecrets(item.text))
    is ThinkItem -> item.copy(text = redactSecrets(item.text))
    is NoteItem -> item.copy(text = redactSecrets(item.text))
    is ToolItem -> item.copy(
        title = redactSecrets(item.title), input = item.input?.let(::redactSecrets), out = item.out?.let(::redactSecrets),
        patch = item.patch?.let(::redactSecrets),
        diff = item.diff?.let { it.copy(old = redactSecrets(it.old), new = redactSecrets(it.new)) },
    )
    else -> item
}

/** Claude Code's task output files: /tmp/claude-<uid>/<project>/<session>/tasks/<id>.output, nothing else. */
private val TASK_OUTPUT = Regex("""^/tmp/claude-\d+/[A-Za-z0-9_.-]+/[A-Za-z0-9_-]+/tasks/[A-Za-z0-9_-]{1,64}\.output$""")

/** Claude Code's subagent logs: <home>/.claude/projects/<project>/<session>/subagents/agent-<id>.jsonl. */
private val SUBAGENT_LOG = Regex("""^/(?:[^/]+/)*\.claude/projects/[A-Za-z0-9_.-]+/[A-Za-z0-9_-]+/subagents/agent-[A-Za-z0-9_-]+\.jsonl$""")

/** Whether the output view may read [path]: only a Claude task output file, with no `..` or `.` parts. */
fun isClaudeTaskOutput(path: String?): Boolean =
    path != null && TASK_OUTPUT.matches(path) && path.split('/').none { it == ".." || it == "." }

/** Whether the transcript view may read [path]: only a Claude subagent log. */
fun isClaudeSubagentLog(path: String?): Boolean =
    path != null && SUBAGENT_LOG.matches(path) && path.split('/').none { it == ".." || it == "." }

/** The command a shell row shows: the command Claude asked to run when known, else the process's command line. */
fun shellRowCommand(p: ProcInfo): String = p.shell?.takeIf { it.isNotBlank() } ?: p.cmd

/** A shell row's terminal output, when the computer found it and it is a Claude task output file. */
fun shellOutputFile(p: ProcInfo): String? = p.output?.takeIf(::isClaudeTaskOutput)

/** A task's state in words: "running", "finished · exit 0", "failed · exit 144", "killed", or "finished". */
fun taskStateText(t: TaskInfo): String = when {
    t.running -> "running"
    t.status == null -> "finished"
    else -> {
        val word = when (t.status) {
            "completed" -> "finished"
            "failed" -> "failed"
            "killed", "stopped" -> "stopped"
            else -> t.status.replace('_', ' ')
        }
        if (t.exit != null) "$word · exit ${t.exit}" else word
    }
}

/** Whether a finished task ended badly (a failure status or a nonzero exit code). */
fun taskEndedBadly(t: TaskInfo): Boolean = !t.running && (t.status == "failed" || (t.exit != null && t.exit != 0))

/**
 * Null when the subagent's transcript can be shown (a Claude subagent with its own log), else what the view says
 * instead: "Transcript not available for <agent>." with the row's status text when there is one.
 */
fun subagentTranscriptUnavailable(agent: String?, agentName: String?, file: String?, status: String? = null): String? {
    if (agent.equals("claude", true) && isClaudeSubagentLog(file)) return null
    val who = agentName?.takeIf { it.isNotBlank() } ?: agent?.takeIf { it.isNotBlank() } ?: "this agent"
    return "Transcript not available for $who." + (status?.takeIf { it.isNotBlank() }?.let { "\n\n$it" } ?: "")
}

/** The most output the phone keeps for one task (the end of it); earlier pages are read on request. */
const val TASK_OUTPUT_CAP = 256 * 1024

/**
 * A task's output on the phone: [text] is the file's bytes from [start] to [end] (as decoded and masked on the
 * computer), capped at [TASK_OUTPUT_CAP] characters. New output is appended at the end; an earlier page is put in
 * front. [start] and [end] are byte offsets in the file (what the computer's reads carry), never character counts,
 * so "Load earlier output" asks for exactly the bytes before [start] and a page of non-ASCII output joins with
 * nothing repeated or missing. [marks] are where each read begins in [text]: (character index, byte offset).
 */
data class OutputWindow(
    val text: String = "", val start: Long = -1, val end: Long = -1,
    val marks: List<Pair<Int, Long>> = emptyList(),
) {
    /** Whether there is output before what is shown. */
    val hasEarlier get() = start > 0

    /** Appends a read that began at [readStart] and ended at [next] (the first read sets the window). */
    fun append(readStart: Long, add: String, next: Long): OutputWindow {
        val first = start < 0 || end < 0 || readStart != end
        val merged = if (first) add else text + add
        val begin = if (first) readStart.coerceAtLeast(0) else start
        val base = if (first) listOf(0 to begin) else marks.ifEmpty { listOf(0 to begin) }
        val m = if (first || add.isEmpty() || text.isEmpty()) base else base + (text.length to readStart)
        if (merged.length <= TASK_OUTPUT_CAP) return OutputWindow(merged, begin, next, m)
        // Dropped from the front: the window starts later, at the next line start after the cut, so no part of a
        // token is left at the front edge. Its byte offset is exact: the read the cut falls in began at a known
        // byte, and the text before the cut in that read is the file's own bytes when nothing in it was masked
        // (a mask always contains '•', and an undecodable byte shows as U+FFFD), so its UTF-8 length counts them.
        // Otherwise the cut moves on to the next read's start (or keeps the last read whole, a little over the cap).
        val cut = merged.length - TASK_OUTPUT_CAP
        var drop = merged.indexOf('\n', cut).let { if (it in cut until merged.length - 1) it + 1 else cut }
        if (drop < merged.length && Character.isLowSurrogate(merged[drop])) drop++
        val seg = m.indexOfLast { it.first <= drop }.coerceAtLeast(0)
        val (segAt, segByte) = m[seg]
        val prefix = merged.substring(segAt, drop)
        val newStart: Long
        if (prefix.none { it == '•' || it == '\uFFFD' }) {
            newStart = segByte + utf8Length(prefix)
        } else {
            val nextMark = m.getOrNull(seg + 1)
            if (nextMark != null) { drop = nextMark.first; newStart = nextMark.second } else { drop = segAt; newStart = segByte }
        }
        if (drop == 0) return OutputWindow(merged, begin, next, m)
        val kept = listOf(0 to newStart) + m.filter { it.first > drop }.map { (it.first - drop) to it.second }
        return OutputWindow(merged.substring(drop), newStart.coerceAtLeast(1), next, kept)
    }

    /** Puts an earlier page (that ends where this window begins) in front, keeping the cap from the front. */
    fun prepend(pageStart: Long, page: String): OutputWindow {
        val merged = page + text
        val m = listOf(0 to pageStart) + (if (page.isNotEmpty() && text.isNotEmpty()) listOf(page.length to start) else emptyList()) +
            marks.filter { it.first > 0 }.map { (it.first + page.length) to it.second }
        if (merged.length <= TASK_OUTPUT_CAP) return OutputWindow(merged, pageStart, end, m)
        // Cut from the end (detached until "Back to the end"), never between the two halves of a surrogate pair.
        var n = TASK_OUTPUT_CAP
        if (Character.isHighSurrogate(merged[n - 1])) n--
        return OutputWindow(merged.substring(0, n), pageStart, -1, m.filter { it.first < n })
    }
}

/** The UTF-8 length in bytes of [s] (a lone surrogate counts as the 3-byte replacement the encoder writes). */
internal fun utf8Length(s: CharSequence): Long {
    var n = 0L
    var i = 0
    while (i < s.length) {
        val c = s[i]
        n += when {
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
            else -> 3
        }
        i++
    }
    return n
}
