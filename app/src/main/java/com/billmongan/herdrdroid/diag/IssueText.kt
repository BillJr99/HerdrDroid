package com.billmongan.herdrdroid.diag

import com.billmongan.herdrdroid.herdr.INSTALLED_AGENT_NAMES
import com.billmongan.herdrdroid.herdr.RelaySecretScan
import java.net.URLEncoder
import org.json.JSONObject

/*
 * 2.3.2: what a report looks like as a public GitHub issue. Everything here is pure: the text is cleaned, shown, and
 * sent as it was shown.
 */

internal const val ISSUE_REPO = "BillJr99/HerdrDroid"
internal const val ISSUES_URL = "https://github.com/$ISSUE_REPO/issues"

/** GitHub takes 65,536 characters; the rest is left for the fence and the note that says it was cut. */
internal const val MAX_ISSUE_BODY = 60_000
internal const val MAX_ISSUE_TITLE = 256
private const val MAX_ISSUE_LINK = 7_000

/** What only this phone knows is private: the servers it has, the names the user gave things, and what was typed. */
internal data class Known(
    /** The names servers go by, whole ("user@host" among them). */
    val labels: List<String> = emptyList(),
    /** Server names, hosts and logins. These go even inside a word. */
    val servers: List<String> = emptyList(),
    /** Tab, pane, session and folder names. */
    val names: List<String> = emptyList(),
    /** Messages, commands and questions of the chats. */
    val messages: List<String> = emptyList(),
)

internal data class Cleaned(val text: String, val taken: Int)

private const val MARK = 0xE000
private val CONTROLS = Regex("""(?![\n\t])\p{Cc}|\p{Cf}|[\uE000-\uF8FF]""")
private val PLACEHOLDER = """\[(?:server|path|name|email|address|link|phone|secret|code|message|login|host|(?:[a-z-]+ )*redacted)\]"""
private val KEPT = listOf(
    Regex("""~/\[path\]|$PLACEHOLDER"""),
    Regex("""https://github\.com/BillJr99/HerdrDroid(?:/(?:issues|pull|releases)(?:/[\w.-]+)*)?(?:#[\w-]+)?(?![^\s)\]}>,.;:!'"`])"""),
    // A crash report's class names and frames, which read like host and file names.
    Regex("""(?<![\w.])(?:java|javax|kotlin|kotlinx|android|androidx|dalvik|libcore|sun|okhttp3|okio|com\.android|com\.billmongan\.herdrdroid|com\.hierynomus|net\.schmizz|org\.bouncycastle|org\.json)(?:\.[a-z][\w$]*)*\.[A-Z][\w$]*(?:\.[\w$<>-]*\w>?)*(?:\((?:[\w$-]+\.(?:kt|java)(?::\d+)?|Native Method|Unknown Source(?::\d+)?)\))?"""),
)
private val PLACEHOLDERS = Regex(PLACEHOLDER)

/** A whole frame line, of any library. Only in a crash report, which the app writes itself. */
private val FRAME = Regex("""(?m)^\tat [\w$.<>-]+\([^()\n/\\]*\)$""")

private val ASSIGNED = Regex("""(?i)\b([\w-]*(?:password|passwd|passphrase|secret|token|api[_-]?key|apikey|credential)[\w-]*["']?\s*[:=]\s*)("[^"\n]*"|'[^'\n]*'|[^\s\[\uE000-\uF8FF][^\s]*)""")
private val PASSWORD_FLAG = Regex("""(?i)((?:--password|--token|--secret|sshpass\s+-p)[\s=]+)([^\s\[\uE000-\uF8FF][^\s]*)""")
private val CODE = Regex("""(?i)\b((?:code|otp|pin|totp|passcode)\b[ \t]*(?:is\b|[:=])?[ \t]*)(\d{3}[ -]?\d{1,5}|[A-Z0-9]{4}-[A-Z0-9]{4})\b""")
private val BARE_CODE = Regex("""(?<![\w.,:#/-])(?:\d{6}|[A-Z0-9]{4}-[A-Z0-9]{4})(?![\w.,:/-])""")
private val LONG_TOKEN = Regex("""(?<![\w-])[\w-]{20,}(?![\w-])""")
private val URL = Regex("""(?i)\b[a-z][a-z0-9+.-]*://[^\s\uE000-\uF8FF"'<>)\]]+""")
private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
private val HOME = Regex("""(?:[A-Za-z]:)?[/\\](?:home|Users)[/\\]([^/\\\s:'"`()\[\]]+)((?:[/\\][^\s:'"`()\[\]]*)*)|(?<![\w/])/root(?![\w-])((?:/[^\s:'"`()\[\]]*)*)""")
private val TILDE = Regex("""(?<![\w~])~[\w.-]*[/\\][^\s'"`()\[\]]*""")
private val RELATIVE = Regex("""(?<![\w~.+@/\\-])(?:[\w.+@-]+[/\\])+[\w.+@-]*""")
private val NOT_A_PATH = setOf("and/or", "on/off", "yes/no", "y/n", "n/a", "i/o", "input/output", "read/write", "tcp/ip", "he/she", "w/o")
private val IPV6 = Regex("""(?i)(?<![\w:.])(?=(?:[0-9a-f]*:){4}|[0-9a-f:]*::)(?:[0-9a-f]{0,4}:){2,7}(?:[0-9a-f]{1,4}|(?:\d{1,3}\.){3}\d{1,3})?(?:%\w+)?(?![\w:])""")
private val IPV4 = Regex("""(?<![\d.])(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?(?![\d]|\.\d)""")
private val HOST_PORT = Regex("""(?<![\w.-])(?:localhost(?::\d+)?|[A-Za-z][\w-]*(?:\.[\w-]+)*:\d{2,5})(?![\w.:-])""")
private val PHONE = Regex("""(?<![\w.-])(?:\+\d[\d ().-]{6,}\d|(?:\(\d{3}\) ?|\d{3}[ .-])\d{3}[ .-]?\d{4}|\d{3}-\d{4}|0\d{2,4}[ -]\d{3,4}[ -]\d{3,4})(?![\w-])""")

