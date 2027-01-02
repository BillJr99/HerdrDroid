package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ThinkItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.UserItem

/*
 * 2.2.15 (the user, 2026-12-04: "for the background shells and subagents list show the command of each shell and let
 * me click on them to see a terminal output view of them and same for subagents let me click and see their
 * transcript when possible"). The rules behind the Work screen's shell and subagent rows, kept apart from the
 * Compose code so they can be tested: which command a row shows, which file its output view may read, how a
 * finished task's end is described, when a subagent's transcript can be shown, and the secret masking applied
 * to output and transcript text on the phone (the computer masks the same patterns first, in transcript.py).
 */

/**
 * Secret-looking tokens. Kept in step with SECRET_TEXT in transcript.py. A quoted value's closing quote is optional,
 * so a value cut at the line end (password="hunter2 with no closing quote) is masked too; still one linear scan.
 * Follow-up (review r2, codex final review): a PEM private key's body is masked whole, BEGIN line to END line (or to
 * the end of the text); pass=, pwd= and DB_PASS= style keys count; a value runs to the next space or quote, so , ; and
 * & inside it no longer end it (unless another key= follows them, as in a URL query); and an all-digit value is masked too (DB_PASSWORD=123456), except under a key that
 * names a count or a limit (input_tokens=1234, max_tokens: 4096), which is ordinary output.
 */
private const val SECRET_KEY_WORDS =
    """token|secret|passw(?:or)?d|passphrase|pass|pwd|api[_-]?key|apikey|credential|private[_-]?key|cookie|session[_-]?key|(?<![a-z])pin(?![a-z])"""
private val STRONG_KEY = Regex("""(?i)token|secret|passw(?:or)?d|passphrase|pass[_-]?code|pass[_-]?key|api[_-]?key|apikey|credential|private[_-]?key|cookie|session[_-]?key|(?<![a-z])pin(?![a-z])""")
/** A value that is only a shell variable is a name, not a secret. */
private val SHELL_NAME = Regex("""^\$\{?[A-Za-z_][A-Za-z0-9_]*\}?$""")
private fun shellName(value: String): Boolean = SHELL_NAME.matches(value.trim('"', '\''))
/** A key word ending in pass or pwd (DB_PASS, PGPASS, MYSQL_PWD) names a password; these words do not. */
private val NOT_A_PASS = setOf("bypass", "compass", "surpass", "overpass", "underpass", "trespass", "encompass", "multipass",
    "onepass", "firstpass", "secondpass")
private val COUNT_KEY = setOf("tokens", "count", "limit", "len", "length", "size", "max", "min", "total", "timeout", "ttl",
    "expiry", "expires", "used", "remaining", "budget", "num")
private val KEY_PARTS = Regex("""[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\d+""")
private val NUMBER_VALUE = Regex("""\d[\d,._]*""")
private val PEM_BLOCK =
    Regex("""(-----BEGIN [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----)([\s\S]*?)(-----END [A-Z0-9 ]{0,40}PRIVATE KEY(?: BLOCK)?-----|\z)""")
// The unquoted value uses possessive quantifiers: java.util.regex recurses per repetition of an alternation group and
// overflowed the stack on a value of about 5000 characters (review 2). Same matches as the Python pattern.
// A backslash-escaped quote inside a quoted value no longer ends it (codex final review round 2, P1 2); the quoted forms
// repeat possessively, which java.util.regex runs as a loop, not by recursion.
private val KEY_VALUE =
    Regex("""(?i)(?<![\w.-])([\w.-]{0,80}?(?:$SECRET_KEY_WORDS)[\w.-]{0,80})(["']?\s*[=:]\s*)(?!\s|•+(?:\s|$))("(?:[^"\\\r\n]|\\[^\r\n])*+"?|'(?:[^'\\\r\n]|\\[^\r\n])*+'?|(?=[^\s"',;&?]|[,;&?](?![\w.-]{1,40}=))[^\s"',;&?]*+(?:[,;&?](?![\w.-]{1,40}=)[^\s"',;&?]*+)*+)""")

/** [key] split into lower-case words: DB_PASS -> db, pass; dbPassword -> db, password; maxTokens -> max, tokens. */
internal fun keyParts(key: String): List<String> = KEY_PARTS.findAll(key).map { it.value.lowercase() }.toList()

/** (the value without quotes and trailing punctuation, that trailing punctuation). */
private fun valueParts(value: String): Pair<String, String> {
    var bare = value.trim('"', '\'')
    var tail = ""
    if (value.length > 1 && value[0] != '"' && value[0] != '\'' && value.last() in ",;.)]}") {
        tail = value.last().toString() // punctuation after the value, as in {"password": 1234, ...}
        bare = bare.dropLast(1)
    }
    return bare to tail
}

