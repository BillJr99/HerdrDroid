package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.questions.isQueueList
import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.UserItem

/*
 * 2.2.15 (the user, 2026-12-04: "Update 2.2.15 so that when an agent asks to run a command with ! Herdrdroid catches it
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
internal data class BangRequest(val command: String, val sendText: String?, val fenced: Boolean, val explicitBang: Boolean = true,
    /** 2.2.20: where it was asked, so that a request answered once stays answered and the same command asked again later does not. */
    val ids: Set<String> = emptySet(),
    /** The chat item that asked last. */
    val item: String? = null,
    /** 2.2.33: a "! command" that has its paragraph to itself, under words that report nothing: as good as a block. */
    val alone: Boolean = false,
    /** 2.2.33: the name of a gap left to fill in ("CODE", "<host>"): such a command has no Run, only Edit. */
    val blank: String? = null,
) {
    val multiLine: Boolean get() = '\n' in command
    /** 2.2.33: the commands in [command], in order (see [BangSplit]). */
    val steps: List<String> by lazy { BangSplit.split(command) }
    /** 2.2.33: what goes to the agent's input box, one "! " message per command; null when one of them can't be one line. */
    val typed: List<String>? by lazy { steps.map { "! $it" }.takeIf { t -> t.isNotEmpty() && t.all(BangCommands::sendable) } }
    /** The one message that runs it, when it is one command. */
    val one: String? get() = if (steps.size > 1) sendText else typed?.singleOrNull() ?: sendText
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

    /**
     * 2.2.20: messages the agent's log keeps as the user's, though nobody typed them: another agent's line or report, a
     * task's end note, a compacted session's summary, a notice this app sent (2.3.0). They do not answer a request.
     */
    private val AUTOMATIC = Regex("""^\s*(?:\[(?:FROM|TO):|\[SYSTEM NOTIFICATION\b|\[budget notice\b|HerdrDroid notice, for information only|Answer this first, before you go on with your work|From the user's HerdrDroid app,|Recommend only\. Never answer|<[a-z]+(?:-[a-z]+)+[ >/]|<task-notification\b|This session is being continued from a previous conversation|(?:Stop|SubagentStop|SessionStart|UserPromptSubmit|PreToolUse|PostToolUse|PreCompact) hook\b)""")

    /** A message in the agent's log that you did not write: another agent's, or a notice of the agent's own program. */
    internal fun cameByItself(text: String): Boolean = AUTOMATIC.containsMatchIn(text)

    private val AGAIN = Regex("""(?i)\b(?:again|once more|one more time|retry|re-?run|this time)\b""")

    /** The agent takes back what it asked for earlier. */
    private val TAKEN_BACK = Regex("""(?i)\bnever ?mind (?:that|this|it|running (?:it|that|this)|(?:that|this|the)(?: last| previous| earlier)? command)\s*(?:[.,;:!\u2013\u2014]|$)|\bnever ?mind\s*(?:[.;:!\u2013\u2014]|$)|\bnever ?mind\s*,\s*I\b|\bno (?:longer )?need to run\b(?=\s*(?:(?:that|it|this|them|the (?:\w+ )?command)\b|`|[.!,;]|$))|\bno longer need (?:you )?to run\b|\b(?:do not|don't) run (?:that|it)(?: command)?(?: any ?more| now)?[.,;:!]|\bignore (?:that|the (?:last|previous|earlier)) command\b|\brun this instead\b|\binstead,? (?:please )?run\b""")

    /**
     * 2.2.20: what the agent still asks the user to run, each command once, in the order first asked: the requests since
     * the last message the user typed, and older ones that [open] knows (a card that was shown stays). A message that came
     * by itself ([AUTOMATIC]) ends nothing. Gone are a request the user has answered ([settled]), one run from the agent's
     * own box since ("! command" in the log), and the ones the agent took back or replaced.
     * 2.2.33: only the last message of a turn asks. Text that a tool call follows in its turn is the agent's note about
     * what it does next, and until the newest turn is over ([finished]) nobody knows whether one follows.
     */
    fun requests(items: List<Item>, settled: (String) -> Boolean = { false }, open: (String) -> Boolean = { false },
                 finished: Boolean = true): List<BangRequest> {
        val newestTurn = items.indexOfLast { it is UserItem }
        // Background jobs can keep the pane busy after Claude ends its reply.
        val turnedOver = (items.asReversed().takeWhile { it !is UserItem }.firstOrNull { it is TextItem } as? TextItem)?.ends == true
        val note = BooleanArray(items.size)
        var tool = false
        for (i in items.indices.reversed()) when (items[i]) {
            is UserItem -> tool = false
            is ToolItem -> tool = true
            else -> note[i] = tool
        }
        val typed = items.indexOfLast { it is UserItem && !it.text.startsWith("! ") && !AUTOMATIC.containsMatchIn(it.text) }
        val live = LinkedHashMap<String, BangRequest>()
        var turn: String? = null
        val answered = HashSet<String>()
        items.forEachIndexed { i, item ->
            if (item is UserItem) {
                if (AUTOMATIC.containsMatchIn(item.text)) return@forEachIndexed
                turn = item.key
                if (item.text.startsWith("! ")) live.values.filter { it.one == item.text.trim() || it.command == item.text.substring(2).trim() }
                    .forEach { live.remove(it.command); answered += it.command }
            }
            if (item !is TextItem) return@forEachIndexed
            if (TAKEN_BACK.containsMatchIn(item.text)) live.clear()
            val plan = ownPlan(item.text)
            for (r in find(item.text)) {
                // An approval queue's list is only looked at, and you need it whenever an agent names it.
                val list = r.explicitBang && isQueueList(r.command)
                if (note[i] && !list || plan && !r.explicitBang) continue
                val ids = setOfNotNull("item ${item.key}\n${r.command}", turn?.takeUnless { list }?.let { "turn $it\n${r.command}" })
                // Every id is asked, so that each mark made before the session had its name is taken over.
                if (ids.count(settled) > 0) { live.remove(r.command); answered += r.command; continue }
                // "`! make` worked" names an answered command; only a block, a line of its own or "again" asks for it anew.
                if (r.command in answered && !r.fenced && !r.alone && !AGAIN.containsMatchIn(item.text) && !pleased(item.text, r.command)) continue
                if ((i <= typed || !finished && i > newestTurn && !turnedOver) && ids.none(open)) continue
                live[r.command] = r.copy(ids = live[r.command]?.ids.orEmpty() + ids, item = item.key, blank = blankIn(r.command, item.text))
            }
        }
        return live.values.toList()
    }

    /**
     * 2.2.19: the commands in [text] the agent wrote as "! <command>" (a bare line, a code block or a span) that one
     * composer message can run, each once and as written; "please run" asks and Copy-only blocks are left out.
     */
    fun executable(text: String): List<BangRequest> = find(text, anyBare = true).filter { it.explicitBang && it.sendText != null }

    /**
     * 2.2.20: every command in [text] a long press may offer to run, asked for or not: what [find] finds, then the shell
     * blocks and the code spans that read as a command.
     */
    fun offered(text: String): List<BangRequest> {
        val out = find(text, anyBare = true).toMutableList()
        for (b in com.billmongan.herdrdroid.ui.Md.parse(text)) {
            if (b is com.billmongan.herdrdroid.ui.MdBlock.Code) fromCode(b.code, b.lang)?.let(out::add)
        }
        var fence: String? = null
        for (line in text.lines()) {
            val marker = FENCE.matchEntire(line)?.groupValues?.get(1)
            if (fence != null) { if (isClose(line, fence)) fence = null; continue }
            if (marker != null) { fence = marker; continue }
            for (m in SPAN.findAll(line)) {
                val c = m.groupValues[2].trim()
                if (spanCommand(c) && !placeholder(c)) out += fromSpan(m.groupValues[2]) ?: plain(c)
            }
        }
        return out.distinctBy { it.command }.filter { valid(it.command) }.take(MAX_OFFERED)
    }

    private const val MAX_OFFERED = 8

    /** "Please run `x`" asks for it, however often it ran before. */
    private fun pleased(text: String, command: String) =
        Regex("""(?i)\bplease (?:re-?)?(?:run|execute)\s+`+(?:! ?)?""" + Regex.escape(command) + "`").containsMatchIn(text)

    private val GAP = Regex("""(?<![\w${'$'}.{/<-])(YOUR[_-][A-Z0-9_-]+|CODE|N{4,}|X{4,})(?![\w=}/-])""")
    private val ANGLE = Regex("""(?<![<\w])<([A-Za-z][\w-]*)>""")
    private val CAPITALS = Regex("""(?<![\w${'$'}{=-])[A-Z][A-Z0-9_]{2,}(?![\w=}-])""")

    /**
     * 2.2.33: the gap in [command] that must be filled in first, or null. Only what clearly is one: YOUR_..., CODE, NNNN,
     * <name>, or a word in capitals that [text] says to replace. HEAD, README and the like are left alone.
     */
    fun blankIn(command: String, text: String = ""): String? =
        GAP.find(command)?.value
            ?: ANGLE.findAll(command).firstOrNull { "</${it.groupValues[1]}>" !in command }?.value
            ?: CAPITALS.findAll(command).map { it.value }.firstOrNull { w ->
                Regex("""(?i:\b(?:replace|swap|substitute|fill in)\b)[^.\n]{0,40}\b$w\b|\b$w\b[^.\n]{0,30}(?i:\bwith your\b)|(?i:\bin place of)\s+`?$w\b""").containsMatchIn(text)
            }

    /** A whole code block as a command, for a long press on it; null for another language's code. */
    fun fromCode(code: String, lang: String? = null): BangRequest? {
        if (lang?.trim()?.lowercase().orEmpty() !in SHELL) return null
        val body = code.split('\n')
        return fromBlock(body) ?: code.trim('\n').takeIf { valid(it) && !placeholder(it.trim()) }?.let { plain(it, fenced = true) }
    }

    /** A code span that reads as a command and not as a name, a value or a path. */
    private fun spanCommand(c: String) = c.startsWith("! ") ||
        Regex("""(?:sudo |[A-Z_]+=\S+ )*(?:\.{0,2}/|~/)?[a-z][a-zA-Z0-9_./+-]* +[^ =({].*""").matches(c) || Regex("""\.{1,2}/\S+""").matches(c)

    /**
     * 2.2.33: the agent's log shows [request]'s command run in its own box after it was asked for. With the request no
     * longer among [items], all of them are newer than it.
     */
    fun ranSince(items: List<Item>, request: BangRequest): Boolean {
        if (request.item == null) return false
        val asked = items.indexOfLast { it.key == request.item }
        return items.drop(asked + 1).any { it is UserItem && !it.sending && it.text.startsWith("! ") &&
            (it.text.trim() == request.one || it.text.substring(2).trim() == request.command) }
    }

    /** The requests in [items]' newest turn, each command once, in the order written. */
    fun inNewestTurn(items: List<Item>): List<BangRequest> = requests(items)

    /** 2.2.20: the one plain line a card shows over a command that can do lasting harm, or null. */
    fun warning(command: String): String? {
        val risk = when {
            DOWNLOAD_TO_SHELL.containsMatchIn(command) -> "Careful: this downloads a script and runs it."
            ROOT.containsMatchIn(command) -> "Careful: this runs as the administrator (root)."
            DELETES.containsMatchIn(command) -> "Careful: this deletes or overwrites data."
            else -> null
        }
        val rest = PUBLIC_ID.replace(command, " ")
        if (strictPreview(rest) == rest || shown(command) != command) return risk
        return listOfNotNull(risk, "This has a long value that may be a key.").joinToString("\n")
    }

    private const val AT = """(?:^|[;&|(\n`]|\b(?:sudo|doas|xargs|env|then|do|else)\s|\s-exec(?:dir)?\s)\s*(?:[A-Z_]+=\S*\s+)*(?:\S*/)?"""
    private val DOWNLOAD_TO_SHELL = Regex("""\b(?:curl|wget|fetch)\b[^\n]*\|\s*(?:sudo\s+(?:-\S+\s+)*)?(?:\S*/)?(?:ba|z|da|k|fi)?sh\b|\b(?:ba|z|da)?sh\s+(?:-c\s+)?["']?(?:<\(|\$\()\s*(?:curl|wget)\b|\b(?:curl|wget)\b[^\n]*\|\s*(?:sudo\s+)?(?:python3?|perl|ruby|node)\b""")
    private val ROOT = Regex(AT + """(?:sudo|doas|pkexec)\b|(?:^|[;&|\n])\s*su\s+(?:-|root)""")
    private val DELETES = Regex(AT + """(?:rm|rmdir|unlink|shred|dd|mkfs\S*|truncate|wipefs)\b|\s-delete\b|\bgit\s+(?:\S+\s+)*(?:clean\s+-\S*f|reset\s+--hard|branch\s+-D|push\s+(?:\S+\s+)*(?:--force\S*|-f|--delete)\b)|\b(?:docker|podman)\s+(?:\w+\s+)?(?:rm|rmi|prune)\b|\brsync\b[^\n]*--delete|\b(?:DROP|TRUNCATE)\s+(?:TABLE|DATABASE)\b""")

    private val FENCE = Regex("""^ *(`{3,}|~{3,})([^`]*)$""")
    private val LIST = Regex("""^ *(?:[-*+•]|\d{1,3}[.)]) +""")
    private val QUOTE = Regex("""^ {0,3}>""")
    private val SPAN = Regex("""(?<!`)(`+)(?!`)(.+?)(?<!`)\1(?!`)""")

    /** An ask that starts its line, with its colon, and what follows it. */
    private val ASK = Regex("""(?i)^ {0,3}((?:run this(?: command)?|please run(?: this(?: command)?)?|you can run|ask \w+ to run|run:)(?::|[ \t]|$))[ \t]*(.*)$""")
    private val SHELL = setOf("", "sh", "shell", "bash", "zsh", "console", "shell-session", "shellscript", "sh-session")
    /** A block of these may hold a "! " command; in another language "!" is a comment, a rule or its own syntax. */
    private val BANG_BLOCKS = SHELL + setOf("text", "txt", "plaintext")

    /**
     * 2.2.33: in a block that begins at a "$ " prompt, the commands are the prompt lines and what a backslash continues;
     * the rest is what they printed, which must never be run.
     */
    private fun typedLines(body: List<String>): List<String> {
        if (body.firstOrNull { it.isNotBlank() }?.trimStart()?.startsWith("$ ") != true) return body
        var on = false
        return body.filter { line -> (on || line.trimStart().startsWith("$ ")).also { on = it && line.endsWith("\\") } }
            .map { if (it.trimStart().startsWith("$ ")) it.trimStart().removePrefix("$ ") else it }
    }
    private val BARE = Regex("""(?:[./~][^ ]+|[a-zA-Z0-9_+-]+)(?:[ \t]+[^\r\n]+)?""")

    /**
     * hd235: a span with no "! " counts as a command only when its first word names a program or a path. A CI run
     * number, a commit hash, a version, a branch, a file name and a URL are values, not commands.
     */
    private fun looksLikeCommand(command: String): Boolean {
        val program = command.takeWhile { !it.isWhitespace() }
        if (program.none { it.isLetter() } || COMMIT_ID.matches(program) || VERSION.matches(program)) return false
        if (program.startsWith("./") || program.startsWith("../")) return true
        if (program.startsWith('/') || program.startsWith("~/")) return command.length > program.length
        return '/' !in program && '.' !in program && ':' !in program
    }

    private val COMMIT_ID = Regex("""(?i)[0-9a-f]{7,40}""")
    private val VERSION = Regex("""(?i)v?\d+(?:\.\d+)+(?:[-+][\w.-]+)?""")
    private val NOUN_RUN = Regex("""(?i)(?:\b(?:ci|test|the|this|last|in|of|for|build|pipeline|workflow|job|\d+)|,)\s+run\s*:?\s*$""")
    private val PURPOSE_ORDER = Regex("""(?i)\bto \w+(?: \w+){0,3},\s+run\s*$""")
    private val PROSE = Regex("""(?i)^(?:the|this|these|your|it|a|an|some|that|tests?)(?=\s+(?!-)|['\u2019,:]|$)| (?:to|for example|because|which|when|if|so that) |(?<![ \t]\.{0,2})[.?!]$""")

    /** Who is asked: "run", "execute" and the like as an order to the reader, not as a report or a possibility. */
    private const val ORDER = """(?:^|[.;:!,(]\s+|\b(?:please|(?:(?<!\w )|(?<=\b(?:and|please|so|to|you|you should|you must) ))(?:then|now|just)|you(?:'ll| will)? (?:need|have) to|you (?:should|must)|(?:could|can|would) you(?: please)?|(?:need|want|like|ask) you to|and|next,?)\s+)"""
    private const val VERB = """(?:run|execute|type|paste|enter|(?:re)?install(?: it)? with|start(?: it)? with|fix(?: it)? with|finish with)"""
    private val ORDERS = Regex("""(?i)$ORDER$VERB\b|\brun (?:it|this|that|these|them)(?: \w+)? yourself\b|\byourself:\W*$|(?:^|\b(?:$VERB|do|try|use)\b[^.]*?\b)(?:(?:on|from) your (?:own )?(?:machine|computer|side|end|laptop|terminal|shell)|in (?:a|your)(?: \w+)? (?:terminal|shell))\b""")
    private val ORDER_SPAN = Regex("""(?i)$ORDER$VERB(?: (?:this|the following)(?: command)?)?:?\s*$""")
    /** After the span: the sentence ends, or goes on about the reader doing it, not about what the command is for. */
    private val ORDER_TAIL = Regex("""(?i)^\s*(?:[.:!]?\s*$|[.!]\s|yourself\b|(?:in|from|on) (?:a|your|the)\b|and (?:then )?(?:tell|let|send|paste|reply|share|report|say)\b|,? (?:then|and then)\b|(?:when|once) you\b|now\b|for me\b|once\b|first\b|next\b|too\b)""")
    /** An example, a report of what ran, someone's output or a file's content: never a request. */
    private val NOT_ORDER = Regex("""(?i)\bfor (?:example|instance)\b|\be\.g\.|\bexamples?\b|\bme to (?:run|execute)\b|\bsuch as\b|\b(?:I|we|it|he|she|they|you|CI|which|that|script|hook|job|workflow|test|step|agent)(?:'ve|'ll|'d| have| has| had| will| would| just| already| also| then| can| could)* (?:run|ran|runs|executed?s?|typed?|used|installed)\b(?! it yourself)|\b(?:do not|don't|never|avoid|instead of|rather than|without)\b(?![^,;:.]*[,;:.]\s*(?:so,?\s+)?please\s+(?:run|execute|type|paste)\b)|\bif you (?:ever|want(?! me to)|like|prefer|would)\b|\b(?:contains?|contents?|reads|outputs?|prints?|printed|shows?|showed|says|said|returns?|returned|results?|looks? like|logs?|failed|see|quoted?)\b[^.]*:\W*$""")
    /** "I already ran", "we have run", and what may stand between that and the colon: "this command", "it earlier". */
    private const val HAS_RUN = """\b(?:(?:I|we|you|it|this|that|they|command)(?:['\u2019](?:ve|d)| have| had| has| was| already| just)* (?:ran|executed)|(?:I|we)(?:['\u2019]ve| have)(?: already| just)* run)"""
    private const val WHAT_RAN = """(?: (?:this|that|it|these|those|the))?(?: (?:following|same|exact|shell))?(?: (?:command|one|line|script)s?)?(?: (?:already|earlier|before|successfully|for you|myself))*"""
    /**
     * 2.2.33: the words right above a block or a line that is one "! command", when they show it as output or as something
     * that ran, or forbid it. No other words about it keep its card away.
     */
    private val REPORTED = Regex("""(?i)(?:\b(?:contains?|reads|prints?|printed|shows?|showed|says|said|returns?|returned)|$HAS_RUN)$WHAT_RAN\s*:\W*$|^\W*(?:the )?(?:\w+ )?(?:output|log|result|error)s?\s*:\W*$|^\W*(?:please )?(?:do not|don['\u2019]t|never) (?:run|execute|type|paste|use)\b""")
    private fun reported(before: String) = REPORTED.containsMatchIn(lastSentence(before))
    private val YOU_RUN = Regex("""(?i)\b(?:can|could|would|will) you (?:please )?(?:run|execute)\b|\byou (?:can|could|will|'ll) (?:now |then )?(?:run|execute)\b|\byou(?:'ll| will)? (?:need|have) to (?:run|execute|type|paste)\b""")
    private val ASKED_AFTER = Regex("""(?i)^\W*(?:please )?run (?:it|that|this|them|these)\b(?! (?:to|will|would))""")
    private val FIRST_WORD = Regex("""^\s*(?:#|[A-Za-z_][A-Za-z0-9_]*=|\(?\s*(?:[./~]\S*|[a-z][A-Za-z0-9_.+-]*)(?:\s+\S|\s*$))""")

    /** A heading or sentence that points at the block under it, with no colon: "Please run the command below." */
    private val POINTS = Regex("""(?i)(?:^(?:#{1,6}\s+)?|[.!?]\s+)(?:please\s+)?(?:run|execute)\s+(?:this|these|the following|the commands? below|the below)\b[^.!?:]*\.?$""")

    /** Words that only talk about a command: a report, the agent's own offer, or how to answer later. */
    private val ASKING = Regex("""(?i)\b(?:run|execute|type|paste|enter|please)\b""")
    private val ABOUT_LEAD = Regex("""(?i)\b(?:cards? for|where|tests? covers?|covers?|fixed|handles?|supports?|mentions?|about)\b[^.;!?]*$""")
    private val ABOUT_TAIL = Regex("""(?i)^\s*(?:is what|is how|is the|was|ran|runs|now (?:closes|works|runs)|closes|works|fails|failed|prints?|printed|shows?|showed)\b""")
    private val OFFERS = Regex("""(?i)\b(?:want me to|shall I|should I|may I|can I|I['\u2019]?m (?:about|going) to|I am (?:about|going) to|I['\u2019]ll|I will)\s+(?:now |then |just |first )?(?:run|execute)\b""")
    private val LATER = Regex("""(?i)\bfor (?:example|instance)\b|\be\.g\.|\b(?:after (?:that|this)|afterwards|later|from then on|in future|next time|in place of|with your own)\b""")
    private val PLEASE = Regex("""(?i)\bplease\b""")
    private fun later(words: String) = LATER.containsMatchIn(words) && !PLEASE.containsMatchIn(words)
    private fun only(lead: String, tail: String) = OFFERS.containsMatchIn(lead) || later(lead) ||
        !ASKING.containsMatchIn(lead) && (ABOUT_LEAD.containsMatchIn(lead) || ABOUT_TAIL.containsMatchIn(tail))

    /** One code span, and not two with words between them ("`a` and `b`"), which must never run as one text. */
    private fun whole(s: String) = SPAN.matchEntire(s)?.takeIf { it.groupValues[1] !in it.groupValues[2] }
    private val TWO = Regex("""`\s*(?:,|and|then|and then)\s*`|\s(?:and|then)\s+!\s""")
    private val CHAIN = Regex("""(?i)\s*,?\s*(?:and then|and|then)\s+(?:(?:run|execute)\s+)?""")
    private val NEXT = Regex("""(?i)^\s*,?\s*(?:and then|and|then)\s+(?:(?:run|execute)\s+)?`""")

    /** A heading over the agent's own steps ("My plan:", "Next steps for me:"); one that speaks to the reader is not. */
    private val OWN_STEPS = Regex("""(?i)\b(?:my (?:plan|next steps?|to-?dos?)|I['\u2019]ll|I will|I['\u2019]m going to|for me)\b""")
    private val READER = Regex("""(?i)\b(?:you|your|please)\b""")
    private fun ownSteps(line: String) = line.trimEnd().split(Regex("""[.!?] +""")).last().let { OWN_STEPS.containsMatchIn(it) && !READER.containsMatchIn(it) }

    /** 2.2.33: the agent talks to itself ("Let me", "Let's") and nowhere to the reader. */
    private val SELF = Regex("""(?i)\blet me\b(?! know)|\blet['\u2019]s\b""")
    private fun ownPlan(text: String) = SPAN.replace(text, "`").let { SELF.containsMatchIn(it) && !READER.containsMatchIn(it) }

    /**
     * 2.3.7 (the user: "This rendered as a command card"): "Next step is claude's: review it, then run `make test`" gives the
     * step to someone else. A login name on the user's servers is the user.
     */
    private const val AGENT = """(?:the )?(?:claude|codex|gemini|agy|grok|omp|pi|muse|hermes|opencode|copilot|kiro|vibe|junie|freehand|coordinator)(?:-[\w-]+)?"""
    private val SOMEONES_STEP = Regex("""(?i)\b(?:step|turn|job|task|part|move|action)s? (?:(?:is|are) (?!(?:let|that|what|here|there|it|who|how|today|now)['\u2019])([\p{L}][\w-]*)['\u2019]s|(?:(?:is|are) )?for ($AGENT) ?:)""")
    private fun someoneElses(sentence: String): Boolean {
        val m = SOMEONES_STEP.find(sentence) ?: return false
        val name = m.groupValues[1].ifEmpty { m.groupValues[2] }.lowercase()
        return com.billmongan.herdrdroid.ui.TextQuestion.readers.none { it.startsWith(name) || it.length >= 3 && name.startsWith(it) }
    }

    /** Judged by the words around a command, not by the command's own. */
    private fun notOrder(line: String) = NOT_ORDER.containsMatchIn(YOU_RUN.replace(SPAN.replace(line, "`"), "run"))

    /**
     * 2.2.33: words that offer a command for some other time (how to undo the change, an example, only if something fails)
     * and ask for nothing now. An undo that is itself what the reader is asked to do ("please", "I need you to undo it") stays a request.
     */
    private val OFFERED_ONLY = Regex("""(?i)\bfor (?:example|instance)\b|\be\.g\.|(?:^\W*|\b(?:an|another|some|one|more) )examples?\b(?=\W*$|,|\W+(?:of|with|command|use|usage)\b)|\bonly (?:if|when|in case)\b|\bif you (?:ever|want(?! me to)|like|prefer)\b|^\W*(?:(?:the|an?) )?(?:undo|revert|roll ?back|optional(?:ly)?)\b(?: (?:it|this|that|later|command|step|with|is|line))*(?: \([^)]*\))?\W*$""")
    private val TO_UNDO = Regex("""(?i)(?<!\byou )\bto (?:undo|revert|roll ?back|(?:roll|back) (?:it|this|that|them|everything) (?:back|out))\b""")
    private val ASKS_NOW = Regex("""(?i)\bplease\b|(?<!\bif )(?<!\bshould )\byou (?:must|need to|have to)\b""")
    private fun offeredOnly(sentence: String) =
        OFFERED_ONLY.containsMatchIn(sentence) || TO_UNDO.containsMatchIn(sentence) && !ASKS_NOW.containsMatchIn(sentence)

    private val SENTENCE_END = Regex("""(?i)(?<!\be\.g)(?<!\bi\.e)[.!?;][*_"')]*\s+""")
    private val JOINS = Regex("""(?i)[\s,*_]*(?:and|or|then|and then)?[\s,*_]*""")
    /** The last sentence of [text], the code in it left out. */
    private fun lastSentence(text: String): String {
        val words = SPAN.replace(text, "`")
        return words.substring(SENTENCE_END.findAll(words).lastOrNull()?.let { it.range.last + 1 } ?: 0)
    }

    /** The words of [line] that introduce the code span at [at]: its own sentence, from the "! command" before it unless "and" joins the two. */
    private fun leadIn(line: String, at: Int): String {
        var from = 0
        var end = at
        for (m in SPAN.findAll(line).filter { it.range.last < at && fromSpan(it.groupValues[2]) != null }.toList().asReversed()) {
            if (!JOINS.matches(line.substring(m.range.last + 1, end))) { from = m.range.last + 1; break }
            end = m.range.first
        }
        return lastSentence(line.substring(from, end))
    }

    /** [line], the last one of text above a command, offers it only: a heading, or a sentence that ends in a colon. */
    private fun offersBelow(line: String) =
        (line.startsWith("#") || line.trimEnd().trimEnd('*', '_').endsWith(':')) && offeredOnly(lastSentence(line.trimEnd()))

    /** [text] without bold marks, each "you can run" read as the order it is. */
    private fun orderText(text: String) = YOU_RUN.replace(text.replace("**", "").replace("__", ""), "please run")

    /** The line before a block, or the one after it, asks the reader to run the block. */
    private fun asksFor(before: String, after: String, body: List<String>): Boolean {
        val first = body.firstOrNull { it.isNotBlank() } ?: return false
        if (!FIRST_WORD.containsMatchIn(first) || PROSE.containsMatchIn(first) && ' ' in first.trim() && first.trim().last() in ".?!") return false
        if (notOrder(before) || someoneElses(lastSentence(before.trimEnd()))) return false
        return before.trimEnd().trimEnd('*', '_').lastOrNull().let { it == ':' || it == '?' } && ORDERS.containsMatchIn(orderText(before)) ||
            POINTS.containsMatchIn(orderText(before).trim()) ||
            ASKED_AFTER.containsMatchIn(after) && !notOrder(after)
    }

    /** "Please run `make install` yourself": the spans of [line] the reader is told to run, one card each. */
    private fun ordered(line: String): List<BangRequest> {
        if (notOrder(line)) return emptyList()
        /** Where the last command taken ends, so that "and then `the next`" is taken too. */
        var chain = -1
        return SPAN.findAll(line).mapNotNull { m ->
            val c = m.groupValues[2].trim()
            val tail = line.substring(m.range.last + 1)
            val lead = orderText(line.substring(0, m.range.first))
            val asked = chain >= 0 && CHAIN.matches(line.substring(chain, m.range.first)) ||
                ORDER_SPAN.containsMatchIn(lead) && (!NOUN_RUN.containsMatchIn(lead) || PURPOSE_ORDER.containsMatchIn(lead))
            val take = !c.startsWith("!") && !placeholder(c) && !offeredOnly(leadIn(line, m.range.first)) &&
                !someoneElses(lastSentence(line.substring(0, m.range.first))) && BARE.matches(c) &&
                asked && looksLikeCommand(c) &&
                (ORDER_TAIL.containsMatchIn(tail) || NEXT.containsMatchIn(tail))
            chain = if (take) m.range.last + 1 else -1
            c.takeIf { take }?.let { plain(it) }
        }.toList()
    }

    /** Preserve the original bytes. Only one safe line can go through an agent's composer. */
    fun plain(command: String, fenced: Boolean = false): BangRequest {
        val text = "! $command".takeIf { sendable(it) && !command.trimStart().startsWith("!") }
        return BangRequest(command, text, fenced, explicitBang = false)
    }

    fun valid(command: String) = command.isNotBlank() && command.length <= MAX_SEND_CHARS && !hidden(command) && !lookAlike(command)

    /**
     * 2.2.20: [command] as the card, the long-press menu and the Run editor show it. Web addresses, e-mail addresses and
     * IPs are whole, for you must see where a command goes; only keys, tokens and passwords are hidden, also those inside
     * an address. It is equal to [command] when there is none. Everywhere else [Redact.text] hides addresses too.
     */
    fun shown(command: String): String {
        var out = command
        for ((re, with) in COMMAND_SECRETS) out = re.replace(out, with)
        // A setting such as PasswordAuthentication=no names a password and holds none.
        val rest = HARMLESS.fold(SWITCH.replace(out, "")) { s, re -> re.replace(s, " ") }
        if (Redact.secrets(redactSecrets(rest)) != rest) out = Redact.secrets(redactSecrets(out))
        return if (SENSITIVE_CONTEXT.containsMatchIn(out)) strictPreview(out) else out
    }

    // A random argument alone is a warning. Authentication and URL contexts still hide it.
    private val SENSITIVE_CONTEXT = Regex("""(?i)://|@|\blogin\b|\bgit\s+(?:config|-c)\b|\b(?:x-auth|authorization|cookie|bearer|token|password|secret|api-key)\b""")
    private val PUBLIC_ID = Regex("""(?i)\b(?:ocid1\.[\w-]+\.[\w-]+\.[\w-]*\.[a-z0-9]+|(?:sha256:)?[0-9a-f]{64}|[0-9a-f]{40}|arn:[a-z0-9-]+:[a-z0-9-]+:[a-z0-9-]*:\d*:[^\s'"]+|ssh-(?:ed25519|rsa)\s+[a-z0-9+/]+=*)(?![\w+/])""")

    private fun strictPreview(masked: String): String {
        val out = LONG_RUN.replace(masked) { m -> if (readable(masked, m.range)) m.value else "[long value redacted]" }
        return RelaySecretScan.withoutRandom(out)
    }

    /**
     * The long run of [text] at [at] is a path or a commit, not a key. Hex digits are a commit or a checksum only as a part of
     * a path, behind "@", or as a word of a git command, and never in front of "@": many services give out keys in hex.
     */
    private fun readable(text: String, at: IntRange): Boolean {
        val before = text.substring(0, at.first)
        val word = before.takeLastWhile { !it.isWhitespace() }
        val query = word.any { it == '?' || it == '#' }
        val parts = text.substring(at).split('/')
        return parts.withIndex().all { (i, part) ->
            when {
                HEX_ID.matches(part) -> !(i == parts.lastIndex && text.getOrNull(at.last + 1) == '@') &&
                    (!query && (i > 0 || word.endsWith('/')) || word.endsWith('@') || i == 0 && gitWord(before.dropLast(word.length), word))
                part.length >= 40 || HEX.matches(part) -> false
                "://" in word && !query -> true
                else -> part.length < 8 || WORD_PIECE.findAll(part).map { it.value.length }.toList().let { it.sum() >= 3 * it.size }
            }
        }
    }

    /** A commit after [word] would be named by the git command that [before] ends in; a setting's value would not. */
    private fun gitWord(before: String, word: String) =
        GIT.containsMatchIn(before) && !GIT_SETTING.containsMatchIn(before) && COMMIT_PREFIX.matches(word)

    /** The hosts in [command]'s web addresses that it surely reaches as they read: none where the shell or curl may read another one. */
    fun hosts(command: String): List<IntRange> = ADDRESS.findAll(command).mapNotNull { m ->
        val before = command.substring(0, m.range.first)
        val word = before.takeLastWhile { !it.isWhitespace() }
        val quote = ADDRESS_PREFIX.matchEntire(word)?.groupValues?.get(1) ?: return@mapNotNull null
        if (before.dropLast(word.length).let { it.endsWith("\\ ") || it.endsWith("\\\t") }) return@mapNotNull null
        val rest = command.substring(m.range.last + 1)
        val ends = rest.firstOrNull().let { it != null && it in "/?#" } ||
            if (quote.isEmpty()) rest.isEmpty() || rest[0].isWhitespace()
            else rest.startsWith(quote) && rest.getOrNull(1).let { it == null || it.isWhitespace() || it in ";|&)" }
        m.groups[1]!!.range.takeIf { ends }
    }.toList()
    private val ADDRESS = Regex("""(?i)(?<![a-z0-9+.-])[a-z][a-z0-9+.-]*://(?:(?:[a-z0-9_.%~+:=-]|\[redacted\])*@)?([a-z0-9.-]+(?::[0-9]+)?)(?![a-z0-9.:-])""")
    private val ADDRESS_PREFIX = Regex("""\(*(?:--?[\w-]+=|\w+=)?(["']?)""")

    private const val SECRET_NAME = """(?:key|token|sig|signature|secret|passw(?:or)?d|passphrase|pass|pwd|auth|credentials?|session|jwt)"""
    private val COMMAND_SECRETS = listOf(
        // Up to the last "@" before the path: a password may hold one itself.
        Regex("""://[^/\s"']*:[^/\s"']*@""") to "://[redacted]@",
        Regex("""(?i)(?<=[?&#])([\w.%\[\]-]*$SECRET_NAME=)[^&\s"'#]+""") to "$1[redacted]",
        // A key as the name in an address: long, with digits. A short name can't be told from a login.
        Regex("""://(?=[^/\s"'@]*?(?:[0-9a-fA-F]{16}|\b(?=[A-Za-z_]*\d)\w{20}))[^/\s"']*@""") to "://[redacted]@",
        // The word after a setting's name, as in "mytool configure set mytool_secret_access_key VALUE".
        Regex("""(?i)(?<![^\s"'])([\w.]*\w[._](?:secret|token|password|passwd|passphrase|(?:api|access|private|secret)_?key)\s+["']?)(?![-$\s\[|&;<>"'])[^\s"']+""") to "$1[redacted]",
        // curl -u name:password, and name:password@host without a scheme.
        Regex("""(\bcurl\b[^\n|;]*?\s(?:-[A-Za-z]*[uU]\s*|--(?:proxy-)?user[\s=]+)["']?[^\s"':]+:)(?!\$)[^\s"']+""") to "$1[redacted]",
        Regex("""(?i)\b(?!mailto:)([a-z0-9._%+-]+:)[^\s/@"']+@(?=[\w-]+(?:\.[\w-]+)+)""") to "$1[redacted]@",
        Regex("""(?i)(?<!\S)(--(?:[\w-]+-)?(?:password|passwd|passphrase|token|secret|api-?key)\s+)(?![-$\s]|"\$)\S+""") to "$1[redacted]",
    )
    /** What names a secret and holds none: a variable, a command that reads one, a word after "token:" in a sentence. */
    private val HARMLESS = listOf(
        Regex("""(?:\b\w+=|\b(?:Bearer|Basic) )?"?\${'$'}(?:\{\w+\}|\w+|\([a-z][a-z -]{0,40}\))"?"""),
        Regex("""(?i)\b(?:token|password|secret|key): [a-z]+\b"""),
        Regex("""--password-stdin\b"""),
    )
    private val SWITCH = Regex("""(?i)(?<!\S)[\w.-]+=(?:yes|no|true|false)(?!\S)""")
    private val LONG_RUN = Regex("""\b(?:[A-Za-z0-9+/]{40,}={0,2}|[0-9a-fA-F]{32,39}(?![A-Za-z0-9]))""")
    private val HEX = Regex("""[0-9a-fA-F]{32,}""")
    private val HEX_ID = Regex("""[0-9a-f]{32,40}""")
    private val WORD_PIECE = Regex("""[A-Z]?[a-z]+|[A-Z]+|[0-9]+""")
    private val GIT = Regex("""(?:^!?|[\n;&|(])\s*(?:\w+=\S*\s+)*(?:sudo\s+)?git\s[^\n;&|]*$""")
    private val GIT_SETTING = Regex("""\s(?:-c\s*\S*=|--config|config\s|credential)""")
    private val COMMIT_PREFIX = Regex("""["']?(?:--[\w-]+=(?:[\w./-]+:)?)?(?:[^\s:/=?"'@]*\.{2,3}|[\^+])?""")

    /**
     * 2.2.20: [text] reads as another command or address than it is: a word that mixes Latin letters with Cyrillic, Greek
     * or the like, styled letters, or a host with any character that is not plain ASCII.
     */
    internal fun lookAlike(text: String): Boolean {
        if (text.all { it.code < 0x80 }) return false
        fun odd(s: String) = s.any { it.code >= 0x80 }
        return STYLED.containsMatchIn(text) ||
            WORD.findAll(text).any { w -> w.value.codePoints().toArray().map { Character.UnicodeScript.of(it) }.let { s -> Character.UnicodeScript.LATIN in s && s.any { it !in PLAIN_SCRIPTS } } } ||
            HOST.findAll(text).any { odd(it.value) } ||
            NET_TOOL.containsMatchIn(text) && text.split(Regex("""[\s"'/=]+""")).any { '.' in it && odd(it) }
    }
    private val WORD = Regex("""[\p{L}\p{M}]+""")
    /** Full-width Latin letters and the mathematical alphabets. */
    private val STYLED = Regex("""[\x{FF21}-\x{FF3A}\x{FF41}-\x{FF5A}\x{1D400}-\x{1D7FF}]""")
    private val HOST = Regex("""://[^/\s"'?#\\]+|[^\s"'@]+@[^\s"'/:]+""")
    private val NET_TOOL = Regex("""\b(?:curl|wget|ssh|scp|sftp|rsync|nc|ncat|telnet|ping|fetch)\b""")
    private val PLAIN_SCRIPTS = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED,
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL)

    /** What a refused command says. */
    const val HIDDEN = "Not run: the command is too long, or it has characters that can't be seen or that look like other ones. Copy it and check it first."

    /**
     * 2.2.20: [text] has a character that does not show, or that shows as something else than the shell reads: a control
     * character, a zero-width or direction mark, a tag character, a space that is not the plain one, or half a character.
     */
    fun hidden(text: String): Boolean = text.codePoints().anyMatch { c ->
        c != '\n'.code && c != '\t'.code && c != ' '.code && (c in UNSEEN || when (Character.getType(c).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR,
            Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> true
            else -> false
        })
    }
    /** Invisible, though Unicode calls them letters, marks or symbols: joiners, fillers, variation selectors, the blank Braille cell. */
    private val UNSEEN = setOf(0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x2800, 0x3164, 0xFFA0) + (0x180B..0x180F) + (0xFE00..0xFE0F) + (0xE0000..0xE0FFF)

    private fun requested(line: String): BangRequest? {
        val (_, ask, rest) = ASK.matchEntire(line)?.groupValues ?: return null
        val span = whole(rest.removeSuffix(".").trimEnd())
        // Words that are no code span are a command only behind a colon: "You can run into trouble there" is not one.
        val body = span?.groupValues?.get(2) ?: rest.takeIf {
            ask.trimEnd().endsWith(':') && BARE.matches(it) && !PROSE.containsMatchIn(it) && '`' !in it
        } ?: return null
        return body.takeUnless { it.isBlank() || it.startsWith("!") || placeholder(it) || !looksLikeCommand(it) }?.let { plain(it) }
    }

    /**
     * Every request in [text] (Markdown as the agent wrote it), each command once. [anyBare]: a bare "! " line that reads
     * like a sentence counts too, which a long press may offer and a card may not.
     */
    fun find(text: String, anyBare: Boolean = false): List<BangRequest> {
        val out = mutableListOf<BangRequest>()
        val lines = text.replace("\r\n", "\n").split('\n')
        /** The last line of text, for the block under it. */
        var before = ""
        var awaitingBlock = false
        /** 2.2.33: the line of text that introduces what follows; it holds for commands on adjoining lines, not past a blank line after one. */
        var intro = ""
        var afterCommand = false
        /** In a list of the agent's own steps: only an explicit "! command" there is for the reader. */
        var own = false
        /** Under words about another time ("After that, you can:"), a span shows how, and asks for nothing now. */
        var afterwards = false
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val followsAsk = awaitingBlock
            if (raw.isNotBlank()) awaitingBlock = false else if (afterCommand) intro = ""
            if (QUOTE.containsMatchIn(raw)) {
                // A quote is someone else's words; a fence opened inside it is skipped with it.
                before = ""
                intro = ""
                i++
                continue
            }
            // 2.2.20: a list item's own text counts like a paragraph's, and its blocks are indented with it.
            val item = LIST.find(raw)
            val line = if (item != null) raw.substring(item.range.last + 1) else raw
            if (item == null && raw.isNotBlank() && !raw.startsWith(" ")) {
                own = ownSteps(raw)
                if (SPAN.matchEntire(raw.trim()) == null) afterwards = later(raw) && (raw.trimEnd().endsWith(':') || raw.startsWith("#"))
            }
            val open = FENCE.matchEntire(line)
            // A long press may still offer what is no request ([anyBare]).
            val optional = !anyBare && offersBelow(intro)
            if (open != null) {
                val marker = open.groupValues[1]
                val indent = raw.indexOf(marker)
                val body = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && !isClose(lines[j].drop(minOf(indent, lines[j].length - lines[j].trimStart(' ').length)), marker)) {
                    body += lines[j].drop(minOf(indent, lines[j].length - lines[j].trimStart(' ').length)); j++
                }
                val lang = open.groupValues[2].trim().substringBefore(' ').lowercase()
                val unasked = !anyBare && !followsAsk && !before.trimEnd().endsWith(':') &&
                    body.firstOrNull { it.isNotBlank() && !it.trimStart().startsWith("#") }?.trimStart()?.let(TIGHT::matches) == true
                val bang = if (lang in BANG_BLOCKS && !unasked) fromBlock(body) else null
                val after = lines.drop(j + 1).firstOrNull { it.isNotBlank() }.orEmpty()
                if (bang != null) { if (!reported(before) && !optional || isQueueList(bang.command)) out += bang }
                else if (j < lines.size && lang in SHELL && !own && !optional && (followsAsk || asksFor(before, after, body))) {
                    val command = typedLines(body).joinToString("\n")
                    if (command.isNotBlank() && !placeholder(command.trim())) out += plain(command, fenced = true)
                }
                before = ""
                intro = ""
                i = j + 1
                continue
            }
            // A line that starts with "! " is a command on its own (only that line; prose has "!" elsewhere).
            // Without the space ("!login now") it takes a colon above it.
            val bare = if (line.length - line.trimStart(' ').length <= 3 && (line.trimStart().startsWith("! ") || before.trimEnd().endsWith(':')))
                fromBlock(listOf(line))?.takeUnless { TWO.containsMatchIn(it.command) } else null
            if (bare != null) {
                if (anyBare || !optional && (!PROSE.containsMatchIn(bare.command) || '"' in bare.command || '\'' in bare.command)) out += bare.copy(fenced = false, alone = item == null && !reported(before))
                before = ""
                afterCommand = true
                i++
                continue
            }
            if (ASK.matchEntire(line)?.groupValues?.get(2) == "") awaitingBlock = true
            val asked = requested(line).takeUnless { own }
            if (asked != null) out += asked
            else {
                if (line.length - line.trimStart(' ').length <= 3 && !own) out += ordered(line)
                val alone = item == null && whole(line.trim()) != null && !reported(before)
                for (m in SPAN.findAll(line)) fromSpan(m.groupValues[2])?.takeIf {
                    val lead = leadIn(line, m.range.first)
                    val tight = !m.groupValues[2].trim().startsWith("! ")
                    !notOrder(lead) && (anyBare || !offeredOnly(lead) && !(optional && line.substring(0, m.range.first).isBlank()) &&
                        !afterwards && !only(lead, line.substring(m.range.last + 1)) && (!tight || lead.isBlank() || ASKING.containsMatchIn(lead)))
                }?.let { out += it.copy(alone = alone) }
            }
            if (line.isNotBlank()) {
                before = line
                // A line that is one "! command" and nothing else introduces nothing.
                afterCommand = whole(line.trim())?.let { fromSpan(it.groupValues[2]) } != null
                if (!afterCommand) intro = line
            }
            i++
        }
        val alone = out.filter { it.alone }.mapTo(HashSet()) { it.command }
        return out.distinctBy { it.command }.map { if (it.command in alone) it.copy(alone = true) else it }
    }

    private fun isClose(line: String, marker: String): Boolean {
        val t = line.trimStart(' ')
        if (line.length - t.length > 3) return false
        val run = t.takeWhile { it == marker[0] }
        return run.length >= marker.length && t.drop(run.length).isBlank()
    }

    /** A block whose first non-blank line is "! ...": all of it, as written, without that "! ". */
    internal fun fromBlock(body: List<String>): BangRequest? {
        val all = body.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        // Comments above the command stay with it.
        val notes = all.takeWhile { it.trimStart().startsWith("#") || it.isBlank() }
        val lines = all.drop(notes.size)
        val first = lines.firstOrNull() ?: return null
        val rest = bangRest(first.trimStart()) ?: return null
        if (rest.isBlank() || placeholder(rest.trim())) return null
        // Several "! " lines are several commands: the script has none of the marks, as the card shows it.
        val more = lines.drop(1)
        val each = more.any { it.isNotBlank() } && more.all { it.isBlank() || bangRest(it.trimStart()) != null }
        val command = (notes + rest + if (each) more.map { bangRest(it.trimStart()) ?: "" } else more).joinToString("\n")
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
    private fun bangRest(s: String): String? = when {
        s.startsWith("! ") -> s.substring(2).trimStart(' ')
        TIGHT.matches(s) -> s.substring(1)
        else -> null
    }
    /** "!gcloud auth login": a program's name and what it is given, with no space after the "!". */
    private val TIGHT = Regex("""![a-z][a-z0-9_.-]* +\S.*""")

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
            text.substring(2).isNotBlank() && !hidden(text)
}

