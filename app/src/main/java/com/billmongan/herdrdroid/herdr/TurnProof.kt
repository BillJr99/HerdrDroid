package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONArray
import org.json.JSONObject

/*
 * 2.3.1: what is known about a finished turn. Tests come from the results in the agent's log, the rest from Git. Nothing is
 * taken from what the agent says, and what can't be known says so.
 */

/**
 * One finished turn. [end]: the key of its last item. [started] and [next]: the computer's time of the message that began it and
 * of the one after it, null where the log has none. [last]: nothing came after it.
 */
data class Turn(val end: String, val started: Long?, val next: Long?, val last: Boolean, val tests: List<TestRun>)

/** One test command. [ok] is null when its result was not seen. A count is null where the program gives none. */
data class TestRun(val command: String, val ok: Boolean?, val passed: Int? = null, val failed: Int? = null, val exit: Int? = null) {
    val result: String get() = when {
        ok == null -> "result not seen"
        passed != null || (failed ?: 0) > 0 ->
            listOfNotNull(failed?.takeIf { it > 0 }?.let { "$it failed" }, passed?.let { "$it passed" }).joinToString(", ") +
                if (ok == false && (failed ?: 0) == 0) ", but the run failed" + (exit?.let { " (exit status $it)" } ?: "") else ""
        exit != null -> if (ok) "passed (exit status 0)" else "failed (exit status $exit)"
        else -> if (ok) "passed" else "failed"
    }
}

data class TurnCommit(val id: String, val subject: String, val pushed: Boolean)

/** What Git says. [commits] is null when they are not known, and [why] says why. [files]: not committed now; null when not asked. */
data class TurnGit(
    val root: String, val commits: List<TurnCommit>?, val more: Boolean = false, val remote: String = "", val why: String? = null,
    val files: Int? = null, val filesMore: Boolean = false,
)

object TurnProof {
    /** The turns that ended and in which the agent ran something. [over]: the agent is at its prompt. */
    fun turns(items: List<Item>, times: Map<String, Long>, over: Boolean): List<Turn> {
        val out = ArrayList<Turn>()
        var start: UserItem? = null
        var body = ArrayList<Item>()
        fun close(next: UserItem?) {
            val done = next != null || over || (body.lastOrNull { it !is NoteItem } as? TextItem)?.ends == true
            if (done && body.any { it is ToolItem }) {
                out += Turn(body.last().key, start?.let { times[it.key] }, next?.let { times[it.key] }, next == null, tests(body))
            }
        }
        for (it in items) {
            if (it is UserItem) {
                if (it.sending) continue
                close(it)
                start = it
                body = ArrayList()
            } else body += it
        }
        close(null)
        return out
    }

    /** The last run of each test command, in the order they ran. */
    fun tests(items: List<Item>): List<TestRun> {
        val runs = LinkedHashMap<String, TestRun>()
        for (t in items) {
            if (t !is ToolItem || t.kind != "shell") continue
            val command = commandOf(t) ?: continue
            val found = TestCommands.find(command) ?: continue
            val run = read(t, command, found)
            runs.remove(run.command)
            runs[run.command] = run
        }
        return runs.values.toList()
    }

    /** The command as the agent gave it. */
    private fun commandOf(t: ToolItem): String? {
        val o = t.input?.takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return t.input?.takeIf { it.isNotBlank() && !it.startsWith("{") } ?: t.title.removePrefix("$ ").ifBlank { null }
        return when (val c = o.opt("command") ?: o.opt("cmd") ?: o.opt("input")) {
            is JSONArray -> (0 until c.length()).map { c.optString(it) }.filterNot { it == "bash" || it == "-lc" || it == "-c" }.joinToString(" ")
            is String -> c
            else -> null
        }?.ifBlank { null }
    }

    private fun read(t: ToolItem, command: String, found: TestCommands.Found): TestRun {
        val label = redactSecrets(found.text).replace(Regex("\\s+"), " ").trim().let { if (it.length > 120) it.take(120) + "…" else it }
        if (t.state == ToolState.RUNNING) return TestRun(label, null)
        // What was cut off stands in [ToolItem.tests]; the last whole line before the cut is one line further up.
        val lines = t.out.orEmpty().lines().let { if (t.tests != null) it.dropLast(2) + t.tests.lines() else it }
        val s = TestSummary.read(lines.filterNot { it.isNotBlank() && it.trim() in command })
        val exit = t.exit?.takeIf { found.ownsExit }
        val ok = when {
            s?.ok == false || exit != null && exit != 0 -> false
            s?.ok == true || exit == 0 -> true
            else -> null
        }
        return TestRun(label, ok, s?.passed, s?.failed, exit)
    }

