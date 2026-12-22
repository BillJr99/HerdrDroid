package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject

/** One process running in a pane; [cmd] has secret-looking values masked on the computer. */
data class ProcInfo(
    val pid: Int, val ppid: Int, val depth: Int, val name: String, val cmd: String,
    val ageSec: Long, val cpu: Double, val rssKb: Long,
    /** 2.2.8: for a shell Claude Code started, the command it runs (masked like [cmd]), else null. */
    val shell: String? = null,
    /** Process group, 0 when unknown. Rows of one pipeline share it. */
    val pgid: Int = 0,
    /** Parent's group from the same process sample, 0 when unknown. */
    val parentPgid: Int = 0,
    /** 2.2.15: a background shell's terminal output (its Claude task .output file), else null. */
    val output: String? = null,
)

/** A Claude subagent: its own log [file], a title, and whether it wrote in the last two minutes. */
data class SubagentInfo(val id: String, val file: String, val title: String, val updated: Long, val active: Boolean, val kb: Int)

/**
 * A Claude background task: its output [file], what it is, and whether something still writes it. 2.2.15: the
 * whole [command] it runs (masked on the computer), and once it ended Claude's [status] and [exit] code.
 */
data class TaskInfo(val id: String, val file: String, val title: String, val updated: Long, val running: Boolean, val kb: Int,
    val command: String? = null, val status: String? = null, val exit: Int? = null)

/** Everything running under one pane. */
data class WorkInfo(val procs: List<ProcInfo>, val subagents: List<SubagentInfo>, val tasks: List<TaskInfo>,
    val agentOwnedOnly: Boolean = false,
    val reportedBackgroundShells: Int? = null,
    val subagentsVerified: Boolean = false,
    val reportedSubagents: Int? = null,
) {
    val activeSubagents get() = subagents.count { it.active }
    val runningTasks get() = tasks.count { it.running }
    /** A process list alone cannot establish an empty subagent list. */
    fun subagentCount(agent: String?): Int? = when {
        reportedSubagents != null -> maxOf(activeSubagents, reportedSubagents)
        subagentsVerified || subagents.isNotEmpty() -> activeSubagents
        agent.isNullOrBlank() -> 0
        else -> null
    }
    /** Processes other than the pane's shell, a launcher and the agent: what the agent started. */
    fun childProcs(agent: String?): Int = if (agentOwnedOnly) procs.size
        else (protectedPids(this, agent)).let { keep -> procs.count { it.pid !in keep } }

    /** Live agent descendants, excluding known helpers and their descendants. */
    fun activeProcs(agent: String?): List<ProcInfo> {
        if (agentOwnedOnly) return procs
        val root = agentProcess(procs, agent)
        val parents = root?.let { mutableSetOf(it.pid) }
            ?: procs.filter { agent.isNullOrBlank() && it.depth == 0 }.mapTo(mutableSetOf()) { it.pid }
        val runtime = kiroRuntime(procs, agent, root)
        return buildList {
            for (proc in procs) {
                if (proc.pid != root?.pid && proc.ppid in parents && !HELPER.containsMatchIn(proc.cmd)) {
                    parents += proc.pid
                    if (proc.pid !in runtime) add(proc)
                }
            }
        }
    }

    /** The reports can overlap with process observations, so use the largest count. */
    fun shellCount(agent: String?): Int =
        maxOf(jobCount(activeProcs(agent)), runningTasks, reportedBackgroundShells ?: 0)

    /** What is still active: running subagents, running background tasks, and active processes. */
    fun activeCount(agent: String?): Int = (subagentCount(agent) ?: activeSubagents) + shellCount(agent)
}

/**
 * Count top-level jobs, using a distinct PGID even after its leader exits. Siblings inheriting their
 * parent's group count separately. With no parent group, require a live leader as in older samples.
 */
fun jobCount(rows: List<ProcInfo>): Int {
    val pids = rows.mapTo(HashSet()) { it.pid }
    val jobs = HashSet<Int>()
    for (row in rows) {
        if (row.ppid in pids) continue
        val dedicated = row.pgid > 0 && if (row.parentPgid > 0) row.pgid != row.parentPgid else row.pgid in pids
        // PIDs are positive; negative keys identify jobs by group without colliding with a PID.
        jobs.add(if (dedicated) -row.pgid else row.pid)
    }
    return jobs.size
}

/** Long-lived helpers an agent starts on demand. Kept in step with HELPER_RE in transcript.py. */
val HELPER = Regex(
    "language[-_ ]?server|langserver|\\blsp\\b|pyright|pylsp|gopls|rust-analyzer|clangd|jdtls|tsserver|" +
        "eslint_d|biome|\\bmcp\\b|mcp[-_]|[-_]mcp\\b|mcpproxy|watchman|ssh-agent|gpg-agent|dbus-|app-server|codex-code-mode-host|daemon",
    RegexOption.IGNORE_CASE,
)