/** Whether one KEY_VALUE match is a secret (its value is masked) or ordinary output. */
private fun keyValueSecret(m: MatchResult): Boolean {
    val key = m.groupValues[1]
    val sep = m.groupValues[2]
    val value = m.groupValues[3]
    val parts = keyParts(key)
    val bare = valueParts(value).first
    if (shellName(value)) return false // PASS=$PASS is a name, not a secret.
    if (!STRONG_KEY.containsMatchIn(key)) {
        val weak = parts.filter { (it.endsWith("pass") || it.endsWith("pwd")) && it !in NOT_A_PASS }
        if (weak.isEmpty()) return false // bypass=1, compass: north
        // A test summary's "PASS: 12" or "pass: 3"; "pass: hunter2" is still a secret.
        if (':' in sep && parts.size == 1 && (key.uppercase() == key || NUMBER_VALUE.matches(bare))) return false
        // PWD=/srv/app or OLDPWD=/tmp, the working folder; MYSQL_PWD=/x is a password.
        if (parts.joinToString("") in setOf("pwd", "oldpwd") && value.take(1) in setOf("/", "~")) return false
    }
    if (NUMBER_VALUE.matches(bare) && parts.any { it in COUNT_KEY }) return false // input_tokens=1234
    return true
}

/**
 * [text] with the values of its secret key=value pairs masked. Kept in step with key_value_matches in transcript.py.
 * An unquoted value runs over , ; & and ? but stops before one that starts another key= pair, so a pair that is not a
 * secret never hides the next one (review: bypass=1&token=x, PWD=/srv;PASSWORD=x). A secret's value then runs on to the
 * next space or quote (a password that itself holds "&w=x" is masked whole), except in a URL query (the key right after
 * ? or &), where &name= starts the next parameter and an & inside a value would be written %26. Linear: a value is
 * extended only for a secret, and the scan goes on after it.
 */
private fun keyValueSub(text: String): String {
    var out: StringBuilder? = null
    var last = 0
    var pos = 0
    while (pos <= text.length) {
        val m = KEY_VALUE.find(text, pos) ?: break
        var end = m.range.last + 1
        if (keyValueSecret(m)) {
            val value = m.groupValues[3]
            val before = if (m.range.first > 0) text[m.range.first - 1] else ' '
            if (value[0] != '"' && value[0] != '\'' && before != '?' && before != '&') {
                while (end < text.length && !text[end].isWhitespace() && text[end] != '"' && text[end] != '\'') end++
            }
            val sb = out ?: StringBuilder(text.length).also { out = it }
            val valueStart = m.groups[3]!!.range.first
            sb.append(text, last, valueStart).append("•••").append(valueParts(text.substring(valueStart, end)).second)
            last = end
        }
        pos = end
    }
    return out?.append(text, last, text.length)?.toString() ?: text
}