    fun git(json: String): TurnGit {
        val o = Changes.answer(json)
        val commits = o.optJSONArray("commits")
        return TurnGit(
            root = redactSecrets(o.optString("root")),
            commits = commits?.let { a -> (0 until a.length()).map { i ->
                a.getJSONObject(i).let { TurnCommit(it.getString("id"), redactSecrets(it.optString("subject")), it.optBoolean("pushed")) }
            } },
            more = o.optBoolean("more"), remote = o.optString("remote"), why = if (o.has("why")) o.optString("why") else null,
            files = if (o.has("files")) o.optInt("files") else null, filesMore = o.optBoolean("files_more"),
        )
    }

    private fun count(n: Int, one: String, more: Boolean = false) = "$n${if (more) "+" else ""} $one${if (n == 1 && !more) "" else "s"}"

    /** "Tests: 18 passed", from the last run. */
    fun testLine(tests: List<TestRun>): String {
        val last = tests.lastOrNull() ?: return "No test run seen"
        val bad = tests.dropLast(1).count { it.ok == false }
        return "Tests: ${last.result}" + if (bad > 0) " (${count(bad, "other run")} failed)" else ""
    }

    fun commitLine(g: TurnGit): String {
        val c = g.commits ?: return "Commits not known"
        if (c.isEmpty()) return if (g.more) "Commits not known" else "No commits"
        val waiting = c.count { !it.pushed }
        val push = when {
            waiting == 0 -> "pushed"
            g.remote == "none" -> "no remote to push to"
            g.remote != "known" -> "not known if pushed"
            waiting == c.size -> "not pushed"
            else -> "$waiting not pushed"
        }
        return "${count(c.size, "commit", g.more)}, $push"
    }

    /** Null for an older turn: Git can't say what was not committed then. */
    fun fileLine(g: TurnGit): String? = g.files?.let { if (it == 0) "nothing left uncommitted" else "${count(it, "file", g.filesMore)} not committed" }
}

/** Finds a test program in a shell command, by the command's own words. */
internal object TestCommands {
    /** [text]: the part that runs the tests. [ownsExit]: the whole command's exit status is this part's. */
    class Found(val text: String, val ownsExit: Boolean)

    private const val PRE = """(?:[\w.~/-]*/)?"""
    private val RUNNER = Regex(
        "^(?:" + listOf(
            """${PRE}(?:pytest|py\.test|jest|vitest|mocha|ctest|rspec|phpunit|tox|nox|ava)\b""",
            """${PRE}python[\d.]*\s+(?:-[A-Za-z]+\s+)*(?:-m\s+(?:pytest|unittest)\b|\S*(?:test_\w*|\w*_tests?|runtests)\.py\b)""",
            """${PRE}cargo\s+(?:\+\S+\s+)?(?:test|nextest\s+run|t)\b""",
            """${PRE}go\s+test\b""",
            """(?:npm|pnpm|yarn|bun)\s+(?:-\S+\s+)*(?:run\s+)?test\b\S*""",
            """${PRE}playwright\s+test\b""",
            """${PRE}gradlew?\s(?:.*\s)?(?!-|\S*(?:compile|assemble|package|process))\S*(?:[tT]est(?!s\b)\w*|check)\b""",
            """${PRE}mvnw?\s(?:.*\s)?(?:test|verify|install|package)\b""",
            """(?:dotnet|swift|mix|deno|bazel|zig\s+build|flutter|dart|composer)\s+test\b""",
            """(?:rake|rails)\s+(?:test|spec)\b""",
            """node\s+(?:-\S+\s+)*--test\b""",
            """(?:make|just)\s+(?:\S+\s+)*(?:[\w-]+[-_])?(?:tests?|check)(?:[-_][\w-]*)?(?=\s|$)""",
            """(?:(?:ba|z|da)?sh\s+(?:-[a-z]+\s+)*)?(?:[\w.~/-]*[/_.-])?(?:run)?tests?(?:[-_][\w-]*)?\.sh\b""",
        ).joinToString("|") + ")",
    )
    private val WRAPPER = Regex(
        """^(?:\w+=(?:"[^"]*"|'[^']*'|\S*)|env|sudo|time|nohup|exec|command|nice(?:\s+-n\s*\d+|\s+-\d+)?|timeout(?:\s+-\S+)*\s+[\d.]+[smh]?|xvfb-run(?:\s+-a)?""" +
            """|(?:uv|poetry|pipenv|hatch|pdm)\s+run|bundle\s+exec|npx(?:\s+-\S+)*|(?:pnpm|yarn|npm)\s+(?:exec|dlx)(?:\s+--)?|bunx)\s+""",
    )
    /** A command that hands its words to another shell or computer. */
    private val CARRIER = Regex("""^(?:docker|podman|kubectl|ssh|(?:ba|z|da)?sh)\s""")
    private val CARRIED = Regex("""(?<![\w./=-])(?:pytest|cargo\s+(?:nextest\s+run|test)|go\s+test|(?:\./)?gradlew?\s[^'"]*?[tT]est\w*|(?:npm|pnpm|yarn)\s+(?:run\s+)?test|python[\d.]*\s+-m\s+(?:pytest|unittest))\b""")
    /** Lists, builds or explains the tests and runs none. */
    private val RUNS_NONE = Regex("""\s(?:--no-run|--collect-only|--co|--help|-h|--version|--dry-run|--list|--list-tests|--listTests|-DskipTests\S*|-Dmaven\.test\.skip\S*)(?=\s|$)""")
    private val HEREDOC = Regex("""<<-?\s*(['"]?)(\w+)\1([^\n]*)\n.*?(?:\n[ \t]*\2[ \t]*(?=\n|$)|$)""", RegexOption.DOT_MATCHES_ALL)