/** New output of a background task since a byte offset; [start] is where [text] begins in the file. */
data class TailRead(val text: String, val next: Long, val size: Long, val cut: Boolean, val start: Long = -1)

private fun JSONObject.optStr(k: String): String? = if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null

private fun JSONObject.list(k: String): List<JSONObject> = (optJSONArray(k) ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }

fun parseWork(json: String): WorkInfo {
    val o = JSONObject(json.trim())
    if (!o.optBoolean("ok")) throw IllegalStateException(o.optString("why").ifBlank { "That pane's work couldn't be read." })
    val agentOwnedOnly = o.has("active_procs")
    return WorkInfo(
        procs = o.list(if (agentOwnedOnly) "active_procs" else "procs").map {
            ProcInfo(it.optInt("pid"), it.optInt("ppid"), it.optInt("depth"), it.optString("name"), redactCommandText(it.optString("cmd")),
                it.optLong("age"), it.optDouble("cpu"), it.optLong("rss"),
                it.optString("shell").takeIf { s -> s.isNotEmpty() && !it.isNull("shell") }?.let(::redactCommandText),
                it.optInt("pgid"), it.optInt("parent_pgid"), it.optStr("output"))
        },
        subagents = o.list("subagents").map {
            // Titles and commands are masked here too (codex final review P1 2): the list, the reader's header and
            // the Markdown export all take the title from these rows.
            SubagentInfo(it.optString("id"), it.optString("file"), redactSecrets(it.optString("title")), it.optLong("updated"), it.optBoolean("active"), it.optInt("kb"))
        },
        tasks = o.list("tasks").map {
            // A task title with no description is its command: masked like the command field, never more weakly
            // (--token VALUE, --password VALUE; final review round 2).
            TaskInfo(it.optString("id"), it.optString("file"), redactCommandText(it.optString("title")), it.optLong("updated"), it.optBoolean("running"), it.optInt("kb"),
                it.optStr("command")?.let(::redactCommandText), it.optStr("status"), if (it.has("exit") && !it.isNull("exit")) it.optInt("exit") else null)
        },
        agentOwnedOnly = agentOwnedOnly,
        subagentsVerified = o.optBoolean("subagents_verified"),
    )
}

fun parseWorkCounts(json: String): Map<String, Int> = parseCounts(json, "counts")

/** Subagents plus background tasks still running, per pane. */
fun parseBusyCounts(json: String): Map<String, Int> = parseCounts(json, "busy")

private fun parseCounts(json: String, key: String): Map<String, Int> {
    val o = JSONObject(json.trim())
    if (!o.optBoolean("ok")) return emptyMap()
    val c = o.optJSONObject(key) ?: return emptyMap()
    return c.keys().asSequence().associateWith { c.optInt(it) }
}

fun parseTail(json: String): TailRead {
    val o = JSONObject(json.trim())
    if (!o.optBoolean("ok")) throw IllegalStateException(o.optString("why").ifBlank { "That output couldn't be read." })
    return TailRead(o.optString("text"), o.optLong("next"), o.optLong("size"), o.optBoolean("cut"), o.optLong("start", -1))
}

/**
 * The pids that never get a Stop button: the agent's own process and everything above it (the
 * pane's shell, a launcher). The agent's process is the shallowest one whose program name has the
 * agent's name in it, or else whose command line does (not counting a launcher script).
 * A pane without an agent protects only its shell.
 */
fun protectedPids(work: WorkInfo, agent: String?): Set<Int> {
    if (work.agentOwnedOnly) return emptySet()
    val byPid = work.procs.associateBy { it.pid }
    // The pane's shell and any launcher (agent-startup.py) are never work.
    val roots = work.procs.filter { it.depth == 0 || it.cmd.contains("agent-startup") }.map { it.pid }.toMutableSet()
    val agentProc = agentProcess(work.procs, agent)
    roots += kiroRuntime(work.procs, agent, agentProc)
    var cur: ProcInfo? = agentProc
    while (cur != null) {
        roots += cur.pid
        cur = byPid[cur.ppid]
    }
    return roots
}

// Older servers supply the entire tree. Keep Kiro's resident processes out of the stop menu.
private fun kiroRuntime(procs: List<ProcInfo>, agent: String?, root: ProcInfo?): Set<Int> {
    if (root == null || ruleAgent(agent) != "kiro") return emptySet()
    fun ProcInfo.bundled(program: String) = name == program &&
        Regex("""(?:.*/)?kiro-cli/(?:runtime/[^/]+/)?$program""").matches(cmd.substringBefore(' '))
    val bun = procs.filter { it.ppid == root.pid && it.bundled("bun") }.mapTo(mutableSetOf()) { it.pid }
    return bun + procs.filter { it.ppid in bun && it.bundled("node") }.map { it.pid }
}

