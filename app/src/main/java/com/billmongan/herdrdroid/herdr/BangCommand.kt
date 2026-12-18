package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem

/*
 * 2.2.15 (Bill, 2026-12-04: "Update 2.2.15 so that when an agent asks to run a command with ! Herdrdroid catches it
 * and asks for approval via a question card and sends it into chat").
 *
 * Agents often ask you to run a shell command yourself by typing it in their composer with a "!" prefix (Claude
 * Code's shell mode, OpenCode's "Run a command", and the same in Codex, Grok, Antigravity and Muse). This file finds
 * those requests in the agent's newest turn, with no Android in it, so it is tested on its own: a fenced code block
 * whose first non-blank line starts with "! ", and an inline code span starting with "! ". Text inside a quote
 * ("> " lines), the user's own messages and tool output are never read.
 */

/**
 * One request to run a command. [command] is exactly as the agent wrote it, without the leading "! " (a fenced block
 * keeps all its lines). [sendText] is the one composer message that runs it ("! " and the command on one line), or
 * null when it can only be copied: several commands in one block, control characters, or nothing to run.
 */
internal data class BangRequest(val command: String, val sendText: String?, val fenced: Boolean, val explicitBang: Boolean = true) {
    val multiLine: Boolean get() = '\n' in command
}

internal object BangCommands {
    /** The most characters a command card offers to type; a longer one is Copy only. */
    const val MAX_SEND_CHARS = 4_000

    /**
     * The agents whose composer runs a message starting with "!" in the shell: Claude Code, OpenCode (and its
     * variants), Codex, and Grok, Antigravity and Muse (each captured running `sleep 120` in its own shell mode,
     * see [Backgrounder]). Other agents use a new terminal for plain commands.
     */
    fun runsInComposer(agent: String?): Boolean =
        isOpenCode(agent) || agent?.let(::canonicalAgent) in setOf("claude", "codex", "grok", "agy", "muse")

    /** The agent's newest turn: the text it wrote after your last message, or "" when there is none. */
    fun newestTurn(items: List<Item>): String {
        val start = items.indexOfLast { it is UserItem } + 1
        return items.drop(start).filterIsInstance<TextItem>().joinToString("\n\n") { it.text }
    }

    /**
     * 2.2.19: the commands in [text] the agent wrote as "! <command>" (a bare line, a code block or a span) that one
     * composer message can run, each once and as written; "please run" asks and Copy-only blocks are left out.
     */
    fun executable(text: String): List<BangRequest> = find(text, bareLines = true).filter { it.explicitBang && it.sendText != null }

    /** The requests in [items]' newest turn, each command once, in the order written. */
    fun inNewestTurn(items: List<Item>): List<BangRequest> = find(newestTurn(items))

    private val FENCE = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")
    private val QUOTE = Regex("""^ {0,3}>""")
    private val SPAN = Regex("""(?<!`)(`+)(?!`)(.+?)(?<!`)\1(?!`)""")

    private val ASK = Regex("""(?i)^ {0,3}(?:run this(?: command)?|please run(?: this(?: command)?)?|you can run|ask Bill to run|run:)(?::|[ \t]|$)[ \t]*(.*)$""")
    private val SHELL = setOf("", "sh", "shell", "bash", "zsh")
    private val BARE = Regex("""(?:[./~][^ ]+|[a-zA-Z0-9_+-]+)(?:[ \t]+[^\r\n]+)?""")
    private val PROSE = Regex("""(?i)^(?:the|this|these|your|it|a|an|some|that|tests?)\b| (?:to|for example|because|which|when|if|so that) |[.?!]$""")

    /** Preserve the original bytes. Only one safe line can go through an agent's composer. */
    fun plain(command: String, fenced: Boolean = false): BangRequest {
        val text = "! $command".takeIf { sendable(it) && !command.trimStart().startsWith("!") }
        return BangRequest(command, text, fenced, explicitBang = false)
    }

