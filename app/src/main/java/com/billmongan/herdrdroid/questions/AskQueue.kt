package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.shq
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.WriteCommand
import kotlinx.coroutines.withContext
import org.json.JSONObject

/*
 * 2.2.33: the approval queue of a server. An agent whose command needs an approval files a request there and goes on
 * with other work; nothing waits on a prompt. The app reads the list, and sends a decision for exactly the request it
 * showed: every decision carries the digest of the whole request, and the server refuses it when that has changed.
 */

/** Whether what a request does can be undone, as the server says. */
internal enum class Undo { YES, NO, UNKNOWN }

/** One open request, as the server listed it. [command] is masked there; [cut]: it is not all of it. */
internal data class AskItem(
    val id: String, val digest: String, val created: Long, val expires: Long,
    val pane: String, val tab: String, val agent: String, val host: String, val cwd: String,
    val command: String, val cut: Boolean, val summary: String, val reason: String, val undo: Undo,
    /** A part of [command] is hidden, so nobody can judge it from here: never approved in the app. */
    val masked: Boolean = false,
    val toolId: String? = null,
    val overrideRequired: Boolean = true,
)

/** How a request that is no longer open ended: its [status], and [by] whom it was decided ("app", "telegram", "shell"). */
internal data class AskDecided(val status: String, val by: String) {
    val approved: Boolean get() = status != "denied"
}

/** A read of the queue: its open requests, how the others ended, and the server's clock (seconds). */
internal data class AskList(val now: Long, val items: List<AskItem>, val decided: Map<String, AskDecided> = emptyMap(),
    val batchCode: Boolean = false, val expired: Set<String> = emptySet(), val toolId: String? = null)

private val ASK_ID = Regex("""[A-Za-z0-9][A-Za-z0-9._-]{0,63}""")
private val ASK_DIGEST = Regex("""[0-9a-fA-F]{16,128}""")

private fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

/** An open request, or null for one that is decided or that the app can't decide safely. */
private fun askItem(o: JSONObject): AskItem? {
    if (o.text("status") != "open") return null
    val id = o.text("id").takeIf(ASK_ID::matches) ?: return null
    val digest = o.text("digest").takeIf(ASK_DIGEST::matches) ?: return null
    // Without a clear false the command counts as shortened, so it has to be opened in full first.
    val cut = o.opt("cut") != false
    return AskItem(
        id, digest, o.optLong("created"), o.optLong("expires"), o.text("pane"), o.text("tab"), o.text("agent"),
        o.text("host"), o.text("cwd"), o.text("command"), cut, o.text("summary").trim(), o.text("reason").trim(),
        when (o.text("undo")) { "yes" -> Undo.YES; "no" -> Undo.NO; else -> Undo.UNKNOWN },
        masked = o.has("masked") && o.opt("masked") != false,
        overrideRequired = o.opt("override") != false,
    )
}

/** The queue's list, or null for anything that is not one. */
internal fun parseAskList(json: String): AskList? = runCatching {
    val o = JSONObject(json.trim())
    val items = o.getJSONArray("items")
    val all = (0 until items.length()).mapNotNull(items::optJSONObject)
    val tool = (o.opt("tool_id") as? String)?.takeIf {
        o.opt("answer_signed") == 1 && o.opt("batch_code") == true && it.matches(Regex("[0-9a-f]{32}"))
    }
    if (o.optInt("v") != 1) null else AskList(o.getLong("now"), all.mapNotNull { askItem(it)?.copy(toolId = tool) }.distinctBy { it.id },
        toolId = tool,
        decided = all.filter { it.text("status") !in setOf("", "open", "expired") }.associate { it.text("id") to AskDecided(it.text("status"), it.text("decided_by")) },
        batchCode = o.opt("batch_code") == true,
        expired = all.filter { it.text("status") == "expired" }.map { it.text("id") }.toSet())
}.getOrNull()

/** One request with its whole command, or null when the answer is not that. */
internal fun parseAskWhole(json: String): AskItem? = runCatching {
    val o = JSONObject(json.trim())
    if (o.optInt("v") != 1) null else askItem(o.getJSONObject("item"))
}.getOrNull()

/** What the shell answers when the server has no queue tool. */
internal const val NO_ASK_QUEUE = 127