private val SECRET_TEXT: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    PEM_BLOCK to { m: MatchResult -> m.groupValues[1] + (if (m.groupValues[2].isNotEmpty()) "\n•••\n" else "") + m.groupValues[3] },
    Regex("""\b(sk-(?:ant-|proj-)?[A-Za-z0-9_-]{8,})""") to { _: MatchResult -> "sk-•••" },
    Regex("""\b(gh[pousr]_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{20,})""") to { _: MatchResult -> "gh•••" },
    Regex("""\b(xox[abposr]-[A-Za-z0-9-]{8,})""") to { _: MatchResult -> "xox•••" },
    Regex("""\b((?:AKIA|ASIA)[0-9A-Z]{16})\b""") to { _: MatchResult -> "AKIA•••" },
    Regex("""(?i)\b(bearer\s+)[A-Za-z0-9._~+/=-]{8,}""") to { m: MatchResult -> m.groupValues[1] + "•••" },
    // Other Authorization schemes (Basic, Token, Digest ...), or a bare long credential after the header name.
    Regex("""(?i)\b((?:proxy-)?authorization["']?\s*[:=]\s*["']?(?:basic|token|digest|negotiate|ntlm|apikey|key)\s+)(?![•\s])[^\s"']+""") to
        { m: MatchResult -> m.groupValues[1] + "•••" },
    Regex("""(?i)\b((?:proxy-)?authorization["']?\s*[:=]\s*["']?)(?!•)[A-Za-z0-9._~+/=-]{16,}""") to { m: MatchResult -> m.groupValues[1] + "•••" },
    // A Cookie or Set-Cookie header with name=value pairs: the whole value, to the line end (quoted values too).
    Regex("""(?i)\b((?:set-)?cookie["']?\s*:\s*)(?![•\s])[^\s=;"'\r\n]+=[^\r\n]*""") to { m: MatchResult -> m.groupValues[1] + "•••" },
    // A value that starts with ••• but goes on in the same shell word (•••secret'') is a part-masked leak and is masked whole;
    // a value that is only ••• is already masked (final review round 3).
    // sshpass -p VALUE / -pVALUE, and the MySQL client family's -pVALUE (its bare -p asks for the password instead).
    // The flag group is bounded and possessive: an open group loop recursed in java.util.regex (stack overflow).
    Regex("""(?i:\bsshpass)((?:\s+-[a-oq-zA-Z]\S*+(?:\s+[^\s-]\S*+)?+){0,8}+\s+-p\s*)(?!\s|•+(?:\s|$))("(?:[^"\\\r\n]|\\[^\r\n])*+"?|'(?:[^'\\\r\n]|\\[^\r\n])*+'?|[^\s"']+)""") to
        { m: MatchResult -> m.value.substring(0, m.groups[2]!!.range.first - m.range.first) + "•••" },
    // Named tools only, ended by (?![\w.-]) (mariadb[\w-]* was quadratic, review 3 B1); quoted arguments before -p may
    // hold ; or |; gcc's -pthread is not a password.
    Regex("""(?i:\b(?:mysql|mysqladmin|mysqldump|mysqlimport|mysqlcheck|mysqlshow|mysqlpump|mariadb|mariadb-admin|mariadb-dump|mariadb-import|mariadb-check|mariadb-show))(?![\w.-])((?:'[^'\r\n]*'|"[^"\r\n]*"|[^\r\n|;&'"]){0,200}?\s-p)(?!\s|•+(?:\s|$)|thread\b)("(?:[^"\\\r\n]|\\[^\r\n])*+"?|'(?:[^'\\\r\n]|\\[^\r\n])*+'?|[^\s"']+)""") to
        { m: MatchResult -> m.value.substring(0, m.groups[2]!!.range.first - m.range.first) + "•••" },
    KEY_VALUE to { _: MatchResult -> "" }, // keyValueSub, see redactSecrets
    // 2.2.33: the one-time code in an approval queue's answer line.
    Regex("""(\sanswer\s+)[0-9]{3}\s?[0-9]{3}\b""") to { m: MatchResult -> m.groupValues[1] + "•••" },
    Regex("""://[^/\s:@]+:[^/\s@]+@""") to { _: MatchResult -> "://•••@" },
    // 2.3.24: a one-time code after a word that names it (otp, totp, code, pin, passcode, 2fa, check, verify).
    Regex("""(?i)\b(?:otp|totp|passcode|2fa|code|pin|check|verify)\b[\s:=]{0,4}(?:(?:--?)[\w.-]+[\s:=]{0,4})?(\d{6,8}|\d{3}[ -]\d{3})\b""") to
        { m: MatchResult -> m.value.substring(0, m.groups[1]!!.range.first - m.range.first) + "•••" },
    // 2.3.24: a secret piped in (echo/printf into --password-stdin, sudo -S or --with-token).
    Regex("""(?i)\b(echo|printf)\s+([^\n|]*?)(?=\s*\|[^\n|]*(?:--password-stdin|sudo\s+-S|--with-token))""") to
        { m: MatchResult -> if (shellName(m.groupValues[2])) m.value else m.groupValues[1] + " •••" },
    // 2.3.24: curl/wget/http(s) -u name:VALUE and --user name:VALUE, in the same pipeline part.
    Regex("""(?i)\b(?:curl|wget|https?)\b[^\n|;]*?\s(?:-[A-Za-z]*[uU]\s*|--(?:proxy-)?user[\s=]+)["']?[^\s"':]+:(?!\$)([^\s"']+)""") to
        { m: MatchResult -> m.value.substring(0, m.groups[1]!!.range.first - m.range.first) + "•••" },
    // 2.3.24: -storepass/-keypass VALUE.
    Regex("""(?i)(-[a-z]*storepass|-[a-z]*keypass)([= ])([^\s]+)""") to
        { m: MatchResult -> if (shellName(m.groupValues[3])) m.value else m.groupValues[1] + m.groupValues[2] + "•••" },
    // 2.3.24: -passin/-passout pass:VALUE.
    Regex("""(?i)(-[a-z]*pass(?:in|out))([= ])(pass:)?([^\s]+)""") to
        { m: MatchResult -> if (shellName(m.groupValues[4])) m.value else m.groupValues[1] + m.groupValues[2] + (m.groups[3]?.value ?: "") + "•••" },
    // 2.3.24: aws_secret_access_key VALUE.
    Regex("""(?i)(\baws_secret_access_key)([= ])([^\s]+)""") to
        { m: MatchResult -> if (shellName(m.groupValues[3])) m.value else m.groupValues[1] + m.groupValues[2] + "•••" },
    // 2.3.24: redis-cli -a VALUE.
    Regex("""(?i)(\bredis-cli\b[^\n]*?-a)([= ])([^\s]+)""") to
        { m: MatchResult -> if (shellName(m.groupValues[3])) m.value else m.groupValues[1] + m.groupValues[2] + "•••" },
    // 2.3.24: zip -P VALUE.
    Regex("""(?i)(\bzip\b[^\n]*?-P)([= ])([^\s]+)""") to
        { m: MatchResult -> if (shellName(m.groupValues[3])) m.value else m.groupValues[1] + m.groupValues[2] + "•••" },
)