private val COMMON = setOf("shell", "home", "documents", "src", "tmp", "users", "app", "repos", "workspace", "main", "root", "agent", "server")

/** Whether a name is one the app or herdr gave: an agent's, with or without its number. */
private fun agentName(s: String) = INSTALLED_AGENT_NAMES.any { s.equals(it, true) || Regex("""(?i)${Regex.escape(it)}[ -]?(?:tmp)?\d+""").matches(s) }

/**
 * [raw] as it may be posted in public, and how many things came out of it. The same kind of thing gets the same word. It
 * can miss: a name nothing told the app about, or private words in ordinary writing, stay.
 */
internal fun cleanForIssue(raw: String, known: Known, frames: Boolean = false): Cleaned {
    val marks = ArrayList<Pair<String, Boolean>>()
    fun mark(word: String, counts: Boolean = true): String {
        val at = marks.indexOf(word to counts).takeIf { it >= 0 } ?: marks.size.also { marks += word to counts }
        return (MARK + at).toChar().toString()
    }
    var text = CONTROLS.replace(raw.replace("\r\n", "\n"), "")
    if (frames) text = FRAME.replace(text) { mark(it.value, counts = false) }
    for (keep in KEPT) text = keep.replace(text) { mark(it.value, counts = false) }
    fun take(re: Regex, word: String) { text = re.replace(text) { mark(word) } }
    fun takeAll(found: List<String>, word: String, inWords: Boolean) {
        for (s in found.map { it.trim() }.filter { it.length >= 2 }.distinct().sortedByDescending { it.length }) {
            val quoted = Regex.escape(s)
            take(Regex(if (inWords && s.length >= 3) "(?i)$quoted" else """(?i)(?<![\p{L}\p{N}])$quoted(?![\p{L}\p{N}])"""), word)
        }
    }
    val users = HOME.findAll(text).map { it.groupValues[1] }.filter { it.isNotEmpty() }.toList()

    text = Redact.secrets(text)
    text = ASSIGNED.replace(text) { it.groupValues[1] + mark("[secret]") }
    text = PASSWORD_FLAG.replace(text) { it.groupValues[1] + mark("[secret]") }
    text = CODE.replace(text) { it.groupValues[1] + mark("[code]") }
    text = LONG_TOKEN.replace(text) { m -> if (m.value.count(Char::isDigit) >= 2 && m.value.any(Char::isLetter)) mark("[secret]") else m.value }
    takeAll(known.messages.filter { it.trim().length >= 8 }, "[message]", inWords = true)
    take(URL, "[link]")
    takeAll(known.labels.filter { !agentName(it) }, "[server]", inWords = true)
    take(EMAIL, "[email]")
    text = HOME.replace(text) { m ->
        val rest = m.groupValues[2] + m.groupValues[3]
        mark(if (rest.trim('/', '\\').isEmpty()) "~" else "~/[path]")
    }
    take(TILDE, "~/[path]")
    text = RELATIVE.replace(text) { m ->
        val word = m.value.trimEnd('.')
        if (word.lowercase() in NOT_A_PATH || word.none(Char::isLetter)) m.value else mark("[path]") + m.value.substring(word.length)
    }
    takeAll(known.servers, "[server]", inWords = true)
    takeAll(users, "[name]", inWords = false)
    take(IPV6, "[address]")
    take(IPV4, "[address]")
    take(HOST_PORT, "[address]")
    takeAll(known.names.filter { n -> !agentName(n.trim()) && n.trim().lowercase() !in COMMON && n.any(Char::isLetter) }, "[name]", inWords = false)
    take(PHONE, "[phone]")
    take(BARE_CODE, "[code]")
    text = maskScreen(text, emptyList())
    var homes = 0
    // Backwards, so a mark inside what a later one kept comes out too.
    for (i in marks.indices.reversed()) {
        val (word, counts) = marks[i]
        val c = (MARK + i).toChar()
        if (counts && word == "~") homes += text.count { it == c }
        text = text.replace(c.toString(), word)
    }
    // Every word that stands for something, those the report was already masked with when it was noted among them.
    return Cleaned(text, homes + PLACEHOLDERS.findAll(text).count())
}