/** What the two tools are called on a server where the user named none. */
internal const val QUEUE_TOOL = "user-ask-queue"
internal const val CODE_TOOL = "user-totp"

/**
 * The words of a `for` in sh that find a tool, in fixed folders and not through a PATH: [default], then the same without
 * "user-", then a program in the user's own folders whose name ends that way.
 */
internal fun askToolFinder(default: String): String {
    // The Approvals plugin looks in the same folders in the same order.
    fun at(n: String) = TOOL_FOLDERS.joinToString(" ") { "$it/$n" }
    val short = default.removePrefix("user-")
    return at(default) + " " + at(short) + """ "${'$'}HOME"/.local/bin/*-$short "${'$'}HOME"/bin/*-$short"""
}

/** The plugin's own code tool, by its full path: it works without its link in ~/.local/bin (2.3.5). */
internal const val PLUGIN_CODE_TOOL = "\"${'$'}HOME\"/.local/share/herdrdroid/plugins/approval-code/$CODE_TOOL"

private val TOOL_FOLDERS = listOf("\"${'$'}HOME\"/.local/bin", "\"${'$'}HOME\"/bin", "/usr/local/bin", "/opt/homebrew/bin", "/usr/bin", "/bin")

/** Runs [run], in which "$q" is the program, in sh, whatever the login shell is; [NO_ASK_QUEUE] when there is none. */
internal fun toolScript(finder: String, run: String, label: String, vararg args: String): String = "sh -c " + shq(
    """for q in $finder; do if [ -x "${'$'}q" ]; then $run; fi; done; exit $NO_ASK_QUEUE""",
) + " $label " + args.joinToString(" ", transform = ::shq)