/** [text] with secret-looking tokens (PEM private keys, sk-, ghp_, xox, AKIA, Bearer, key=value with a secret-ish key) masked. */
fun redactSecrets(text: String): String {
    if (text.isEmpty()) return text
    var out = text
    for ((rx, rep) in SECRET_TEXT) out = if (rx === KEY_VALUE) keyValueSub(out) else rx.replace(out, rep)
    return out
}

/** A flag naming a secret, as SECRET_ARG in transcript.py (mask_args, mask_shell). */
private val SHELL_SECRET_ARG =
    Regex("""(?i)(token|secret|passw(or)?d|passwd|passphrase|(?<![a-z])pass(?![a-z])|(?<![a-z])pwd(?![a-z])|api[_-]?key|apikey|(?<![a-z])auth(?:orization|token|-token)?(?![a-z])|bearer|credential|private[_-]?key|cookie|session[_-]?key|(?<![a-z])pin(?![a-z]))""")
/** A --flag and the whole shell word after it (a quoted part, an escaped quote and an adjacent tail included). */
private val FLAG_AND_VALUE =
    Regex("""(?<!\S)(-{1,2}[\w.-]+)(\s+|=)(?![-•\s])((?:"(?:[^"\\\r\n]|\\[^\r\n])*+"?|'[^'\r\n]*+'?|[^\s"']++)++)""")

/**
 * A command line, or a task title made from one, masked on the phone at least as strongly as transcript.py's
 * mask_shell (final review round 2): the whole shell word after --token, --password, --auth ... (a quoted value, a
 * value with an escaped quote and a quoted value with a tail joined to it included), then the text patterns of
 * [redactSecrets]. Used for task titles and commands and process command lines, so a title never shows what the
 * command field hides.
 */
fun redactCommandText(text: String): String {
    if (text.isEmpty()) return text
    fun masked(t: String) = redactSecrets(FLAG_AND_VALUE.replace(t) { m ->
        if (SHELL_SECRET_ARG.containsMatchIn(m.groupValues[1])) m.groupValues[1] + m.groupValues[2] + "•••" else m.value
    })
    // As mask_shell: each shell word holding quotes is read as the shell would join it (TOKEN='a b'c, -p'hun'ter2,
    // "hunter's2"), so the text patterns never stop inside it; that form is shown whenever it masks anything.
    val joined = masked(joinShellWords(text))
    return if ('•' in joined) joined else masked(text)
}

private val SHELL_WORD_TEXT = Regex("""(?:"(?:[^"\\\r\n]|\\[^\r\n])*+"?|'[^'\r\n]*+'?|[^\s"']++)++""")
private val SHELL_WORD_PIECE = Regex(""""(?:[^"\\\r\n]|\\[^\r\n])*+"?|'[^'\r\n]*+'?|[^\s"']++""")
private val WORD_HEAD = Regex("""^(?:-p|-{1,2}[\w.-]+=|[A-Za-z_][\w.-]*=)""")

/** [text] with every shell word that holds a quote joined as the shell would, then quoted whole when it must be. */
private fun joinShellWords(text: String): String = SHELL_WORD_TEXT.replace(text) { m ->
    val w = m.value
    if ('"' !in w && '\'' !in w) return@replace w
    val head = WORD_HEAD.find(w)?.value.orEmpty()
    val value = SHELL_WORD_PIECE.findAll(w.substring(head.length)).joinToString("") { p ->
        when (p.value[0]) {
            '"' -> p.value.drop(1).removeSuffix("\"").replace(Regex("""\\(.)"""), "$1")
            '\'' -> p.value.drop(1).removeSuffix("'")
            else -> p.value
        }
    }
    if (value.none { it.isWhitespace() || it == '"' || it == '\'' } && head.isNotEmpty()) head + value
    else { val q = if ('\'' !in value) '\'' else '"'; head + q + value.replace(q.toString(), "") + q }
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