/** The title as it is posted: one line, cleaned. */
internal fun issueTitle(raw: String, known: Known): Cleaned =
    cleanForIssue(raw.replace(Regex("\\s*\\n\\s*"), " "), known).let { Cleaned(it.text.trim().take(MAX_ISSUE_TITLE), it.taken) }

/**
 * The body of an issue: [shown] rows of the report (by number, the taken-out ones too) between two fences longer than
 * any in them, so nothing in them mentions anyone, links or embeds. [cut] says what did not fit.
 */
internal data class IssueBody(val fence: String, val shown: List<Int>, val cut: String?, val text: String, val included: List<String>)

internal fun issueBody(rows: List<String>, removed: Set<Int>, max: Int = MAX_ISSUE_BODY): IssueBody {
    val shown = ArrayList<Int>()
    val included = ArrayList<String>()
    var length = 0
    var cut: String? = null
    for (i in rows.indices) {
        if (i in removed) { shown += i; continue }
        if (length + rows[i].length + 1 > max) {
            val left = (i until rows.size).count { it !in removed }
            cut = "[Cut here: the report was too long for GitHub. $left ${if (left == 1) "line" else "lines"} left off.]"
            break
        }
        length += rows[i].length + 1
        shown += i
        included += rows[i]
    }
    cut?.let { included += it }
    val longest = included.maxOfOrNull { row -> Regex("`+").findAll(row).maxOfOrNull { it.value.length } ?: 0 } ?: 0
    val fence = "`".repeat(maxOf(3, longest + 1))
    return IssueBody(fence, shown, cut, (listOf(fence) + included + fence).joinToString("\n"), included)
}

/** The first of [lines] that still looks like it holds a secret, or null. Such a text is not posted. */
internal fun secretLine(lines: List<String>): Int? {
    fun holds(s: String) = Redact.holdsSecret(s) || RelaySecretScan.withoutRandom(s) != s
    // Each line alone first, then each with the next, so a key that a screen broke over two rows is seen.
    return lines.indices.firstOrNull { holds(lines[it]) }
        ?: (0 until lines.size - 1).firstOrNull { holds(lines[it].trimEnd() + lines[it + 1].trimStart()) }
}

/** The command that posts: fixed, with the title and body on its input, never on its command line. */
internal const val ISSUE_COMMAND = "PATH=\"\$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:\$PATH\"; " +
    "command -v gh >/dev/null 2>&1 || { echo HERDRDROID_NO_GH; exit 127; }; " +
    "gh api --method POST --hostname github.com repos/$ISSUE_REPO/issues --input - --jq .html_url"

internal fun issueInput(title: String, body: String): ByteArray = JSONObject().put("title", title).put("body", body).toString().toByteArray(Charsets.UTF_8)

internal sealed interface IssueState {
    data object Posting : IssueState
    data class Posted(val url: String) : IssueState
    /** It may or may not be on GitHub. */
    data object Uncertain : IssueState
    /** Nothing was posted, for the reason [why]. */
    data class NotPosted(val why: String) : IssueState
}

private val ISSUE_URL = Regex("""https://github\.com/BillJr99/HerdrDroid/issues/(\d+)""")

internal fun issueNumber(url: String?): String? = url?.let { ISSUE_URL.matchEntire(it)?.groupValues?.get(1) }

/** What the answer of [ISSUE_COMMAND] on [server] means. */
internal fun issueOutcome(exit: Int, out: String, err: String, server: String): IssueState {
    val url = out.trim()
    return when {
        exit == 0 && issueNumber(url) != null -> IssueState.Posted(url)
        exit == 127 && "HERDRDROID_NO_GH" in out -> IssueState.NotPosted("gh is not installed on $server.")
        exit == 4 || "HTTP 401" in err || "gh auth login" in err -> IssueState.NotPosted("gh on $server is not signed in to GitHub.")
        exit == com.billmongan.herdrdroid.herdr.NO_CHANNEL -> IssueState.NotPosted("$server had no free channel, so nothing was sent.")
        else -> Regex("""HTTP (4\d\d)""").find(err)?.let { IssueState.NotPosted("GitHub refused it (${it.value}).") } ?: IssueState.Uncertain
    }
}

/** GitHub's new issue form filled in. The second value is false when the body is too long for a link and must be pasted. */
internal fun issueLink(title: String, body: String): Pair<String, Boolean> {
    fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    val whole = "$ISSUES_URL/new?title=${enc(title)}&body=${enc(body)}"
    return if (whole.length <= MAX_ISSUE_LINK) whole to true else "$ISSUES_URL/new?title=${enc(title)}" to false
}