private fun agentProcess(procs: List<ProcInfo>, agent: String?): ProcInfo? {
    if (agent.isNullOrBlank()) return null
    val a = ruleAgent(agent) ?: return null
    // A helper the agent left running (Codex's app server, say) is never taken for the agent itself.
    val ok = procs.filter { !HELPER.containsMatchIn(it.cmd) }
    // A whole word, as in transcript.py (1.3.0): "pi" is not pip or pigz; "kiro-cli" still matches kiro.
    val word = Regex("(?<![a-z0-9])" + Regex.escape(a) + "(?![a-z0-9])")
    return ok.filter { word.containsMatchIn(it.name.lowercase()) }.minByOrNull { it.depth }
        ?: ok.filter { a != "claude" && word.containsMatchIn(it.cmd.lowercase()) && !it.cmd.contains("agent-startup") }
            .minByOrNull { it.depth }
}

fun ageText(sec: Long): String = when {
    sec < 60 -> "${sec}s"
    sec < 3600 -> "${sec / 60}m"
    sec < 86400 -> "${sec / 3600}h ${(sec % 3600) / 60}m"
    else -> "${sec / 86400}d ${(sec % 86400) / 3600}h"
}

/** A folder's git state for its card: branch, changed files, commits ahead of and behind upstream. */
data class GitInfo(val branch: String?, val changed: Int, val ahead: Int, val behind: Int)

fun parseGit(json: String): Map<String, GitInfo> {
    val o = JSONObject(json.trim())
    if (!o.optBoolean("ok")) return emptyMap()
    val g = o.optJSONObject("git") ?: return emptyMap()
    return g.keys().asSequence().associateWith { k ->
        val i = g.getJSONObject(k)
        GitInfo(i.optString("branch").takeIf { !i.isNull("branch") && it.isNotBlank() }, i.optInt("changed"), i.optInt("ahead"), i.optInt("behind"))
    }
}

/** One search result: the agent, its session ([ref], in [db] for SQLite agents), and the matching text. */
data class SearchHit(val agent: String, val ref: String, val db: String?, val whenSec: Long, val title: String?, val snippet: String)

fun parseSearch(json: String): List<SearchHit> {
    val o = JSONObject(json.trim())
    if (!o.optBoolean("ok")) throw IllegalStateException(o.optString("why").ifBlank { "The search failed." })
    return o.list("hits").map {
        SearchHit(
            it.optString("agent"), it.optString("ref"), it.optString("db").takeIf { d -> d.isNotBlank() && !it.isNull("db") },
            it.optLong("when"), it.optString("title").takeIf { t -> t.isNotBlank() && !it.isNull("title") }, it.optString("snippet"),
        )
    }
}

/** A shell count explicitly reported by Claude's live composer footer. */
internal fun visibleBackgroundShellCount(agent: String?, screen: String): Int? {
    if (!agent.equals("claude", true)) return null
    val rows = stripAnsi(screen).lines().map { it.trimEnd() }.filter { it.isNotBlank() }
    val minIdx = maxOf(0, rows.size - 13)
    val modeIdx = (rows.lastIndex downTo minIdx).firstOrNull { rows[it].trimEnd().endsWith("· ↓ to manage") } ?: return null
    if (modeIdx < 3) return null
    val tail = rows.subList(modeIdx + 1, rows.size)
    if (tail.any { val t = it.trimStart(); !(t.startsWith("●") || t.startsWith("◯") || t.startsWith("⎿") || t.startsWith("·")) }) return null
    if (!workComposerRule.matches(rows[modeIdx - 1].trim()) ||
        !rows[modeIdx - 2].trimStart().startsWith("❯") ||
        !workComposerRule.matches(rows[modeIdx - 3].trim())) return null
    return claudeBackgroundShellCount(rows[modeIdx])?.takeIf { it > 0 }
}

private val workComposerRule = Regex("─{20,}")
private val AGY_FOOTER_SUBAGENTS = Regex("""(?:^\?\s+for\s+shortcuts\b|esc\s+to\s+cancel\b|·\s+(?:minimal|low|medium|high|xhigh|max)\s+·).*·\s+(\d+)\s+subagent(?:\(s\)|s)?\s*$""", RegexOption.IGNORE_CASE)

/** 2.2.13: Agy prints its running subagent count on the right side of its bottom footer ("... · 1 subagent(s)"). */
internal fun visibleSubagentCount(agent: String?, screen: String): Int? {
    if (ruleAgent(agent) !in setOf("agy", "antigravity")) return null
    val rows = stripAnsi(screen).lines().map { it.trim() }.filter { it.isNotBlank() }.takeLast(3)
    for (row in rows.asReversed()) {
        val count = AGY_FOOTER_SUBAGENTS.find(row)?.groupValues?.get(1)?.toIntOrNull()
        if (count != null) return count.takeIf { it > 0 }
    }
    return null
}

/** Agents whose live viewport footer reports background shells or subagents. */
internal fun hasVisibleWorkFooter(agent: String?): Boolean =
    ruleAgent(agent) in setOf("claude", "agy", "antigravity")

/** Work belongs to the occupying terminal and session, as well as its pane ID. */
internal fun Pane.sameWorkIdentity(other: Pane): Boolean = !isProbe && !other.isProbe && sameOccupant(this, other)