    fun valid(command: String) = command.isNotBlank() && command.length <= MAX_SEND_CHARS &&
        command.none { (it.isISOControl() && it != '\n' && it != '\t') || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

    private fun requested(line: String): BangRequest? {
        val rest = ASK.matchEntire(line)?.groupValues?.get(1) ?: return null
        val span = SPAN.matchEntire(rest.removeSuffix(".").trimEnd())
        val body = span?.groupValues?.get(2) ?: rest.takeIf {
            BARE.matches(it) && !PROSE.containsMatchIn(it) && '`' !in it
        } ?: return null
        return body.takeUnless { it.isBlank() || it.startsWith("!") || placeholder(it) }?.let { plain(it) }
    }

    /** Every "!" request in [text] (Markdown as the agent wrote it), each command once. */
    fun find(text: String, bareLines: Boolean = false): List<BangRequest> {
        val out = mutableListOf<BangRequest>()
        val lines = text.replace("\r\n", "\n").split('\n')
        var awaitingBlock = false
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val followsAsk = awaitingBlock
            if (line.isNotBlank()) awaitingBlock = false
            if (QUOTE.containsMatchIn(line)) {
                // A quote is someone else's words; a fence opened inside it is skipped with it.
                i++
                continue
            }
            val open = FENCE.matchEntire(line)
            if (open != null) {
                val marker = open.groupValues[1]
                val body = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && !isClose(lines[j], marker)) { body += lines[j]; j++ }
                val bang = fromBlock(body)
                if (bang != null) out += bang
                else if (followsAsk && j < lines.size && open.groupValues[2].trim().lowercase() in SHELL) {
                    val command = body.joinToString("\n")
                    if (command.isNotBlank() && !placeholder(command.trim())) out += plain(command, fenced = true)
                }
                i = j + 1
                continue
            }
            // 2.2.19: only for the long-press Execute ([executable]), never a card: a line that starts with "! " is a
            // bang command on its own (only that line; prose has "!" elsewhere).
            val bare = if (bareLines && line.length - line.trimStart(' ').length <= 3) fromBlock(listOf(line)) else null
            if (bare != null) {
                out += bare.copy(fenced = false)
                i++
                continue
            }
            if (ASK.matchEntire(line)?.groupValues?.get(1) == "") awaitingBlock = true
            requested(line)?.let(out::add)
            for (m in SPAN.findAll(line)) fromSpan(m.groupValues[2])?.let(out::add)
            i++
        }
        return out.distinctBy { it.command }
    }

    private fun isClose(line: String, marker: String): Boolean {
        val t = line.trimStart(' ')
        if (line.length - t.length > 3) return false
        val run = t.takeWhile { it == marker[0] }
        return run.length >= marker.length && t.drop(run.length).isBlank()
    }

    /** A block whose first non-blank line is "! ...": all of it, as written, without that "! ". */
    internal fun fromBlock(body: List<String>): BangRequest? {
        val lines = body.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        val first = lines.firstOrNull() ?: return null
        val rest = bangRest(first.trimStart()) ?: return null
        if (rest.isBlank() || placeholder(rest.trim())) return null
        val command = (listOf(rest) + lines.drop(1)).joinToString("\n")
        return BangRequest(command, sendTextFor(command), fenced = true)
    }

    private fun fromSpan(content: String): BangRequest? {
        // CommonMark: one space on each side of a span's content is padding when both are there.
        val c = if (content.length >= 2 && content.startsWith(' ') && content.endsWith(' ') && content.isNotBlank())
            content.substring(1, content.length - 1) else content
        val rest = bangRest(c) ?: return null
        val command = rest.trim()
        if (command.isEmpty() || placeholder(command)) return null
        return BangRequest(command, sendTextFor(command), fenced = false)
    }

    /** Prose about the syntax, not a request: "! <command>", "! your-cmd-here", "! ...". */
    private fun placeholder(command: String): Boolean =
        Regex("""^<[^>]*>$""").matches(command) || command == "..." || command.endsWith(" ...") || command.endsWith("\u2026") ||
            Regex("""(?i)^(your|the|some)[-_ ](cmd|command)(?:[-_ ]here)?$""").matches(command) ||
            Regex("""(?i)^(cmd|command)$""").matches(command)

    /** What follows "! " at the start of [s], or null when [s] does not start that way. */
    private fun bangRest(s: String): String? =
        if (s.startsWith("! ")) s.substring(2).trimStart(' ') else null

    /**
     * The one composer message that runs [command], or null when it is not one logical command on a line the
     * composer takes whole: a block whose lines all but the last end in a backslash is one command (the shell drops
     * each backslash and line break, so the lines are joined exactly that way); any other block of several lines is
     * several commands, Copy only. Tabs and other control characters would drive the composer itself (completion,
     * keys), so they are Copy only too.
     */
    internal fun sendTextFor(command: String): String? {
        if (!valid(command)) return null
        val lines = command.split('\n')
        val joined = if (lines.size == 1) command else {
            if (lines.dropLast(1).any { !it.endsWith("\\") || it.endsWith("\\\\") }) return null
            lines.dropLast(1).joinToString("") { it.dropLast(1) } + lines.last()
        }
        val one = joined.trim()
        if (one.isEmpty() || one.length > MAX_SEND_CHARS || one.any { it.isISOControl() } || one.startsWith("!")) return null
        return "! $one"
    }

    /** True when [text] is a message a "!" card may type: "! " and one line of command, nothing else. */
    fun sendable(text: String): Boolean =
        text.startsWith("! ") && text.length > 2 && text.length <= MAX_SEND_CHARS + 2 && text.none { it.isISOControl() } &&
            text.substring(2).isNotBlank()
}

/** 2.2.17: true when a composer draft for [agent] is a single-line "! <cmd>" shell command. */
internal fun isTypedBangCommand(agent: String?, text: String): Boolean =
    BangCommands.runsInComposer(agent) && BangCommands.sendable(text.trim())

/** Shell-mode signs an agent shows only after "!" in its empty box (Codex, OpenCode, Antigravity, Grok; 2.2.19). */
private val SHELL_MODE_SIGN = Regex("""(?i)\bshell mode\b|\bbash mode\b|\brun shell command\b""")

/** The rows of [screen] as text, each without the box's side frame. */
private fun frameRows(screen: String): List<String> =
    stripAnsi(screen).lines().map { it.trim().trim('\u2502', '\u2503').trim() }.filter { it.isNotEmpty() }

/**
 * 2.2.19: true when [after] shows the agent's shell mode, entered by typing "!" into the empty box of [before]
 * (captured from each agent): Claude Code, Codex, Grok, Antigravity and Muse Code show the "!" alone in the box;
 * OpenCode takes the "!" and names its shell mode instead ("Shell", "esc exit shell mode"). Only a change from
 * [before] counts, so a "!" row or a hint already on the screen (scrollback, a helper list) does not.
 */
internal fun bangModeShown(before: String, after: String): Boolean {
    val was = frameRows(before)
    val now = frameRows(after)
    if (now.count { it == "!" } > was.count { it == "!" }) return true
    return now.any { SHELL_MODE_SIGN.containsMatchIn(it) } && was.none { SHELL_MODE_SIGN.containsMatchIn(it) }
}

/** 2.2.19: true when [screen] shows [command] and the agent's input line no longer holds it (it was submitted). */
internal fun bangCommandShown(screen: String, command: String, agent: String?): Boolean {
    val probe = command.take(40)
    val input = inputLineOf(screen, agent) ?: return false
    return probe !in input && stripAnsi(screen).lines().any { probe in it }
}