internal fun askQueueCommand(vararg args: String): String = askQueueScript("""exec "${'$'}q" "${'$'}@"""", *args)

private fun askQueueScript(run: String, vararg args: String): String = toolScript(askToolFinder(QUEUE_TOOL), run, "ask-queue", *args)

/** Whether [text] names one of the tools. */
internal fun namesTool(text: String): Boolean = TOOL_WORD.containsMatchIn(text)
private val TOOL_WORD = Regex("""(?<![\w])(?:[\w.]+-)*(?:ask-queue|totp)(?![\w-])""")

private suspend fun Herdr.askQueue(connection: Any, vararg args: String): ExecResult {
    val command = askQueueCommand(*args)
    return commands?.immediate(command, ASK_SECONDS, connection) ?: ssh.execNow(command, ASK_SECONDS, connection)
}

private const val ASK_SECONDS = 15L

internal suspend fun Herdr.askQueueList(connection: Any): ExecResult = askQueue(connection, "list", "--json")

internal suspend fun Herdr.askQueueShow(connection: Any, item: AskItem): ExecResult =
    askQueue(connection, "show", item.id, "--digest", item.digest, "--json")

internal suspend fun Herdr.askQueueDecide(connection: Any, item: AskItem, approve: Boolean): ExecResult =
    withContext(WriteCommand.MARK) { askQueue(connection, "decide", item.id, if (approve) "approve" else "deny", "--digest", item.digest, "--via", "app") }

/** Answers [picks] in one go with a [code] from the user's authenticator, which goes over standard input and into no command line. */
internal suspend fun Herdr.askQueueAnswer(connection: Any, picks: List<Pair<AskItem, Boolean>>, code: String): ExecResult {
    fun part(word: String, yes: Boolean) = picks.filter { it.second == yes }.map { "${it.first.id}:${it.first.digest}" }.let { if (it.isEmpty()) it else listOf(word) + it }
    val command = askQueueCommand("answer", "-", *(part("yes", true) + part("no", false)).toTypedArray())
    val typed = ByteArray(code.length + 1) { i -> code.getOrElse(i) { '\n' }.code.toByte() }
    return try {
        withContext(WriteCommand.MARK) { commands?.input(command, typed, connection) ?: ssh.execInputNow(command, typed, ASK_SECONDS, connection) }
    } finally {
        typed.fill(0)
    }
}

/**
 * How [id] ended in what the tool printed to an answer, as the exit code that one decision would have had; null when it
 * says nothing of it.
 */
internal fun answeredExit(r: ExecResult, id: String, approve: Boolean): Int? {
    val expected = if (approve) "approved" else "denied"
    val opposite = if (approve) "denied" else "approved"
    if (r.out.lineSequence().any { it.startsWith("$id $opposite: ") }) return 1
    if (r.out.lineSequence().any { it.startsWith("$id $expected: ") }) return 0
    val why = r.err.lineSequence().firstOrNull { it.startsWith("NOT answered: $id ") } ?: return null
    return when { "already decided" in why -> 4; "masked" in why -> 6; "changed" in why -> 3; else -> 1 }
}

private val LIST_COMMAND = Regex("""(?:[\w./~-]*[-/])?ask-queue(?:[ \t]+list)?""")
/** A line, or a piece in backticks, that names the list or an answer to it: "! ask-queue", also after a shell's own prompt mark. */
private val LIST_LINE = Regex("""(?:^|[!$#>\u276f%`])[ \t]*${LIST_COMMAND.pattern}[ \t]*(?:$|`|(?:show|answer)[ \t])""", RegexOption.MULTILINE)

/** Whether [command] (without its "!") only prints an approval queue's list. */
internal fun isQueueList(command: String): Boolean = LIST_COMMAND.matches(command.trim())
/** The same for any single command of the queue's tool, such as an answer line with a blank for the code. */
internal fun isQueueCommand(command: String): Boolean = QUEUE_COMMAND.matches(command.trim())
private val QUEUE_COMMAND = Regex("""${LIST_COMMAND.pattern}(?:[ \t]+(?:show|answer)[ \t][^\n;|&<>`$]*)?""")
/** Whether [text], from any pane, names the list. It only chooses what is shown: a card is never built from it. */
internal fun namesQueueList(text: String): Boolean = LIST_LINE.containsMatchIn(text)
internal fun AskItem.namedIn(text: String): Boolean = Regex("""(?<![\w-])${Regex.escape(id)}(?![\w-])""").containsMatchIn(text)

/** The tool's own line on [id] in an answer that it took, such as "Approved: Q-1a2b, helper. Deletes a local tag." */
internal fun answeredText(r: ExecResult, id: String): String? = r.out.lineSequence().firstNotNullOfOrNull { l ->
    listOf("approved", "denied").firstOrNull { l.startsWith("$id $it: ") }?.let { it.replaceFirstChar(Char::uppercase) + ": " + inertLine(l.removePrefix("$id $it: ")).take(300) }
}

/** What [askTerminalCommand] ends with when neither yes nor no was typed. */
internal const val ASK_NO_ANSWER = 90

/** The tool's own yes/no prompt line in the approval terminal. */
internal const val ASK_TERMINAL_PROMPT = "Type yes to approve it, or no to deny it, and send:"

/**
 * 2.3.9: true only once the whole request has been shown and [ASK_TERMINAL_PROMPT] stands as the
 * last line (non-blank request text above it, no trailing newline or following output).
 */
internal fun askTerminalPromptReady(text: String): Boolean {
    val nl = text.lastIndexOf('\n')
    if (nl <= 0) return false
    if (text.substring(nl + 1).trimEnd(' ', '\t') != ASK_TERMINAL_PROMPT) return false
    return text.substring(0, nl).isNotBlank()
}

internal const val AUTH_PROMPT = "Code from your authenticator:"

// Match a single ordered footer. The three instructions must name the same tool and decision pair.
// The two-space indents are literal. Command lines have at least four leading spaces.
private val TERMINAL_FOOTER = Regex(
    """\n  yes: ((?:[\w.-]+-)?${QUEUE_TOOL.removePrefix("user-")}) decide (${ASK_ID.pattern}) approve --digest (${ASK_DIGEST.pattern})""" +
        """\n  no:  \1 decide \2 deny --digest \3""" +
        """\n  A secret is masked in it: yes only in a terminal \(an ssh login outside herdr and tmux\), no from anywhere\.""" +
        """(?:\n\nTo answer, with the code from your authenticator:""" +
        """\n  \1 answer CODE yes \d+""" +
        """\nIn a chat put ! in front, and send it when the agent is idle, because a code is good for about a minute\.)?\z"""
)

internal fun terminalRequest(text: String): String {
    val split = text.lastIndexOf("\n$ASK_TERMINAL_PROMPT")
    if (split < 0) return text
    val request = text.substring(0, split).trimEnd('\n').replace(TERMINAL_FOOTER, "")
    val rest = text.substring(split + 1 + ASK_TERMINAL_PROMPT.length).trim()
    return if (rest.isEmpty() || rest == "yes" || rest == "no" || rest.endsWith(AUTH_PROMPT)) request
    else "$request\n$rest"
}

/**
 * For a request the tool takes only in a terminal: it prints the request there and waits for a typed yes or no. The app
 * never types the answer by itself. A request that changed since [item] was drawn is not shown and not decided.
 */
internal fun askTerminalCommand(item: AskItem): String = askQueueScript(
    """"${'$'}q" show "${'$'}1" --digest "${'$'}2" || exit; printf "\n$ASK_TERMINAL_PROMPT "; IFS= read -r a || exit $ASK_NO_ANSWER; """ +
        """case "${'$'}a" in [Yy]es) w=approve;; [Nn]o) w=deny;; *) echo "Nothing was decided."; exit $ASK_NO_ANSWER;; esac; exec "${'$'}q" decide "${'$'}1" "${'$'}w" --digest "${'$'}2"""",
    item.id, item.digest,
)

internal suspend fun Herdr.askQueueTerminal(connection: Any, item: AskItem, typed: kotlinx.coroutines.channels.ReceiveChannel<String>, onText: (String) -> Unit): Int {
    val command = askTerminalCommand(item)
    return commands?.terminal(command, connection, typed, onText) ?: ssh.execTerminal(command, connection, typed, onText = onText)
}

/** [text] as plain characters: each one that does not show, or that turns the text around, is written out as its number. */
internal fun inert(text: String): String = buildString {
    var i = 0
    while (i < text.length) {
        val c = text.codePointAt(i)
        val s = String(Character.toChars(c))
        i += s.length
        if (c in 0x20..0x7e || c == 0x0a || c == 0x09 || !BangCommands.hidden(s)) append(s) else append("\u2039U+%04X\u203A".format(c))
    }
}

/** [inert], on one line. */
internal fun inertLine(text: String): String = inert(text).replace(Regex("""\s+"""), " ").trim()

internal const val MASK = "[masked]"
/** Without spaces and without the lines of a box drawn around it. */
private fun String.packed() = filterNot { it.isWhitespace() || it in '\u2500'..'\u257f' }

/**
 * Whether this request's command stands on rows of its own in [screen], the rows of a card without a command block. A
 * sentence that quotes the command, or a longer command, is another question. A short one proves nothing.
 */
internal fun AskItem.commandIn(screen: String): Boolean {
    val mine = command.packed()
    if (cut || MASK in mine || mine.length < 8) return false
    val rows = screen.lines().map { it.packed().removePrefix("Command:") }
    return rows.indices.any { from ->
        var at = 0
        var next = from
        while (next < rows.size && rows[next].isNotEmpty() && at < mine.length && mine.startsWith(rows[next], at)) at += rows[next++].length
        // Another row right under it can be the rest of a longer command, unless it asks.
        at == mine.length && rows.getOrNull(next).orEmpty().let { it.isEmpty() || it.endsWith("?") }
    }
}

/**
 * Whether [card], a command an approval card shows, is the one of this request. The screen wraps lines, so spaces do
 * not count; a masked part stands for any text; a shortened command is the beginning of the card's.
 */
internal fun AskItem.sameCommand(card: String): Boolean {
    val mine = command.packed()
    val theirs = card.packed()
    if (mine.replace(MASK, "").isEmpty() || theirs.isEmpty()) return false
    if (MASK !in mine) return if (cut) theirs.startsWith(mine) else theirs == mine
    val parts = mine.split(MASK)
    if (!theirs.startsWith(parts.first())) return false
    var at = parts.first().length
    for (part in parts.drop(1).dropLast(1)) {
        val next = theirs.indexOf(part, at)
        if (next < 0) return false
        at = next + part.length
    }
    val last = parts.last()
    return if (cut) theirs.indexOf(last, at) >= 0 else theirs.length - last.length >= at && theirs.endsWith(last)
}