/** Only a hand-typed draft may omit the space. Command cards and the wire format still require it. */
internal fun typedBangText(text: String): String? {
    val draft = text.trim(' ')
    if (!draft.startsWith("!") || draft.startsWith("!!")) return null
    val line = if (draft.startsWith("! ")) draft else "! " + draft.drop(1)
    return line.takeIf { BangCommands.sendable(it) }
}

internal fun isTypedBangCommand(agent: String?, text: String): Boolean =
    BangCommands.runsInComposer(agent) && typedBangText(text) != null

private val BOX_EDGE = Regex("""^[\s\u00A0]*[╭╰├└┌]?[─━═]{4,}""")

/**
 * 2.2.20: what is typed in [agent]'s input box while it is in its shell mode: "" when only the mode itself shows, null
 * when the box is not in it. Captured from each agent: Claude Code, Codex, Grok, Antigravity and Muse Code show a "!"
 * first in the box; OpenCode takes the "!" and names the mode under the box instead. Only the lowest box counts, never a
 * hint or a "!" row elsewhere on the screen.
 */
internal fun shellModeText(screen: String, agent: String?): String? {
    if (isOpenCode(agent)) return openCodeShellText(screen)
    val raw = withoutClaudeAgentList(screen.lines().map { it.replace("\r", "") })
    val rows = raw.map(::stripAnsi)
    val close = rows.indexOfLast { BOX_EDGE.containsMatchIn(it) }
    val open = (close - 1 downTo 0).firstOrNull { BOX_EDGE.containsMatchIn(rows[it]) } ?: return null
    val typed = rows.subList(open + 1, close).map { it.trim().trim('\u2502', '\u2503').trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    if (!typed.startsWith("!")) return null
    val text = typed.drop(1).trim()
    // 2.2.33: the agent's own hint behind the "!" is not typed text.
    val only = (open + 1 until close).singleOrNull { rows[it].isNotBlank() }
    return if (only != null && shellModeHint(agent, text, raw[only], raw[only - 1])) "" else text
}

/**
 * 2.2.20: the "!" in [agent]'s input box, with what is typed behind it, as a draft: a message typed there would run in the
 * shell, so it waits as for any other draft, and the chat's Draft card can clear it. Null for Claude Code, whose empty "!"
 * mode the app leaves by itself, and when the box is in its ordinary mode.
 */
internal fun shellModeDraft(screen: String, agent: String?): ComposerDraft? =
    if (!BangCommands.runsInComposer(agent) || agent.equals("claude", true) || inputLineOf(screen, agent) != null) null
    else shellModeText(screen, agent)?.let { ComposerDraft("! $it".trim(), bounded = true) }

/**
 * 2.2.19: true when [screen] shows [command] and the agent's input line no longer holds it (it was submitted).
 * 2.2.20: a narrow pane wraps a long command across rows, so the rows are read without the breaks and the runs of
 * spaces, and the run that counts is the newest one: a command from earlier in the chat is not it. Each agent draws
 * its own prefix on the command row ("! ls", "$ ls", "You ran ls"), so the command's own words are what is looked for.
 */
internal fun bangCommandShown(screen: String, command: String, agent: String?): Boolean {
    val input = inputLineOf(screen, agent) ?: return false
    val wanted = command.replace(Regex("\\s+"), " ").trim()
    if (wanted.isEmpty()) return false
    // Still in the box means it was not submitted: that row is the input line, not a run that happened.
    if (wanted.replace(" ", "") in input.replace(Regex("\\s+"), " ").replace(" ", "")) return false
    val rows = withoutClaudeAgentList(stripAnsi(screen).lines().map { it.replace("\r", "") })
    if (agent?.let(::canonicalAgent) == "codex") {
        // Only the newest shell entry counts. Codex inserts a vertical bar when it wraps
        // the command. Output starts with a corner and can itself contain command text.
        val prefix = "• You ran "
        val start = rows.indexOfLast { it.startsWith(prefix) || it.startsWith("! ") }
        if (start < 0) return false
        var rest = command.trim()
        for (i in start until rows.size) {
            val part = when {
                i == start -> rows[i].removePrefix(prefix).removePrefix("! ")
                rows[i].startsWith("  │ ") -> rows[i].drop(4)
                else -> break
            }.trim()
            // A wrap may split a word or fall between words. Keep spaces inside each row.
            if (part.isEmpty() || !rest.startsWith(part)) return false
            rest = rest.drop(part.length).trimStart()
        }
        return rest.isEmpty()
    }
    // 2.2.33: Claude Code draws a command as its own "! " row, over its result or "Queued". The first word may stand further
    // down as well ("permissions" in the footer holds "rm"), so the newest such row alone decides.
    if (agent?.let(::canonicalAgent) == "claude") {
        val own = rows.indexOfLast { it.startsWith("! ") }
        if (own >= 0) return sameBang(bangRow(rows, own).drop(2).trimStart(), command)
    }
    val flat = rows.map { it.replace(" ", "") }
    // The command's first word, as drawn: "python3" from "python3 -I ...", so a wrap that splits the path still finds
    // the row the command starts on. The newest such row is this run; an older one is an earlier command.
    val first = Regex("[A-Za-z0-9_./-]+").find(wanted) ?: return false
    val typed = rows.indices.indexOfLast { rows[it].trimStart().let { r -> r.startsWith("!") || r.startsWith("$") } && flat[it].contains(first.value) }
    val last = if (typed >= 0) typed else flat.indexOfLast { it.contains(first.value) }
    if (last < 0) return false
    // The command must be the newest entry: another command drawn after it means this one is from earlier in the chat.
    if (rows.drop(last + 1).any { it.startsWith("!") || it.startsWith("$") }) return false
    // The entry runs to the agent's reply ("⎿ ...") or the box, read without the breaks, so a wrapped command is the
    // same text as one on a single row.
    val entry = flat.subList(last, flat.size)
        .takeWhileIndexed { i -> !rows[last + i].contains("\u23bf") }
    return entry.joinToString("").contains(wanted.replace(" ", ""))
}

/** [List.takeWhile] with the index, so the row the entry stops at can be read from the original rows. */
private inline fun <T> List<T>.takeWhileIndexed(predicate: (Int) -> Boolean): List<T> {
    val out = ArrayList<T>()
    for (i in indices) if (predicate(i)) out.add(this[i]) else break
    return out
}

/** The command whose "! " row is [at], with the rows it wraps onto (indented by two), a line break where each row ends. */
private fun bangRow(rows: List<String>, at: Int): String = (listOf(rows[at]) + rows.drop(at + 1).takeWhile {
    it.startsWith("  ") && it.isNotBlank() && !it.trimStart().startsWith("\u23bf")
}.map { it.drop(2) }).joinToString("\n").trimEnd()

/**
 * [shown], a command as [bangRow] read it, is [command], every space of it. Only where a row ends can the screen have lost
 * one: a row that ends in a space broke there, any other may have broken inside a word or at a space.
 */
internal fun sameBang(shown: String, command: String): Boolean {
    val rows = shown.split('\n')
    return Regex(rows.withIndex().joinToString("") { (i, row) ->
        val text = row.trimEnd()
        Regex.escape(text) + when { i == rows.lastIndex -> ""; text.length < row.length -> "\\s+"; else -> "\\s*" }
    }).matches(command.trim())
}

private val CLAUDE_HOLDS = Regex("""^\s*\u23bf\s+Queued · \S.* to send now\s*$""")

/**
 * 2.2.33: the "! " commands Claude Code holds until its turn ends, oldest first (captured 2.1.355: each a "! " row with
 * the rows it wraps onto, blank rows between them, and one "\u23bf  Queued · ctrl+enter to send now" under the last).
 * It has taken these: they run by themselves.
 */
internal fun claudeWaitingBangs(screen: String): List<String> {
    if ("Queued · " !in screen) return emptyList()
    val rows = stripAnsi(screen).lines().map { it.replace("\r", "") }
    val end = rows.indexOfLast { CLAUDE_HOLDS.matches(it) }
    val out = ArrayDeque<String>()
    var i = end - 1
    while (i >= 0) {
        val row = rows[i]
        // A result belongs to a command that has started; anything else at the edge is not the queue.
        if (row.trimStart().startsWith("\u23bf") || row.isNotBlank() && row[0] !in " !❯") break
        if (row.startsWith("! ")) out.addFirst(bangRow(rows, i))
        i--
    }
    return out
}