    fun find(command: String): Found? {
        val parts = split(HEREDOC.replace(command.replace("\\\n", " ")) { it.groupValues[3] + "\n" })
        val at = parts.indexOfLast { runs(bare(it.text)) }
        if (at < 0) return null
        val text = bare(parts[at].text)
        return Found(text, ownsExit = at == parts.lastIndex && parts[at].after != "&" && RUNNER.containsMatchIn(text))
    }

    private fun runs(s: String) = !RUNS_NONE.containsMatchIn(s) && (RUNNER.containsMatchIn(s) || CARRIER.containsMatchIn(s) && CARRIED.containsMatchIn(s))

    private fun bare(part: String): String {
        var s = part.trim().trimStart('(', '{', ' ')
        while (true) s = WRAPPER.find(s)?.let { s.substring(it.range.last + 1).trimStart() } ?: return s
    }

    private class Part(val text: String, val after: String)

    /** The commands of a line, split where the shell splits them and not inside quotes. */
    private fun split(s: String): List<Part> {
        val out = ArrayList<Part>()
        var from = 0
        var quote = ' '
        var i = 0
        fun cut(size: Int) {
            if (s.substring(from, i).isNotBlank()) out += Part(s.substring(from, i), s.substring(i, i + size))
            i += size
            from = i
        }
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && quote != '\'' -> i += 2
                quote != ' ' -> { if (c == quote) quote = ' '; i++ }
                c == '"' || c == '\'' -> { quote = c; i++ }
                s.startsWith("&&", i) || s.startsWith("||", i) -> cut(2)
                c == ';' || c == '\n' || c == '|' -> cut(1)
                c == '&' && s.getOrNull(i - 1) != '>' && s.getOrNull(i + 1) != '>' -> cut(1)
                else -> i++
            }
        }
        i = s.length
        if (s.substring(from.coerceAtMost(i)).isNotBlank()) out += Part(s.substring(from), "")
        return out
    }
}

/** Reads the last lines of the test programs it knows. */
internal object TestSummary {
    data class Result(val ok: Boolean, val passed: Int?, val failed: Int?)

    private val COLOR = Regex("\u001B\\[[0-9;]*m")
    private val PYTEST = Regex("""^=*\s*((?:\d+ [a-z]+(?: passed)?(?:, )?)+) in [\d.]+s""")
    private val NO_TESTS = Regex("""^=*\s*no tests ran in """)
    private val UNITTEST = Regex("""^Ran (\d+) tests? in """)
    private val UNITTEST_END = Regex("""^(?:OK|FAILED)(?: \([a-z ]+=\d.*\))?$""")
    private val NAMED = Regex("""([a-z][a-z ]*)=(\d+)""")
    private val CARGO = Regex("""^test result: (ok|FAILED)\. (\d+) passed; (\d+) failed""")
    private val NEXTEST = Regex("""^Summary \[.*\] +\d+(?:/\d+)? tests? run: (.+)$""")
    private val JEST = Regex("""^Tests:?\s+(.*\d.*(?:\d total|\(\d+\)))$""")
    private val FILES = Regex("""^Test (?:Suites:|Files)\s+(\d+) failed""")
    private val MOCHA = Regex("""^(\d+) (passing|failing)\b""")
    private val PLAYWRIGHT = Regex("""^(\d+) (?:(passed) \([\d.]+\w+\)|(failed))$""")
    private val GRADLE = Regex("""^(\d+) tests? completed, (\d+) failed""")
    private val BUILD = Regex("""^(?:\[\w+\] )?BUILD (SUCC|FAIL)""")
    private val MAVEN = Regex("""^(?:\[\w+\] )?Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)$""")
    private val DOTNET = Regex("""^(?:Passed|Failed)!\s+- Failed:\s+(\d+), Passed:\s+(\d+)""")
    private val CTEST = Regex("""^\d+% tests passed, (\d+) tests? failed out of (\d+)""")
    private val RSPEC = Regex("""^(\d+) examples?, (\d+) failures?(.*)""")
    private val PHPUNIT_OK = Regex("""^OK \((\d+) tests?, \d+ assertions?\)""")
    private val PHPUNIT = Regex("""^Tests: (\d+), Assertions: \d+(.*)""")
    private val NODE = Regex("""^(?:#|\u2139) (pass|fail) (\d+)$""")
    private val GO = Regex("""^(?:(ok)\s+\S+\s+(?:[\d.]+s|\(cached\))|FAIL\s+\S+\s+(?:[\d.]+s|\[.+\])|--- FAIL: .*)""")

    private fun number(text: String, word: String) = Regex("""(\d+) $word""").find(text)?.groupValues?.get(1)?.toInt() ?: 0

    /** 2.3.2: a number no count reaches, and no Int may hold. A line with one is not a summary. */
    private val TOO_BIG = Regex("""(?<![\d.])\d{10}""")

    /** All the summaries together, or null when there is none. */
    fun read(output: List<String>): Result? {
        var passed: Int? = null
        var failed: Int? = null
        var good = false
        var bad = false
        fun add(p: Int, f: Int) { passed = (passed ?: 0) + p; failed = (failed ?: 0) + f; if (f > 0) bad = true else good = true }
        var ran: Int? = null
        for (raw in output) {
            val s = COLOR.replace(raw, "").trim()
            if (s.isEmpty() || s.length > 400 || TOO_BIG.containsMatchIn(s)) continue
            fun on(r: Regex, use: (List<String>) -> Unit): Boolean = r.find(s)?.let { use(it.groupValues); true } ?: false
            // "OK" or "FAILED" belongs to the "Ran N tests" above it.
            val n = ran
            if (n != null && UNITTEST_END.containsMatchIn(s)) {
                val of = NAMED.findAll(s).associate { it.groupValues[1] to it.groupValues[2].toInt() }
                val f = (of["failures"] ?: 0) + (of["errors"] ?: 0) + (of["unexpected successes"] ?: 0)
                add((n - f - (of["skipped"] ?: 0)).coerceAtLeast(0), f)
                if (s.startsWith("FAILED")) bad = true
                ran = null
                continue
            }
            on(UNITTEST) { ran = it[1].toInt() } ||
                on(PYTEST) { g -> if (Regex("""\d (?:passed|failed|errors?|skipped)""").containsMatchIn(g[1])) add(number(g[1], "passed"), number(g[1], "failed") + number(g[1], "errors?")) } ||
                on(NO_TESTS) { add(0, 0); bad = true } ||
                on(CARGO) { add(it[2].toInt(), it[3].toInt()); if (it[1] == "FAILED") bad = true } ||
                on(NEXTEST) { add(number(it[1], "passed"), number(it[1], "failed")) } ||
                on(PHPUNIT) { g ->
                    val f = Regex("""(?:Errors|Failures): (\d+)""").findAll(g[2]).sumOf { it.groupValues[1].toInt() }
                    val skipped = Regex("""(?:Skipped|Incomplete): (\d+)""").findAll(g[2]).sumOf { it.groupValues[1].toInt() }
                    add((g[1].toInt() - f - skipped).coerceAtLeast(0), f)
                } ||
                on(JEST) { add(number(it[1], "passed"), number(it[1], "failed")) } ||
                on(FILES) { bad = true } ||
                on(MOCHA) { if (it[2] == "passing") add(it[1].toInt(), 0) else add(0, it[1].toInt()) } ||
                on(PLAYWRIGHT) { if (it[2].isNotEmpty()) add(it[1].toInt(), 0) else add(0, it[1].toInt()) } ||
                on(GRADLE) { add((it[1].toInt() - it[2].toInt()).coerceAtLeast(0), it[2].toInt()) } ||
                on(BUILD) { if (it[1] == "SUCC") good = true else bad = true } ||
                on(MAVEN) { val f = it[2].toInt() + it[3].toInt(); add(it[1].toInt() - f - it[4].toInt(), f) } ||
                on(DOTNET) { add(it[2].toInt(), it[1].toInt()) } ||
                on(CTEST) { add(it[2].toInt() - it[1].toInt(), it[1].toInt()) } ||
                on(RSPEC) { g -> val f = g[2].toInt() + number(g[3], "errors? occurred"); add((g[1].toInt() - g[2].toInt() - number(g[3], "pending")).coerceAtLeast(0), f) } ||
                on(PHPUNIT_OK) { add(it[1].toInt(), 0) } ||
                on(NODE) { if (it[1] == "pass") add(it[2].toInt(), 0) else if (it[2] != "0") add(0, it[2].toInt()) } ||
                on(GO) { if (it[1] == "ok") good = true else bad = true }
        }
        return if (good || bad) Result(!bad, passed, failed) else null
    }
}
