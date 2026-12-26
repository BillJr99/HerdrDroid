package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.sameCardOccupant

import com.billmongan.herdrdroid.plugins.pluginCommand
import com.billmongan.herdrdroid.board.BoardCommand
import com.billmongan.herdrdroid.board.BoardEndpoint
import com.billmongan.herdrdroid.board.BoardInventory
import com.billmongan.herdrdroid.board.parseBoardInventory
import com.billmongan.herdrdroid.providerusage.PROVIDER_USAGE_MAX_BYTES
import com.billmongan.herdrdroid.providerusage.PROVIDER_USAGE_READ_COMMAND
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.TranscriptRead
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The computer had no free channel (sshd takes 10 sessions on one connection): nothing ran, and the link is fine. */
internal const val NO_CHANNEL = -3

/** Single-quotes a value for the remote shell. */
fun shq(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

/**
 * A program path from the server settings as one shell word (1.3.0, from a code review: it went
 * into every command unquoted, so a space or a ";" in it broke or ran as a command). "~/" stays
 * the home folder.
 */
fun programPath(p: String): String =
    if (p == "~") "\"\$HOME\"" else if (p.startsWith("~/")) "\"\$HOME\"/" + shq(p.removePrefix("~/")) else shq(p)

private val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007]*\u0007|\u001B[()][A-Z0-9]")

/**
 * Pane text without its styles. 2.1.1: Claude Code (2.1.329) marks the current tab of its
 * multi-question bar only by colour, so a styled bar row keeps that mark as [TAB_CURRENT_MARK]
 * before the current tab's box ([markCurrentTab]); [parseTabBar] reads it. Every other row, and a
 * plain read, comes out as before.
 */
fun stripAnsi(s: String): String {
    if (s.indexOf('\u001B') < 0) return s
    if ((s.indexOf('←') < 0 || s.indexOf('→') < 0) && !SGR_REVERSE.containsMatchIn(s)) return ANSI.replace(s, "")
    val rows = s.split('\n')
    if (rows.none(::tabBarCandidate)) return ANSI.replace(s, "")
    return ANSI.replace(rows.joinToString("\n") { row -> if (tabBarCandidate(row)) markCurrentTab(row) ?: row else row }, "")
}

/**
 * Untrusted terminal read boundary: drop any pre-existing internal [TAB_CURRENT_MARK]
 * before [stripAnsi] derives a fresh focus mark from genuine ANSI styles.
 */
internal fun stripUntrustedAnsi(raw: String): String =
    stripAnsi(raw.replace(TAB_CURRENT_MARK.toString(), ""))

/**
 * Zero-width word joiner: the current tab of Claude's question bar, kept from a styled read
 * (2.1.1). It draws as nothing, so a screen shown with it looks the same.
 */
internal const val TAB_CURRENT_MARK = '\u2060'

private fun tabBarCandidate(row: String): Boolean =
    row.indexOf('\u001B') >= 0 && row.indexOf('←') >= 0 && row.indexOf('→') >= 0 && row.any { it in "☐☒✔✓☑" } ||
        (SGR_REVERSE.containsMatchIn(row) && plainAskBar(ANSI.replace(row, "")))

/**
 * Terminal glyphs that the app's fonts lack, mapped to plain ones. Android draws a missing glyph
 * from a fallback font, and some come out as emoji: Claude's "⏵⏵ auto mode on" showed a
 * pause-like sign, and its "⏸ plan mode on" a pause emoji.
 */
private val GLYPHS = listOf(
    "\u23F5\u23F5" to "\u00BB", // ⏵⏵ -> »
    "\u23F5" to "\u203A", // ⏵ -> ›
    "\u23F8" to "\u2016", // ⏸ -> ‖
    "\u23EF" to "\u00BB", // ⏯ -> »
    "\u23F9" to "\u25A0", // ⏹ -> ■
)

/** Pane text as the phone shows it: no ANSI codes, and only glyphs the app's fonts can draw. */
fun forPhone(s: String): String = GLYPHS.fold(stripUntrustedAnsi(s)) { acc, (from, to) -> acc.replace(from, to) }

/** Every herdr action the app performs, as one command line over SSH. */
/**
 * Which herdr a computer runs: the herdr TUI's server (`herdr`), or herdr-core (`hc`, the server
 * behind Herdr App). The two don't share agents; a server in the app talks to one of them.
 */
enum class Backend { TUI, CORE }

/** What a computer has: which herdr is installed and which one's server is running. */
/** herdr's own pane count in a list read, and how many of them this app parsed (2.2.5). */
data class PaneListCounts(val raw: Int, val parsed: Int)
internal data class PaneSnapshot(val panes: List<Pane>, val complete: Boolean)

/** One parsed pane list read (2.2.5). */
data class TuiPaneList(val panes: List<Pane>, val raw: Int)

private const val TABS_MARK = "@@herdrdroid-tabs@@"

data class Detected(val tuiInstalled: Boolean, val tuiRunning: Boolean, val coreInstalled: Boolean, val coreRunning: Boolean, val hcPath: String?)

class Herdr internal constructor(
    internal val ssh: HerdrSsh, herdrPath: String, val backend: Backend, hcPath: String?,
    internal val commands: Commands?,
) {
    constructor(ssh: HerdrSsh, herdrPath: String, backend: Backend = Backend.TUI, hcPath: String? = null) :
        this(ssh, herdrPath, backend, hcPath, null)

    /** 2.2.6: the connection this client runs on, so a failure can be matched to it. */
    internal val transport: HerdrSsh get() = ssh

    /**
     * Where pane lists are parsed (2.3.5 step 3). Tests swap in a recorder; the app parses
     * off the main thread while state is still written where the caller runs.
     */
    internal var parseDispatcher: CoroutineDispatcher = Dispatchers.Default

    internal interface Commands {
        val connection: Any?
        suspend fun bulk(command: String): com.billmongan.herdrdroid.ssh.ExecResult
        suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): com.billmongan.herdrdroid.ssh.ExecResult
        suspend fun beforeAdmit(command: String, expectedConnection: Any?) {}
        suspend fun input(command: String, input: ByteArray, expectedConnection: Any): com.billmongan.herdrdroid.ssh.ExecResult =
            error("Unexpected command with stdin")

        /** The transcript reader's follow mode. Production uses [HerdrSsh.execStream]. */
        suspend fun follow(command: String, input: ByteArray, onLine: suspend (String) -> Unit): Int =
            error("Unexpected follow")

        /** A program at a terminal of its own. Production uses [HerdrSsh.execTerminal]. */
        suspend fun terminal(command: String, expectedConnection: Any, typed: kotlinx.coroutines.channels.ReceiveChannel<String>, onText: (String) -> Unit): Int =
            error("Unexpected terminal")
    }
    // The path is the user's setting; "~" stays unquoted so the remote shell expands it.
    // Left at the default, herdr is looked up the way hc is: on the PATH, else in ~/.local/bin, where
    // its installer puts it (a non-interactive SSH shell often lacks ~/.local/bin on the PATH).
    internal val herdr = herdrPath.trim().let { p ->
        if (p.isBlank() || p == "herdr") "\"\$(command -v herdr || echo \"\$HOME/.local/bin/herdr\")\"" else programPath(p)
    }
    private val hc = hcPath?.takeIf { it.isNotBlank() }?.let(::shq) ?: "\"\$(command -v hc || echo \"\$HOME/.local/bin/hc\")\""
    internal val core get() = backend == Backend.CORE

    internal fun cmd(vararg args: String) = herdr + " " + args.joinToString(" ") { shq(it) }
    internal fun hcCmd(vararg args: String) = hc + " " + args.joinToString(" ") { shq(it) }

    /** herdr-core has no way to rename a terminal, so the app hides Rename there. */
    val canRename: Boolean get() = !core

    /**
     * The system python3 by its absolute path when it is there: a non-interactive SSH command
     * doesn't read ~/.bashrc, and `python3` on an interactive PATH may be a virtualenv's.
     */
    internal val PY = "\"\$([ -x /usr/bin/python3 ] && echo /usr/bin/python3 || echo python3)\""

    /**
     * The transcript reader sent compressed (about a quarter of its size): python3 inflates it
     * from standard input and runs it, with the same arguments as before.
     */
    internal val PYZ = "$PY -c 'import sys,zlib;exec(compile(zlib.decompress(sys.stdin.buffer.read()),\"transcript.py\",\"exec\"))'"
    private var zFrom: ByteArray? = null
    private var zTo: ByteArray? = null

    internal fun z(script: ByteArray): ByteArray {
        if (zFrom === script) return zTo!!
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(9)).use { it.write(script) }
        return out.toByteArray().also { zFrom = script; zTo = it }
    }

    internal val connectionIdentity: Any? get() = if (commands == null) ssh.connectionIdentity else commands.connection

    /**
     * 2.2.6: a command on the send lane that changes something on the computer (types text, presses
     * keys, closes a tab). Only these mark the action's [com.billmongan.herdrdroid.ssh.SendTrace] as
     * started, so a guard read earlier in the same action never makes a send look already sent.
     */
    internal suspend fun runWrite(command: String, timeoutSeconds: Long = 30, expectedConnection: Any? = null, permit: WritePermit? = null): String =
        kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.WriteCommand.MARK) { runNow(command, timeoutSeconds, expectedConnection, permit) }

    /** 2.2.8: a write whose exit and output the caller reads itself (the bound send's markers). */
    internal suspend fun runWriteResult(command: String, expectedConnection: Any?, permit: WritePermit?,
        timeoutSeconds: Long = 30): com.billmongan.herdrdroid.ssh.ExecResult =
        kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.WriteCommand.MARK) {
            commands?.let { permit.admit(); it.immediate(command, timeoutSeconds, expectedConnection) }
                ?: ssh.execNow(command, timeoutSeconds, expectedConnection, permit)
        }

    /** A command on the send lane: it doesn't wait behind reads. */
    internal suspend fun runNow(command: String, timeoutSeconds: Long = 30, expectedConnection: Any? = null, permit: WritePermit? = null): String {
        // The test seam claims the permit itself, so fakes see the same no-write-after-revoke rule.
        val r = commands?.let { permit.admit(); it.immediate(command, timeoutSeconds, expectedConnection) }
            ?: ssh.execNow(command, timeoutSeconds, expectedConnection, permit)
        if (r.exit != 0) {
            val msg = r.terminalFailureMessage()
            throw HerdrError(msg, r.exit)
        }
        return r.out
    }

    /**
     * Streams what the agent adds to its log, for up to [seconds]: the reader's follow mode checks
     * about three times a second and prints a line whenever something changed. Returns when the
     * stream ends; [onRead] gets each read.
     */
    suspend fun followTranscript(pane: Pane, cursor: String, script: ByteArray, seconds: Int, onRead: suspend (TranscriptRead) -> Unit) {
        val agent = pane.agent ?: return
        val live = Transcript.withLive(cursor, pane.id, pane.namedSession, pane.chain)
        val command = "$PYZ __follow__ ${shq(agent)} ${shq(pane.cwd)} ${shq(live)} $seconds"
        val scriptBytes = z(script)
        val deliver: suspend (String) -> Unit = { line ->
            runCatching { Transcript.parseRead(line).readIn(pane) }.getOrNull()?.let { onRead(it) }
        }
        val seam = commands
        if (seam != null) seam.follow(command, scriptBytes, deliver) else ssh.execStream(command, scriptBytes, onLine = deliver)
    }

    /**
     * 2.2.20: runs `pane_stream.py` ([script]) for up to [seconds] on its own channel: one line per changed pane to
     * [onLine], leaving out the rows whose digests are in [known]. It ends an earlier one of the same [phone]. Returns its exit status, or [NO_CHANNEL].
     */
    suspend fun streamPanes(seconds: Int, slow: Int, known: Map<String, String>, phone: String, script: ByteArray, over: Any? = null, onLine: suspend (String) -> Unit): Int {
        val command = "$PYZ __panes__ $seconds $slow ${shq(JSONObject(known).toString())} ${shq(phone)}"
        return commands?.follow(command, z(script), onLine) ?: ssh.execStream(command, z(script), over, onLine)
    }

    internal suspend fun run(command: String): String {
        val r = commands?.bulk(command) ?: ssh.exec(command)
        if (r.exit != 0) {
            val msg = (r.err.ifBlank { r.out }).trim().lines().lastOrNull { it.isNotBlank() } ?: "exit ${r.exit}"
            throw HerdrError(msg, r.exit)
        }
        return r.out
    }

    /**
     * Each pane's status as herdr itself reported it in the last [panes] read, before the app's own
     * screen promotion (2.1.4): herdr's waits match herdr's state, not the shown one.
     */
    @Volatile var herdrStates: Map<String, Status> = emptyMap()
        private set

    /** 2.2.33: the pane stream saw herdr give [pane] another status since that read. */
    internal fun turned(pane: String, status: Status) = synchronized(statesLock) {
        turns[pane] = ++turnCount to status
        herdrStates = herdrStates + (pane to status)
    }
    private val statesLock = Any()
    private var turnCount = 0L
    /** The last turn of each pane, numbered in the order they were seen: a list read that began before one doesn't take it back. */
    private val turns = HashMap<String, Pair<Long, Status>>()

    /** The last pane list read, for a follow-up read on the same connection. */
    @Volatile var panes0Cache: List<Pane> = emptyList()
        private set

    /**
     * 2.2.5: what the last pane list read gave, for the diagnostic log: herdr's own count (raw) and
     * how many parsed. Null before the first read.
     */
    @Volatile var lastListCounts: PaneListCounts? = null
        private set

    /** 2.2.6: the read is named "list-read" in the diagnostic log. */
    suspend fun panes(): List<Pane> = paneSnapshot().panes

    internal val paneQuotaSource = PaneQuotaSource({ connectionIdentity }, { command, connection ->
        commands?.immediate(command, QUOTA_TIMEOUT_SECONDS, connection)?.let { it.exit to it.out.toByteArray() }
            ?: kotlinx.coroutines.withTimeoutOrNull(QUOTA_TIMEOUT_SECONDS * 1_000) {
                ssh.execBytes(command, QUOTA_TIMEOUT_SECONDS, QUOTA_OUTPUT_LIMIT, expectedConnection = connection)
            } ?: (-2 to ByteArray(0))
    })

    internal suspend fun tuiPaneList(withHolds: Boolean = false): TuiPaneList {
        // Panes and tab labels in one round trip; a tab list failure only loses the labels.
        // 2.2.5: the pane list's own exit status comes back after the marker. Before, the line's
        // status was the tab list's (always 0), so a failed pane list reached the parser as empty
        // text and its error was lost.
        val projection = if (withHolds) "; printf '\\n$HOLDS_MARK\\n'; $PY -IB -c ${shq(PANE_HOLD_SCRIPT)} 2>/dev/null || true" else ""
        return parseTuiPaneList(run(paneTabListCommand() + projection))
    }

    /** The holds last read, for a list whose hold file could not be read (2.2.32): kept a few minutes, since one may be lifted unseen. */
    @Volatile private var lastHolds: Map<String, PaneQuotaHold>? = null

    internal suspend fun panesRead(): PaneSnapshot {
        if (core) {
            val panes = corePanes(run(hcCmd("ls", "--json")))
            lastListCounts = PaneListCounts(panes.size, panes.size)
            return PaneSnapshot(panes, complete = false)
        }
        val turnsBefore = synchronized(statesLock) { turnCount }
        val read = tuiPaneList(withHolds = true)
        lastListCounts = PaneListCounts(read.raw, read.panes.size)
        val list = read.panes
        // herdr doesn't always mark a Claude question dialog (AskUserQuestion) as blocked, so the
        // bottom of each Claude pane that isn't already waiting is checked for the dialog's footer.
        // 2.1.1: the read is long enough to reach past the blank rows a short conversation leaves
        // under a fullscreen dialog (showsQuestionDialog looks at the last rows with text), and
        // Claude's sessions list with a session awaiting input counts as needing you too.
        // 2.1.2: herdr skips screen detection for OpenCode and calls a pane with a permission dialog
        // done or idle, so those panes are read in the same round trip and marked for display only.
        // 2.3.5 step 3: the screen parsing below is the list read's heavy CPU work (a freeze with
        // much free memory). Heavy screens run on [parseDispatcher] while the state writes
        // afterwards run where the caller runs; the turn check still drops a read a newer turn
        // overtook. Small screens stay inline, so a caller draining only the main thread still
        // sees the result (2.3.5 review 2 A).
        // 2.2.0: an OpenCode pane herdr calls blocked is read too, to tell a real dialog from a stale block.
        val askable = screenAskable(list) + list.filter { isOpenCode(it.agent) && it.status == Status.NEEDS_YOU } +
            updateReadable(list)
        val tails = if (askable.isEmpty()) emptyMap() else {
            runCatching { previews(askable.map { it.id }, CLAUDE_STATUS_READ_LINES) }.getOrDefault(emptyMap())
        }
        val marked = if (askable.isEmpty()) list else try {
            val check: () -> List<Pane> = {
                // 2.2.5: a screen this app can't read must not cost the whole list; herdr's states stand.
                markScreenNeedsYou(list, tails.mapValues { it.value.tail })
            }
            if (tails.values.sumOf { it.tail.length } > 32 * 1024) withContext(parseDispatcher) { check() }
            else check()
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (e: Exception) {
            com.billmongan.herdrdroid.diag.DiagLog.log("link", "stage=parse result=screen-check-skipped error=${e.javaClass.simpleName}")
            list
        }
        synchronized(statesLock) {
            herdrStates = list.associate { p -> p.id to (turns[p.id]?.takeIf { it.first > turnsBefore }?.second ?: p.status) }
        }
        val order = listOf(Status.NEEDS_YOU, Status.WORKING, Status.DONE, Status.IDLE, Status.UNKNOWN)
        panes0Cache = marked
        return PaneSnapshot(marked.sortedWith(compareBy({ order.indexOf(it.status) }, { it.id })),
            complete = read.raw == read.panes.size)
    }

    /**
     * The pane list and tab list from one [panes] read (2.2.5, separated out so herdr 0.9.5's real
     * output can be tested). A pane list that failed throws [HerdrError] with its exit status. A
     * line printed before the JSON is skipped, and one pane herdr reports in a shape this app can't
     * read is left out instead of losing the whole list.
     */
    internal fun parseTuiPaneList(both: String): TuiPaneList {
        val paneText = both.substringBefore(TABS_MARK)
        val after = both.substringAfter(TABS_MARK, "")
        val statusWord = after.substringBefore('\n').trim()
        val status = statusWord.toIntOrNull()
        if (status != null && status != 0) throw HerdrError("herdr pane list exited $status", status)
        val tabsText = if (status != null) after.substringAfter('\n', "") else after
        val marker = "\n$HOLDS_MARK\n"
        val holds = paneHolds(tabsText.substringAfter(marker, ""), java.time.Instant.now())?.also { lastHolds = it }
            ?: lastHolds?.takeIf { last -> last.isNotEmpty() && last.values.all { it.observed.plusSeconds(HOLDS_KEPT_SECONDS) > java.time.Instant.now() } }
        val holdsRead = holds != null
        val labels = runCatching {
            val tabs = JSONObject(tabsText.substringBefore(marker).trim()).getJSONObject("result").getJSONArray("tabs")
            (0 until tabs.length()).associate { tabs.getJSONObject(it).let { t -> t.optString("tab_id") to t.optString("label") } }
        }.getOrDefault(emptyMap())
        val start = paneText.indexOf('{')
        if (start < 0) throw HerdrError("herdr pane list printed no JSON", -4)
        val arr = JSONObject(paneText.substring(start)).getJSONObject("result").getJSONArray("panes")
        val panes = (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val p = arr.getJSONObject(i)
                val tab = labels[p.optString("tab_id")].orEmpty()
                val nickname = if (p.isNull("label")) "" else p.optString("label")
                val pane = tuiPane(p, nickname.ifBlank { tab })
                if (tab.isNotBlank() && tab != pane.tabLabel) pane.copy(serverTabLabel = tab, holdsRead = holdsRead) else if (holdsRead) pane.copy(holdsRead = true) else pane
            }.getOrNull()
        }
        if (holds.isNullOrEmpty() || arr.length() != panes.size) return TuiPaneList(panes, arr.length())
        // A pane nickname is not a tab identity. Never guess between duplicate labels or split panes.
        val labelCounts = labels.values.groupingBy { it }.eachCount()
        val paneCounts = panes.groupingBy { it.tabId }.eachCount()
        val matched = panes.map { pane ->
            val tab = labels[pane.tabId]
            val hold = tab?.let { holds[it] }
            if (hold != null && pane.agent != null && !pane.isProbe && labelCounts[tab] == 1 && paneCounts[pane.tabId] == 1)
                pane.copy(quotaHold = hold) else pane
        }
        return TuiPaneList(shareAgentHolds(matched), arr.length())
    }

    private fun tuiPane(p: JSONObject, tabLabel: String = panes0Cache.firstOrNull {
        it.id == p.optString("pane_id") && it.tabId == p.optString("tab_id") &&
            it.terminalId != null && it.terminalId == p.optString("terminal_id")
    }?.tabLabel.orEmpty()): Pane {
        val agent = p.optString("agent").takeIf { !p.isNull("agent") && it.isNotBlank() }?.let(::canonicalAgent)
            ?: titleAgent(p.optString("terminal_title_stripped"))
            ?: agentFromTabLabel(tabLabel)
        return Pane(
            id = p.getString("pane_id"),
            tabId = p.optString("tab_id"),
            workspaceId = p.optString("workspace_id"),
            agent = agent,
            tabLabel = tabLabel,
            status = when (p.optString("agent_status")) {
                "blocked" -> Status.NEEDS_YOU
                "working" -> Status.WORKING
                "done" -> Status.DONE
                "idle" -> Status.IDLE
                else -> Status.UNKNOWN
            },
            title = p.optString("terminal_title_stripped"),
            cwd = p.optString("foreground_cwd", p.optString("cwd")),
            sessionId = p.optJSONObject("agent_session")?.let { session ->
                val reported = p.optString("agent")
                session.optString("value").takeIf {
                    session.optString("kind") == "id" && reported.isNotBlank() &&
                        session.optString("agent") == reported && it.isNotBlank() && !session.isNull("value")
                }
            // Junie 26.12.1: herdr's hooks report the session in tokens.bill_session, not agent_session.
            } ?: "junie".takeIf { agent == "junie" }?.let {
                p.optJSONObject("tokens")?.optString("bill_session")?.takeIf { it.isNotBlank() }
            },
            sessionLog = p.optJSONObject("agent_session")?.takeIf { it.optString("kind") == "path" && it.optString("agent") == p.optString("agent") }
                ?.optString("value")?.takeIf { it.endsWith(".jsonl") },
            focused = p.optBoolean("focused", false),
            // 2.2.20: herdr says working for Claude's background agents too; its title shows "✳" then, a spinner in a turn.
            backgroundBusy = agent == "claude" && p.optString("agent_status") == "working" && p.optString("terminal_title").startsWith("✳ "),
            scrollOffset = p.optJSONObject("scroll")?.takeIf { it.has("offset_from_bottom") }?.optInt("offset_from_bottom"),
            terminalId = p.opt("terminal_id")?.takeUnless { it == JSONObject.NULL }?.toString()?.takeIf { it.isNotBlank() },
        )
    }

    internal fun relayPort(script: ByteArray): PromptRelayPort = object : PromptRelayPort {
        override val owner get() = this@Herdr
        override val connectionIdentity get() = this@Herdr.connectionIdentity
        // 2.2.2: a scrolled-back pane comes back with its offset, so the relay can say so (SCROLLED) instead of "not reachable".
        override suspend fun pane(id: String, connection: Any) = relayPane(id, connection) { occupants[id] = it }
        /** 2.2.19: each pane's occupant digest, from the same reply as [pane]'s last read of it. */
        private val occupants = java.util.concurrent.ConcurrentHashMap<String, String>()
        override suspend fun viewport(id: String, connection: Any) =
            runNow(cmd("pane", "read", id, "--source", "visible", "--format", "ansi"), 5, connection)
        override suspend fun settled(pane: Pane, viewport: String, connection: Any, allowed: () -> Boolean) =
            withoutProvenSuggestion(pane, viewport, connection, allowed)
        override suspend fun noticeHistory(pane: Pane, cursor: String, connection: Any): TranscriptRead? =
            this@Herdr.noticeHistory(pane, cursor, script, connection)

        override suspend fun hasWork(pane: Pane, connection: Any): Boolean {
            val arg = org.json.JSONArray(listOf(listOf(pane.id, pane.agent.orEmpty(), pane.cwd, pane.sessionId.orEmpty()))).toString()
            val command = "$PYZ __workcounts__ ${shq(arg)}"
            val input = z(script)
            val r = commands?.input(command, input, connection) ?: ssh.execInput(command, input, 8, connection)
            if (r.exit != 0) return true
            // Missing or malformed evidence is not an idle result.
            val counts = JSONObject(r.out)
            return !counts.optBoolean("ok") || counts.optJSONObject("busy")?.opt(pane.id) != 0
        }
        override suspend fun send(pane: Pane, text: String, connection: Any) =
            sendMessage(pane, text, allowTerminalFallback = false, expectedConnection = connection, clearBashMode = false)
        // The permit is checked by the SSH transport after it has the connection (2.0.1 finding 4).
        override suspend fun send(pane: Pane, text: String, connection: Any, permit: WritePermit) =
            sendPermitted(pane, text, connection, permit)
        // 2.2.2: Force Send's prompt to a working agent, still herdr's agent prompt (it reaches a working agent), never --force.
        override suspend fun sendForced(pane: Pane, text: String, connection: Any, permit: WritePermit) =
            sendMessage(pane, text, allowTerminalFallback = false, expectedConnection = connection, permit = permit, busyOk = true, clearBashMode = false)
        override suspend fun sendRelayed(pane: Pane, text: String, connection: Any, permit: WritePermit, force: Boolean) =
            sendMessage(pane, text, allowTerminalFallback = false, expectedConnection = connection, permit = permit, busyOk = force,
                occupant = occupants[pane.id], clearBashMode = false)
        // 2.2.7: a message too long to type, as a checked file in this computer's inbox.
        override suspend fun upload(name: String, bytes: ByteArray, connection: Any) = uploadVerified(name, bytes, connection)
    }

    /** No tab list, status enrichment, bulk lock, or reconnect during a card tap. */
    internal suspend fun cardPane(id: String, connection: Any): Pane? {
        if (core) return corePanes(runNow(hcCmd("ls", "--json"), 5, connection)).singleOrNull { it.id == id }
        val p = JSONObject(runNow(cmd("pane", "get", id), 5, connection)).getJSONObject("result").getJSONObject("pane")
        return tuiPane(p).takeIf { it.id == id && p.optJSONObject("scroll")?.opt("offset_from_bottom") == 0 }
    }

    /**
     * 2.2.7 (the user, "check right before send"): [cardPane] with its occupant digest
     * ([cardOccupantDigest], from the same `pane get` reply [CARD_SEND_CHECK] reads on the
     * computer). herdr-core has no such reply: the digest is null there.
     */
    internal suspend fun cardPaneGuarded(id: String, connection: Any): Pair<Pane, String?>? {
        if (core) return cardPane(id, connection)?.let { it to null }
        return guardedPane(id, runNow(cmd("pane", "get", id), 5, connection))
    }

    private fun guardedPane(id: String, details: String): Pair<Pane, String?>? {
        val p = JSONObject(details).getJSONObject("result").getJSONObject("pane")
        val pane = tuiPane(p).takeIf { it.id == id && p.optJSONObject("scroll")?.opt("offset_from_bottom") == 0 } ?: return null
        return pane to cardOccupantDigest(p)
    }

    /** [cardPaneGuarded] with the live screen read right after it; [viewport] is null where the two are separate reads. */
    internal class CardRead(val pane: Pane, val occupant: String?, val viewport: String?)

    /**
     * 2.2.20 (asked for: "fewer network calls for live user interactions means less latency"): the pane's details and its
     * live screen in one command, so an answer takes one read and one checked send. The send still compares both on
     * the computer ([CARD_SEND_CHECK]), so a pane that changed between or after these two reads gets nothing.
     */
    internal suspend fun cardRead(id: String, connection: Any): CardRead? {
        if (core || commands != null) return cardPaneGuarded(id, connection)?.let { (pane, occupant) -> CardRead(pane, occupant, null) }
        val (details, screen) = splitCardRead(runNow(cardReadCommand(id), 10, connection)) ?: return null
        return guardedPane(id, details)?.let { (pane, occupant) -> CardRead(pane, occupant, screen) }
    }

    internal fun cardReadCommand(id: String) = cmd("pane", "get", id) + " && echo $CARD_READ_MARK && { " + visibleSnapshot(id, ansi = true) + "; }"

    /**
     * 2.3.0: the live screen and its pane record in one command, screen first, so a pane reused between the two fails
     * the occupant check. Returns null on a parse problem, a missing part, an empty screen, or a non-zero exit, so
     * the caller falls back to the two separate reads. A fake [commands] seam runs the same command, so a test sees
     * the one round trip too. herdr-core has one view and no TUI read, so it falls back.
     */
    internal suspend fun readScreenThenPane(id: String, connection: Any, expected: Pane? = null, timeoutSeconds: Long = 3): Pair<String, Pane>? {
        if (core) return null
        // A fresh mark: a screen that happens to hold the constant mark or a forged record cannot be mistaken for the split.
        val mark = "$CARD_READ_MARK-${java.util.UUID.randomUUID()}"
        val out = try {
            runNow(visibleSnapshot(id, ansi = true) + " && echo $mark && " + cmd("pane", "get", id), timeoutSeconds, connection)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Exception) {
            return null
        }
        val at = out.indexOf("$mark\n").takeIf { it >= 0 } ?: return null
        val pane = runCatching { guardedPane(id, out.substring(at + mark.length + 1)) }.getOrNull()?.first ?: return null
        // The record is read after the screen, so a pane reused between the two is the record's, not the screen's.
        if (expected != null && !pane.sameCardOccupant(expected)) return null
        val screen = out.substring(0, at)
        screen.takeIf { it.isNotBlank() }?.let { return it to pane }
        return null
    }

    /**
     * 2.2.7 (the user, "check right before send"): a card's answer, sent by one command on the computer
     * that first reads the pane again ([CARD_SEND_CHECK]) and types only when its occupant and
     * screen still match [guard]. [CardChanged] when they don't, [CardCheckFailed] when the check
     * itself failed (nothing was typed either way). Without a guard (herdr-core), the input goes
     * as before, bound only to [connection].
     */
    internal suspend fun sendCardInput(
        paneId: String, input: CardInput, guard: CardGuard?, connection: Any, permit: WritePermit? = null,
        /** 2.2.7: this computer has no python3 (found earlier this session): the shell check only. */
        shellOnly: Boolean = false,
        /** 2.2.7: python3 was missing, so this answer was checked by the shell version. */
        onShellFallback: () -> Unit = {},
    ) {
        if (guard == null || core) {
            when (input) {
                is CardInput.Keys -> if (permit != null) sendPermittedKeys(paneId, input.keys, connection, permit)
                    else sendKeys(paneId, *input.keys.toTypedArray(), expectedConnection = connection)
                is CardInput.Submit -> error("Atomic submission requires a guarded Herdr TUI pane")
                is CardInput.Text -> {
                    require(permit == null)
                    if (input.enter) typeAndEnter(paneId, input.text, connection) else sendText(paneId, input.text, connection)
                }
            }
            return
        }
        // One write, the permit claimed once: the failover to the shell check happens inside it,
        // on the computer, so a voice answer's single-use permit is never needed twice.
        val command = cardSendCommand(paneId, input, guard, shellOnly)
        val r = kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.WriteCommand.MARK) {
            commands?.let {
                it.beforeAdmit(command, connection)
                permit.admit()
                it.immediate(command, 30, connection)
            }
                ?: ssh.execNow(command, 30, connection, permit)
        }
        val lines = r.out.lines().map { it.trim() }
        if (!shellOnly && SHELL_CHECK_MARK in lines) onShellFallback()
        if (r.exit == 0) return
        // 2.2.8 (Codex's re-review 6): after the passed line the keys had started: whatever the exit, a
        // failure may have reached the pane ([DeliveryUncertain]). Before it, only the check's own refusal
        // line with its exit means the question changed; anything else, the check failed.
        val why = (r.err.ifBlank { r.out }).trim().lines().lastOrNull { it.isNotBlank() && it.trim() != CARD_PASSED_MARK } ?: "exit ${r.exit}"
        when {
            r.exit == NO_CHANNEL -> throw CardCheckFailed("Not sent. ${r.err}", busy = true)
            r.exit < 0 || CARD_PASSED_MARK in lines -> throw DeliveryUncertain(why)
            r.exit == CARD_CHANGED_EXIT && CARD_REFUSED_MARK in lines -> throw CardChanged()
            else -> throw CardCheckFailed()
        }
    }

    /**
     * The one command [sendCardInput] runs: the check ([CARD_SEND_CHECK]; where python3 is missing
     * or can't run, exit 127 or 126, [SHELL_CHECK_MARK] and then [CARD_SEND_CHECK_SH] in the same
     * command), then, only when it passed, the same send-keys or send-text as before.
     * [shellOnly]: the shell check alone.
     */
    internal fun cardSendCommand(paneId: String, input: CardInput, guard: CardGuard, shellOnly: Boolean = false): String {
        val check = checkCommand(paneId, guard.occupant, guard.screen, shellOnly)
        val send = when (input) {
            is CardInput.Keys -> cmd("pane", "send-keys", paneId, *input.keys.toTypedArray())
            // pane run sends the literal argument and Enter in one pane.send_input request.
            is CardInput.Submit -> cmd("pane", "run", paneId, input.text)
            is CardInput.Text -> cmd("pane", "send-text", paneId, input.text) +
                (if (input.enter) " && " + cmd("pane", "send-keys", paneId, "enter") else "")
        }
        // 2.2.8 (Codex's re-review 6): the passed line goes out just before the keys (see [sendCardInput]).
        return "$check && echo $CARD_PASSED_MARK && $send"
    }

    /** The check before a write: [CARD_SEND_CHECK], failing over to [CARD_SEND_CHECK_SH] where python3 can't run. */
    private fun checkCommand(paneId: String, occupant: String, screen: String, shellOnly: Boolean): String {
        val args = "$herdr ${shq(paneId)} ${shq(occupant)} ${shq(screen)}"
        val shell = "sh -c ${shq(CARD_SEND_CHECK_SH)} herdrdroid-check $args"
        return if (shellOnly) "( $shell )"
            else "( $PY -c ${shq(CARD_SEND_CHECK)} $args; st=\$?; " +
                "if [ \"\$st\" -eq 126 ] || [ \"\$st\" -eq 127 ]; then echo $SHELL_CHECK_MARK; $shell; else exit \"\$st\"; fi )"
    }

    /**
     * 2.3.0: [press] on Grok's screen only: the computer reads the live screen in the same command and types nothing
     * unless the occupant is the same and the screen still has what the key needs ([GrokDashboard]).
     */
    internal suspend fun sendGrokKey(paneId: String, press: GrokKey, occupant: String, connection: Any, permit: WritePermit): Boolean {
        if (core) return false
        val rules = JSONObject().put("need", org.json.JSONArray(press.need)).put("not", org.json.JSONArray(press.not)).toString()
        val command = occupantCheckCommand(paneId, occupant) + " && $PY -c ${shq(GROK_SCREEN_CHECK)} $herdr ${shq(paneId)} ${shq(rules)}" +
            " && echo $OCCUPANT_PASSED_MARK && " + cmd("pane", "send-keys", paneId, press.key)
        val result = runWriteResult(command, connection, permit)
        if (result.exit == 0) return true
        if (result.exit == -2 || result.out.lineSequence().any { it.trim() == OCCUPANT_PASSED_MARK }) throw DeliveryUncertain("The key may have gone through.")
        return false
    }

    /**
     * 2.2.8 (Codex's re-review 2): the occupant-only check, on the computer, in the same command as a
     * write: its occupant digest must still be [occupant] ([cardOccupantDigest]), wherever the pane is
     * scrolled, or the command exits [OCCUPANT_CHANGED_EXIT] before anything is typed.
     */
    internal fun occupantCheckCommand(paneId: String, occupant: String, shellOnly: Boolean = false) =
        checkCommand(paneId, occupant, "-", shellOnly)

    /** 2.2.8: [paneId]'s occupant as the computer reports it now, with its digest, on [connection] (any scroll). */
    internal suspend fun boundOccupant(paneId: String, connection: Any): Pair<Pane, String>? {
        if (core) return null
        val p = JSONObject(runNow(cmd("pane", "get", paneId), 5, connection)).getJSONObject("result").getJSONObject("pane")
        val pane = tuiPane(p).takeIf { it.id == paneId } ?: return null
        return pane to cardOccupantDigest(p)
    }

    /** [cardPane], but a scrolled-back pane is returned with its offset rather than as null (2.2.2: the relay refuses it as SCROLLED). */
    internal suspend fun relayPane(id: String, connection: Any, occupant: (String) -> Unit = {}): Pane? {
        if (core) return cardPane(id, connection)
        val p = JSONObject(runNow(cmd("pane", "get", id), 5, connection)).getJSONObject("result").getJSONObject("pane")
        val pane = tuiPane(p).takeIf { it.id == id } ?: return null
        occupant(cardOccupantDigest(p))
        val offset = p.optJSONObject("scroll")?.opt("offset_from_bottom")
        return if (offset == 0) pane else pane.copy(scrollOffset = (offset as? Number)?.toInt()?.takeIf { it != 0 } ?: -1)
    }

    /** Only the live viewport, with no fallback into old scrollback. */
    internal suspend fun readCardViewport(id: String, connection: Any, timeoutSeconds: Long = 5): String = stripUntrustedAnsi(
        readStyledViewport(id, connection, timeoutSeconds)
    )

    internal suspend fun readStyledViewport(id: String, connection: Any, timeoutSeconds: Long = 5): String =
        if (core) runNow(hcCmd("read", id, "--lines", "80"), timeoutSeconds, connection)
        else runNow(visibleSnapshot(id, ansi = true), timeoutSeconds, connection)

    /**
     * The pane's screen as it is shown at the computer (`--source visible`), which moves nothing
     * (1.3.1). Compared with [read] (the bottom of its output) it tells whether someone has
     * scrolled the pane back. herdr-core has one view only.
     */
    suspend fun readVisible(paneId: String, lines: Int = 60): String =
        if (core) read(paneId, lines)
        else forPhone(run(cmd("pane", "read", paneId, "--source", "visible", "--lines", lines.toString())))

    /**
     * The bottom of a pane's screen. On its own channel (1.4.2, the user's Codex card that showed
     * nothing): a read never waits behind a long command such as a big session log being read, so
     * the screen, and the question on it, show while that runs.
     */
    /**
     * The pane's screen with its styles kept (1.4.6), for telling an agent's dim placeholder from
     * typed text ([isPlaceholderText]). herdr-core, or a herdr without `--format ansi`, gives the
     * plain screen, where only the known hints count.
     */
    // Herdr can scroll idle full-screen agents on a plain-text recent read. The ANSI snapshot
    // preserves terminal scrollback without sending mouse events into the live application.
    private fun recentSnapshot(paneId: String, lines: Int) =
        cmd("pane", "read", paneId, "--source", "recent", "--lines", lines.toString(), "--format", "ansi")

    // Card reads (including recovery) and dispatch must agree on the serializer. Plain
    // visible text trims row endings, which can change the exact command identity.
    private fun visibleSnapshot(paneId: String, ansi: Boolean, lines: Int? = null): String {
        val args = mutableListOf("pane", "read", paneId, "--source", "visible")
        if (lines != null) args += listOf("--lines", lines.toString())
        if (ansi) args += listOf("--format", "ansi")
        return cmd(*args.toTypedArray())
    }

    suspend fun readStyled(paneId: String, lines: Int = 40): String =
        if (core) read(paneId, lines)
        else runCatching { runNow(recentSnapshot(paneId, lines), timeoutSeconds = 5) }
            .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; read(paneId, lines) }

    /**
     * Only what the pane shows now (`--source visible`). Card recovery uses ANSI to keep the
     * same glyphs and row endings as dispatch; ordinary readers still get the plain snapshot.
     */
    suspend fun readVisible(paneId: String): String = readVisible(paneId, preserveGlyphs = false)

    internal suspend fun readVisible(paneId: String, preserveGlyphs: Boolean, expectedConnection: Any? = null): String =
        if (core) read(paneId, 60, preserveGlyphs, expectedConnection) else screenText(
            runNow(visibleSnapshot(paneId, ansi = preserveGlyphs), timeoutSeconds = 5, expectedConnection = expectedConnection), preserveGlyphs,
        )

    private fun screenText(text: String, preserveGlyphs: Boolean) = if (preserveGlyphs) stripUntrustedAnsi(text) else forPhone(text)

    /**
     * 2.2.7, Export pane screen: the visible screen exactly as herdr returns it, plain and then
     * ANSI, unchanged by the app. herdr-core has one plain read, given for both.
     */
    internal suspend fun exportScreens(paneId: String): Pair<String, String> =
        if (core) runNow(hcCmd("read", paneId, "--lines", "80"), timeoutSeconds = 5).let { it to it }
        else runNow(visibleSnapshot(paneId, ansi = false), timeoutSeconds = 5) to runNow(visibleSnapshot(paneId, ansi = true), timeoutSeconds = 5)

    /**
     * The notification's strict read (2.1.2) with its styles kept: the same [read] (the bottom
     * [lines] rows, no card-recovery fallback), as ANSI, so an OpenCode permission's highlighted
     * button can be seen before a key goes in. herdr-core gives plain text, where no button counts
     * as highlighted.
     */
    internal suspend fun readStrictStyled(paneId: String, lines: Int): String =
        if (core) read(paneId, lines, preserveGlyphs = true)
        else try {
            runNow(recentSnapshot(paneId, lines), timeoutSeconds = 5)
        } catch (e: HerdrError) {
            if (e.exit == -2 || e.exit == NO_CHANNEL) throw e
            runNow(visibleSnapshot(paneId, ansi = true, lines = lines), timeoutSeconds = 5)
        }

    /** Bounded history from the same connection as the live card, without a visible-read fallback. */
    internal suspend fun readCardHistory(paneId: String, lines: Int, connection: Any): String? =
        if (core) null else try {
            val styled = runNow(recentSnapshot(paneId, lines), timeoutSeconds = 5, expectedConnection = connection)
            // 2.2.15: a styled read short of [lines] may still lack rows the plain read has ([mergeHistoryReads]).
            if (styled.lines().size >= lines - 1) styled
            else mergeHistoryReads(styled, runNow(cmd("pane", "read", paneId, "--source", "recent", "--lines", lines.toString(),
                "--format", "text"), timeoutSeconds = 5, expectedConnection = connection))
        } catch (e: HerdrError) {
            if (e.exit == -2 || e.exit == NO_CHANNEL) throw e
            null
        }

    /** Chat-only history with Herdr's soft-wrap information applied. Never used for input or cards. */
    internal suspend fun readUnwrappedChat(paneId: String, lines: Int, connection: Any): String? {
        if (core) return null
        return try {
            val command = cmd("pane", "read", paneId, "--source", "recent-unwrapped", "--lines", lines.toString(), "--format", "ansi")
            stripAnsi(runNow(command, timeoutSeconds = 5, expectedConnection = connection)).takeIf { it.isNotBlank() }
        } catch (e: HerdrError) {
            if (e.exit == -2 || e.exit == NO_CHANNEL || e.isMissingPane(paneId)) throw e
            null // An older Herdr may not support this source.
        }
    }

    /**
     * 2.2.19: rows [range] of the pane's scrollback, or with no range the last
     * [TerminalScrollback.INITIAL_ROWS] rows ([TERMINAL_HISTORY_READ]). Null on herdr-core, on a herdr
     * without the socket method, or when the answer can't be read: the view then keeps its live tail.
     */
    internal suspend fun readHistoryRows(paneId: String, range: IntRange?, connection: Any): HistoryPage? {
        if (core) return null
        val args = if (range == null) "bottom ${TerminalScrollback.INITIAL_ROWS} 0" else "range ${range.first} ${range.last + 1}"
        return try {
            parseHistoryPage(runNow("$PY -I -B -c ${shq(TERMINAL_HISTORY_READ)} ${shq(paneId)} $args", timeoutSeconds = 10,
                expectedConnection = connection))
        } catch (e: HerdrError) {
            if (e.exit == -2 || e.exit == NO_CHANNEL) throw e
            null
        }
    }

    suspend fun read(paneId: String, lines: Int = 200, preserveGlyphs: Boolean = false, expectedConnection: Any? = null): String =
        if (core) screenText(runNow(hcCmd("read", paneId, "--lines", lines.toString()), timeoutSeconds = 5, expectedConnection = expectedConnection), preserveGlyphs)
        else try {
            screenText(runNow(recentSnapshot(paneId, lines), timeoutSeconds = 5, expectedConnection = expectedConnection), preserveGlyphs)
        } catch (e: HerdrError) {
            if (e.exit == -2 || e.exit == NO_CHANNEL || e.isMissingPane(paneId)) throw e
            screenText(runNow(visibleSnapshot(paneId, ansi = preserveGlyphs, lines = lines), timeoutSeconds = 5, expectedConnection = expectedConnection), preserveGlyphs)
        }

    /**
     * Waits until any agent pane in [panes] changes state, or [timeoutMs] passes (1.4.1, "fewer
     * polls"): one command that runs `herdr agent wait <pane> --until <each other state>` for every
     * agent pane at once, prints the first that changed and stops the rest. It runs on the send
     * lane, so it never holds up reads or answers. Returns the pane that changed, or null on a timeout,
     * or null when it can't wait here (herdr-core, no agent panes, or an error), so the caller polls.
     */
    suspend fun waitForChange(panes: List<Pane>, timeoutMs: Long): String? = waitForWake(panes, timeoutMs)?.paneId

    /** What ended a [waitForWake]: a pane whose herdr state changed, or ([screen]) whose screen shows a dialog (2.1.4). */
    data class Wake(val paneId: String, val screen: Boolean)

    /**
     * [waitForChange], and also (2.1.4, the user: the drawer's yellow badge lit late) a wait on the
     * screen of each pane in [screens] for the footer of a Claude or OpenCode dialog herdr doesn't
     * report (`herdr pane wait-output`, which herdr checks on the computer, so nothing crosses the
     * link until it matches). One command on the send lane, as before.
     */
    suspend fun waitForWake(panes: List<Pane>, timeoutMs: Long, screens: List<Pane> = emptyList()): Wake? {
        if (core) return null
        val script = waitScript(panes, timeoutMs, screens) ?: return null
        val command = "bash -c " + shq(script)
        val seconds = timeoutMs / 1000 + 20
        val r = runCatching { commands?.immediate(command, seconds, null) ?: ssh.execNow(command, timeoutSeconds = seconds) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; return null }
        // A change is the pane that changed. Anything else (a timeout, a wait that failed, herdr
        // without agent wait) is null, and the caller polls with its usual gap instead of starting
        // another wait straight away (1.4.1, from two code reviews).
        return parseWake(r.out)
    }

    /** The shell script [waitForWake] runs, or null when there is nothing to wait on. */
    internal fun waitScript(panes: List<Pane>, timeoutMs: Long, screens: List<Pane> = emptyList()): String? {
        val agents = panes.filter { it.agent != null }
        if (agents.isEmpty()) return null
        val states = herdrStates
        val body = StringBuilder()
        for (p in agents) {
            val until = waitUntilStates(p, states[p.id]).joinToString(" ") { "--until $it" }
            body.append("( $herdr agent wait ${shq(p.id)} $until --timeout $timeoutMs >/dev/null 2>&1 && echo ${shq("@@chg " + p.id)} ) & pids=\"\$pids \$!\"; ")
        }
        val ids = agents.map { it.id }.toSet()
        for (p in screens.filter { it.id in ids }.distinctBy { it.id }) {
            val regex = screenWakeRegex(p.agent) ?: continue
            // A herdr without wait-output, or one that fails, sleeps out the round instead of ending it,
            // so the state waits still stand.
            val wait = cmd("pane", "wait-output", "--regex", regex, "--source", "visible", "--timeout", timeoutMs.toString(), p.id)
            body.append("( $wait >/dev/null 2>&1 && echo ${shq("@@scr " + p.id)} || sleep ${timeoutMs / 1000 + 5} ) & pids=\"\$pids \$!\"; ")
        }
        // The first wait's own status is the script's (1.4.1, from a second review: a trailing
        // "true" made a failed wait look like a timeout). 2.1.4: the waits still running are stopped
        // with their herdr processes, not only their subshells, so none is left behind on the computer.
        // 2.2.8 (the user: a closed app's watch still held a `herdr agent wait` on the computer): a watchdog
        // reads the command's standard input, which only ends when the phone closes the channel (the
        // app closed, the link dropped, the wait was cancelled); then it stops every wait at once, so
        // none outlives the phone's interest in it. It is stopped too when the waits end normally.
        // (A background job's standard input is /dev/null unless it is given one, so it reads a copy, fd 3.)
        val dog = "( cat <&3 >/dev/null 2>&1; for p in \$pids; do pkill -P \"\$p\" 2>/dev/null; done; kill \$pids 2>/dev/null ) >/dev/null 2>&1 & dog=\$!; "
        return "exec 3<&0; pids=; ${body}${dog}wait -n 2>/dev/null; rc=\$?; for p in \$pids; do pkill -P \"\$p\" 2>/dev/null; done; kill \$pids 2>/dev/null; " +
            "pkill -P \"\$dog\" 2>/dev/null; kill \$dog 2>/dev/null; exit \$rc"
    }

    /** Each agent's program version here (1.4.0): agent kind to version, for the parsers and the debug bundle. */
    /**
     * The agents' versions (1.4.0). On the send lane, so no read waits for it, and every agent's
     * --version at once under one 10-second cap (1.4.1, from a code review: one at a time on the
     * connection's lock, pane reads waited up to a minute).
     */
    suspend fun agentVersions(): Map<String, String> = runCatching { AgentVersions.parse(ssh.execNow(AgentVersions.script(), timeoutSeconds = 10).out) }.getOrDefault(emptyMap())

    /** The last few lines of every pane, fetched in one round trip. */
    suspend fun previews(ids: List<String>, lines: Int = 12): Map<String, Peek> {
        if (ids.isEmpty()) return emptyMap()
        val script = ids.joinToString("; ") { id ->
            "echo ${shq("@@herdrdroid@@$id")}; ${if (core) hcCmd("read", id, "--lines", lines.toString()) else recentSnapshot(id, lines)} 2>/dev/null"
        }
        val raw = (commands?.bulk(script) ?: ssh.exec(script)).out
        val styled = parsePreviews(raw)
        return parsePreviews(forPhone(raw)).mapValues { (id, p) -> p.copy(styled = styled[id]?.tail.orEmpty()) }
    }

    /** Splits [previews]' output at each pane's marker. */
    internal fun parsePreviews(out: String): Map<String, Peek> {
        val result = mutableMapOf<String, Peek>()
        var current: String? = null
        val buf = StringBuilder()
        fun flush() {
            current?.let { id ->
                val line = buf.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() && !isChrome(it) } ?: ""
                result[id] = Peek(line, buf.toString())
            }
            buf.clear()
        }
        // A read with --format ansi ends without a newline (2.1.2, from the 2.1.1 acceptance), so the
        // next pane's marker can follow the last row of the one before on the same line. Taken only at
        // the line's start, it was missed: every later pane's rows went to the first, whose drawer
        // entry then showed another pane's model line ("GPT-6.2-Sol · default" from FixtureB's b3).
        val mark = "@@herdrdroid@@"
        for (line in out.lines()) {
            val at = line.indexOf(mark)
            if (at >= 0) {
                if (at > 0) buf.appendLine(line.substring(0, at))
                flush()
                current = line.substring(at + mark.length)
            } else {
                buf.appendLine(line)
            }
        }
        flush()
        return result
    }

    /** Sends a message the way an agent expects it; plain panes get the text and Enter. */
    /** How the last message went out, for the diagnostic log. */
    @Volatile var lastSendRoute = ""
        private set

    /**
     * One agent prompt over [connection] that the transport starts only if [permit] is still open
     * when it holds the connection: no forced answer, no typed fallback, no replay (2.0.1 finding 4).
     */
    internal suspend fun sendPermitted(pane: Pane, text: String, connection: Any, permit: WritePermit, typedFallback: Boolean = false) =
        sendMessage(pane, text, allowTerminalFallback = false, expectedConnection = connection, permit = permit, typedFallback = typedFallback, clearBashMode = false)

    /**
     * [occupant] (2.2.8): the pane's occupant digest the message is bound to. Each write then goes in one
     * command behind [occupantCheckCommand], so the computer types it only into that occupant;
     * [OccupantChanged] when another one is there, [CardCheckFailed] when the check couldn't run.
     * [shellOnly]: this computer has no python3. [admission] (2.2.19) is asked right before each write starts.
     * [clearBashMode]: Claude's box shows an empty "!" mode, which is left first. No default: a caller that forgets it could run a message in the shell.
     */
    suspend fun sendMessage(pane: Pane, text: String, allowTerminalFallback: Boolean = true, expectedConnection: Any? = null,
                            occupant: String? = null, shellOnly: Boolean = false, clearBashMode: Boolean,
                            admission: (() -> Boolean)? = null) =
        sendMessage(pane, text, allowTerminalFallback, expectedConnection, permit = null, occupant = occupant, shellOnly = shellOnly, clearBashMode = clearBashMode, admission = admission)

    private suspend fun sendMessage(
        pane: Pane, text: String, allowTerminalFallback: Boolean, expectedConnection: Any?, permit: WritePermit?,
        busyOk: Boolean = false, occupant: String? = null, shellOnly: Boolean = false, typedFallback: Boolean = false,
        clearBashMode: Boolean, admission: (() -> Boolean)? = null,
    ) {
        // A permit is for one write, so each step asks [admission] with its own.
        fun next() = permit ?: admission?.let(::WritePermit)
        require(occupant == null || (!core && expectedConnection != null))
        // 2.2.8: behind the occupant check, in the same command. Codex's re-review 3: the check's refusal
        // is told by its own line, and the passed line goes out just before the first write, so a write
        // step's exit (whatever its number) is never taken for a refusal: after that line, a failure is
        // [DeliveryUncertain], never "nothing typed".
        suspend fun write(command: String) {
            val permit = next()
            if (occupant == null) { runWrite(command, expectedConnection = expectedConnection, permit = permit); return }
            val full = occupantCheckCommand(pane.id, occupant, shellOnly) + " && echo $OCCUPANT_PASSED_MARK && " + command
            val r = runWriteResult(full, expectedConnection, permit)
            if (r.exit == 0) return
            val lines = r.out.lines().map { it.trim() }
            val why = (r.err.ifBlank { r.out }).trim().lines().lastOrNull { it.isNotBlank() && it.trim() != OCCUPANT_PASSED_MARK } ?: "exit ${r.exit}"
            when {
                r.exit == NO_CHANNEL -> throw HerdrError(why, r.exit)
                r.exit < 0 || OCCUPANT_PASSED_MARK in lines -> throw DeliveryUncertain(why)
                r.exit == OCCUPANT_CHANGED_EXIT && OCCUPANT_REFUSED_MARK in lines -> throw OccupantChanged()
                else -> throw CardCheckFailed()
            }
        }
        // herdr's own status picks the route: an OpenCode pane marked needs-you from its screen
        // keeps the send it had (2.1.2).
        val status = pane.sendStatus
        // 2.2.2: a forced relay may prompt a working agent; never one waiting on you.
        val sendable = if (busyOk) setOf(Status.IDLE, Status.DONE, Status.WORKING) else setOf(Status.IDLE, Status.DONE)
        require(allowTerminalFallback || (pane.agent != null && status in sendable))
        require(permit == null || (!allowTerminalFallback && expectedConnection != null))
        lastSendRoute = when {
            core -> "hc send"
            pane.agent != null && status != Status.NEEDS_YOU -> "herdr agent prompt"
            else -> "herdr pane run"
        }
        // 2.2.7 (the user: "make sure herdrdroid can tell omp about the cross server session"): Oh My Pi
        // and Copilot draw no cursor, so a blank box may hold typed spaces; their own delete-to-line-start
        // key (Ctrl+U, a no-op on an empty line) goes first, in the same command, so the prompt never
        // follows stray spaces and the send no longer waits for a box it can't prove empty.
        val clear = (AgentComposers.clearKey(pane.agent) ?: if (clearBashMode) "backspace" else null)?.takeIf { status != Status.NEEDS_YOU }
        if (core) {
            // hc send pastes and presses Enter; it refuses a terminal waiting on a question
            // unless forced, and a message sent then is meant as the answer.
            if (status == Status.NEEDS_YOU) runWrite(hcCmd("send", "--force", pane.id, text), expectedConnection = expectedConnection, permit = next())
            else runWrite((clear?.let { hcCmd("keys", pane.id, it) + " && " } ?: "") + hcCmd("send", pane.id, text), expectedConnection = expectedConnection, permit = next())
            return
        }
        if (pane.agent != null && status != Status.NEEDS_YOU) {
            // 2.2.15 (the user: Vibe sends and its model picker did not go out): herdr refuses `agent prompt` for an
            // agent it does not run itself (Vibe: "agent_not_ready", before any input). Where the caller has
            // proved the box empty (a menu write) or the send may be typed anyway (a message or a bound send),
            // the same command then types it with `pane run`, so one write, one permit, nothing typed twice.
            val typed = typedPromptFallback(pane.agent) && (allowTerminalFallback || typedFallback)
            val prompt = if (typed) agentPromptOrTyped(pane.id, text) else cmd("agent", "prompt", pane.id, text)
            if (typed) lastSendRoute = "herdr agent prompt, typed if herdr does not run the agent"
            try {
                write((clear?.let { cmd("pane", "send-keys", pane.id, it) + " && " } ?: "") + prompt)
                return
            } catch (e: HerdrError) {
                if (!allowTerminalFallback || e.exit == NO_CHANNEL) throw e
                // No answer from the computer: the prompt may be in, so it is never typed a second time.
                if (e.exit < 0) throw DeliveryUncertain(e.message.orEmpty())
                // Fall through to typing it in, which works in any pane.
                lastSendRoute = "agent prompt refused; submitted with pane run"
            }
        }
        // 2.2.20: the refused prompt may not have left Claude's "!" mode; in a box out of it the key does nothing.
        if (clearBashMode) write(cmd("pane", "send-keys", pane.id, "backspace"))
        if (occupant != null) { write(terminalSubmitCommand(pane.id, text)); return }
        typeAndEnter(pane.id, text, expectedConnection, admission = admission)
    }

    /**
     * Types [text] without pressing Enter. herdr-core has no plain typing, so there short text
     * (a menu number, a y or n) goes as key presses.
     */
    suspend fun sendText(paneId: String, text: String, expectedConnection: Any? = null): String {
        if (!core) return runWrite(cmd("pane", "send-text", paneId, text), expectedConnection = expectedConnection)
        val keys = text.map { c -> when (c) { ' ' -> "space"; else -> c.toString() } }
        return runWrite(hcCmd("keys", paneId, *keys.toTypedArray()), expectedConnection = expectedConnection)
    }

    private fun terminalSubmitCommand(paneId: String, text: String) = cmd("pane", "run", paneId, text)

    /**
     * 2.2.15: `agent prompt`, and only when herdr answers "agent_not_ready" (it does not run that agent, so it
     * typed nothing) the same text with `pane run`, in one shell command. Any other failure keeps its exit
     * and message, so it is never typed after a refusal that may have reached the pane.
     */
    internal fun agentPromptOrTyped(paneId: String, text: String): String =
        "{ o=\$(" + cmd("agent", "prompt", paneId, text) + " 2>&1); r=\$?; if [ \$r -eq 0 ]; then printf '%s\\n' \"\$o\"; " +
            "else case \"\$o\" in *'\"agent_not_ready\"'*) " + terminalSubmitCommand(paneId, text) + " ;; " +
            "*) printf '%s\\n' \"\$o\" >&2; exit \$r ;; esac; fi; }"

    /**
     * Submit text and Enter as one native input request. A lost acknowledgement cannot authorize
     * a retry or clearing a draft whose origin the app cannot prove.
     */
    suspend fun typeAndEnter(paneId: String, text: String, expectedConnection: Any? = null, settleMillis: Int = 0, admission: (() -> Boolean)? = null) {
        val permit = admission?.let(::WritePermit)
        if (core) { runWrite(hcCmd("send", "--force", paneId, text), expectedConnection = expectedConnection, permit = permit); return }
        require(settleMillis in 0..1_000)
        if (settleMillis == 0) {
            val result = runWriteResult(terminalSubmitCommand(paneId, text), expectedConnection, permit)
            if (result.exit == 0) return
            val problem = HerdrError(result.terminalFailureMessage(), result.exit)
            if (problem.isMissingPane(paneId) || problem.exit == NO_CHANNEL) throw problem
            throw DeliveryUncertain("The terminal submission could not be confirmed.")
        }
        // The Grok picker needs its slash command to settle before Enter. This explicit legacy
        // path cannot treat a failure after the paste as permission to touch the composer again.
        val pause = "sleep ${settleMillis / 1_000}.${(settleMillis % 1_000).toString().padStart(3, '0')} && "
        val paste = cmd("pane", "send-text", paneId, text)
        val submit = cmd("pane", "send-keys", paneId, "enter")
        val result = runWriteResult("$paste && echo $PASTED_MARK && $pause$submit", expectedConnection, permit)
        if (result.exit == 0) return
        if (result.exit == -2 || result.out.lineSequence().any { it.trim() == PASTED_MARK }) {
            // The composer may contain this paste, the submitted message, or a newer user draft.
            // Never clear or retry without proof of what the target now contains.
            throw DeliveryUncertain("The paste or submission could not be confirmed.")
        }
        val message = result.err.ifBlank { result.out }.lineSequence().lastOrNull { it.isNotBlank() }?.trim()
            ?: "exit ${result.exit}"
        throw HerdrError(message, result.exit)
    }

    /**
     * 2.2.8 (from Muse's review): the background key (Ctrl+B) for [step], in one command on the
     * computer behind the occupant check ([occupantCheckCommand], bound to [occupant]) and a fresh
     * read of the screen ([BACKGROUND_CHECK]): it goes only while that screen still shows the step's
     * hint and no dialog. True when it went; false when the screen check refused (nothing typed).
     * [OccupantChanged] or [CardCheckFailed] when nothing was typed for another reason;
     * [DeliveryUncertain] when the key may have gone. Never on herdr-core (no occupant check there).
     */
    internal suspend fun sendBackgroundKey(
        paneId: String, step: BackgroundStep, viewport: String, occupant: String, connection: Any, permit: WritePermit? = null,
        key: String = Backgrounding.KEY, composerRegion: String? = null,
    ): Boolean {
        if (core || viewport.isBlank()) return false
        // 2.2.13: Claude's running row and spinner tick every second, so a byte-exact viewport can never
        // match a second read; its check compares the running task's identity instead (Send now (interrupt):
        // the queued messages Claude shows).
        val task = when (step) {
            BackgroundStep.CLAUDE -> claudeRunningTask(viewport) ?: return false
            BackgroundStep.CLAUDE_QUEUED -> claudeQueuedIdentity(viewport) ?: return false
            BackgroundStep.CLAUDE_QUEUED_EDIT -> claudeEditableQueue(viewport)?.singleOrNull() ?: return false
            else -> null
        }
        val check = "$PY -c ${shq(BACKGROUND_CHECK)} $herdr ${shq(paneId)} ${shq(step.check)} " +
            (task?.let { sha256Hex(it.toByteArray(Charsets.UTF_8)) } ?: "-") +
            (if (task != null && composerRegion != null) " " + sha256Hex(composerRegion.toByteArray(Charsets.UTF_8)) else "")
        val full = occupantCheckCommand(paneId, occupant) + " && " + check + " && " +
            "echo $OCCUPANT_PASSED_MARK && " +
            // 2.2.18: a key of several presses ("ctrl+x ctrl+s") goes as its keys, in order, in one send-keys.
            cmd("pane", "send-keys", paneId, *key.split(' ').filter { it.isNotEmpty() }.toTypedArray())
        val r = runWriteResult(full, connection, permit)
        if (r.exit == 0) return true
        val lines = r.out.lines().map { it.trim() }
        val why = (r.err.ifBlank { r.out }).trim().lines().lastOrNull { it.isNotBlank() && it.trim() != OCCUPANT_PASSED_MARK } ?: "exit ${r.exit}"
        when {
            r.exit == -2 || OCCUPANT_PASSED_MARK in lines -> throw DeliveryUncertain(why)
            r.exit == BACKGROUND_REFUSED_EXIT && BACKGROUND_REFUSED_MARK in lines -> return false
            r.exit == CARD_CHANGED_EXIT && CARD_REFUSED_MARK in lines -> return false
            r.exit == OCCUPANT_CHANGED_EXIT && OCCUPANT_REFUSED_MARK in lines -> throw OccupantChanged()
            else -> throw CardCheckFailed()
        }
    }

    internal suspend fun sendKeys(paneId: String, vararg keys: String, expectedConnection: Any? = null, permit: WritePermit? = null) =
        if (core) runWrite(hcCmd("keys", paneId, *keys), expectedConnection = expectedConnection, permit = permit)
        else runWrite(cmd("pane", "send-keys", paneId, *keys), expectedConnection = expectedConnection, permit = permit)

    /** Bracket the screen read so an unrelated occupant at a reused public ID is never painted. */
    internal suspend fun <T> readTerminalFrame(pane: Pane, connection: Any, read: suspend (Pane) -> T): Pair<Pane, T> {
        if (core) return pane to read(pane)
        suspend fun lookup(id: String): Pane? = try {
            relayPane(id, connection)
        } catch (e: HerdrError) {
            if (!e.isMissingPane(id)) throw e
            null
        }
        val original = lookup(pane.id)
        val live = original?.takeIf { pane.matchesTerminal(it) } ?: run {
            val resolved = resolveTerminalPane(pane, connection)
            lookup(resolved.id)?.takeIf { pane.matchesTerminal(it) } ?: throw terminalUnavailable()
        }
        val screen = try { read(live) } catch (e: HerdrError) {
            if (!e.isMissingPane(live.id)) throw e
            throw terminalUnavailable()
        }
        if (lookup(live.id)?.let { sameOccupant(live, it) } != true) throw terminalUnavailable()
        return live to screen
    }

    /**
     * Terminal keys target a specific terminal, even when Herdr changes its public pane ID.
     * Only Herdr's explicit lookup rejection establishes that no key could have been sent.
     */
    internal suspend fun sendTerminalKeys(pane: Pane, keys: List<String>, connection: Any, stillCurrent: () -> Boolean) =
        sendTerminalInput(pane, connection, stillCurrent, keys)

    internal suspend fun pasteTerminalText(pane: Pane, text: String, connection: Any, stillCurrent: () -> Boolean) =
        sendTerminalInput(pane, connection, stillCurrent, emptyList(), text)

    internal suspend fun sendTerminalInput(
        pane: Pane, connection: Any, stillCurrent: () -> Boolean, keys: List<String>, text: String? = null, step: StepPermit? = null,
    ) {
        fun checkTarget() {
            if (connectionIdentity !== connection || !stillCurrent())
                throw HerdrError("the computer, connection, or open terminal changed. Open the terminal and try again.", 1)
        }
        fun permit() = step.attempt { connectionIdentity === connection && stillCurrent() }
        checkTarget()
        if (core) {
            val input = text?.map { c -> if (c == ' ') "space" else c.toString() } ?: keys
            runWrite(hcCmd("keys", pane.id, *input.toTypedArray()), expectedConnection = connection, permit = permit())
            return
        }
        suspend fun dispatch(live: Pair<Pane, String>): Boolean {
            val (target, digest) = live
            checkTarget()
            val input = if (text == null) cmd("pane", "send-keys", target.id, *keys.toTypedArray())
                else cmd("pane", "send-text", target.id, text)
            val command = occupantCheckCommand(target.id, digest) + " && echo $OCCUPANT_PASSED_MARK && " + input
            val result = runWriteResult(command, connection, permit = permit())
            if (result.exit == 0) return true
            val lines = result.out.lines().map { it.trim() }
            val why = result.terminalFailureMessage()
            val problem = HerdrError(why, result.exit)
            if (OCCUPANT_PASSED_MARK in lines) {
                if (problem.isMissingPane(target.id)) return false
                throw DeliveryUncertain(why)
            }
            if (result.exit == -2) throw DeliveryUncertain(why)
            if (result.exit == NO_CHANNEL) throw problem
            throw HerdrError("the terminal could not be verified. Reopen it from the pane list.", result.exit)
        }
        val original = try { boundOccupant(pane.id, connection) } catch (e: HerdrError) {
            if (!e.isMissingPane(pane.id)) throw e
            null
        }
        if (original != null && pane.matchesTerminal(original.first) && dispatch(original)) return
        checkTarget()
        val target = resolveTerminalPane(pane, connection)
        val verified = try { boundOccupant(target.id, connection) } catch (e: HerdrError) {
            if (!e.isMissingPane(target.id)) throw e
            null
        }
        if (verified == null || !pane.matchesTerminal(verified.first) || !dispatch(verified)) throw terminalUnavailable()
    }

    internal suspend fun resolveTerminalPane(pane: Pane, connection: Any): Pane =
        panesOn(connection).singleOrNull { pane.matchesTerminal(it) } ?: throw terminalUnavailable()

    private fun Pane.matchesTerminal(now: Pane): Boolean {
        if (agent != now.agent || sessionId != now.sessionId) return false
        return if (terminalId != null) terminalId == now.terminalId else sessionId != null && cwd == now.cwd
    }

    internal fun exactViewportCheck(paneId: String, viewport: String, requireBottom: Boolean = false, requireIdle: Boolean = false,
                                    screenIdle: Boolean = false): String {
        val digest = sha256Hex(viewport.toByteArray(Charsets.UTF_8))
        return "$PY -c ${shq(EXACT_VIEWPORT_CHECK)} $herdr ${shq(paneId)} ${shq(digest)}" +
            (if (requireBottom || requireIdle || screenIdle) " bottom" else "") + (if (requireIdle) " idle" else "") +
            (if (screenIdle) " screenidle" else "")
    }

    /** Per pane: the text a probe did not prove a suggestion (null: any text), and until when it is not probed again. */
    private val probedUntil = java.util.concurrent.ConcurrentHashMap<String, Pair<String?, Long>>()

    internal val probeLetters = ProbeLetters()

    /**
     * 2.3.0: the screen a send's guards judge. It is [screen] itself, unless Oh My Pi's box holds only suggestion-coloured
     * text and a probe ([SUGGESTION_PROBE]) just proved that nothing is typed there: then the same screen with that box
     * empty. The box shows the suggestion again afterwards, and the message replaces it as typing does. Every send path
     * calls this right after its read, holding the pane's dispatch lane; no question may be open and [allowed] is asked
     * as the probe starts. A failure of any kind leaves the draft standing, so the message is held.
     */
    internal suspend fun withoutProvenSuggestion(pane: Pane, screen: String, connection: Any?, allowed: () -> Boolean): String {
        val box = AgentComposers.maybeSuggestion(screen, pane.agent) ?: return screen
        if (core || connection == null || !allowed()) return screen
        val shown = forPhone(screen)
        if (detectPrompt(shown, false, pane.agent) != null || detectUnnumberedMenu(shown) != null) return screen
        probedUntil[pane.id]?.let { (text, until) -> if ((text == null || text == box) && System.currentTimeMillis() < until) return screen }
        val key = probeChar(box) ?: return screen
        try {
            val (live, occupant) = cardPaneGuarded(pane.id, connection) ?: return screen
            if (occupant == null || !sameOccupant(pane, live) || live.status == Status.NEEDS_YOU || live.status == Status.UNKNOWN) return screen
            val command = occupantCheckCommand(pane.id, occupant) + " && " +
                "$PY -c ${shq(SUGGESTION_PROBE)} $herdr ${shq(pane.id)} ${shq(key.toString())} ${probeDigest(box)} $occupant"
            val permit = WritePermit(allowed)
            // Not marked as the action's write: a send that fails after this has not typed its message.
            val r = commands?.let { permit.admit(); it.immediate(command, PROBE_SECONDS, connection) }
                ?: ssh.execNow(command, PROBE_SECONDS, connection, permit)
            if (r.exit > 0 || r.exit == NO_CHANNEL) return screen // a check refused, or it never ran: nothing was typed
            val read = r.out.lines().lastOrNull { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
            fun part(name: String) = read?.opt(name) as? String
            val verdict = judgeProbe(box, key, part("seen"), part("after"))
            if (verdict == ProbeVerdict.SUGGESTION) return AgentComposers.withoutSuggestion(screen)
            // A lost answer (a negative exit) proves nothing either, but the probe went on and pressed its Backspace.
            if (verdict == ProbeVerdict.UNSURE) probeLetters.left(pane.id, key)
            probedUntil[pane.id] = if (verdict == ProbeVerdict.UNSURE && r.exit == 0) null to System.currentTimeMillis() + PROBE_LEFT_MS
                else box to System.currentTimeMillis() + PROBE_AGAIN_MS
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: Exception) {
            // Not proven. The probe presses its Backspace on the computer, whatever happened to the link.
        }
        return screen
    }

    /** Draft keys only after the host compares the app's last ANSI viewport byte for byte. */
    internal suspend fun sendCheckedDraftKeys(
        paneId: String, keys: List<String>, viewport: String, occupant: String, connection: Any, permit: WritePermit,
        requireBottom: Boolean = false,
        /** 2.2.15: the agent whose draft is checked; with it, only the draft's box is compared ([draftRegion]). */
        agent: String? = null,
    ): Boolean {
        if (core || viewport.isBlank()) return false
        val region = if (agent != null && !requireBottom) draftRegion(viewport, agent) else null
        val screenCheck = if (region == null) exactViewportCheck(paneId, viewport, requireBottom)
            else "$PY -c ${shq(DRAFT_REGION_CHECK)} $herdr ${shq(paneId)} " + draftRegionArgs(viewport, region).joinToString(" ") { shq(it) }
        val check = occupantCheckCommand(paneId, occupant) + " && " + screenCheck
        val send = cmd("pane", "send-keys", paneId, *keys.toTypedArray())
        val result = runWriteResult("$check && echo $OCCUPANT_PASSED_MARK && $send", connection, permit)
        if (result.exit == 0) return true
        val lines = result.out.lineSequence().map(String::trim).toSet()
        if (result.exit == -2 || OCCUPANT_PASSED_MARK in lines) throw DeliveryUncertain("The key may have gone through.")
        return false
    }

    /** Submit a native warning command only from the live warning and a guarded empty composer. */
    internal suspend fun submitWarningCommand(pane: Pane, warning: String, connection: Any, allowed: () -> Boolean): Boolean {
        if (core || !allowed()) return false
        val (live, occupant) = cardPaneGuarded(pane.id, connection) ?: return false
        if (occupant == null || !sameOccupant(pane, live) || !allowed()) return false
        val viewport = readStyledViewport(pane.id, connection, timeoutSeconds = 2)
        val (after, afterOccupant) = cardPaneGuarded(pane.id, connection) ?: return false
        if (occupant != afterOccupant || !sameOccupant(live, after) || !allowed()) return false
        val command = checkedWarningCommand(after, viewport, warning) ?: return false
        val check = occupantCheckCommand(pane.id, occupant) + " && " + exactViewportCheck(pane.id, viewport, requireBottom = true, requireIdle = true)
        val send = cmd("pane", "run", pane.id, command)
        val result = runWriteResult("$check && echo $OCCUPANT_PASSED_MARK && $send", connection, WritePermit(allowed))
        if (result.exit == 0) return true
        if (result.exit == -2 || result.out.lineSequence().any { it.trim() == OCCUPANT_PASSED_MARK })
            throw DeliveryUncertain("The warning command may have gone through.")
        return false
    }

    /** What a sign-in card asks of the pane. The code goes with Enter; the command is the harness's own; cancel is its key. */
    internal enum class LoginAction { CODE, COMMAND, CANCEL }

    /**
     * 2.2.13: one sign-in step, sent to [pane] only while its screen still shows the same sign-in flow
     * ([shown], read again here) and the occupant and screen are byte for byte what this read saw. The
     * typed text is a credential when [action] is CODE: it is never logged or put in an error, and a
     * failure says only that the pane could not be checked. True when it went; false when nothing was
     * typed; [DeliveryUncertain] (fixed text) when it may have gone.
     */
    internal suspend fun submitLoginAction(
        pane: Pane, action: LoginAction, text: String?, shown: LoginPrompt, connection: Any, allowed: () -> Boolean,
    ): Boolean {
        if (core || !allowed()) return false
        val (live, occupant) = cardPaneGuarded(pane.id, connection) ?: return false
        if (occupant == null || !sameOccupant(pane, live) || !allowed()) return false
        val viewport = readStyledViewport(pane.id, connection, timeoutSeconds = 2)
        val (after, afterOccupant) = cardPaneGuarded(pane.id, connection) ?: return false
        if (occupant != afterOccupant || !sameOccupant(live, after) || !allowed()) return false
        val now = detectLogin(after.agent, stripAnsi(viewport)) ?: return false
        if (!now.sameAs(shown)) return false
        val typed = when (action) {
            LoginAction.CODE -> text?.trim()?.takeIf { now.flow == LoginFlow.PASTE_BACK && loginCodeIsSendable(it) } ?: return false
            LoginAction.COMMAND -> now.loginCommand?.takeIf { now.flow == LoginFlow.SIGNED_OUT || now.flow == LoginFlow.TOKEN_EXPIRED } ?: return false
            LoginAction.CANCEL -> null
        }
        val cancelKey = if (action == LoginAction.CANCEL) now.cancelKey ?: return false else null
        val check = occupantCheckCommand(pane.id, occupant) + " && " + exactViewportCheck(pane.id, viewport, requireBottom = true)
        val send = if (typed != null) cmd("pane", "run", pane.id, typed) else cmd("pane", "send-keys", pane.id, cancelKey!!)
        val result = runWriteResult("$check && echo $OCCUPANT_PASSED_MARK && $send", connection, WritePermit(allowed))
        if (result.exit == 0) return true
        if (result.exit == -2 || result.out.lineSequence().any { it.trim() == OCCUPANT_PASSED_MARK })
            throw DeliveryUncertain("The sign-in step may have gone through.")
        return false
    }

    /**
     * 2.2.15: a restart-to-apply update notice (Claude Code's "Update installed · restart to apply", Grok's "Restart to
     * apply"): the harness's own quit command, typed into [pane] only when a fresh read shows the same notice, the
     * agent idle with its input box positively empty and no question open, and the occupant and screen are byte for
     * byte what that read saw. True when it went; false when nothing was typed; [DeliveryUncertain] when it may have.
     */
    internal suspend fun submitUpdateQuit(pane: Pane, shown: AgentUpdates.Notice, connection: Any, allowed: () -> Boolean): Boolean {
        if (core || !allowed() || !shown.restartToApply) return false
        val command = AgentUpdates.spec(shown.harness)?.quitCommand ?: return false
        val (live, occupant) = cardPaneGuarded(pane.id, connection) ?: return false
        if (occupant == null || !sameOccupant(pane, live) || !allowed()) return false
        val viewport = readStyledViewport(pane.id, connection, timeoutSeconds = 2)
        val (after, afterOccupant) = cardPaneGuarded(pane.id, connection) ?: return false
        if (occupant != afterOccupant || !sameOccupant(live, after) || !allowed()) return false
        val agent = after.agent ?: return false
        if (ruleAgent(agent) != shown.harness || after.status !in setOf(Status.IDLE, Status.DONE)) return false
        val now = AgentUpdates.notice(agent, viewport) ?: return false
        if (now != shown || inputLineOf(viewport, agent) != "" || composerDraftOf(viewport, agent) != null ||
            composerFooterSaysWorking(viewport, agent) || detectPrompt(viewport, blocked = false, agent = agent) != null) return false
        val check = occupantCheckCommand(pane.id, occupant) + " && " + exactViewportCheck(pane.id, viewport, requireBottom = true, requireIdle = true)
        val result = runWriteResult("$check && echo $OCCUPANT_PASSED_MARK && " + cmd("pane", "run", pane.id, command), connection, WritePermit(allowed))
        if (result.exit == 0) return true
        if (result.exit == -2 || result.out.lineSequence().any { it.trim() == OCCUPANT_PASSED_MARK })
            throw DeliveryUncertain("The quit command may have gone through.")
        return false
    }

    /** 2.2.15: why a "!" command card typed nothing, or that it went ([submitBangCommand]). */
    internal enum class BangSend {
        SENT, DRAFT, NOT_IDLE, ASKING, NOT_CHECKED, HELPER_VIEW, NO_SHELL_MODE, UNCONFIRMED,
        /** Herdr accepted the command and Codex left shell mode. Output may have scrolled away. */
        SUBMITTED,
        /** 2.2.20: the "!" is (or may be) in the box, but the link or the screen went before the command could follow. */
        BANG_LEFT,
    }

    /** 2.2.19: reads after "!" (for the shell mode) and after Enter (for the command), [bangReadPauseMs] apart. */
    @Volatile internal var bangReads = 6
    @Volatile internal var bangReadPauseMs = 250L

    /** The first fresh read of [paneId] that [ok] accepts, or null after [bangReads] reads. */
    private suspend fun readUntil(paneId: String, connection: Any, ok: (String) -> Boolean): String? {
        repeat(bangReads) {
            delay(bangReadPauseMs)
            val screen = try {
                readStyledViewport(paneId, connection, timeoutSeconds = 2)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
            if (screen != null && ok(screen)) return screen
        }
        return null
    }

    /**
     * Verify the occupant and empty composer before sending ! alone. Only type a command after
     * a fresh read shows empty shell mode. Resume only the bang this row owns. [typing] marks
     * the first possible write. [BangSend.SENT] has a visible receipt. [BangSend.SUBMITTED]
     * confirms submission without claiming a result. Never replay a write of uncertain outcome.
     */
    internal suspend fun submitBangCommand(pane: Pane, text: String, connection: Any, force: Boolean = false,
                                           ownBang: Boolean = false, onBang: (Boolean) -> Unit = {}, typing: () -> Unit = {},
                                           allowed: () -> Boolean): BangSend {
        if (core || !allowed() || !BangCommands.sendable(text)) return BangSend.NOT_CHECKED
        // A refused check typed nothing: the screen moved after the read (a timer, a new row), so it is read again.
        repeat(BANG_TRIES) { tryBangCommand(pane, text, connection, force, ownBang, onBang, typing, allowed)?.let { return it } }
        return BangSend.NOT_CHECKED
    }

    /** The check that runs on the computer right before a write: Claude's input box alone (timers tick around it), else the whole screen. */
    private fun bangScreenCheck(pane: Pane, viewport: String, screenIdle: Boolean): String {
        val box = if (judgedByScreen(pane)) claudeBoxRegion(viewport) else null
        return if (box == null) exactViewportCheck(pane.id, viewport, requireBottom = true, screenIdle = screenIdle && !judgedByScreen(pane))
        else "$PY -c ${shq(DRAFT_REGION_CHECK)} $herdr ${shq(pane.id)} " + draftRegionArgs(viewport, box).joinToString(" ") { shq(it) }
    }

    /** A blocked status herdr left behind is not judged here: that pane keeps the whole-screen check. */
    private fun judgedByScreen(pane: Pane) = takesInputDuringBackgroundWork(pane.agent) && pane.status != Status.NEEDS_YOU

    private fun checkRefused(r: com.billmongan.herdrdroid.ssh.ExecResult) =
        r.exit == CARD_CHANGED_EXIT && r.out.lineSequence().none { it.trim() == OCCUPANT_PASSED_MARK }

    /** One attempt of [submitBangCommand]; null when nothing was typed because the screen moved between the read and the check. */
    private suspend fun tryBangCommand(pane: Pane, text: String, connection: Any, force: Boolean, ownBang: Boolean, onBang: (Boolean) -> Unit, typing: () -> Unit, allowed: () -> Boolean): BangSend? {
        val viewport: String
        val after: Pane
        val occupant: String?
        try {
            val (live, digest) = cardPaneGuarded(pane.id, connection) ?: return BangSend.NOT_CHECKED
            if (digest == null || !sameOccupant(pane, live) || !allowed()) return BangSend.NOT_CHECKED
            viewport = readStyledViewport(pane.id, connection, timeoutSeconds = 2)
            val (now, nowDigest) = cardPaneGuarded(pane.id, connection) ?: return BangSend.NOT_CHECKED
            if (digest != nowDigest || !sameOccupant(live, now) || !allowed()) return BangSend.NOT_CHECKED
            // 2.2.19: the status of this read, never the one the chat row held at the tap (it can be a turn behind).
            if (!takesInputDuringBackgroundWork(now.agent) && live.status == Status.WORKING) return BangSend.NOT_IDLE
            after = now
            occupant = digest
        } catch (_: HerdrError) {
            return BangSend.NOT_CHECKED
        }
        val agent = after.agent ?: return BangSend.NOT_CHECKED
        if (!BangCommands.runsInComposer(agent)) return BangSend.NOT_CHECKED
        if (detectPrompt(viewport, blocked = after.status == Status.NEEDS_YOU, agent = agent) != null) return BangSend.ASKING
        val working = if (takesInputDuringBackgroundWork(agent)) claudeBusy(viewport) && !force
            else after.status == Status.WORKING || composerFooterSaysWorking(viewport, agent)
        if (working) return BangSend.NOT_IDLE
        if (claudeSubagentView(viewport) != null) return BangSend.HELPER_VIEW
        // Already in its shell mode: taken over only when this command's own earlier try left the "!" there, alone.
        val inShellMode = shellModeText(viewport, agent)?.also { if (!ownBang || it.isNotEmpty()) return BangSend.DRAFT } != null
        if (!inShellMode) onBang(false)
        if (!inShellMode && inputLineOf(viewport, agent) == null) return BangSend.NOT_CHECKED
        if (!inShellMode && inputLineOf(viewport, agent) != "" || composerDraftOf(viewport, agent) != null) return BangSend.DRAFT
        // 2.2.19 (the user: "Run as command doesn't work"): typed in one write, "! cmd" reached OpenCode and Antigravity
        // as a message to their model, because their shell mode starts only when "!" is typed into an empty box. So
        // "!" goes alone, a fresh read must show the shell mode, and only then the command goes, with Enter. A last
        // read confirms the command left the input box and shows on the screen.
        val sameAgent = occupantCheckCommand(pane.id, checkNotNull(occupant)) + " && "
        suspend fun write(screen: String, idle: Boolean, vararg keys: String) = runWriteResult(
            sameAgent + bangScreenCheck(after, screen, idle) + " && echo $OCCUPANT_PASSED_MARK && " + cmd("pane", *keys), connection, WritePermit(allowed))
        if (!inShellMode) {
            onBang(true)
            typing()
            val bang = try { write(viewport, true, "send-text", pane.id, "!") } catch (_: WriteRevoked) {
                onBang(false)
                return BangSend.NOT_CHECKED
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                return BangSend.BANG_LEFT // only the "!" was on its way, never the command
            }
            if (checkRefused(bang)) { onBang(false); return null }
            if (bang.exit != 0) {
                if (bang.exit < 0 && bang.exit != NO_CHANNEL || bang.out.lineSequence().any { it.trim() == OCCUPANT_PASSED_MARK }) return BangSend.BANG_LEFT
                onBang(false)
                return BangSend.NOT_CHECKED
            }
        }
        val command = text.removePrefix("!").trim()
        repeat(BANG_TRIES) {
            // Every read of the shell mode must show its box empty: what was typed there meanwhile is not ours to send.
            var read = false
            var typed: String? = null
            val mode = (if (inShellMode && it == 0) viewport else readUntil(pane.id, connection) { s ->
                read = true
                typed = shellModeText(s, agent)
                typed != null
            }) ?: return if (read) BangSend.NO_SHELL_MODE else BangSend.BANG_LEFT
            if (!typed.isNullOrEmpty()) return BangSend.DRAFT
            // Resuming our own shell prompt skips the initial bang write.
            if (inShellMode) typing()
            // The preceding "!" cannot tell us whether the command itself reached the pane.
            val trace = com.billmongan.herdrdroid.ssh.SendTrace()
            val result = try {
                kotlinx.coroutines.withContext(trace) { write(mode, false, "run", pane.id, command) }
            } catch (_: WriteRevoked) {
                return BangSend.BANG_LEFT
            } catch (e: Exception) {
                if (!trace.started && (e is com.billmongan.herdrdroid.ssh.ConnectionChanged || e is com.billmongan.herdrdroid.ssh.LinkDown)) {
                    com.billmongan.herdrdroid.diag.DiagLog.log("recover", "${pane.id}: command interrupted before submission")
                    return BangSend.BANG_LEFT
                }
                throw e
            }
            if (checkRefused(result)) return@repeat
            if (result.exit != 0) {
                if (result.exit < 0 && result.exit != NO_CHANNEL || result.out.lineSequence().any { it.trim() == OCCUPANT_PASSED_MARK })
                    throw DeliveryUncertain("The command may have gone through.")
                return BangSend.BANG_LEFT
            }
            // A fast command can scroll its own receipt out of the viewport. Only after a successful
            // guarded run can a return from shell mode to the same Codex session confirm submission.
            var returned = false
            val receipt = readUntil(pane.id, connection) { screen ->
                returned = canonicalAgent(agent) == "codex" && inputLineOf(screen, agent) == "" &&
                    shellModeText(screen, agent) == null
                bangCommandShown(screen, command, agent)
            }
            if (receipt != null) return BangSend.SENT
            if (returned && allowed()) {
                val current = try { cardPaneGuarded(pane.id, connection) } catch (_: HerdrError) { null }
                if (current != null && current.second == occupant && sameOccupant(after, current.first)) return BangSend.SUBMITTED
            }
            return BangSend.UNCONFIRMED
        }
        return BangSend.BANG_LEFT
    }

    /** How a resume launch after an update ended. */
    internal sealed interface UpdateRestart {
        /** The launch ran and herdr (or the pane) took it. */
        object Started : UpdateRestart
        /** Nothing was typed: the pane was not the same terminal at its shell prompt, or could not be checked. */
        object NotSent : UpdateRestart
        /** The launch ran and failed; [message] is its own last error line. */
        data class Failed(val message: String) : UpdateRestart
    }

    /** 2.2.15: the documented resume launch of [run]'s harness, sent at its shell prompt under the usual checks. */
    internal suspend fun submitUpdateRestart(pane: Pane, run: UpdateRun, connection: Any, allowed: () -> Boolean): UpdateRestart {
        val spec = run.spec
        return submitResumeLaunch(pane, run.harness, run.terminalId, spec.herdrKind, spec.executable, spec.resumeArgs(run.sessionId), connection, allowed)
    }

    /**
     * 2.2.17: an agent that quit out of [pane]. Sends the fixed launch [kind]/[executable] and [args] through the
     * same guarded shell-prompt check as an update restart; nothing typed is free text.
     */
    internal suspend fun submitResumeLaunch(
        pane: Pane, expectAgent: String?, expectedTerminal: String?, kind: String?, executable: String, args: List<String>,
        connection: Any, allowed: () -> Boolean,
    ): UpdateRestart {
        if (core || !allowed()) return UpdateRestart.NotSent
        val (live, occupant) = cardPaneGuarded(pane.id, connection) ?: return UpdateRestart.NotSent
        if (occupant == null || expectedTerminal != null && live.terminalId != expectedTerminal || !allowed()) return UpdateRestart.NotSent
        val liveAgent = ruleAgent(live.agent)
        if (liveAgent != null && expectAgent != null && liveAgent != expectAgent) return UpdateRestart.NotSent
        val viewport = readStyledViewport(pane.id, connection, timeoutSeconds = 2)
        val (after, afterOccupant) = cardPaneGuarded(pane.id, connection) ?: return UpdateRestart.NotSent
        if (occupant != afterOccupant || after.terminalId != live.terminalId || !allowed()) return UpdateRestart.NotSent
        if (!AgentUpdates.atShellPrompt(viewport)) return UpdateRestart.NotSent
        val check = occupantCheckCommand(pane.id, occupant) + " && " + exactViewportCheck(pane.id, viewport, requireBottom = true)
        val launch = kind?.let { k ->
            cmd("agent", "start", pane.tabLabel.ifBlank { k }, "--kind", k, "--pane", pane.id, "--timeout", "90000", "--", *args.toTypedArray())
        } ?: cmd("pane", "run", pane.id, (listOf(executable) + args).joinToString(" "))
        val result = runWriteResult("$check && echo $OCCUPANT_PASSED_MARK && $launch", connection, WritePermit(allowed), timeoutSeconds = 120)
        if (result.exit == 0) return UpdateRestart.Started
        val passed = result.out.lineSequence().any { it.trim() == OCCUPANT_PASSED_MARK }
        if (result.exit == -2) throw DeliveryUncertain("The restart may have gone through.")
        if (!passed) return UpdateRestart.NotSent
        val why = (result.err.lines() + result.out.lines()).map { it.trim() }
            .lastOrNull { it.isNotBlank() && it != OCCUPANT_PASSED_MARK }?.take(300)
        return UpdateRestart.Failed(why ?: "The restart failed (exit ${result.exit}).")
    }

    /** Called only from a user tap while the caller holds the pane's dispatch lane. */
    internal suspend fun readPaneWarnings(pane: Pane, connection: Any, allowed: () -> Boolean,
        canOpen: () -> Boolean): PaneWarningResult {
        if (core) return PaneWarningResult.Unavailable("Open in terminal to read.")
        fun current() = connectionIdentity === connection && allowed()
        return try {
            readCodexWarningPages(
                expected = pane,
                allowed = ::current,
                read = read@{
                    val (live, occupant) = cardPaneGuarded(pane.id, connection) ?: return@read null
                    if (occupant == null || !sameOccupant(pane, live) || !current()) return@read null
                    val viewport = readStyledViewport(pane.id, connection, timeoutSeconds = 2)
                    val (after, afterOccupant) = cardPaneGuarded(pane.id, connection) ?: return@read null
                    if (occupant != afterOccupant || !sameOccupant(live, after) || !current()) return@read null
                    WarningPaneFrame(after, occupant, viewport)
                },
                send = { frame, key ->
                    sendCheckedDraftKeys(pane.id, listOf(key), frame.viewport, frame.occupant, connection,
                        WritePermit { current() && (key != "f2" || canOpen()) }, requireBottom = true)
                },
                pause = { delay(100) },
                canOpen = canOpen,
            )
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (_: DeliveryUncertain) {
            PaneWarningResult.Unavailable("A warning key may have gone through. Open Terminal to check the pane.")
        } catch (_: Exception) {
            PaneWarningResult.Unavailable("The pane could not be verified. Open Terminal to check it.")
        }
    }

    /** Keys that go only while [permit] is open; on herdr-core as `hc keys` (2.2.0: the mode menu works there too). */
    internal suspend fun sendPermittedKeys(paneId: String, keys: List<String>, connection: Any, permit: WritePermit) =
        runWrite(if (core) hcCmd("keys", paneId, *keys.toTypedArray()) else cmd("pane", "send-keys", paneId, *keys.toTypedArray()),
            expectedConnection = connection, permit = permit)

    private fun usageSnapshotCommand(paneId: String, agent: String) =
        "$PY -c ${shq(USAGE_OVERLAY_SNAPSHOT)} $herdr ${shq(paneId)} ${shq(agent)}"

    internal suspend fun readUsageOverlay(paneId: String, agent: String, anyAgent: Boolean = false, expectedConnection: Any? = null): UsageOverlay? =
        (readUsageState(paneId, agent, anyAgent, expectedConnection) as? UsageState.Open)?.overlay

    /** The guarded live snapshot (occupant digest and visible screen), or null when refused or unreadable. */
    private suspend fun panelSnapshot(paneId: String, agent: String): Pair<String, String>? {
        if (core) return null
        val json = runNow(usageSnapshotCommand(paneId, agent), timeoutSeconds = 5).trim()
        if (json.isEmpty()) return null
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val visible = o.optString("visible")
        if (visible.length > 20_000) return null
        return (o.optString("occupant").ifEmpty { return null }) to visible
    }

    /**
     * The guarded live read for closing an informational panel (2.2.1, [closePanelAndVerify]): a
     * positively identified panel, the composer back, something that must not get an Esc, or can't tell.
     */
    internal suspend fun readPanelState(paneId: String, agent: String): PanelState {
        val (occupant, visible) = panelSnapshot(paneId, agent) ?: return PanelState.Unknown
        return panelStateOf(agent, occupant, visible)
    }

    /**
     * The guarded live read of [paneId] (2.1.4): its usage dialog in a known layout, no dialog, or
     * can't tell (the read was refused: the pane is working, scrolled back, or changed occupant;
     * or the dialog's hint is drawn in a layout the app doesn't know).
     */
    internal suspend fun readUsageState(paneId: String, agent: String, anyAgent: Boolean = false, expectedConnection: Any? = null): UsageState {
        // 2.2.1: [anyAgent] when a panel shows on a recent read of an agent outside the usage set.
        if (core || (agent !in USAGE_DIALOG_AGENTS && !anyAgent)) return UsageState.Unknown
        val json = runNow(usageSnapshotCommand(paneId, agent), timeoutSeconds = 5, expectedConnection = expectedConnection).trim()
        if (json.isEmpty()) return UsageState.Unknown
        val objectJson = runCatching { JSONObject(json) }.getOrNull() ?: return UsageState.Unknown
        val visible = objectJson.optString("visible")
        if (visible.length > 20_000) return UsageState.Unknown
        if (dismissibleUsageFrame(agent, visible) != null) return UsageState.Open(UsageOverlay(objectJson.getString("occupant"), visible))
        return if (usageDialogHint(agent, visible) || visible.isBlank()) UsageState.Unknown else UsageState.Closed
    }

    internal suspend fun closeUsageOverlay(paneId: String, agent: String, overlay: UsageOverlay, expectedConnection: Any? = null): Boolean {
        if (core || dismissibleUsageFrame(agent, overlay.visible) == null) return false
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(overlay.visible.toByteArray()).joinToString("") { "%02x".format(it) }
        val expected = "${shq(overlay.occupant)} ${shq(digest)}"
        // Repeat the exact compare on the server, rather than sending an unguarded Escape over SSH.
        // Herdr does not expose an atomic compare-and-send; the final local CLI call is still separate.
        return runWrite("${usageSnapshotCommand(paneId, agent)} $expected", timeoutSeconds = 5, expectedConnection = expectedConnection).trim() == "sent"
    }

    /**
     * Scrolls Claude's /btw panel one step (2.1.4): Down, under the same server-side exact-snapshot
     * check as [closeUsageOverlay], so it goes only to the panel just read. Only for a panel the app opened.
     */
    internal suspend fun scrollBtwOverlay(paneId: String, overlay: UsageOverlay, expectedConnection: Any? = null): Boolean {
        if (core || claudeBtwOverlay(overlay.visible) == null) return false
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(overlay.visible.toByteArray()).joinToString("") { "%02x".format(it) }
        return runWrite("${usageSnapshotCommand(paneId, "claude")} ${shq(overlay.occupant)} ${shq(digest)} down", timeoutSeconds = 5, expectedConnection = expectedConnection).trim() == "sent"
    }

    /**
     * Reads what the agent in [pane] has added to its own session log since [cursor], by sending
     * the transcript reader on standard input to the computer's python3. Nothing is installed or
     * written there. Null when the pane has no agent.
     */
    /** 2.2.6: the read is named "log-read" in the diagnostic log. */
    suspend fun transcript(pane: Pane, cursor: String, script: ByteArray, open: Boolean = false): TranscriptRead? =
        kotlinx.coroutines.withContext(com.billmongan.herdrdroid.diag.ReadLabel("log-read").let { if (open) it + com.billmongan.herdrdroid.ssh.OpenPane else it }) {
            transcriptRead(pane, cursor, script)
        }

    private suspend fun transcriptRead(pane: Pane, cursor: String, script: ByteArray): TranscriptRead? {
        val agent = pane.agent ?: return null
        val command = "$PYZ ${shq(agent)} ${shq(pane.cwd)} ${shq(Transcript.withLive(cursor, pane.id, pane.namedSession, pane.chain))}"
        val scriptBytes = z(script)
        val seam = commands
        val r = if (seam != null) seam.input(command, scriptBytes, checkNotNull(seam.connection))
            else ssh.execInput(command, scriptBytes)
        if (r.exit != 0 || r.out.isBlank()) {
            val why = r.err.trim().lines().lastOrNull { it.isNotBlank() } ?: "the reader exited ${r.exit}"
            return TranscriptRead(false, why, "", false, false, null, emptyList())
        }
        return Transcript.parseRead(r.out).readIn(pane)
    }

    /** The report of the live session, marked with the terminal it was read in. */
    private fun TranscriptRead.readIn(pane: Pane) = copy(live = live?.copy(terminal = pane.terminalId))

    /** A short receipt read bound to the notice's connection, with no automatic reconnect. */
    internal suspend fun noticeHistory(pane: Pane, cursor: String, script: ByteArray, connection: Any): TranscriptRead? {
        val agent = pane.agent ?: return null
        val command = "$PYZ ${shq(agent)} ${shq(pane.cwd)} ${shq(Transcript.withLive(cursor, pane.id, pane.namedSession))}"
        val input = z(script)
        val result = commands?.input(command, input, connection) ?: ssh.execInput(command, input, 3, connection)
        return if (result.exit == 0 && result.out.isNotBlank()) Transcript.parseRead(result.out) else null
    }

    /** One image inside an agent's log, fetched with the reader's image mode. */
    suspend fun logImage(file: String, offset: Long, index: String, script: ByteArray): ByteArray {
        val r = ssh.execInput("$PYZ __image__ ${shq(file)} $offset ${shq(index)}", z(script))
        val o = runCatching { JSONObject(r.out) }.getOrNull() ?: throw HerdrError("The image couldn't be read.", r.exit)
        if (!o.optBoolean("ok")) throw HerdrError(o.optString("why").ifBlank { "The image couldn't be read." }, r.exit)
        return java.util.Base64.getMimeDecoder().decode(o.getString("data"))
    }

    /** One OpenCode blob (an attachment it stored in its database). */
    suspend fun blob(db: String, hash: String, script: ByteArray): ByteArray {
        val r = ssh.execInput("$PYZ __blob__ ${shq(db)} ${shq(hash)}", z(script))
        val o = runCatching { JSONObject(r.out) }.getOrNull() ?: throw HerdrError("The attachment couldn't be read.", r.exit)
        if (!o.optBoolean("ok")) throw HerdrError(o.optString("why").ifBlank { "The attachment couldn't be read." }, r.exit)
        return java.util.Base64.getMimeDecoder().decode(o.getString("data"))
    }

    /** A file on the computer, up to [maxBytes]; "~/" paths are taken from the home folder. */
    suspend fun fetchFile(path: String, maxBytes: Long = 50L * 1024 * 1024): ByteArray {
        val p = if (path.startsWith("~/")) "\"\$HOME\"/" + shq(path.removePrefix("~/")) else shq(path)
        // The type too (1.3.0, from a code review): /dev/zero, /dev/urandom or a pipe has size 0 and
        // would be read forever, so only a regular file is fetched, and never more than [maxBytes].
        // The mode bits (%f, hex), not %F, whose words are translated on a host in another language
        // (1.3.2, from a code review): a regular file has 0x8000 in S_IFMT (0xF000).
        val (mode, size) = ssh.exec("stat -L -c '%f|%s' -- $p").let { r ->
            if (r.exit != 0) throw HerdrError("That file isn't there (${path.substringAfterLast('/')}).", r.exit)
            val f = r.out.trim().split('|')
            (f.getOrNull(0)?.toLongOrNull(16) ?: -1L) to (f.getOrNull(1)?.toLongOrNull() ?: 0L)
        }
        if (mode < 0 || (mode and 0xF000L) != 0x8000L) throw HerdrError("That isn't a regular file, so it isn't fetched.", 0)
        if (size > maxBytes) throw HerdrError("That file is ${size / (1024 * 1024)} MB, over the ${maxBytes / (1024 * 1024)} MB limit.", 0)
        val (exit, bytes) = ssh.execBytes("head -c ${maxBytes} -- $p", maxBytes = (maxBytes + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        if (exit != 0) throw HerdrError("That file couldn't be read.", exit)
        return bytes
    }

    /**
     * Copies a file from the phone to ~/.herdrdroid/inbox on the computer and returns its full
     * path there, so a message can point the agent at it.
     */
    suspend fun upload(name: String, bytes: ByteArray): String = uploadVerified(name, bytes).path

    /**
     * 2.2.7 (the user: "I'm not sure if that attached file actually got to you"): [upload] with a
     * receipt. The same command that writes the file reads back its size and SHA-256 on the
     * computer; a mismatch is written again once, then refused ([UploadMismatch]), so a message
     * never points at a missing or partial file. Logged with the inbox file name, size and result only.
     * [admission] (2.2.19) is asked right before each try starts ([WriteRevoked]).
     */
    suspend fun uploadVerified(name: String, bytes: ByteArray, expectedConnection: Any? = connectionIdentity,
                               admission: (() -> Boolean)? = null): UploadReceipt {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_').take(80).ifBlank { "file" }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val want = sha256Hex(bytes)
        // Pre-review H1: unique per upload (two long texts in the same second used one name, so the
        // first message pointed at the second text): the content's hash and a random part.
        val unique = want.take(8) + "-" + java.util.UUID.randomUUID().toString().take(8)
        val rel = ".herdrdroid/inbox/$stamp-$unique-$safe"
        val f = "\"\$HOME\"/${shq(rel)}"
        val command = inboxUploadCommand(rel, bytes.size)
        var last: String? = null
        // 2.2.7 (Codex's review): bound to the connection it started on (a replacement refuses it)
        // and counted as a send, so the small-packets fallback waits for it instead of cutting it.
        val pinned = expectedConnection
        if (pinned != null && connectionIdentity !== pinned) throw com.billmongan.herdrdroid.ssh.ConnectionChanged()
        ssh.beginSend()
        try {
            for (attempt in 1..2) {
                val permit = admission?.let(::WritePermit)
                val r = commands?.let { permit.admit(); it.input(command, bytes, pinned ?: it.connection ?: Any()) }
                    ?: ssh.execInput(command, bytes, timeoutSeconds = 120, expectedConnection = pinned, permit = permit)
                if (r.exit != 0) {
                    val err = r.err.trim().lines().lastOrNull { it.isNotBlank() }.orEmpty()
                    // Pre-review M4: a full disk or a refused folder will not get better by trying again.
                    val permanent = Regex("No space|Permission denied|Read-only file system|Disk quota", RegexOption.IGNORE_CASE).containsMatchIn(err)
                    com.billmongan.herdrdroid.diag.DiagLog.log("send", "upload bytes=${bytes.size} try=$attempt result=failed exit=${r.exit} permanent=$permanent")
                    throw UploadFailed(err.ifBlank { "the upload failed (exit ${r.exit})" }, permanent)
                }
                val out = r.out.lines().map { it.trim() }
                val at = out.lastIndexOf(UPLOAD_MARKER)
                val path = out.getOrNull(at + 1).orEmpty()
                val size = out.getOrNull(at + 2)?.toLongOrNull()
                val hash = out.getOrNull(at + 3)?.lowercase()
                val noSum = hash == "nosum"
                val ok = at >= 0 && path.isNotEmpty() && size == bytes.size.toLong() && (noSum || hash == want)
                // Pre-review L7: no file name in the log, only the size and the result.
                com.billmongan.herdrdroid.diag.DiagLog.log("send", "upload bytes=${bytes.size} try=$attempt verify=${if (!ok) "mismatch" else if (noSum) "size-only" else "ok"} remote_bytes=${size ?: "unknown"}")
                if (ok) return UploadReceipt(path, bytes.size.toLong(), if (noSum) "" else want)
                last = if (size != bytes.size.toLong()) "the computer has ${size ?: "unknown"} of ${bytes.size} bytes" else "its checksum didn't match"
                // The mismatched copy is set aside (never deleted) so the next try writes a fresh one.
                runCatching {
                    val keep = "mv -f $f \"\$HOME\"/${shq("$rel.failed")} 2>/dev/null; true"
                    commands?.let { it.immediate(keep, 10, pinned) } ?: ssh.execNow(keep, 10, pinned)
                }
            }
        } finally {
            ssh.endSend()
        }
        throw UploadMismatch(last ?: "it couldn't be checked")
    }

    /**
     * 2.2.7 Send a secret: this computer's runner for [SecretDrop] (the secret only on stdin), bound
     * to [connection] (Codex's review): a command never opens or uses a replacement connection
     * ([com.billmongan.herdrdroid.ssh.ConnectionChanged] instead), and the save counts as a send.
     */
    internal fun secretRunOn(connection: Any) = SecretDrop.Run { command, stdin ->
        if (stdin != null) commands?.let { it.input(command, stdin, connection) }
            ?: ssh.execInput(command, stdin, timeoutSeconds = 120, expectedConnection = connection)
        else commands?.let { it.immediate(command, 10, connection) } ?: ssh.execNow(command, 10, connection)
    }

    /** 2.2.7 Send a secret: the send lane's count on this client's connection, for the whole send. */
    internal fun beginSecretSend() = ssh.beginSend()
    internal fun endSecretSend() = ssh.endSend()

    /** Automatic usage collection must never write to a pane. No inline-command fallback. */
    internal suspend fun readQuota(paneIds: List<String>, profile: QuotaProfile): QuotaReading? {
        val live = if (profile.cliCommand != null) cliQuota(profile) else screenQuota(paneIds, profile)
        return withReportFallback(profile, live)
    }

    private suspend fun screenQuota(paneIds: List<String>, profile: QuotaProfile): QuotaReading? {
        val parse = profile.screenUsage ?: return null
        if (core) return null
        return paneIds.firstNotNullOfOrNull { pane ->
            try {
                parse(readVisible(pane)).takeIf { it.isNotEmpty() }?.let { QuotaReading(System.currentTimeMillis(), it) }
            } catch (_: HerdrError) {
                null
            }
        }
    }

    private val reportLock = kotlinx.coroutines.sync.Mutex()
    private val providerUsageLock = kotlinx.coroutines.sync.Mutex()
    private var lastReport: Pair<Long, String?>? = null

    /** The server's saved quota report, read at most once a minute for every agent and the drawer together; null without one. */
    internal suspend fun savedReport(): String? = reportLock.withLock {
        lastReport?.takeIf { System.nanoTime() - it.first < 60_000_000_000L }?.let { return@withLock it.second }
        val r = pollExec(SAVED_QUOTA_REPORT_COMMAND, timeoutSeconds = 30)
        val json = r.out.takeIf { r.exit == 0 && it.length <= 256 * 1024 }
        if (r.exit != NO_CHANNEL) lastReport = System.nanoTime() to json
        json
    }

    /**
     * 2.3.5 (hd235-provider-usage): the server's provider-usage file, over the connection the app already has.
     * Null when there is no file, it is a link, or it is over [PROVIDER_USAGE_MAX_BYTES]; a bad file never raises.
     */
    internal suspend fun readProviderUsageFile(): String? = providerUsageLock.withLock {
        val r = pollExec(PROVIDER_USAGE_READ_COMMAND, timeoutSeconds = 30)
        if (r.exit != 0) return@withLock null
        r.out.takeIf { it.length <= PROVIDER_USAGE_MAX_BYTES }
    }

    /** 2.2.12: each agent session's context use by tab label; empty when the report is missing or fails. */
    internal suspend fun contextUse(): Map<String, ContextReading> {
        val r = pollExec(CONTEXT_COMMAND, timeoutSeconds = 45)
        if (r.exit != 0) return emptyMap()
        return parseContextUse(r.out, System.currentTimeMillis())
    }

    private suspend fun cliQuota(profile: QuotaProfile): QuotaReading? {
        val cmd = profile.cliCommand ?: return null
        val parse = profile.parseCli ?: return null
        val r = pollExec("PATH=\"\$HOME/.local/bin:\$PATH\" $cmd", timeoutSeconds = 60)
        if (r.exit != 0) return null
        val items = runCatching { parse(r.out) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return QuotaReading(System.currentTimeMillis(), items)
    }

    /** Closes a tab and everything in it (a helper made with [startAgent]). */
    /**
     * Closes [tabId] only over [connection], the one the user confirmed on: a reconnect in between
     * refuses with ConnectionChanged rather than closing on a different link (2.0.1 finding 2).
     */
    internal suspend fun closeTabOn(tabId: String, connection: Any) {
        if (core) {
            runCatching { runWrite(hcCmd("kill", tabId), expectedConnection = connection) }
            runWrite(hcCmd("rm", tabId), expectedConnection = connection)
            return
        }
        runWrite(cmd("tab", "close", tabId), expectedConnection = connection)
    }

    private fun paneTabListCommand(): String =
        cmd("pane", "list") + "; s=\$?; echo \"$TABS_MARK \$s\"; " + cmd("tab", "list") + " 2>/dev/null || true"

    internal suspend fun panesOn(connection: Any): List<Pane> =
        if (core) corePanes(runNow(hcCmd("ls", "--json"), 5, connection)) else parseTuiPaneList(runNow(paneTabListCommand(), 10, connection)).panes

    suspend fun closeTab(tabId: String) {
        if (core) {
            runCatching { run(hcCmd("kill", tabId)) }
            run(hcCmd("rm", tabId))
            return
        }
        run(cmd("tab", "close", tabId))
    }

    /** Renames a tab: in the app it is the session's name. */
    suspend fun renameTab(tabId: String, label: String) {
        // herdr-core keeps a terminal's name from `hc run --name`; `hc label name=` only adds a label.
        if (core) throw HerdrError("herdr-core can't rename a session.", 0)
        run(cmd("tab", "rename", tabId, label))
    }

    /**
     * Which agent programs this computer has, by `command -v` in a login shell: what the New
     * session sheet offers. Nothing is installed or changed.
     */
    suspend fun installedAgents(): List<String> {
        val names = INSTALLED_AGENT_NAMES
        // A login shell finds most; the usual per-user install folders catch the rest.  The check
        // is by program name (Kiro's is kiro-cli); what comes back is the agent's name.
        val command = "bash -lc " + shq(names.joinToString("; ") {
            val exe = agentExecutable(it)
            "{ command -v $exe || test -x \"\$HOME/.local/bin/$exe\" || test -x \"\$HOME/.$it/bin/$exe\"; } >/dev/null 2>&1 && echo $it"
        })
        val r = commands?.bulk(command) ?: ssh.exec(command)
        return r.out.lines().map { it.trim() }.filter { it in names }
    }

    /** A folder's entries, folders first, through the computer's python3 (names, kinds, sizes, times). */
    suspend fun listDir(path: String): List<DirEntry> {
        val target = if (path.startsWith("~")) "\"\$HOME\"" + shq(path.removePrefix("~")) else shq(path)
        val py = "import os,sys,json\np=os.path.realpath(sys.argv[1])\nout=[]\n" +
            "for e in sorted(os.scandir(p),key=lambda e:(not e.is_dir(),e.name.lower())):\n" +
            "  try:\n    st=e.stat()\n    out.append([e.name,e.is_dir(),st.st_size,int(st.st_mtime)])\n" +
            "  except Exception:\n    out.append([e.name,e.is_dir(),0,0])\n" +
            "print(json.dumps({'path':p,'entries':out[:2000]}))"
        val r = ssh.execInput("$PY - $target", py.toByteArray())
        if (r.exit != 0) throw HerdrError(r.err.trim().lines().lastOrNull() ?: "That folder couldn't be read.", r.exit)
        return parseDir(r.out)
    }

    internal suspend fun boardInventory(connection: Any): BoardInventory {
        check(!core)
        val command = cmd("plugin", "list", "--json")
        val result = commands?.immediate(command, 10, connection) ?: ssh.execNow(command, 10, connection)
        if (result.exit != 0) throw HerdrError("The Board plugin inventory could not be read.", result.exit)
        return parseBoardInventory(JSONObject(result.out))
    }

    /** 2.2.13: the read-only `board_setup.py probe` (plugin registration and any Board store on disk). */
    internal suspend fun probeBoardSetup(connection: Any, script: String): JSONObject {
        check(!core)
        val command = "HERDR_BIN_PATH=$herdr $PY -I -B -c ${shq(script)} probe"
        val result = commands?.input(command, ByteArray(0), connection) ?: ssh.execInputNow(command, ByteArray(0), 30, connection)
        if (result.exit == NO_CHANNEL) throw HerdrError(result.err, result.exit)
        if (result.exit != 0) throw HerdrError("The Board state could not be read. Check Python 3.12 on the server.", result.exit)
        return JSONObject(result.out)
    }

    internal suspend fun installBoardPlugin(
        connection: Any, script: String, bundle: ByteArray,
        mode: com.billmongan.herdrdroid.board.BoardSetupMode = com.billmongan.herdrdroid.board.BoardSetupMode.CREATE,
    ): JSONObject {
        check(!core)
        val command = "HERDR_BIN_PATH=$herdr $PY -I -B -c ${shq(script)}" + (mode.wire?.let { " $it" } ?: "")
        val result = commands?.input(command, bundle, connection) ?: ssh.execInputNow(command, bundle, 75, connection)
        if (result.exit == NO_CHANNEL) throw HerdrError(result.err, result.exit)
        if (result.exit != 0) throw HerdrError("The Board installer could not run. Check Python 3.12 on the server.", result.exit)
        return JSONObject(result.out)
    }

    internal fun boardEndpoint(root: String, connection: Any) = BoardEndpoint { operation, body ->
        val command = pluginCommand(root, "board.py", operation.wire)
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        val result = commands?.input(command, payload, connection)
            ?: ssh.execInputNow(command, payload, if (operation == BoardCommand.Wait) 32 else 15, connection, gives = operation == BoardCommand.Wait)
        val reply = runCatching { JSONObject(result.out) }.getOrNull()
        if (reply == null || (result.exit == 0) != (reply.opt("ok") == true))
            throw HerdrError("The Board plugin did not return a valid reply.", result.exit)
        reply
    }

    /** Past sessions of [agent] in [cwd], newest first, from the reader's session-list mode. */
    suspend fun sessions(
        agent: String, cwd: String, script: ByteArray, expectedConnection: Any? = null, timeoutSeconds: Long = 60,
    ): List<PastSession> {
        val command = "$PYZ __sessions__ ${shq(agent)} ${shq(cwd)}"
        val input = z(script)
        val r = commands?.let { it.input(command, input, expectedConnection ?: checkNotNull(it.connection)) }
            ?: ssh.execInput(command, input, timeoutSeconds, expectedConnection)
        val o = runCatching { JSONObject(r.out) }.getOrNull() ?: throw HerdrError("The session list couldn't be read.", r.exit)
        if (!o.optBoolean("ok")) throw HerdrError(o.optString("why").ifBlank { "The session list couldn't be read." }, r.exit)
        return parseSessions(o.optJSONArray("sessions") ?: org.json.JSONArray())
    }

    /** The shell form of a path, with "~" taken from the home folder. */
    internal fun shellPath(path: String) =
        if (path == "~") "\"\$HOME\"" else if (path.startsWith("~/")) "\"\$HOME\"/" + shq(path.removePrefix("~/")) else shq(path)

    /** Copies a file from the phone into [dir] (never over an existing file) and returns its path. */
    suspend fun uploadTo(dir: String, name: String, bytes: ByteArray): String {
        val safe = safeName(name) ?: throw HerdrError("That name can't be used for a file.", 0)
        val target = shellPath(dir.trimEnd('/') + "/" + safe)
        val r = ssh.execInput(
            "set -C; [ -e $target ] && { echo 'A file with that name is already there.' >&2; exit 3; }; cat > $target && printf %s $target",
            bytes, timeoutSeconds = 120,
        )
        if (r.exit != 0) throw HerdrError(r.err.trim().lines().lastOrNull { it.isNotBlank() } ?: "The upload failed (exit ${r.exit}).", r.exit)
        return r.out.trim()
    }

    /** Makes a folder inside [dir]. */
    suspend fun makeFolder(dir: String, name: String) {
        val safe = safeName(name) ?: throw HerdrError("That name can't be used for a folder.", 0)
        val r = ssh.exec("mkdir -- " + shellPath(dir.trimEnd('/') + "/" + safe))
        if (r.exit != 0) throw HerdrError(r.err.trim().ifBlank { "The folder couldn't be made." }, r.exit)
    }

    /** Renames [path] within its folder, refusing to replace anything already there. */
    suspend fun rename(path: String, newName: String) {
        val safe = safeName(newName) ?: throw HerdrError("That name can't be used.", 0)
        val to = path.substringBeforeLast('/') + "/" + safe
        val r = ssh.exec("mv -n -- ${shellPath(path)} ${shellPath(to)} && [ -e ${shellPath(to)} ] && [ ! -e ${shellPath(path)} ]")
        if (r.exit != 0) throw HerdrError(r.err.trim().ifBlank { "It couldn't be renamed (is that name taken?)." }, r.exit)
    }

    /**
     * Moves [path] into ~/scratch/herdrdroid-recycled-<date>, the recycle bin, instead of
     * deleting it. Nothing is ever deleted from the phone. Returns where it went.
     */
    suspend fun recycle(path: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val bin = "~/scratch/herdrdroid-recycled-$stamp"
        val name = path.trimEnd('/').substringAfterLast('/')
        val clock = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val dest = "$bin/$clock-$name"
        val r = ssh.exec("mkdir -p ${shellPath(bin)} && mv -n -- ${shellPath(path)} ${shellPath(dest)} && [ ! -e ${shellPath(path)} ]")
        if (r.exit != 0) throw HerdrError(r.err.trim().ifBlank { "It couldn't be moved to ~/scratch." }, r.exit)
        return dest
    }

    /**
     * A read with stdin from the background polls (log models, work counts, the work list, git
     * status). It goes through the command seam when there is one, like the transcript read, so a
     * test's fake computer answers it. Before, these reads dialed the fixture host on an IO thread,
     * and the refusal that came back declared the link lost in the middle of a test
     * (hd-flaky-stalestatus-1215).
     */
    internal suspend fun pollInput(command: String, input: ByteArray, timeoutSeconds: Long = 60): com.billmongan.herdrdroid.ssh.ExecResult {
        val seam = commands
        return if (seam != null) seam.input(command, input, checkNotNull(seam.connection))
            else ssh.execInput(command, input, timeoutSeconds = timeoutSeconds)
    }

    private val pollLock = kotlinx.coroutines.sync.Mutex()

    /** Counts the background reads that got no answer (no connection, no free channel, out of time), as opposed to an answer without a figure. */
    @Volatile internal var pollsWithoutAnswer = 0
        private set

    /**
     * The same for a background read without stdin (context use, a CLI usage report). 2.2.20: on a channel of its own,
     * one at a time, so a slow report never holds up the chat, the pane list or another read.
     */
    private suspend fun pollExec(command: String, timeoutSeconds: Long): com.billmongan.herdrdroid.ssh.ExecResult = pollLock.withLock {
        val seam = commands
        val connection = ssh.connectionIdentity
        val r = if (seam != null) seam.immediate(command, timeoutSeconds, seam.connection)
            else if (connection == null) com.billmongan.herdrdroid.ssh.ExecResult(-1, "", "not connected")
            else ssh.execInputNow(command, null, timeoutSeconds, connection, optional = true)
        if (r.exit < 0) pollsWithoutAnswer++
        r
    }

    /**
     * The model each Claude pane last answered with, read from the end of its newest session log
     * ("message":{"model":"claude-…"}), since Claude's footer doesn't show it. One short python3
     * run for all of them; nothing is written. Panes without a log are left out.
     * 2.2.32: a pi pane's footer names only its route, so the model that answered its last reply is read
     * from its log in the same run and kept in [readLogModels], as every answer is: a pane's log is read about
     * once a minute, whoever asks. [listed]: every pane the server has; what was read for any other is dropped.
     */
    suspend fun logModels(panes: List<Pane>, listed: Collection<Pane>? = null, now: Long = System.currentTimeMillis()): Map<String, String> {
        val server = ssh.diagServerId.orEmpty()
        listed?.let { forgetLogModels(server, it) }
        val want = panes.filter { logModelDue(server, it, now) }
        if (want.isNotEmpty()) {
            val r = pollInput("$PY - " + want.joinToString(" ") { shq(it.id + "\t" + it.cwd + "\t" + (it.sessionLog?.takeIf { _ -> isPiFooterAgent(it.agent) } ?: it.sessionId.orEmpty())) }, LOG_MODELS_PY.toByteArray())
            keepLogModels(server, want, if (r.exit != 0) null else runCatching { JSONObject(r.out.trim()) }.getOrNull(), now)
        }
        return panes.mapNotNull { p -> readLogModels[logKey(server, p)]?.claude?.let { p.id to it } }.toMap()
    }

    // ---- Work under a pane (the reader's __work__, __workcounts__, __tail__ and __stop__ modes) ----

    /** The processes, subagents and background tasks under [pane]. Read-only. */
    suspend fun work(pane: Pane, script: ByteArray): WorkInfo {
        val r = pollInput("$PYZ __work__ ${shq(pane.id)} ${shq(pane.agent.orEmpty())} ${shq(pane.cwd)} ${shq(pane.sessionId.orEmpty())}", z(script), timeoutSeconds = 30)
        if (r.out.isBlank()) throw HerdrError(r.err.trim().lines().lastOrNull { it.isNotBlank() } ?: "The work list couldn't be read.", r.exit)
        return parseWork(r.out)
    }

    /** For the cards: active subagents plus running background tasks, per pane. */
    /** Running subagents per pane, and subagents plus running background tasks ("busy"). */
    suspend fun workCounts(panes: List<Pane>, script: ByteArray): Pair<Map<String, Int>, Map<String, Int>> {
        // Every agent: its running commands count as work too (1.2.5), not only Claude's subagents.
        val list = panes.filter { !it.agent.isNullOrBlank() }
        if (list.isEmpty()) return emptyMap<String, Int>() to emptyMap()
        val arg = org.json.JSONArray(list.map { org.json.JSONArray(listOf(it.id, it.agent.orEmpty(), it.cwd, it.sessionId.orEmpty())) }).toString()
        val r = pollInput("$PYZ __workcounts__ ${shq(arg)}", z(script), timeoutSeconds = 30)
        return runCatching { parseWorkCounts(r.out) to parseBusyCounts(r.out) }.getOrDefault(emptyMap<String, Int>() to emptyMap())
    }

    /** A background task's output since [offset]; -1 starts from its last 64 KB. */
    suspend fun tail(file: String, offset: Long, script: ByteArray, before: Long = -1): TailRead {
        val r = ssh.execInput("$PYZ __tail__ ${shq(file)} $offset" + if (before >= 0) " $before" else "", z(script))
        if (r.out.isBlank()) throw HerdrError(r.err.trim().lines().lastOrNull { it.isNotBlank() } ?: "The output couldn't be read.", r.exit)
        return parseTail(r.out)
    }

    /**
     * Stops process [pid] in [paneId] and everything under it (TERM, or KILL when [force]). The
     * computer checks that the pid is still in that pane first, so a reused pid is never hit.
     */
    suspend fun stopProcess(paneId: String, pid: Int, force: Boolean, script: ByteArray): Int {
        val r = ssh.execInput("$PYZ __stop__ ${shq(paneId)} $pid ${if (force) "KILL" else "TERM"}", z(script))
        val o = runCatching { JSONObject(r.out.trim()) }.getOrNull() ?: throw HerdrError("Stop didn't answer.", r.exit)
        if (!o.optBoolean("ok")) throw HerdrError(o.optString("why").ifBlank { "Couldn't stop it." }, r.exit)
        return o.optInt("sent")
    }

    /** Git branch and changes for each folder that is a repository (one short python3 run). */
    suspend fun gitStatus(cwds: List<String>, script: ByteArray): Map<String, GitInfo> {
        if (cwds.isEmpty()) return emptyMap()
        val arg = org.json.JSONArray(cwds).toString()
        val r = pollInput("$PYZ __git__ ${shq(arg)}", z(script), timeoutSeconds = 40)
        return runCatching { parseGit(r.out) }.getOrDefault(emptyMap())
    }

    /** Messages matching [query] in every agent's logs on the computer, newest first. */
    suspend fun search(query: String, script: ByteArray): List<SearchHit> {
        val r = ssh.execInput("$PYZ __search__ ${shq(query)}", z(script), timeoutSeconds = 60)
        if (r.out.isBlank()) throw HerdrError(r.err.trim().lines().lastOrNull { it.isNotBlank() } ?: "The search didn't finish.", r.exit)
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { parseSearch(r.out) }
    }

    /** Confirms the command exists before the app shows any tabs. */
    suspend fun check() {
        if (core) {
            val c = ssh.exec("$hc --version")
            if (c.exit != 0) throw HerdrError("Couldn't run herdr-core's hc on this computer.", c.exit)
            return
        }
        val r = ssh.exec("$herdr --version")
        if (r.exit != 0) {
            throw HerdrError(
                "Couldn't run \"$herdr\" on this computer. Check the herdr path in the server's settings " +
                    "(for example ~/.local/bin/herdr).",
                r.exit,
            )
        }
    }
}

/** Retry a screen read using a smaller recent capture after a failed visible fallback. */
internal suspend fun recoverPaneRead(
    recent: suspend () -> String,
    visible: suspend () -> String,
    shortRecent: suspend () -> String,
    pause: suspend () -> Unit = { kotlinx.coroutines.delay(180) },
    stopOnMissing: String? = null,
): String {
    var problem = HerdrError("the screen came back empty", -2)
    for ((index, read) in listOf(recent, visible, shortRecent).withIndex()) {
        if (index == 2) pause()
        try {
            val text = read()
            if (text.isNotBlank()) return text
        } catch (e: HerdrError) {
            if (stopOnMissing != null && e.isMissingPane(stopOnMissing)) throw e
            problem = e
        }
    }
    throw problem
}

class HerdrError(message: String, val exit: Int) : Exception(message)

private fun com.billmongan.herdrdroid.ssh.ExecResult.terminalFailureMessage(): String {
    val structured = if (exit == 1) (err.lineSequence() + out.lineSequence())
        .map { it.trim() }.filter { it.startsWith("{") }
        .filter { paneLookupError(it) != null }.distinct().take(2).toList().singleOrNull() else null
    return structured ?: err.ifBlank { out }.lineSequence().map { it.trim() }
        .lastOrNull { it.isNotEmpty() && it != OCCUPANT_PASSED_MARK } ?: "exit $exit"
}

private fun paneLookupError(line: String): String? =
    runCatching { JSONObject(line).optJSONObject("error") }.getOrNull()
        ?.takeIf { it.optString("code") == "pane_not_found" }?.optString("message")

/** Herdr rejects this lookup before any terminal key is attempted. Other failures are ambiguous. */
internal fun HerdrError.isMissingPane(id: String): Boolean {
    if (exit != 1) return false
    return paneLookupError(message.orEmpty()) in setOf("pane $id not found", "pane not found")
}

internal fun terminalUnavailable() =
    HerdrError("this terminal is no longer available on the connected computer. Reopen it from the pane list.", 1)

/** A file or folder name typed on the phone, or null when it has a slash, is empty, or is "." or "..". */
fun safeName(name: String): String? {
    val n = name.trim()
    return n.takeIf { it.isNotEmpty() && it.length <= 200 && '/' !in it && '\u0000' !in it && it != "." && it != ".." }
}

/**
 * One past session of an agent, for the history list. [ref] is the session's log file, or its id
 * in [db] for the agents that keep sessions in SQLite (OpenCode, Hermes).
 */
data class PastSession(val ref: String, val db: String?, val whenSec: Long, val title: String?, val kb: Int) {
    /** The cursor that makes the reader show this session instead of the newest one. */
    fun pinCursor(): String = JSONObject().apply {
        if (db != null) { put("pin_sid", ref); put("db", db) } else put("pin", ref)
    }.toString()
}

fun parseSessions(arr: org.json.JSONArray): List<PastSession> = (0 until arr.length()).mapNotNull { i ->
    val s = arr.optJSONObject(i) ?: return@mapNotNull null
    PastSession(
        ref = s.optString("ref").ifBlank { return@mapNotNull null },
        db = s.optString("db").takeIf { !s.isNull("db") && it.isNotBlank() },
        whenSec = s.optLong("when"),
        title = s.optString("title").takeIf { !s.isNull("title") && it.isNotBlank() },
        kb = s.optInt("kb"),
    )
}

/** One entry in a folder listing. [dir] is the folder's resolved path. */
data class DirEntry(val name: String, val isDir: Boolean, val size: Long, val mtime: Long, val dir: String) {
    val path get() = if (dir == "/") "/$name" else "$dir/$name"
}

fun parseDir(json: String): List<DirEntry> {
    val o = JSONObject(json.trim())
    val dir = o.getString("path")
    val arr = o.getJSONArray("entries")
    return (0 until arr.length()).map { i ->
        val e = arr.getJSONArray(i)
        DirEntry(e.getString(0), e.getBoolean(1), e.optLong(2), e.optLong(3), dir)
    }
}

/** The last few lines of a pane: the one-line preview, and the raw lines the footer model comes from. */
/** 2.2.15: [styled] is the same tail with its styles, for the draft reader ([hasUnsentDraft]). */
data class Peek(val line: String, val tail: String, val styled: String = "")

/** Box-drawing and status-bar lines that make a poor one-line preview. */
private fun isChrome(line: String): Boolean {
    val t = line.trim()
    if (t.isEmpty()) return true
    val boxy = t.count { it in "─│┌┐└┘├┤┬┴┼╭╮╰╯═║╔╗╚╝━┃" }
    return boxy * 2 >= t.length
}

/**
 * One option of a card. [ambiguous] (2.2.8, Codex's per-commit review of a1314cd): the pane cut its
 * label off so that it could be the agent's approve-everything option; it is never sent ([blockedChoiceReason]).
 */
data class Choice(
    val label: String,
    val keys: String,
    val pressEnter: Boolean,
    val ambiguous: Boolean = false,
    val description: String? = null,
    /** 2.2.20: picking it changes files, drops a conversation or removes a sign-in: a second tap first, and no alert button. */
    val changes: Boolean = false,
)
/**
 * A question on screen. [selected] is the number of the highlighted menu option (the ❯ line),
 * when there is one: answers then move the highlight with the arrow keys and press Enter instead
 * of typing a digit, which could land in an option's own text box.
 */
data class Prompt(
    val question: String,
    val choices: List<Choice>,
    val selected: String? = null,
    val escRejects: Boolean = false,
    /** The question laid out for the app: progress steps, heading, command and context (1.2.9). */
    val parts: QuestionParts? = null,
    /**
     * When the screen looks like a question but no parser understood it (1.4.0): the bottom of the
     * screen as it shows, for the fallback card, which offers generic keys instead of choices.
     */
    val region: List<String>? = null,
    /** A list of checkboxes (several can be picked): a choice toggles its row, Enter submits (1.4.0). */
    val multi: Boolean = false,
    /** Codex's menu, whose options name their own keys ("Yes, proceed (y)"): those keys answer it (1.4.2). */
    val shortcuts: Boolean = false,
    /** Buttons side by side (OpenCode's and Vibe's): left and right move between them (1.4.9). */
    val horizontal: Boolean = false,
    /** OpenCode binds number keys to select and submit an option. */
    val numberKeys: Boolean = false,
    /** The prompt can only be reviewed or answered in Terminal. */
    val terminalReview: Boolean = false,
    /** Exact pre-layout approval material. Never rendered or used as history text. */
    internal val approvalIdentity: String? = null,
    /** OpenCode's permission row needs a styled, live focus read before confirming. */
    internal val openCodePermission: Boolean = false,
    /** Exact text of the native single-select question frame, excluding ANSI and row-end padding. */
    internal val openCodeQuestionFrame: String? = null,
    /**
     * The digit of a native OpenCode question's "Type your own answer" row (2.1.2): the question
     * takes free text, typed after that digit opens its editor. Not one of [choices].
     */
    internal val openCodeCustom: String? = null,
    /**
     * An OpenCode question the app reads but only Terminal can answer (2.1.2): several questions
     * (tabs), several answers (checkboxes), or a frame the parser could not prove complete.
     */
    internal val openCodeForm: Boolean = false,
    /** Claude renders this unnumbered button between the checkboxes and "Chat about this". */
    internal val claudeCheckboxAction: Choice? = null,
    /** 2.2.19: a Claude question whose pane hides some options; answered by [ClaudeCompactAsk.answer], never by [menuKeys]. */
    internal val compactAsk: CompactAsk? = null,
    /** Native Hermes clarify choices are available only from a guarded Chat card. */
    internal val hermesClarify: Boolean = false,
    internal val hermesTypedClarify: Boolean = false,
    internal val hermesExpandCommand: Boolean = false,
    /** hd236: a four-option Dangerous Command box whose command stays cut; Allow once confirms first. */
    internal val hermesCutApproval: Boolean = false,
    /**
     * 2.2.15: a prompt block of the herdr "Hermes Telegram" pane ([HermesTelegramPrompt]); each choice's keys are the
     * pane command typed for it ("/approve 3 once"), then Enter, never arrows or digits.
     */
    internal val hermesTelegram: Boolean = false,
    /** Codex request_user_input overlay, not a numbered approval menu. */
    internal val codexQuestion: Boolean = false,
    /** Codex queued question. Only a collapsed picker needs Shift+Left. */
    internal val codexQueued: Boolean = false,
    internal val codexPickerOpen: Boolean = false,
    /**
     * 2.2.17: Codex's own resume-directory picker after an update ("Working directory · resume", four options,
     * the footer "enter continue · esc use session · ^c quit"). Its heading is no dialog edge and its header rows
     * join into one run-on question in the generic read, so the card never confirmed and the chat showed the dark
     * terminal region; this parser proves its frame itself.
     */
    internal val codexResumePicker: Boolean = false,
    /** Muse Code's quota warning: its highlight shows only in colour, so it is answered from a styled live read (2.1.0). */
    internal val museQuota: Boolean = false,
    /** 2.2.12: Muse's "Do you trust this workspace?" dialog, matched by its exact two options (no frame to prove). */
    internal val museTrust: Boolean = false,
    /** 2.2.32: Muse's question dialog or its review step ([detectMuseAsk]). */
    internal val museAsk: Boolean = false,
    /** 2.2.20: Junie's permission, trust or question dialog, read whole and live at the bottom by its own parser (JunieApproval.kt). */
    internal val junieDialog: Boolean = false,
    /** 2.2.20: Freehand's picker, read whole from its own footer up and live at the bottom ([detectFreehandPicker]). */
    internal val freehandPicker: Boolean = false,
    /** Claude's session moved to the background behind its sessions list (2.1.1): Esc returns to it. */
    internal val claudeBackground: Boolean = false,
    /**
     * 2.1.4: the pane shows as needing you, but no parser read a question from its screen. The card
     * says so and offers Show terminal; it sends nothing (see [withNeedsYouCard]).
     */
    internal val unreadQuestion: Boolean = false,
    /** 2.3.0: Grok is blocked and the screen asks nothing: the card offers "Show it" ([GrokDashboard]). */
    internal val grokElsewhere: Boolean = false,
    /**
     * 2.2.2: the question is on screen but not yet confirmed (a complete dialog, read the same twice):
     * a neutral card with no options and no keys, only Show terminal (see [readingQuestionCard]).
     */
    internal val readingQuestion: Boolean = false,
    /**
     * 2.2.4: Claude's permission dialog is taller than the screen: its top rule and title scrolled off,
     * and its command runs from the screen's top row ([claudeFramedDialog]). The card says the command
     * is partly off screen, and the dialog's top is the screen's top ([dialogRead]).
     */
    internal val topOffScreen: Boolean = false,
    /** The complete display includes scrollback that the live send guard cannot verify. */
    internal val rebuiltTallDialog: Boolean = false,
    /** 2.2.7: Oh My Pi's or pi's multi-question Ask dialog, as [OmpAsk] read it. */
    internal val ompAsk: OmpAsk.State? = null,
    /**
     * 2.2.8 (the user: "grok has a question but keeps saying it changed"): Grok shows only part of the
     * command ("… Ctrl+F to expand"). The card offers no answer until the command is shown whole:
     * only Ctrl+F, which expands it in Grok's own box, after which the card reads it again.
     */
    internal val clipped: Boolean = false,
    /** 2.3.0: Grok's approval box: its card lists plain Yes and No first, and its numbers may skip one ([skipsRows]). */
    internal val grokBox: Boolean = false,
    /** AGY subagent Bash approval takes only the explicitly displayed Ctrl+K shortcut. */
    internal val agyApproval: Boolean = false,
    internal val agyFileAccess: Boolean = false,
    /** Kiro advertises its exact one-time approval keys on this page. */
    internal val kiroOnceShortcuts: Boolean = false,
    internal val kiroStartupMigration: Boolean = false,
    /** A proven Claude Code model control uses only keys named by its own picker. */
    internal val claudeModelControl: Boolean = false,
    internal val claudeExitControl: Boolean = false,
    internal val copilotPermissionControl: Boolean = false,
    internal val letterKeys: Boolean = false,
    /** Grok's usage-limit dialog (2.2.15): only its Dismiss is ever sent, never its Upgrade or Buy rows. */
    internal val limitNotice: Boolean = false,
    /** Claude AskUserQuestion answers require a key sequence verified from the current highlight. */
    internal val claudeAsk: Boolean = false,
    internal val recoveredClaudeAsk: Boolean = false,
    internal val recoveredClippedApproval: Boolean = false,
    internal val vibeRelease: Boolean = false,
    /** 2.2.13: the agent's own "update available" prompt (Codex's, Vibe's release dialog): an "Update available" card. */
    val updateAvailable: Boolean = false,
    /** Codex's startup hook trust or hook browser review screen. */
    internal val codexHooksReview: Boolean = false,
    /** Right-hand preview text for Claude Ask options, when one is shown on screen. */
    val preview: String? = null,
    /** 2.2.12: Oh My Pi's tool approval box, read whole by [ompToolApproval]: its options go only as keys. */
    internal val ompApproval: Boolean = false,
    /** hd235: this omp approval's whole command was recovered from the pane's log, so no "part is hidden" note. */
    internal val ompRecovered: Boolean = false,
    /** 2.2.12: Oh My Pi's form Ask with one text field, as [OmpAsk.form] read it. */
    internal val ompForm: OmpAsk.FormState? = null,
    val claudeWriteIn: String? = null,
    internal val claudeWriteInFocused: Boolean = false,
    /** Longest replacement the parser can read back on this screen width; 0 when unknown. */
    internal val claudeWriteInMax: Int = 0,
    /** 2.2.15: Copilot's ask_user dialog ("↑/↓ select · enter accept · ctrl+d decline · esc cancel"), read by [copilotAskUser]. */
    internal val copilotAsk: Boolean = false,
    /**
     * 2.2.15: what Copilot's second input box under its ask_user dialog holds once the highlight is on
     * "Other": "" for its placeholder, the typed text otherwise; null when the box is not drawn.
     */
    internal val copilotOtherInput: String? = null,
    /** 2.2.15 (PR #31 review 6): the Other box's rows as drawn (trimmed), when its text wraps over more than one row. */
    internal val copilotOtherRows: List<String>? = null,
    /** 2.2.15: Grok's ask-user dialog ("1 (○) Red", "z (○) Type your answer here"), read by [grokAskQuestion]. */
    internal val grokAsk: Boolean = false,
    /** 2.2.15: Grok's write-in field: null while closed, "" once "z" opened it empty, else its text. */
    internal val grokWriteIn: String? = null,
    /** 2.2.15: Grok's "[1/2]" step in a multi-question ask (this question, of how many); null for one question. */
    internal val grokStep: Pair<Int, Int>? = null,
    /** 2.2.15: the longest typed answer (in columns) that fits its one-row field on this width; 0 when unknown. */
    internal val freeTextMax: Int = 0,
    /**
     * hd2218 L5: the app built this card itself, not a parser reading an agent's screen, so a
     * "(Recommended)" marker in its option labels is trusted. A parsed agent prompt is never
     * app-owned, so a new parser flag cannot silently earn the Recommended button.
     */
    val appOwned: Boolean = false,
    /**
     * hd2218-lows-4 M1: [selected] is the parser's assumption, not a highlight the terminal showed
     * (Junie and Codex's queued question start the cursor on row 1 when no marker was captured).
     * It still drives the arrow keys, but it never vouches for a "(Recommended)" marker.
     */
    internal val selectedAssumed: Boolean = false,
    /** 2.2.33: pi's permission prompt taller than its pane ([withPiLog]): the log's id of the command it asks about, "" when unread. */
    internal val piCall: String? = null,
) {
    /** 2.2.33: an Oh My Pi Ask of which only the rows on the screen are known yet ([OmpAskWhole]). */
    internal val ompPart: Boolean get() = ompAsk?.part == true

    internal val guardedShortcutApproval: Boolean get() = agyApproval || agyFileAccess || kiroOnceShortcuts || claudeModelControl || claudeExitControl || copilotPermissionControl || vibeRelease || codexHooksReview || recoveredClaudeAsk || recoveredClippedApproval || hermesExpandCommand
    internal val historyReviewOnly: Boolean get() = (topOffScreen || rebuiltTallDialog) && terminalReview

    /**
     * 2.2.8 (Grok's review 4; Codex's review 4B): the exact rows the parser read the dialog from, from
     * the question's first row down to the last option's last row, for the card's guard ([cardRegion]);
     * null when the question wasn't read as one block. Where the dialog sits on the screen, not what it
     * asks: not part of the card's identity (equality, [copy]), so the same question read at another
     * scroll is the same card. [withSpanOf] carries it.
     */
    internal var dialogRows: DialogRows? = null

    /** This card with [other]'s [dialogRows] (a [copy] of a parsed card made in a parser). */
    internal fun withSpanOf(other: Prompt): Prompt = also { it.dialogRows = other.dialogRows }

    /**
     * Never an empty card (1.4.2): a prompt with no choices always has something to show, the
     * screen region or, when the screen couldn't be read, a note saying so, with the generic keys.
     */
    fun forCard(): Prompt = when {
        choices.isNotEmpty() || region.orEmpty().any { it.isNotBlank() } -> this
        else -> copy(region = listOf(UNREAD_SCREEN))
    }

    /** [parts], or the same layout read from the question's text. */
    fun shownParts(): QuestionParts = parts ?: questionParts(listOf(QLine(question)))

    /** Include the native navigation button in Chat only, not in notifications or answer history. */
    internal fun answerRows(): List<Choice> = if (grokBox) choices.sortedBy { if (approvesFromNowOn(it) || isRefusalStanding(it.label)) 1 else 0 }
    else claudeCheckboxAction?.let { action ->
        val (beforeAction, afterAction) = choices.partition {
            isCheckbox(it.label) || isClaudeTypeSomethingLabel(it.label) || compactAsk != null
        }
        beforeAction + action + afterAction
    } ?: choices
}

/** A standing refusal ("Never allow: …"): listed after the plain Yes and No. */
private fun isRefusalStanding(label: String) = label.startsWith("Never allow", ignoreCase = true)

/** Grok's approval skips a number ("1", "3", "4"): an arrow moves one drawn row, not one number. */
internal val Prompt.skipsRows: Boolean get() = grokBox && choices.mapNotNull { it.keys.toIntOrNull() }.zipWithNext().any { (a, b) -> b != a + 1 }

/** What a card with no options shows when the app couldn't read the screen (1.4.2). */
const val UNREAD_SCREEN = "(The app couldn't read this pane's screen yet.)"

/**
 * The card for a pane the app shows as needing you (2.1.4, the user: "it showed the orange you know
 * waiting on you icon but didn't actually render the question in chat"): [prompt] when a parser
 * read one; otherwise, while [status] is NEEDS_YOU, a card that says the app couldn't read the
 * question and offers Show terminal, so the orange state never comes without a card. [suppressed]:
 * something else holds the card's place (an answer being typed, a usage dialog, OpenCode's
 * background drawer, an agent error banner).
 */
internal fun withNeedsYouCard(
    status: Status, prompt: Prompt?, suppressed: Boolean, agent: String,
    codexActivityViewport: String? = null, visibleScreen: String? = null, agentId: String? = null,
): Prompt? = needsYouFallbackCard(status, prompt, suppressed, agent, codexActivityViewport, visibleScreen, agentId)

/** [withNeedsYouCard]'s card: no options and no keys, only the way to the terminal. */
internal fun unreadQuestionCard(agent: String): Prompt = Prompt(
    "$agent waits for you, but the app can't read the question",
    emptyList(), terminalReview = true, unreadQuestion = true,
)

/** Dispatch identity, unlike history deduplication, must not discard punctuation or command text. */
internal fun Prompt.isClaudeWriteInChoice(choice: Choice?): Boolean = claudeAsk && choice != null &&
    (isClaudeTypeSomethingLabel(choice.label) ||
        (claudeCheckboxAction != null && claudeWriteInMax > 0 && isCheckbox(choice.label) &&
            isClaudeTypeSomethingLabel(choice.label.drop(3).trimStart())))

private val CLAUDE_ANSWER_SPACE = Regex("""[\s\u00a0]+""")

internal fun claudeAnswerText(text: String?) = text.orEmpty().replace(CLAUDE_ANSWER_SPACE, " ").trim()

internal fun Prompt.hasNativeClaudeChatAnswer(): Boolean {
    val rows = dialogRows?.rows ?: return false
    if (!claudeAsk || clipped || terminalReview || historyReviewOnly || readingQuestion) return false
    val current = shownParts().tabs.singleOrNull { it.current } ?: return false
    return if (current.submit) claudeReviewAnswers(this) != null else claudeAskFooterStart(rows) >= 0
}

/** Compare the action represented by a complete native Ask, independent of its current viewport. */
internal fun claudeChatAnswerFits(shown: Prompt, fresh: Prompt): Boolean {
    if (!shown.hasNativeClaudeChatAnswer() || !fresh.hasNativeClaudeChatAnswer()) return false
    val oldTabs = shown.shownParts().tabs
    val newTabs = fresh.shownParts().tabs
    if (oldTabs.isEmpty() || oldTabs.map { it.copy(title = claudeAnswerText(it.title)) } !=
        newTabs.map { it.copy(title = claudeAnswerText(it.title)) }) return false
    fun normalized(choice: Choice) = choice.copy(label = claudeAnswerText(choice.label),
        description = claudeAnswerText(choice.description).ifEmpty { null })
    if (oldTabs.any { it.current && it.submit }) {
        // The review is authority for the submitted values, not just its Submit and Cancel labels.
        if (claudeReviewAnswers(shown) == null || claudeReviewAnswers(shown) != claudeReviewAnswers(fresh)) return false
    }
    return claudeAnswerText(shown.question) == claudeAnswerText(fresh.question) &&
        shown.choices.map(::normalized) == fresh.choices.map(::normalized) &&
        shown.claudeCheckboxAction?.let(::normalized) == fresh.claudeCheckboxAction?.let(::normalized) &&
        shown.multi == fresh.multi && shown.recoveredClaudeAsk == fresh.recoveredClaudeAsk &&
        shown.claudeWriteIn == fresh.claudeWriteIn &&
        (shown.preview == null && fresh.preview == null ||
            shown.selected == fresh.selected && claudeAnswerText(shown.preview) == claudeAnswerText(fresh.preview))
}

internal fun cardAnswerStillFits(shown: Prompt, fresh: Prompt?): Boolean {
    if (shown.terminalReview || shown.historyReviewOnly || shown.readingQuestion ||
        fresh == null || fresh.terminalReview || fresh.historyReviewOnly || fresh.readingQuestion) return false
    val s = shown.forCard()
    val f = fresh.forCard()
    if (s.region == listOf(UNREAD_SCREEN)) return false
    if ((s.preview != null || f.preview != null) && s.selected != f.selected) return false
    if (!s.topOffScreen && f.topOffScreen) {
        if (tallDialogFits(s, f)) return true
        return clippedTailMatches(s, f)
    }
    if (normalizedForFit(s) != normalizedForFit(f)) return false
    return true
}

/** One step of Claude's multi-question dialog ("☐ Close 537", "☒ Stop hook", "✔ Submit"). */
data class QTab(val title: String, val done: Boolean, val current: Boolean, val submit: Boolean = false)
enum class QKind { HEADING, TEXT, COMMAND }
data class QBlock(val kind: QKind, val text: String)
/** A question as the app shows it: [tabs] for Claude's multi-question dialog, then [blocks] in screen order. */
data class QuestionParts(val tabs: List<QTab>, val blocks: List<QBlock>) {
    val heading: String? get() = blocks.firstOrNull { it.kind == QKind.HEADING }?.text
    val command: String? get() = blocks.firstOrNull { it.kind == QKind.COMMAND }?.text
    val details: List<String> get() = blocks.filter { it.kind == QKind.TEXT }.map { it.text }
    /** "Question 2 of 4", or null when there is one question. */
    val step: String? get() {
        val qs = tabs.filter { !it.submit }
        if (qs.size < 2) return null
        val at = tabs.indexOfFirst { it.current }
        return if (at in qs.indices) "Question ${at + 1} of ${qs.size}" else "Review and submit (${qs.size} questions)"
    }
}

/** A line of a question as read off the screen: [cmd] when it sat in a box of its own (Grok, Copilot). */
data class QLine(val text: String, val cmd: Boolean = false, val gapBefore: Boolean = false,
                 /** The line began with a single "│" (1.4.8): under a "$ " line, the rest of that command. */
                 val bar: Boolean = false,
                 /**
                  * One line of a command Grok drew row by row (2.1.4): it stays its own line in the
                  * command block, so a multi-line command keeps its lines. [wraps]: Grok wrapped it
                  * ("·" at the end of the row); [cont]: it carries on the row above ("┆" gutter).
                  */
                 val row: Boolean = false, val cont: Boolean = false, val wraps: Boolean = false,
                 /**
                  * 2.2.8 (the user: "make sure all the question text is visible and well formatted
                  * especially code"): a row of a fenced block the agent wrote ("```bash" … "```"),
                  * the fences too, kept as it is: its own line, its indentation, a blank row as "".
                  */
                 val fence: Boolean = false,
                 /** 2.2.8: the column the row's text starts at, inside the dialog's frame, when known (-1 if not). */
                 val indent: Int = -1)

/** 2.2.8: how far up a question is read once it holds a code block or runs on inside its frame. */
internal const val TALL_QUESTION_ROWS = 200

/** 2.2.8: a row that opens or closes a fenced code block ("```", "```bash"). */
internal fun isFenceRow(t: String): Boolean = t.trimStart().startsWith("```")

/**
 * 2.2.8: a dialog row's text and the column it starts at, without the dialog's frame ("│ ",
 * "┃  ", a right-hand "│"): what a code block's indentation is measured from. (-1, "") for a
 * row with nothing but frame.
 */
internal fun rowBody(row: String): Pair<Int, String> {
    var r = row.trimEnd()
    if (r.endsWith("│") || r.endsWith("┃")) r = r.dropLast(1).trimEnd()
    val col = r.indexOfFirst { it != ' ' && it != '│' && it != '┃' }
    return if (col < 0) -1 to "" else col to r.substring(col)
}

/**
 * 2.2.8: each fenced block in [lines] with its rows' indentation given back, relative to the
 * block's opening fence (or its least indented row when the opening fence is not in [lines]).
 */
internal fun withFenceIndent(lines: List<QLine>): List<QLine> {
    val out = lines.toMutableList()
    var i = 0
    while (i < out.size) {
        if (!out[i].fence) { i++; continue }
        var j = i
        while (j + 1 < out.size && out[j + 1].fence && !out[j + 1].gapBefore) j++
        val known = (i..j).filter { out[it].text.isNotEmpty() && out[it].indent >= 0 }
        val base = known.firstOrNull { isFenceRow(out[it].text) }?.let { out[it].indent } ?: known.minOfOrNull { out[it].indent } ?: 0
        for (k in i..j) {
            val q = out[k]
            if (q.text.isNotEmpty() && q.indent > base && !isFenceRow(q.text)) out[k] = q.copy(text = " ".repeat(q.indent - base) + q.text)
        }
        i = j + 1
    }
    return out
}

/**
 * 2.2.8: a dialog's question rows as [QLine]s, top to bottom: a fenced block row by row with its
 * indentation and blank rows kept, every other row through [clean], a blank row a paragraph break.
 */
internal fun dialogQuestionLines(rows: List<String>, clean: (String) -> String): List<QLine> {
    val got = mutableListOf<QLine>()
    var gap = false
    var inFence = false
    for (r in rows) {
        val (col, body) = rowBody(r)
        val fenceRow = isFenceRow(body)
        if (inFence || fenceRow) {
            got += QLine(body.trimEnd(), gapBefore = gap && !inFence, fence = true, indent = col)
            gap = false
            if (fenceRow) inFence = !inFence
            continue
        }
        val c = clean(r)
        if (r.isBlank() || c.isEmpty()) { if (got.isNotEmpty()) gap = true; continue }
        got += QLine(c, gapBefore = gap, indent = col)
        gap = false
    }
    return withFenceIndent(got)
}

private val TAB_ITEM = Regex("""([☐☒✔✓☑])\s*([^☐☒✔✓☑←→]+)""")
/** 2.2.8: a command that opens a heredoc at its end ("python3 -B - <<'PY'", "cat <<EOF"): the terminator in group 2. */
private val HEREDOC_OPEN = Regex("""^\S.*<<-?\s*(['"]?)([A-Za-z_][A-Za-z0-9_]*)\1\s*$""")
/** "Reason: …", "Environment: local", "Read: /path": a labelled line of context, never the heading. */
private val LABEL_LINE = Regex("""^[A-Z][A-Za-z ]{0,24}:\s""")
/** A piece of a path that ends in a file extension: "culus.json", "8.json". */
private val FILE_END = Regex("""\.[A-Za-z0-9]{1,8}$""")
/** The rest of a wrapped path: no spaces, and path characters in it (1.4.2, from review: not a status word). */
private val PATH_PIECE = Regex("""^[^\s]*[/._\-~][^\s]*$""")
/** A label whose value is a path, address or tool name, shown in a monospace block (1.4.2). */
private val PATH_LABEL = Regex("""^(Destination|Path|File|Files|Directory|Target|URL|Host|Server|Tool):\s+(\S.*)$""")
/** A line that only introduces the command under it. */
private val COMMAND_INTRO = Regex("""^(Requesting permission for:?|Bash command|Command|Run command|Shell command)$""", RegexOption.IGNORE_CASE)
/**
 * Who asks, after a Claude Code 2.1.329 permission dialog's title (2.1.4, from the program's own
 * strings): "· from the general-purpose agent", "· from a subagent", "· from the "x" workflow",
 * "· from a workflow", "· from a remote cloud agent", "· from the x plugin", "· from a plugin".
 */
internal val CLAUDE_REQUEST_SOURCE = Regex("""\s+·\s+(from (?:the \S.{0,60} agent|a subagent|the ".{1,60}" workflow|a workflow|a remote cloud agent|the \S.{0,60} plugin|a plugin))\s*$""")
/** A note in a Claude command title's parentheses: "Bash command (unsandboxed)", "(runs on devbox)". */
private val PERMISSION_TITLE_NOTE = Regex("""\s*\([^)]{1,60}\)\s*$""")
/** Claude Code 2.1.329's command dialog titles, with or without a note or who asks (2.1.4). */
private val CLAUDE_COMMAND_TITLE = Regex("""^(Bash command|Run command|PowerShell command|Run PowerShell command)(\s*\([^)]{1,60}\))?(\s+·\s+.{1,80})?$""")
/** Shell signs that make a line read as a command rather than a description. */
private val SHELL_SIGN = Regex("""[/|&><$='"`\\;*~]|\s-{1,2}[A-Za-z]""")

/**
 * Whether [t], the line after a command title, is Claude Code 2.1.329's description of the command
 * that [next] holds (2.1.4): a capitalised sentence with no shell signs, over a line (after Claude's
 * dashed rule, captured) that has them or starts in lower case. The older layout (the command first)
 * reads as before.
 */
private fun claudeDescriptionAbove(t: String, next: QLine?): Boolean {
    if (next == null || t.isEmpty() || !t.first().isUpperCase() || !t.contains(' ')) return false
    if (SHELL_SIGN.containsMatchIn(t)) return false
    val n = next.text.trim()
    return n.isNotEmpty() && (next.row || SHELL_SIGN.containsMatchIn(n) || n.first().isLowerCase())
}

/** Claude Code 2.1.329+'s dashed rules around a permission dialog's command, at the screen's left edge. */
private val CLAUDE_DASHED_RULE = Regex("""^ ?╌{20,}\s*$""")
/** The plain rule Claude draws above a permission dialog, at the screen's left edge. */
internal val CLAUDE_DIALOG_TOP_RULE = Regex("""^─{20,}\s*$""")
/** A row in the dialog's "│" gutter: the command's rows, and a hook's reason (2.2.4). */
private val CLAUDE_GUTTER_ROW = Regex("""^ {0,2}│(?: (.*))?$""")
/**
 * What the card says when a tall dialog's top has scrolled off the screen (2.2.4) and, since 2.2.7,
 * the pane's history read back to [TALL_DIALOG_MAX_LINES] lines still does not reach it ([completeTallDialog]).
 */
/** Note shown when neither the session log nor scrollback held the top of a tall/clipped prompt. */
internal const val CLIPPED_TOP_UNAVAILABLE_NOTE = "Start of the text is not available."
internal const val CLAUDE_TOP_OFF_NOTE = CLIPPED_TOP_UNAVAILABLE_NOTE
internal const val CLAUDE_TITLE_OFF_NOTE = CLIPPED_TOP_UNAVAILABLE_NOTE

/** A Claude permission dialog read by its frame: its lines for [questionParts], and whether its top scrolled off. */
internal class ClaudeFramed(val lines: List<QLine>, val topOffScreen: Boolean, /** 2.2.7: the top rule's row, or -1 when off the read. */ val top: Int = -1)

/**
 * 2.2.4 (the user: "herdrDroid failed to render that yes no question"): Claude Code 2.1.330's permission
 * dialog read by its structure, however tall its command is. From the options up: "Do you want to
 * …?" (a row or two), the explanation (a rule's or a hook's reason, in the "│" gutter or not), a
 * dashed rule, the command's rows, all in the "│" gutter, a dashed rule, the description and the
 * title, and the plain rule on top. The generic walk read at most 20 rows above the options once it
 * had the question, so a tall command lost its title and description, and it took each "│" row after
 * the first as text or as a "$ " command of its own. Here every gutter row is one line of the command,
 * in order, its indentation kept; a row that filled the frame and goes on in the next row is one line.
 * A dialog taller than the screen, whose command runs from the screen's top row with no dashed rule
 * above it, reads with [CLAUDE_TOP_OFF_NOTE] and [ClaudeFramed.topOffScreen]. Anything else (no
 * dashed rules, a row outside the gutter among the command rows, more than a title and a description
 * above the command, chat above the dialog with no rule between) is not this layout: null, and the
 * generic walk reads it as before.
 */
private val CLAUDE_EDIT_DIFF_ROW = Regex("""^ {0,3}\d+ {1,6}(?:[-+] ?)?\S.*$""")

internal fun claudeFramedDialog(raw: List<String>, at: Int, rebuilt: Boolean = false): ClaudeFramed? {
    var i = at - 1
    while (i >= 0 && raw[i].isBlank()) i--
    // The question: "Do you want to proceed?", right above the options (it may wrap over two rows).
    val header = (i downTo maxOf(0, i - 1)).firstOrNull { raw[it].trim().startsWith("Do you want to ") && raw[it].length - raw[it].trimStart().length <= 2 }
        ?: return null
    if ((header..i).any { raw[it].isBlank() || CLAUDE_GUTTER_ROW.matches(raw[it]) }) return null
    val question = (header..i).map { raw[it].trim() }
    val edit = question.first().startsWith("Do you want to make this edit")
    fun commandRow(row: String) = if (edit) CLAUDE_EDIT_DIFF_ROW.matches(row) else CLAUDE_GUTTER_ROW.matches(row)
    // The explanation, up to the dashed rule under the command.
    var k = header - 1
    while (k >= 0 && !CLAUDE_DASHED_RULE.matches(raw[k])) {
        if (CLAUDE_DIALOG_TOP_RULE.matches(raw[k]) || header - k > 30) return null
        k--
    }
    // 2.2.19: a short pane shows only the end of the explanation, the whole command off its top ("↑ 30 more lines").
    val clipped = raw.drop(at).any { CLAUDE_CLIP_CHIP.containsMatchIn(it.trimEnd()) }
    if (k < 0 || k == 0 && clipped) return if (!clipped || edit) null else ClaudeFramed(listOf(QLine(CLAUDE_TOP_OFF_NOTE)) +
        (k + 1 until header).map { (CLAUDE_GUTTER_ROW.find(raw[it])?.groupValues?.get(1) ?: raw[it]).trim() }
            .filter { it.isNotEmpty() }.mapIndexed { n, t -> QLine(t, gapBefore = n == 0) } +
        question.mapIndexed { n, q -> QLine(q, gapBefore = n == 0) }, topOffScreen = true)
    val below = k
    val explanation = (below + 1 until header).map { raw[it] }
    // The command's rows: each in the gutter, up to the dashed rule over the command or the screen's top.
    var j = below - 1
    while (j >= 0 && !CLAUDE_DASHED_RULE.matches(raw[j])) {
        if (!commandRow(raw[j])) return null
        j--
    }
    val commandRows = (j + 1 until below).map { raw[it] }
    if (commandRows.isEmpty() || !edit && commandRows.none {
            CLAUDE_GUTTER_ROW.find(it)?.groupValues?.get(1).orEmpty().isNotBlank()
        }) return null
    // Over the command: the title and the description, under the plain rule (or the screen's top).
    var titleRows = emptyList<String>()
    var topOff = j < 0
    var topRow = -1
    if (j >= 0) {
        var t = j - 1
        while (t >= 0 && !CLAUDE_DIALOG_TOP_RULE.matches(raw[t])) {
            if (raw[t].isBlank() || CLAUDE_GUTTER_ROW.matches(raw[t]) || CLAUDE_DASHED_RULE.matches(raw[t]) || j - t > 3) return null
            t--
        }
        titleRows = (t + 1 until j).map { raw[it].trim() }
        if (t < 0) topOff = true
        else {
            topRow = t
            // A full dialog names its tool on its first row.
            val title = titleRows.firstOrNull() ?: return null
            if (edit) {
                if (!rebuilt || title != "Edit file") return null
            } else if (!CLAUDE_COMMAND_TITLE.matches(title) && !CLAUDE_REQUEST_SOURCE.containsMatchIn(title) &&
                !COMMAND_INTRO.matches(title)) return null
        }
    }
    // The command, one line per row; a row that fills the frame wraps into the next.
    val width = raw.maxOf { it.trimEnd().length }
    val command = mutableListOf<String>()
    var wrapped = false
    for (r in commandRows) {
        val body = if (edit) r.trimEnd() else CLAUDE_GUTTER_ROW.find(r)?.groupValues?.get(1).orEmpty().trimEnd()
        if (wrapped && command.isNotEmpty()) command[command.size - 1] = command.last() + body else command += body
        wrapped = !edit && r.trimEnd().length >= width - 1
    }
    val out = mutableListOf<QLine>()
    if (topOff) out += QLine(if (j < 0) CLAUDE_TOP_OFF_NOTE else CLAUDE_TITLE_OFF_NOTE)
    titleRows.forEachIndexed { n, row -> out += QLine(row, gapBefore = topOff && n == 0) }
    command.filter { it.isNotBlank() }.forEach { out += QLine(it, cmd = true, row = true) }
    // The explanation as text, without the gutter, its paragraphs split at blank rows (questionParts lays it out as before).
    var gap = true
    for (r in explanation) {
        val text = (CLAUDE_GUTTER_ROW.find(r)?.groupValues?.get(1) ?: r).trim()
        if (text.isEmpty()) { gap = true; continue }
        out += QLine(text, gapBefore = gap)
        gap = false
    }
    question.forEachIndexed { n, q -> out += QLine(q, gapBefore = n == 0) }
    return ClaudeFramed(out, topOff, topRow)
}

/** Vibe's "Permission for the file_system.bash tool (…)": the command is the next line. */
private val TOOL_PERMISSION = Regex("""^Permission for the \S+ tool(\s*\(.*\))?$""")
private const val MARKS = "›❯◆◈●○•▸➤▶↓→│┃╭╰╮╯─ "

/**
 * Claude's multi-question tab bar, "←  ☐ Close 537  ☒ Stop hook  ✔ Submit  →", as steps. The
 * current one is the tab a styled read marked ([TAB_CURRENT_MARK], 2.1.1: Left and Right move
 * between tabs without answering, and only the colour shows where); on a plain read it is the first
 * unanswered question (Submit once all are answered). The second value is any question text that
 * followed the bar on the same line.
 */
fun parseTabBar(line: String): Pair<List<QTab>, String>? {
    val unmarked = line.replace(TAB_CURRENT_MARK.toString(), "")
    val t = unmarked.trim()
    // Where the mark sat, as an index into [t]: the mark goes just before the current tab's box.
    val markAt = line.indexOf(TAB_CURRENT_MARK).takeIf { it >= 0 && line.indexOf(TAB_CURRENT_MARK, it + 1) < 0 }
        ?.let { it - (unmarked.length - unmarked.trimStart().length) }
    // 2.2.19: a plain bar whose every question is answered ("Ask  A ✔   B ✔   C ✔   Submit") also reads as box
    // items, each tick a box, with "Submit" among the titles; that dropped the first tab and made Submit current.
    if (t.startsWith("Ask  ")) plainTabsOf(unmarked, markAt)?.let { return it to "" }
    val items = TAB_ITEM.findAll(t).toList()
    if (items.size < 2) return plainTabsOf(unmarked, markAt)?.let { it to "" }
    val titles = items.map { it.groupValues[2].trim() }
    // A plain 2.2.17 bar with two or more answered tabs ("Ask  Tab one ✔   Tab two ✔   …") reads
    // as box items whose last title is not "Submit"; it is still the plain bar, so fall back.
    if (!t.startsWith("←") && titles.none { it.equals("Submit", true) })
        return plainTabsOf(unmarked, markAt)?.let { it to "" }
    val rest = if (t.contains("→")) t.substringAfterLast("→").trim() else ""
    val marked = items.indexOfFirst { it.range.first == markAt }
    val all = items.mapIndexed { i, m ->
        val sub = titles[i].equals("Submit", true)
        QTab(titles[i], done = !sub && m.groupValues[1] != "☐", current = i == marked, submit = sub)
    }
    var tabs = all.filter { it.title.isNotEmpty() }
    if (tabs.none { it.current }) {
        val cur = tabs.indexOfFirst { !it.done && !it.submit }.takeIf { it >= 0 } ?: tabs.indexOfFirst { it.submit }
        if (cur >= 0) tabs = tabs.mapIndexed { i, q -> if (i == cur) q.copy(current = true) else q }
    }
    return tabs to rest
}

/**
 * A styled row of Claude's question bar as plain text with [TAB_CURRENT_MARK] before the current
 * tab's box, or null when the row is not such a bar or its styles don't single out one tab (2.1.1).
 * Claude Code 2.1.329 draws the current tab on a background colour ("ESC[38;5;16mESC[48;5;153m ☐
 * Restart ESC[39mESC[49m"); the other tabs and the arrows have none.
 */
internal fun markCurrentTab(row: String): String? {
    val chars = styledChars(row)
    val plain = chars.joinToString("") { it.ch.toString() }
    if (plain != row.replace(ANSI_SEQ, "") || plain.indexOf(TAB_CURRENT_MARK) >= 0) return null
    if (parseTabBar(plain) == null) return null
    if (parsePlainAskBar(plain) != null) {
        // 2.2.17: the plain bar draws the current tab in reverse video ([markPlainCurrentTab]),
        // whether or not its answered tabs read as box items above.
        return markPlainCurrentTab(chars, plain)
    }
    val items = TAB_ITEM.findAll(plain).toList()
    val lit = items.filter { chars[it.range.first].background.isNotEmpty() }
    if (lit.size != 1) return null
    // A bar drawn wholly on a background (a theme, a selection) singles nothing out.
    val left = plain.indexOf('←')
    if (left >= 0 && chars[left].background.isNotEmpty()) return null
    val at = lit.single().range.first
    return plain.substring(0, at) + TAB_CURRENT_MARK + plain.substring(at)
}

/** The index just past the question's first "?" outside parentheses, or -1. */
private fun firstQuestionEnd(s: String): Int {
    var depth = 0
    s.forEachIndexed { i, c ->
        when (c) {
            '(' -> depth++
            ')' -> depth = maxOf(0, depth - 1)
            '?' -> if (depth == 0 && (i == s.lastIndex || s[i + 1] == ' ')) return i + 1
        }
    }
    return -1
}

/**
 * Lays a question out for the app (1.2.9, the user: "improve the formatting ... Format questions from
 * other agents nicely too"): Claude's tab bar becomes steps; the question is the heading; a command
 * (Codex's "$ …", Grok's and Copilot's boxed line, the line under Antigravity's "Requesting
 * permission for:" or Vibe's "Permission for the … tool") is its own block; the rest is context.
 * Terminal-wrapped lines join into one paragraph; a blank line, a "Label: " line or a line ending
 * in "?" starts a new one. No marker or box characters are kept.
 */
/** 2.2.8: a row of prose: five or more words, ending a sentence or a lead-in. */
private val SENTENCE_ROW = Regex("""^\S+(?:\s+\S+){4,}[.?!:]$""")
/** 2.2.8: an approval's own question ("Run this command?", "Would you like to run the following command?", "Allow …?"). */
private val APPROVAL_ASK = Regex("""^(?:Run this command\?|Would you like to run\b|Allow\b.*\?$|.*\brequires approval$)""", RegexOption.IGNORE_CASE)
/** 2.2.8: a list item's first row ("- x", "• x", "1. x"), never the start of an indented code block. */
private val LIST_ROW = Regex("""^(?:[-*•·◦]|\d{1,3}[.)])\s+\S""")

/**
 * 2.2.8 (the user: "make sure all the question text is visible and well formatted especially code"):
 * rows indented four or more columns past the question's margin right after a blank row (code a
 * terminal drew as Markdown, without its fences) as a fenced block of their own, their relative
 * indentation kept. The margin is where the question's sentences start; rows of unknown column,
 * commands, list items and approval dialogs (whose command is indented under its title) are left
 * as they are.
 */
private fun indentedRunsAsFences(lines: List<QLine>): List<QLine> {
    // Claude's tab row sits left of its question's gutter: never the margin.
    val known = lines.filter { !it.fence && !it.row && it.indent >= 0 && it.text.isNotBlank() && parseTabBar(it.text) == null }
    if (known.size < 3) return lines
    // An approval's command rows are indented under its title: they read as its command, as before.
    if (lines.any { l -> l.cmd || l.text.trim().let { t -> t.startsWith("$ ") || t.startsWith("Do you want to ") ||
            COMMAND_INTRO.matches(t) || CLAUDE_COMMAND_TITLE.matches(t) || CLAUDE_REQUEST_SOURCE.containsMatchIn(t) ||
            TOOL_PERMISSION.matches(t) || APPROVAL_ASK.containsMatchIn(t) } }) return lines
    // The margin: where the question's sentences start (several words ending in . ? ! or :).
    val base = known.filter { SENTENCE_ROW.containsMatchIn(it.text.trim()) }.minOfOrNull { it.indent } ?: known.minOf { it.indent }
    // Four columns in, as Markdown indents code; a detail indented by two ("  Host: …") stays text.
    fun deep(q: QLine) = !q.fence && !q.row && !q.cmd && q.indent >= base + 4 && q.text.isNotBlank()
    val out = mutableListOf<QLine>()
    var i = 0
    while (i < lines.size) {
        val l = lines[i]
        if (i > 0 && deep(l) && l.gapBefore && !LIST_ROW.containsMatchIn(l.text.trim())) {
            var j = i
            while (j + 1 < lines.size && deep(lines[j + 1])) j++
            val col = (i..j).minOf { lines[it].indent }
            out += QLine("```", gapBefore = true, fence = true, indent = col)
            for (k in i..j) { val q = lines[k]; out += q.copy(text = " ".repeat(q.indent - col) + q.text.trim(), gapBefore = false, fence = true) }
            out += QLine("```", fence = true, indent = col)
            i = j + 1; continue
        }
        out += l; i++
    }
    return out
}

fun questionParts(lines: List<QLine>): QuestionParts {
    var tabs = emptyList<QTab>()
    val body = mutableListOf<QLine>()
    for (l in indentedRunsAsFences(lines)) {
        val bar = if (tabs.isEmpty()) parseTabBar(l.text) else null
        if (bar != null) {
            tabs = bar.first
            if (bar.second.isNotEmpty()) body += QLine(bar.second, gapBefore = true)
        } else body += l
    }
    /** [inPlace]: a path or address block that stays with its label among the context (1.4.2). */
    class Para(var text: String, val cmd: Boolean, val inPlace: Boolean = false, val rows: Boolean = false,
        /** 2.2.8: a fenced block, or a heredoc's body: its lines joined by newlines, never by spaces. */
        val verbatim: Boolean = false)
    val paras = mutableListOf<Para>()
    var cmdNext = false
    // The current command block began with "$ ": its "│ ..." lines are the rest of it (1.4.8, from Grok's
    // review: Muse draws a script's lines under "$ python3 - <<'PY'" that way).
    var dollarBlock = false
    // 2.2.8: an open heredoc ("python3 - <<'PY'"): its terminator and the opener's column.
    var heredoc: String? = null
    var heredocCol = -1
    for ((idx, l) in body.withIndex()) {
        // 2.2.8: a fenced block the agent wrote, row by row as on the screen, in its place among the text.
        if (l.fence) {
            val last = paras.lastOrNull()
            if (last != null && last.verbatim && !last.cmd && !l.gapBefore) last.text += "\n" + l.text.trimEnd()
            else paras += Para(l.text.trimEnd(), false, verbatim = true)
            cmdNext = false; dollarBlock = false; heredoc = null
            continue
        }
        // 2.2.8: a heredoc's body, line by line with its indentation, up to its terminator (Hermes's
        // "python3 -B - <<'PY'" over the script), instead of one line of words.
        if (heredoc != null) {
            val last = paras.last()
            val t = l.text.trim()
            if (l.gapBefore || t.isEmpty()) heredoc = null
            else {
                val pad = if (l.indent > heredocCol && heredocCol >= 0) " ".repeat(l.indent - heredocCol) else ""
                last.text += "\n" + pad + t
                if (t == heredoc) heredoc = null
                continue
            }
        }
        // A Grok command row (2.1.4, the user: "parse them nicely maybe as newlines"): a line of its own
        // in the command block, its indentation and every character kept, a ")" or "}" row too.
        if (l.row) {
            val t = l.text.trimEnd()
            if (t.isBlank()) continue
            val last = paras.lastOrNull()
            if (last != null && last.rows && !l.gapBefore) last.text += "\n" + t else paras += Para(t, true, rows = true)
            cmdNext = false; dollarBlock = false
            continue
        }
        val answerRow = l.text.trim().startsWith("→")
        var t = l.text.trim().trimStart { it in MARKS }.trimEnd { it in "│┃╮╯─ " }.trim()
        if (t.isEmpty() || !t.any(Char::isLetterOrDigit)) continue
        // Claude's review step: "● Close 537" over "→ Close it" reads "Close 537: Close it".
        if (answerRow && paras.lastOrNull()?.cmd == false) { paras.last().text += ": " + t; continue }
        if (COMMAND_INTRO.matches(t) || CLAUDE_COMMAND_TITLE.matches(t) && CLAUDE_REQUEST_SOURCE.find(t) == null) { cmdNext = true; continue }
        // 2.1.4: Claude Code 2.1.329 names who asks after the title ("Bash command · from the
        // general-purpose agent"): the title still introduces the command, and the asker is context.
        val source = CLAUDE_REQUEST_SOURCE.find(t)
        if (source != null) {
            val title = t.substring(0, source.range.first).trim()
            if (COMMAND_INTRO.matches(title.replace(PERMISSION_TITLE_NOTE, ""))) cmdNext = true
            paras += Para(if (title.isEmpty()) source.groupValues[1].replaceFirstChar { it.uppercase() }
                else "$title, ${source.groupValues[1]}", false)
            continue
        }
        // Claude Code 2.1.329 draws the command's description above the command (2.1.4, from the
        // program): a sentence right over a line that reads as a command is text; the command follows.
        if (cmdNext && claudeDescriptionAbove(t, body.getOrNull(idx + 1))) { paras += Para(t, false); continue }
        // The dialog's own question is never the command, and starts a paragraph of its own (2.1.4).
        val dialogQuestion = t.startsWith("Do you want to ")
        if (dialogQuestion) cmdNext = false
        // "Destination: /path/to/file" (Codex's edit card), "Path:", "File:", "URL:": the label as
        // text and the value in a monospace block of its own (1.4.2).
        val pathLabel = PATH_LABEL.find(t)
        if (pathLabel != null) {
            paras += Para(pathLabel.groupValues[1] + ":", false)
            paras += Para(pathLabel.groupValues[2].trim(), true, inPlace = true)
            continue
        }
        val dollar = Regex("""^\$\s+(.+)$""").find(t)
        // Every line after it up to a blank line, the "│" lines and the wrapped ones alike (from Grok's
        // review), except Muse's own "Stage 1/2" and "Current argv: [...]" under the command.
        val goesOn = dollarBlock && !l.gapBefore && paras.lastOrNull()?.cmd == true && !CMD_TRAILER.containsMatchIn(t)
        val isCmd = l.cmd || dollar != null || cmdNext || goesOn
        cmdNext = false
        dollarBlock = dollar != null || goesOn
        if (dollar != null) t = dollar.groupValues[1].trim()
        val last = paras.lastOrNull()
        // 2.2.8: a line that opens a heredoc, not after "$ " (that block reads as before): the command,
        // and its body on the lines under it.
        val here = if (dollar == null && !goesOn && !l.cmd && l.indent >= 0) HEREDOC_OPEN.find(t) else null
        if (here != null) {
            paras += Para(t, true, verbatim = true)
            heredoc = here.groupValues[2]; heredocCol = l.indent
            continue
        }
        if (isCmd) {
            if (last != null && last.cmd && !l.gapBefore && dollar == null) last.text += " " + t else paras += Para(t, true)
            continue
        }
        // A long path wrapped onto the next line goes on in its block (1.4.2).
        // The rest of a path wrapped at the terminal's width: a piece with a slash or a file extension,
        // not a new path of its own (starting with / or ~) after a path that already ended (1.4.2, from review).
        if (last != null && last.inPlace && !l.gapBefore && PATH_PIECE.matches(t) && !LABEL_LINE.containsMatchIn(t) &&
            t.first() !in "/~" && (
                (t.contains('/') && last.text.last() in "-_/") ||
                (!t.contains('/') && FILE_END.containsMatchIn(t) && (last.text.last() in "-_." ||
                    (last.text.last().isLetterOrDigit() && !last.text.substringAfterLast('/').contains('.') && (t.first().isLowerCase() || t.first().isDigit())))))) { last.text += t; continue }
        // Grok's title ("Check SSH to devbox: grok usage ...") came joined to its command before.
        // A capitalised line after a "Label: …" line is a new sentence ("Reason: outside workspace"
        // over "Allow access to this file?"); a wrapped label line goes on in lower case.
        val afterLabel = last != null && LABEL_LINE.containsMatchIn(last.text) && t.first().isUpperCase()
        val bullet = l.text.trim().first() in "●•◆"
        if (last == null || last.cmd || last.verbatim || l.gapBefore || afterLabel || bullet || dialogQuestion || LABEL_LINE.containsMatchIn(t) || last.text.endsWith("?") || last.text.endsWith(":"))
            paras += Para(t, false)
        else last.text += " " + t
        if (TOOL_PERMISSION.matches(paras.last().text)) cmdNext = true
    }
    val texts = paras.withIndex().filter { !it.value.cmd && !it.value.verbatim }
    val pick = texts.firstOrNull { !LABEL_LINE.containsMatchIn(it.value.text) && firstQuestionEnd(it.value.text) > 0 }
        ?: texts.firstOrNull { !LABEL_LINE.containsMatchIn(it.value.text) } ?: texts.firstOrNull()
    // The heading first (with the explanation that followed it on the same paragraph), then the
    // command, then the rest of the context in screen order.
    val head = mutableListOf<QBlock>()
    val cmds = mutableListOf<QBlock>()
    val rest = mutableListOf<QBlock>()
    paras.forEachIndexed { i, p ->
        when {
            p.cmd && p.inPlace -> rest += QBlock(QKind.COMMAND, p.text)
            p.cmd -> cmds += QBlock(QKind.COMMAND, p.text)
            i == pick?.index -> {
                val end = firstQuestionEnd(p.text)
                if (end in 1 until p.text.length) {
                    head += QBlock(QKind.HEADING, p.text.substring(0, end).trim())
                    head += QBlock(QKind.TEXT, p.text.substring(end).trim())
                } else head += QBlock(QKind.HEADING, p.text.trimEnd(':'))
            }
            else -> rest += QBlock(QKind.TEXT, p.text)
        }
    }
    return QuestionParts(tabs, (head + cmds + rest).filter { it.text.isNotBlank() })
}

/**
 * 2.2.13 (the user, 2026-11-30: "Match placeholder text too"): a box holds a placeholder, not a draft, only when its text is
 * drawn in the agent's placeholder style ([placeholderStyled]) AND is one of that agent's own placeholder phrases. Text
 * in that style that is not a known phrase is a draft (a theme may draw typed text faint or in the same grey); a known
 * phrase in any other style is typing. Sources (the installed programs, 2026-11-30):
 *  - claude 2.1.332 (binary, function vUa): `Try "<example>"`, eight templates; the file is the user's frequently
 *    edited file name or `<filepath>`. Also [COMPOSER_HINTS] (queued-message and background-session prompts).
 *  - codex 0.172.0 (binary string table): "Ask Codex to do anything", "Ask a follow-up question", "Resuming session...",
 *    "Forking session..." (the strings stored with the composer placeholder).
 *  - muse 1.4.25 (binary tip table, tip text only): the 23 composer tips below; the golden shows two of them.
 *  - kiro 3 (tui.js): "ask a question or describe a task" with or without the comma, then the enter glyph, and its
 *    planner, tangent and sessions variants.
 *  - hermes: [COMPOSER_HINTS] and [STYLED_HINTS] (locales/en.yaml placeholders).
 */
private val MUSE_TIPS: Set<String> = setOf(
    "Type @ to search and insert workspace file paths",
    "Start a message with ! to run a shell command yourself",
    "Paste an image with Ctrl+V \u2014 file paths and URLs work too",
    "Press Alt+V to dictate instead of typing",
    "Tab queues or steers while a run is active",
    "Press ? on an empty composer to see keyboard shortcuts",
    "Press Ctrl+O to expand collapsed tool output",
    "/side asks a quick question without touching this thread",
    "/fork branches the conversation from the latest point",
    "/goal pins a session objective with a progress bar",
    "/resume reopens a past session (--last for the latest)",
    "Ask to 'use a workflow' to fan out parallel agents on big tasks",
    "Say 'use a workflow' to fan out agents on big tasks",
    "Ask to monitor a running build or log and get pinged on changes",
    "/agent opens the subagent command center",
    "/tasks shows workflows, subagents and terminals in one place",
    "/loop 10m <prompt> schedules a recurring prompt",
    "Ctrl+B sends the selected task to the background queue",
    "/skills browses ready-made skills for repeatable procedures",
    "/plugins marketplace installs new commands and skills",
    "/effort adjusts reasoning depth vs speed",
    "/usage shows this session's token usage",
    "/export saves the conversation to a text file",
)

/** A file named in Claude's `Try "..."` examples: the user's frequently edited file (a path, no spaces or quotes) or the literal `<filepath>`. */
private val CLAUDE_FILE = """(?:<filepath>|[\w.@+~/-]{1,120})"""

/**
 * Kiro 3's composer placeholder, built from the forms tui.js draws and nothing else (2026-11-30, function bCi and the
 * prompt default), once for each of its three glyph sets (unicode, ascii and plain) as `[enter, small dot, left arrow]`:
 *  - the default `ask a question, or describe a task <enter>` (with the comma);
 *  - `ask a question or describe a task <enter>`, with `<dot> <left> for sessions` after it when sessions are on;
 *  - the planner's `ask a question or describe a task <enter> <dot> exit plan mode: shift+tab`;
 *  - the tangent's `ask a question or describe a task <dot> /tangent to go back <dot> /tangent ls to view` (no enter glyph);
 *  - a session pane's `/ for commands, <left> for sessions, ? for keys`.
 * No free suffix: any other words after the phrase are typing.
 */
private val KIRO_GLYPHS = listOf(
    Triple("\u21B5", "\u00B7", "\u2190"),
    Triple("enter", ".", "<-"),
    Triple("Enter", "|", "left"),
)
private val KIRO_PLACEHOLDERS: List<Regex> = KIRO_GLYPHS.flatMap { (enter, dot, left) ->
    val d = Regex.escape(dot); val l = Regex.escape(left); val en = Regex.escape(enter)
    listOf(
        Regex("^ask a question, or describe a task $en$"),
        Regex("^ask a question or describe a task $en(?: $d $l for sessions)?$"),
        Regex("^ask a question or describe a task $en $d exit plan mode: shift\\+tab$"),
        Regex("^ask a question or describe a task $d /tangent to go back $d /tangent ls to view$"),
        Regex("^/ for commands, $l for sessions, \\? for keys$"),
    )
}

private val PLACEHOLDER_PATTERNS: Map<String, List<Regex>> = mapOf(
    "claude" to listOf(
        Regex("""^Try "(?:fix lint errors|fix typecheck errors|how do I log an error\?|create a util logging\.py that(?:\u2026|\.\.\.)?)"$"""),
        Regex("""^Try "(?:how does $CLAUDE_FILE work\?|refactor $CLAUDE_FILE|write a test for $CLAUDE_FILE|edit $CLAUDE_FILE to(?:\u2026|\.\.\.)?)"$"""),
    ),
    "codex" to listOf(
        Regex("""^(?:Resuming|Forking) session(?:\u2026|\.\.\.)?$"""),
        // Codex's older example prompt, from the repo's captures and tests (Release146Test, PaneDraftTest; "Find and fix a bug in @filename" is in Release146Test); not in the 0.172.0 binary.
        Regex("""^(?:Explain this codebase|Find and fix a bug in @filename)$"""),
    ),
    "kiro" to KIRO_PLACEHOLDERS,
    // Antigravity 1.6.1 after Shift+Tab: "Plan mode: research & plan only (shift+tab to cycle)".
    "agy" to listOf(Regex("""^[A-Z][a-z-]+ mode: [^()]{3,80} \(shift\+tab to cycle\)$""")),
)

/** True when [text] is one of [agent]'s own placeholder phrases ([COMPOSER_HINTS], [STYLED_HINTS], [MUSE_TIPS], [PLACEHOLDER_PATTERNS]). */
internal fun isPlaceholderPhrase(agent: String?, text: String): Boolean {
    // herdr may report a program alias ("freehand-ai", "claude-code"): the hint tables are keyed by the kind.
    val key = agent?.lowercase()?.let(::canonicalAgent) ?: return false
    val norm = text.trim().replace(Regex("""\s+"""), " ")
    if (norm.isEmpty()) return false
    if (norm in COMPOSER_HINTS[key].orEmpty() || norm in STYLED_HINTS[key].orEmpty()) return true
    if (key == "muse" && norm in MUSE_TIPS) return true
    return PLACEHOLDER_PATTERNS[key].orEmpty().any { it.matches(norm) }
}

/**
 * True when [text], read from [agent]'s input line, is exactly that agent's own hint for an empty
 * line (1.4.4). Only the pane's known agent counts, and only the whole hint: a cut or longer line,
 * or a pane with no known agent, is typing (from Grok's review: never type over real text).
 */
fun isComposerHint(agent: String?, text: String): Boolean {
    val key = agent?.lowercase()?.let(::canonicalAgent) ?: return false
    val norm = text.trim().replace(Regex("""\s+"""), " ")
    // 2.2.33: Claude's `Try "..."` examples count on a plain read too, by their exact forms.
    return norm in COMPOSER_HINTS[key].orEmpty() || key == "claude" && PLACEHOLDER_PATTERNS["claude"].orEmpty().any { it.matches(norm) }
}

/**
 * What is typed in the agent's input line now, read off its screen (1.4.0): the lowest line that
 * starts with a prompt glyph (❯ › > »), without the glyph and box edges; "" when it is empty; null
 * when no input line shows (a question card or a full-screen view), so nothing can be judged.
 * An agent's own hint in an empty line reads as "": on a screen read with its styles (1.4.6), any
 * text drawn entirely as a placeholder ([isPlaceholderText]: faint, or a grey colour); on a plain
 * screen, the known hints ([isComposerHint], 1.4.4).
 */
fun inputLineOf(screen: String, agent: String? = null, menuWrite: Boolean = false): String? {
    // OpenCode draws no prompt glyph (2.1.5): its box, positively found empty, is an empty line;
    // otherwise nothing is judged, as before.
    if (isOpenCode(agent)) return if (openCodeComposerEmpty(screen)) "" else null
    // 2.2.2: pi, Oh My Pi and Copilot draw no prompt glyph either; their boxes are found by shape, and
    // a layout their reader doesn't know is no input line (never the generic glyph search below).
    // A blank Oh My Pi or Copilot box can hold typed spaces the screen can't show (no cursor cell), so
    // for a normal send it is typing (held); only a menu write, which clears the line with the agent's
    // own Ctrl+U before its command, takes it as empty (2.2.2, from Grok's review).
    if (AgentComposers.handles(agent)) return AgentComposers.line(screen, agent)?.let {
        if (it.isEmpty() && !menuWrite && AgentComposers.clearKey(agent) != null) AgentComposers.UNSURE_BLANK else it
    }
    // 2.2.33: in "!" mode Claude's box has no prompt glyph: a queued "❯" row above it is not the input line.
    if (agent.equals("claude", true) && claudeBashModeComposer(screen)) return null
    val (raw, typed, above) = inputRow(screen) ?: return null
    if (typed.isEmpty()) return ""
    // A row read with its styles is judged only by how it is drawn: the same words as a known hint
    // in normal type are typing (from Grok's review). The hint list is for plain reads.
    // 2.2.13: a Claude box of several rows is never empty, whatever its first row is drawn like (composerDraftOf counts the rows).
    if (raw.contains('\u001B')) return if (isPlaceholderText(raw, typed, agent) &&
        !(agent.equals("claude", ignoreCase = true) && composerDraftOf(screen, agent) != null)) "" else typed
    return if (plainHint(agent, typed, raw, above)) "" else typed
}

private val INPUT_LEAD = Regex("""^[\s\u00A0│┃|]*[>❯›»][\s\u00A0]*""")
private val ANSI_SEQ = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)""")

/** The composer's row as read (styles kept) and the text typed in it, or null with no input line (see [inputLineOf]). */
/** The composer row as read, what is typed on it, and the row above it. */
private fun inputRow(screen: String): Triple<String, String, String?>? {
    val lead = INPUT_LEAD
    // Not an input line (from a review): a menu row ("❯ 1. Yes"), a ">>" or ">>>" prompt or nested quote.
    // 2.2.12: a bracketed menu row ("❯ [1] Switch anyway", Hermes's confirm panel) is no input row either.
    val notInput = Regex("""^[\s\u00A0│┃|]*(?:[>❯›»]\s*(?:\d{1,2}[.)]|\[\d{1,2}])\s|>>)""")
    // 1.4.1 (from a code review): colour codes taken out first, and only the composer's own row
    // counts: one between two rule lines (the box agents draw around it), else one inside a
    // "│ ... │" frame, else one with at most a three-line footer under it. A quoted or diff "> " row in the output above is not typing.
    val rawRows = withoutClaudeAgentList(screen.lines().map { it.replace("\r", "") }).takeLast(14)
    val rows = rawRows.map { it.replace(ANSI_SEQ, "") }
    val rule = Regex("""^[\s\u00A0╭╰├└┌]*[─━═╌┄-]{4,}""")
    fun isRule(i: Int) = i in rows.indices && rule.containsMatchIn(rows[i])
    val candidates = rows.indices.filter { lead.containsMatchIn(rows[it]) && !notInput.containsMatchIn(rows[it]) }
    val framed = Regex("""^[\s\u00A0]*([│┃|]).*\1[\s\u00A0]*$""")
    val i = candidates.lastOrNull { isRule(it - 1) && isRule(it + 1) }
        ?: candidates.lastOrNull { framed.matches(rows[it]) }
        ?: candidates.lastOrNull { c -> rows.drop(c + 1).count { it.isNotBlank() && !rule.containsMatchIn(it) } <= 3 }
        ?: return null
    val row = rows[i]
    val content = if (framed.matches(row)) row.trimEnd().dropLast(1) else row
    return Triple(rawRows[i], content.replace(lead, "").trim(), rows.getOrNull(i - 1))
}

/**
 * 2.2.1 (the user: "try to be robust to harness version changes"): the chips of the status row under
 * an agent's boxed input line, found by structure, not by wording or version: the lowest prompt
 * row with a rule right above it, the next rule under it (the box's bottom edge), then up to three
 * non-blank rows under that, each split at "·". Claude Code 2.1.329 and 2.1.330 draw "⏵⏵ auto mode
 * on · 3 shells · ↓ to manage" there, with "esc to interrupt" among the chips while a turn runs.
 * Empty when the screen shows no such box.
 */
internal fun composerFooterChips(screen: String): List<String> {
    val rows = withoutClaudeAgentList(screen.lines().map { it.replace("\r", "") }).takeLast(14).map { it.replace(ANSI_SEQ, "") }
    val rule = Regex("""^[\s\u00A0╭╰├└┌]*[─━═]{4,}""")
    val prompt = rows.indices.lastOrNull { i ->
        i > 0 && INPUT_LEAD.containsMatchIn(rows[i]) && rule.containsMatchIn(rows[i - 1])
    } ?: return emptyList()
    val close = (prompt + 1 until rows.size).firstOrNull { rule.containsMatchIn(rows[it]) } ?: return emptyList()
    return rows.drop(close + 1).filter { it.isNotBlank() }.take(3)
        .flatMap { row -> row.split('·', '•').map { it.trim() }.filter { it.isNotEmpty() } }
}

private val INTERRUPT_CHIP = Regex("""\besc\b.{0,12}\binterrupt""", RegexOption.IGNORE_CASE)

/**
 * 2.2.1: the status row under the input box offers to interrupt a running turn ("esc to
 * interrupt", in any chip and any order), so the agent is working whatever its status says.
 * Background work chips ("3 shells", "1 subagent", "2 background tasks", "↓ to manage") are not
 * a running turn.
 */
internal fun composerFooterSaysWorking(screen: String, agent: String? = null): Boolean {
    if (composerFooterChips(screen).any { INTERRUPT_CHIP.containsMatchIn(it) }) return true
    // Freehand 0.1.5 draws its working row above the input box, not in the footer under it.
    val plain = stripAnsi(screen)
    if (screenAgent(plain) == "freehand" || agent.equals("freehand", true)) {
        return plain.lines().takeLast(14).any { INTERRUPT_CHIP.containsMatchIn(it) }
    }
    // Junie 26.12.1 draws its working row above the input box: "⠴ Thinking... esc to stop" or
    // "⠴ Sending 1 prompt esc to stop" (fixture-working-*). "Type your prompt..." alone is not working.
    if (screenAgent(screen) == "junie" || agent.equals("junie", true)) return junieWorking(screen)
    return false
}

/** Junie's own working row: a braille spinner, then text, then "esc to stop" (fixture-working-*). */
internal val JUNIE_WORKING = Regex("""^\s*[⠀-⣿]\s+.+esc to stop\s*$""")

internal fun junieWorking(screen: String): Boolean = stripAnsi(screen).lines().any { JUNIE_WORKING.containsMatchIn(it) }

/**
 * What is typed in an agent's input box, all of its lines (2.1.0, the user: "when a draft is in the pane
 * text box, maybe show it in chat view and give me the option to send or clear it there"). The first
 * row is found and judged the way [inputLineOf] judges it (prompt glyph, box edges, placeholders);
 * the rows under it count as the draft only inside a box whose end the screen shows:
 * - between box rules (Claude Code, Hermes): down to the next rule of the same span as the one
 *   above the prompt, with only a short footer under it. A typed "----" or a shorter rule inside
 *   the draft is text, not the box's edge. Claude indents its continuation rows under the text;
 *   Hermes's prompt_toolkit box starts them at column 0.
 * - inside a "│ ... │" frame (Grok, older Claude): framed rows down to the bottom edge.
 * - Codex, unboxed, its "›" at column 0: indented rows down to the blank row above its footer.
 * Text drawn as a placeholder or a ghost suggestion (faint, grey, or Hermes's italic) is left out.
 * [ComposerDraft.bounded] is false when rows under the first could be more of the draft or could be
 * the agent's footer; the app then shows what it read but never sends keys for it.
 * [ComposerDraft.menu] is true when a list of commands or suggestions shows under the box, where
 * Enter would pick the highlighted one. Null when the input box is empty, shows only a placeholder,
 * or can't be found.
 */
internal data class ComposerDraft(
    val text: String, val bounded: Boolean, val menu: Boolean = false,
    /** 2.2.19: the box holds more rows than the screen shows, so no key is ever offered for it. */
    val partial: Boolean = false,
    /** 2.2.20: a Muse draft that is the words of a paste label typed as text, not a real fold (see [museLiteralLabel]). */
    val literalLabel: Boolean = false,
    /** 2.3.0: an automatic message the app typed itself, still in the box after its first 20 seconds. */
    val automaticNotice: Boolean = false,
)

/** A pi draft taller than its box ([AgentComposers.piPart]): shown, and holding every send, but never sent or cleared. */
internal fun piPartDraft(screen: String, agent: String?): ComposerDraft? =
    if (!agent.equals("pi", true)) null else AgentComposers.piPart(screen)?.let { ComposerDraft(it, bounded = false, partial = true) }

private const val MAX_DRAFT_ROWS = 30
/** A box rule: only box-drawing lines (no ASCII "-"), at least 20 wide; a corner may start or end it. */
private val DRAFT_BOX_RULE = Regex("""^([\s ]*)([╭╰├└┌]?[─━═]{20,}[╮╯┤┘┐]?)[\s ]*$""")
/**
 * The rule above Claude Code's input box with the session's title in it (2.1.1, Claude Code
 * 2.1.329: "──── … ──── Server1 ─" after /rename or a named session). Only the rule that opens the
 * box may carry a title; the rule that closes it is a plain [DRAFT_BOX_RULE].
 */
private val DRAFT_TITLED_RULE = Regex("""^([\s\u00A0]*)([╭├┌]?[─━═]{20,} [^─━═\s][^─━═]{0,60}? [─━═]{1,4}[╮┤┐]?)[\s\u00A0]*$""")
/** A row of the list Claude Code 2.1.329 draws under its box while helpers run ("  ● main", "  ◯ general-purpose  …  7s"). */
private val CLAUDE_AGENT_LIST_ROW = Regex("""^ {2}[●◯○◉✓✔✗✘] \S.*$""")
/** Claude Code 2.1.329's mode row under its input area: "  ⏵⏵ auto mode on · 4 shells · ↓ to manage", "  ⏸ plan mode on". */
private val CLAUDE_MODE_ROW = Regex("""^ {1,4}(⏵⏵|⏸|⏵)\s+\S.*$""")
/** The "  ↓ 13 more" row that ends Claude Code's background-agent list when it is longer than the screen allows. */
private val CLAUDE_AGENT_LIST_MORE = Regex("""^ {1,4}↓\s*\d+\s+more\s*$""")
/** The last rows of a Claude dialog: its key hints, or one of its option rows. */
private val CLAUDE_DIALOG_END = Regex("""\bEsc to (cancel|reject)\b|^Esc cancel\b|Enter to (select|submit)|↑/↓ to navigate|^([❯›]\s*)?\d{1,2}[.)]\s+\S|^ctrl\+g to edit\b""", RegexOption.IGNORE_CASE)

/**
 * [text] without the rows Claude Code 2.1.329 can keep under a dialog (2.1.4, the user: "a claude pane
 * ... showed the orange you know waiting on you icon but didn't actually render the question in
 * chat"): its mode row ("⏵⏵ auto mode on · 4 shells") and the list of the session and its helpers
 * ("● main", "◯ general-purpose  …"). Those rows have words and Claude's own bullets, so the parser
 * took them for the agent going on after the dialog and dropped the dialog as an old one. Only a
 * trailing block of such rows and blank rows goes, and only right under a dialog's hints or options.
 */
/**
 * A rule across the screen, plain or with the session's title in it ("──── … ──── Session ─"). 2.2.3:
 * Claude Code 2.1.330 draws its input area's closing rule, with the title, under an open dialog's
 * hint row, so the hint row is no longer the last row on screen.
 */
internal val CLAUDE_CLOSING_RULE = Regex("""^[\s\u00A0]*[╭╰├└┌]?[─━═]{20,}( [^─━═\s][^─━═]{0,60}? [─━═]{1,4})?[╮╯┤┘┐]?[\s\u00A0]*$""")

/**
 * Whether [text] ends in Claude's permission-dialog hint row ([isClaudePermissionFooter]), 2.1.4;
 * 2.2.3: with the closing rule Claude Code 2.1.330 draws under it.
 */
internal fun claudePermissionFooterAtBottom(text: String): Boolean {
    val rows = withoutClaudeChromeUnderDialog(stripAnsi(text)).lines().filter { it.isNotBlank() }
    val end = rows.indexOfLast { !CLAUDE_CLOSING_RULE.matches(it) }
    // At most two rules under the hint row: the closing rule (and a frame's own bottom edge).
    return end >= 0 && rows.size - 1 - end <= 2 && isClaudePermissionFooter(rows[end])
}

internal fun withoutClaudeChromeUnderDialog(text: String): String {
    val rows = text.lines()
    var k = rows.size
    var chrome = false
    while (k > 0) {
        // 2.2.19: matched without styling, so a styled read loses the same rows; "↓ 13 more" ends a long list.
        val r = stripAnsi(rows[k - 1]).trimEnd()
        if (r.isBlank()) { k--; continue }
        if (CLAUDE_AGENT_LIST_ROW.matches(r) || CLAUDE_MODE_ROW.matches(r) || CLAUDE_AGENT_LIST_MORE.matches(r)) { chrome = true; k--; continue }
        break
    }
    // 2.2.19: the permission hint row, as Claude Code 2.1.352 draws it, is put in the one form every reader knows.
    val body = rows.take(k)
    val canonical = canonicalClaudePermissionTail(body)
    if (canonical != body) return (canonical + if (chrome) emptyList() else rows.drop(k)).joinToString("\n")
    if (!chrome || k == 0) return text
    val end = rows.take(k).map(::stripAnsi).filter { !isChrome(it) }.takeLast(3).map { it.trim().trim('│', '┃', '|').trim() }
    return if (end.any { CLAUDE_DIALOG_END.containsMatchIn(it) }) rows.take(k).joinToString("\n") else text
}

/** One of Agy's running tasks under its box ("  ● [08:05:16] ! sleep 120 running"). */
private val AGY_TASK_ROW = Regex("""^\s*● \[\d{1,2}:\d{2}(:\d{2})?\] """)
/** Agy's "  ↓ 1 more" overflow row under the task list. */
private val AGY_TASK_MORE = Regex("""^\s*↓\s*\d+\s+more\s*$""")
private val DRAFT_FRAMED = Regex("""^[\s ]*([│┃|]).*\1[\s ]*$""")
private val DRAFT_FRAME_EDGE = Regex("""^[\s ]*[│┃|]""")
private val DRAFT_BOTTOM_EDGE = Regex("""^[\s ]*[╰└]""")
private val DRAFT_TOP_EDGE = Regex("""^[\s ]*[╭┌]""")
/** A menu row ("❯ 1. Yes"; 2.2.12: "❯ [1] Switch anyway") or a ">>" prompt is never the composer. */
private val DRAFT_NOT_INPUT = Regex("""^[\s │┃|]*(?:[>❯›»]\s*(?:\d{1,2}[.)]|\[\d{1,2}])\s|>>)""")
/** The prompt glyph at column 0, as Codex and other unboxed agents draw it. */
private val DRAFT_LEAD_AT_ZERO = Regex("""^[>❯›»][\s ]*""")
/** A row of a command or suggestion list ("/clear  Clear the conversation", "@src/main.kt"). */
private val DRAFT_MENU_DESC = Regex("""[/@][\w.:/-]+\s{2,}\S""")
private val DRAFT_MENU_SELECTOR = Regex("""^[\s │┃|]*[❯›>▸▶]\s*[/@]""")
private val DRAFT_MENU_ROW = Regex("""^[\s │┃|❯›>▸▶]*[/@][\w.:/-]+(\s{2,}\S.*)?[\s │┃|]*$""")

/** 2.2.15: a row inside the box that is a command or suggestion list's row: menu-shaped, with a description column or a selector glyph. */
private fun draftMenuEvident(row: String): Boolean =
    DRAFT_MENU_ROW.matches(row) && (DRAFT_MENU_DESC.containsMatchIn(row) || DRAFT_MENU_SELECTOR.containsMatchIn(row))

/** [text], a piece of the stripped [raw] row, without a ghost suggestion at its end (styled reads only). */
private fun withoutGhost(raw: String, text: String, from: Int, agent: String?, multiRow: Boolean = false): String {
    if (!raw.contains('\u001B') || text.isEmpty()) return text
    val chars = styledChars(raw)
    val plain = chars.joinToString("") { it.ch.toString() }
    if (plain != raw.replace(ANSI_SEQ, "")) return text
    val start = plain.indexOf(text, from).takeIf { it >= 0 } ?: return text
    var keep = text.length
    while (keep > 0) {
        val c = chars[start + keep - 1]
        if (c.ch.isWhitespace() || placeholderStyled(agent, c)) keep-- else break
    }
    // 2.2.13: a trailing run in the placeholder style is dropped only when it is that agent's own placeholder phrase.
    // Claude's and Grok's faint suggestions are the exception (the user, "Claude-only exception" extended to Grok hd2217): a trailing faint run after normal text is never typed text. A wholly styled row is kept here; the one-row case is judged by [isPlaceholderText]. Grok's ghost style is faint or its dim 128 grey only, so text typed in a 150/170 grey theme is never stripped (hd2217 review).
    // 2.2.17 (hd2217 review H2): this runs on the composer row inside the input box only, never on a
    // footer or any other row. The live capture shows Grok draws 128 grey in the footer chrome ("Grok
    // 4.7 (high)"), which is not a ghost and must not be read as one.
    // 2.2.13: a placeholder shows only in an empty one-row box, so in a box of several rows a wholly styled row (nothing normal
    // before it) is never stripped, whatever it says: the rows are counted before any hint is taken out.
    if (keep < text.length && multiRow && keep == 0) return text
    if (keep < text.length && !((agent?.lowercase() == "claude" || agent?.lowercase() == "grok") && keep > 0) && !isPlaceholderPhrase(agent, text.substring(keep))) return text
    return text.substring(0, keep).trimEnd()
}

internal fun composerDraftOf(screen: String, agent: String? = null): ComposerDraft? {
    // 2.2.19 (hd2219-pi-phantom-draft): pi, Oh My Pi and Copilot draw no prompt glyph; their boxes are read by shape
    // only, so a transcript row that starts with a glyph ("❯ git status" in a tool's output) is never their draft.
    if (AgentComposers.handles(agent)) return AgentComposers.line(screen, agent)
        ?.takeIf { it.isNotBlank() }?.let { ComposerDraft(it, bounded = true, menu = false) } ?: piPartDraft(screen, agent)
    // 2.2.33: a box in "!" mode is the box, empty or not: a queued message above it is not looked at instead.
    if (agent.equals("claude", true) && claudeBashModeComposer(screen)) return claudeBashModeDraft(screen)
    val rawRows = withoutClaudeAgentList(screen.lines().map { it.replace("\r", "") }).takeLast(48)
    val rows = rawRows.map { it.replace(ANSI_SEQ, "") }
    /** Where a box rule starts and how wide it is, or null for any other row. */
    fun span(i: Int): IntRange? = rows.getOrNull(i)?.let(DRAFT_BOX_RULE::matchEntire)?.let {
        val at = it.groupValues[1].length
        at until at + it.groupValues[2].length
    }
    /** [span] for the rule that opens a box, which may carry the session's title (Claude Code 2.1.329). */
    fun openSpan(i: Int): IntRange? = span(i) ?: rows.getOrNull(i)?.let(DRAFT_TITLED_RULE::matchEntire)?.let {
        val at = it.groupValues[1].length
        at until at + it.groupValues[2].length
    }
    fun sameSpan(a: IntRange, b: IntRange) = kotlin.math.abs(a.first - b.first) <= 2 && kotlin.math.abs(a.last - b.last) <= 3
    fun isEdge(i: Int) = span(i) != null || rows.getOrNull(i)?.let { DRAFT_TOP_EDGE.containsMatchIn(it) || DRAFT_BOTTOM_EDGE.containsMatchIn(it) } == true
    /** The rows under the box: a short footer, and no other prompt row or box. */
    fun footer(i: Int): List<String>? {
        val under = rows.drop(i + 1)
        if (under.count { it.isNotBlank() } > 5) return null
        if (under.any { INPUT_LEAD.containsMatchIn(it) && !DRAFT_MENU_ROW.matches(it) }) return null
        return under
    }
    fun menuIn(under: List<String>) = under.any { DRAFT_MENU_ROW.matches(it) }
    val candidates = rows.indices.filter { INPUT_LEAD.containsMatchIn(rows[it]) && !DRAFT_NOT_INPUT.containsMatchIn(rows[it]) }
    if (candidates.isEmpty()) return null

    fun build(first: Int, rest: List<Int>, bounded: Boolean, menu: Boolean): ComposerDraft? {
        val row = rows[first]
        val frame = DRAFT_FRAMED.matches(row)
        val content = if (frame) row.trimEnd().dropLast(1) else row
        val leadLen = INPUT_LEAD.find(content)?.range?.last?.plus(1) ?: return null
        val raw = rawRows[first]
        val rawTyped = content.substring(leadLen).trim()
        // The box's own indent before continuation rows: the width of what comes before the text
        // on the first row ("❯ ", or "│ ❯ " less the frame edge).
        val barAt = if (frame) content.indexOfFirst { it == '│' || it == '┃' || it == '|' } else -1
        val indent = leadLen - (barAt + 1)
        // Suggestion or command rows (a popup under the text) are not the draft, nor counted for Backspace.
        // 2.2.13: the box's rows are counted from what is drawn, before any placeholder or ghost text is taken out of them.
        // 2.2.13 (codex rereview4 BLOCK 1): a path or @ mention on a continuation line ("/tmp/project", "@README.md") also
        // matches DRAFT_MENU_ROW, so a menu-shaped row is dropped only with independent evidence of a menu: a
        // description column, a selector glyph, or a second menu-shaped row. Otherwise it is draft text and counts.
        val menuShaped = rest.count { DRAFT_MENU_ROW.matches(rows[it]) }
        fun menuEvident(i: Int): Boolean = DRAFT_MENU_ROW.matches(rows[i]) &&
            (menuShaped >= 2 || DRAFT_MENU_DESC.containsMatchIn(rows[i]) || DRAFT_MENU_SELECTOR.containsMatchIn(rows[i]))
        fun cellOf(i: Int): Triple<Int, String, Int> {
            var t = rows[i].trimEnd()
            var at = 0
            if (frame) {
                val edge = DRAFT_FRAME_EDGE.find(t)
                if (edge != null) { at = edge.range.last + 1; t = t.substring(at) }
                if (t.isNotEmpty() && t.last() in "│┃|") t = t.dropLast(1)
            }
            val pad = minOf(t.takeWhile { it == ' ' || it == ' ' }.length, indent)
            return Triple(i, t.drop(pad).trimEnd(), at + pad)
        }
        val cells = rest.filterNot { menuEvident(it) }.map { cellOf(it) }
        // 2.2.13 (codex rereview5 BLOCK 1): any box with more than one content row is a draft, full stop. A row taken out as
        // menu text still counts as a row, so two continuation lines that look like a menu ("@README.md" then "/tmp/project",
        // or a mention followed by two spaces and prose) cannot leave a wholly faint first row as the one-row exception. The
        // single-faint-row exception applies only to exactly one row with nothing else in the box.
        val multiRow = rest.any { cellOf(it).second.isNotBlank() }
        val more = cells.map { (i, t, from) -> withoutGhost(rawRows[i], t, from, agent, multiRow) }.dropLastWhile { it.isBlank() }
        if (!multiRow && more.all { it.isBlank() }) {
            // A placeholder shows only in an empty box, so it is judged on a one-row draft only.
            if (rawTyped.isEmpty()) return null
            if (raw.contains('\u001B')) { if (isPlaceholderText(raw, rawTyped, agent)) return null }
            else if (plainHint(agent, rawTyped, row, rows.getOrNull(first - 1))) return null
        }
        val typed = withoutGhost(raw, rawTyped, leadLen, agent, multiRow)
        val text = (listOf(typed) + more).joinToString("\n").trim('\n')
        if (text.isBlank()) return null
        return ComposerDraft(text, bounded, menu)
    }

    // Between box rules: the prompt row right under one, closed by the last rule of the same span
    // that has only a footer under it. A typed line of dashes as wide as the box looks just like
    // that edge, so with more than one such rule the end can't be told: shown, not acted on.
    for (c in candidates.asReversed()) {
        val open = openSpan(c - 1) ?: continue
        val closes = (c + 1 until minOf(rows.size, c + 1 + MAX_DRAFT_ROWS)).filter { i -> span(i)?.let { sameSpan(it, open) } == true }
        // 2.2.8: Agy draws its running tasks ("  ● [08:05:16] ! sleep 120 running") between two rules
        // under its box: the box ends at the first rule then, not the last (captured live, 1.5.17).
        // 2.2.17 (hd2217-agy-tasks-draft): the list ends with a "  ↓ 1 more" overflow row, which is
        // chrome too; without it the box was read to the last rule and the tasks became a draft.
        val agyTasks = agent?.lowercase() == "agy" && closes.size >= 2 && footer(closes.last()) != null &&
            (closes.first() + 1 until closes.last()).all { rows[it].isBlank() || span(it) != null || AGY_TASK_ROW.containsMatchIn(rows[it]) || AGY_TASK_MORE.containsMatchIn(rows[it]) }
        val close = (if (agyTasks) closes.first() else closes.lastOrNull { footer(it) != null }) ?: continue
        val under = if (agyTasks) rows.drop(close + 1) else footer(close) ?: continue
        val rest = (c + 1 until close).toList()
        // 2.2.15 (the user: Vibe drafts did not go out): a row of the draft that is only a path ("/srv/notes.md.", a
        // long relayed message's own line) is text; a list inside the box shows a description or a selector.
        return build(c, rest, bounded = closes.first() == close, menu = menuIn(under) || rest.any { draftMenuEvident(rows[it]) })
    }
    // Inside a frame: framed rows down to its bottom edge.
    for (c in candidates.asReversed()) {
        if (!DRAFT_FRAMED.matches(rows[c])) continue
        var end = c + 1
        while (end < rows.size && end - c <= MAX_DRAFT_ROWS && DRAFT_FRAMED.matches(rows[end]) && span(end) == null) end++
        val closed = end < rows.size && (DRAFT_BOTTOM_EDGE.containsMatchIn(rows[end]) || span(end) != null)
        val opened = c > 0 && (span(c - 1) != null || DRAFT_TOP_EDGE.containsMatchIn(rows[c - 1]))
        val under = footer(end) ?: continue
        // More of a frame, or another edge, under the one it stopped at: that was an inner rule
        // (a divider, or typed dashes), and the end can't be told.
        val more = rows.drop(end + 1).any { DRAFT_FRAMED.matches(it) || DRAFT_BOTTOM_EDGE.containsMatchIn(it) || DRAFT_BOX_RULE.matches(it) }
        val rest = (c + 1 until end).toList()
        return build(c, rest, bounded = closed && opened && !more, menu = menuIn(under) || rest.any { draftMenuEvident(rows[it]) })
    }
    // Junie indents its single input row above a blank line and the model footer.
    if (agent.equals("junie", true)) {
        val c = candidates.last()
        val tail = rows.drop(c + 1).filter { it.isNotBlank() }
        if (rows[c].startsWith("      >   ") && rows.getOrNull(c - 1)?.isBlank() == true &&
            rows.getOrNull(c + 1)?.isBlank() == true && tail.singleOrNull()?.trimStart()?.startsWith("~ junie ") == true)
            return build(c, emptyList(), bounded = true, menu = false)
    }
    // No box: the lowest prompt row, its glyph at column 0, with only a short footer under it.
    // A "  > quoted" row of the draft is not a prompt row.
    val c = candidates.lastOrNull { DRAFT_LEAD_AT_ZERO.containsMatchIn(rows[it]) } ?: return null
    // Text right above it may be the start of what it belongs to (a quote in the output).
    val clearAbove = c == 0 || rows[c - 1].isBlank() || isEdge(c - 1)
    val below = rows.drop(c + 1)
    if (below.count { it.isNotBlank() } > 3 + MAX_DRAFT_ROWS) return null
    if (agent?.lowercase() == "codex") {
        // Codex: the draft's rows are indented under it, then a blank row, then its footer block.
        // A viewport may end with blank padding. Find the native "← for agents" footer in the rows
        // under the box, so trailing padding cannot pull the footer into the draft.
        val footerAt = below.indexOfFirst { row ->
            row.replace(ANSI_SEQ, "").trim().startsWith("← for agents")
        }
        val content = below.dropLastWhile { it.isBlank() }
        val footerRow = rawRows.getOrNull(c + content.size)?.trim()
        val nativeFooter = footerRow?.let {
            // Codex draws the footer's "tab" in bold. A plain "tab to queue message" row is
            // draft text (the withoutFooter fixture), not the native footer.
            it.contains("\u001B[1mtab\u001B[0m") ||
                it.replace(ANSI_SEQ, "").trim().startsWith("← for agents")
        } == true
        val lastBlank = when {
            footerAt >= 0 -> below.take(footerAt).indexOfLast { it.isBlank() }
            nativeFooter -> content.indexOfLast { it.isBlank() }
            else -> below.indexOfLast { it.isBlank() }
        }
        val tail = if (footerAt >= 0) below.drop(footerAt) else below.drop(lastBlank + 1)
        if (lastBlank in 0..MAX_DRAFT_ROWS && tail.count { it.isNotBlank() } <= 3 &&
            below.take(lastBlank).all { it.isBlank() || it.startsWith("  ") }) {
            val rest = (c + 1 until c + 1 + lastBlank).toList()
            // A popup list under the text (slash commands, files) is not the draft.
            val menu = menuIn(tail) || rest.any { DRAFT_MENU_ROW.matches(rows[it]) }
            return build(c, rest, bounded = clearAbove, menu = menu)
        }
    }
    if (below.count { it.isNotBlank() } > 3) return null
    // Rows right under it may be more of the draft or the footer: shown, but not acted on.
    val next = below.firstOrNull()
    val single = next == null || next.isBlank() || isEdge(c + 1)
    return build(c, emptyList(), bounded = single && clearAbove, menu = menuIn(below))
}

/**
 * Where Claude Code's or Hermes's input box starts on [screen] (2.1.2, 2.1.1 acceptance finding 5):
 * the index in `screen.lines()` of the rule that opens the box, found the way [composerDraftOf]
 * finds a boxed draft (a prompt row right under an opening rule, closed by a rule of the same span
 * with only a short footer under it, Claude's helper list set aside), whether the box is empty,
 * shows a placeholder or holds a draft. Null for other agents or when no such box shows. The chat
 * built from the screen ends its prose there, so the box's text is never taken for a sent message.
 */
internal fun composerBoxStart(screen: String, agent: String?): Int? {
    if (agent?.lowercase() !in setOf("claude", "hermes")) return null
    val all = withoutClaudeAgentList(screen.lines().map { it.replace("\r", "") })
    val offset = maxOf(0, all.size - 48)
    val rows = all.takeLast(48).map { it.replace(ANSI_SEQ, "") }
    fun span(i: Int): IntRange? = rows.getOrNull(i)?.let(DRAFT_BOX_RULE::matchEntire)?.let {
        val at = it.groupValues[1].length
        at until at + it.groupValues[2].length
    }
    fun openSpan(i: Int): IntRange? = span(i) ?: rows.getOrNull(i)?.let(DRAFT_TITLED_RULE::matchEntire)?.let {
        val at = it.groupValues[1].length
        at until at + it.groupValues[2].length
    }
    fun sameSpan(a: IntRange, b: IntRange) = kotlin.math.abs(a.first - b.first) <= 2 && kotlin.math.abs(a.last - b.last) <= 3
    fun footer(i: Int): Boolean {
        val under = rows.drop(i + 1)
        return under.count { it.isNotBlank() } <= 5 && under.none { INPUT_LEAD.containsMatchIn(it) && !DRAFT_MENU_ROW.matches(it) }
    }
    val candidates = rows.indices.filter { INPUT_LEAD.containsMatchIn(rows[it]) && !DRAFT_NOT_INPUT.containsMatchIn(rows[it]) }
    for (c in candidates.asReversed()) {
        val open = openSpan(c - 1) ?: continue
        val closes = (c + 1 until minOf(rows.size, c + 1 + MAX_DRAFT_ROWS)).filter { i -> span(i)?.let { sameSpan(it, open) } == true }
        if (closes.none { footer(it) }) continue
        return offset + c - 1
    }
    return null
}

/** One character of a styled row and how it is drawn (1.4.6). */
internal data class Styled(val ch: Char, val faint: Boolean, val italic: Boolean, val grey: Boolean, val background: List<Int>, val colored: Boolean = false, val reverse: Boolean = false, val rgb: Int = -1, val idx: Int = -1, val bold: Boolean = false)

/** A colour that reads as grey: the three channels within 28 of each other, of middle brightness. */
private fun greyRgb(r: Int, g: Int, b: Int): Boolean =
    maxOf(r, g, b) - minOf(r, g, b) <= 28 && (r + g + b) / 3 in 90..180

/** The 256-colour palette entry [n] as grey or not (8 is bright black; 16 to 231 the colour cube; 232 to 255 the greys). */
private fun grey256(n: Int): Boolean = when (n) {
    8 -> true
    in 16..231 -> { val lv = intArrayOf(0, 95, 135, 175, 215, 255); val c = n - 16; greyRgb(lv[c / 36], lv[c / 6 % 6], lv[c % 6]) }
    in 232..255 -> (8 + 10 * (n - 232)) in 90..180
    else -> false
}

/** The characters of a row with the SGR state each is drawn in; other escape sequences are dropped. */
internal fun styledChars(row: String): List<Styled> {
    val out = ArrayList<Styled>(row.length)
    var faint = false; var italic = false; var grey = false
    // Bold (SGR 1), which Muse draws a real paste label in (2.2.20).
    var bold = false
    // A foreground colour other than the terminal's default is set (2.1.1).
    var colored = false
    // Reverse video (SGR 7): how Kiro draws its cursor block (2.1.2).
    var reverse = false
    // The exact 24-bit foreground (r shl 16 or g shl 8 or b), -1 when it is not one (2.2.13).
    var rgb = -1
    // The 256-colour palette index of the foreground (38;5;n), -1 when it is not one (2.2.13).
    var idx = -1
    var background = emptyList<Int>()
    var i = 0
    while (i < row.length) {
        val m = if (row[i] == '\u001B') ANSI_SEQ.find(row, i)?.takeIf { it.range.first == i } else null
        if (m != null) {
            val seq = m.value
            if (seq.startsWith("\u001B[") && seq.endsWith("m")) {
                val ps = seq.substring(2, seq.length - 1).split(';').map { it.toIntOrNull() ?: 0 }
                var k = 0
                while (k < ps.size) {
                    when (val c = ps[k]) {
                        0 -> { bold = false; faint = false; italic = false; grey = false; colored = false; reverse = false; rgb = -1; idx = -1; background = emptyList() }
                        1 -> bold = true
                        2 -> faint = true
                        22 -> { faint = false; bold = false }
                        3 -> italic = true
                        23 -> italic = false
                        7 -> reverse = true
                        27 -> reverse = false
                        39 -> { grey = false; colored = false; rgb = -1; idx = -1 }
                        in 30..37 -> { grey = false; colored = true; rgb = -1; idx = -1 }
                        90 -> { grey = true; colored = true; rgb = -1; idx = 8 }
                        in 91..97 -> { grey = false; colored = true; rgb = -1; idx = -1 }
                        38 -> {
                            if (ps.getOrNull(k + 1) == 2 && k + 4 < ps.size) { grey = greyRgb(ps[k + 2], ps[k + 3], ps[k + 4]); colored = true; rgb = (ps[k + 2] shl 16) or (ps[k + 3] shl 8) or ps[k + 4]; idx = -1; k += 4 }
                            else if (ps.getOrNull(k + 1) == 5 && k + 2 < ps.size) { grey = grey256(ps[k + 2]); colored = true; rgb = -1; idx = ps[k + 2]; k += 2 }
                        }
                        in 40..47, in 100..107 -> background = listOf(c)
                        49 -> background = emptyList()
                        48 -> {
                            val n = if (ps.getOrNull(k + 1) == 2) 4 else if (ps.getOrNull(k + 1) == 5) 2 else 0
                            if (n > 0 && k + n < ps.size) { background = ps.subList(k, k + n + 1); k += n }
                        }
                        else -> {}
                    }
                    k++
                }
            }
            i = m.range.last + 1
            continue
        }
        out += Styled(row[i], faint, italic, grey, background, colored, reverse, rgb, idx, bold)
        i++
    }
    return out
}

/**
 * 2.2.20 (live check on a throwaway Muse 1.5.0 tab): a real Muse paste label is drawn bold in grey 138,144,152; the
 * same words typed as text are drawn in the ordinary 204,211,219, not bold. True only for a label-only Muse draft whose
 * every label, in the composer's own rows (between the last two box rules, never the transcript above), is drawn exactly
 * in that plain style, read through [styledChars] so combined codes and escape order do not matter. Any other style, a
 * screen without styles or a box the rows of which can't be told is unknown: false, and the card keeps its cautious words.
 */
internal fun museLiteralLabel(screen: String, agent: String?, draft: ComposerDraft): Boolean {
    if (!agent.equals("muse", true) || !isPasteLabelOnly(draft.text) || '\u001B' !in screen) return false
    val raw = screen.lines().map { it.replace("\r", "") }.takeLast(48)
    val rules = raw.indices.filter { DRAFT_BOX_RULE.matches(raw[it].replace(ANSI_SEQ, "")) }
    if (rules.size < 2) return false
    // The box's own prompt row is right under its opening rule; a region without it is not read as the composer.
    if (!INPUT_LEAD.containsMatchIn(raw[rules[rules.size - 2] + 1].replace(ANSI_SEQ, ""))) return false
    val labels = Regex(PASTE_LABEL_BODY)
    var found = 0
    for (row in raw.subList(rules[rules.size - 2] + 1, rules.last())) {
        val chars = styledChars(row).filterNot { it.ch.isWhitespace() }
        for (m in labels.findAll(chars.joinToString("") { it.ch.toString() })) {
            found++
            val plain = m.range.all { k -> chars[k].let { c -> c.rgb == (204 shl 16 or (211 shl 8) or 219) && !c.bold && !c.faint && !c.italic && !c.reverse } }
            if (!plain) return false
        }
    }
    // A label wrapped over two rows is found by neither row, so it is counted in the draft and not here: unknown.
    return found > 0 && found == labels.findAll(draft.text.filterNot(Char::isWhitespace)).count()
}

/**
 * 2.2.13: [c] is drawn in [agent]'s own placeholder style, as observed in the 2026-11-30 captures: faint (SGR 2: Claude
 * Code, Codex), Hermes's italic, Muse's exactly 103,108,116 and Kiro's exactly 158,158,158. No other grey is a
 * placeholder, because a theme may draw typed text in one (a draft in 150 or 170 grey is a draft).
 */
internal fun placeholderStyled(agent: String?, c: Styled): Boolean = c.faint || when (agent?.lowercase()?.let(::canonicalAgent)) {
    // Hermes draws its example prompts in gold (palette 136), italic in most skins.
    "hermes" -> c.italic || c.idx == 136
    "muse" -> c.rgb == (103 shl 16 or (108 shl 8) or 116)
    "kiro" -> c.rgb == (158 shl 16 or (158 shl 8) or 158)
    // Freehand 0.1.5 draws its placeholder in xterm-256 grey 247 (not faint).
    "freehand" -> c.idx == 247
    "agy" -> c.idx == 8
    "grok" -> c.rgb == (128 shl 16 or (128 shl 8) or 128)
    else -> false
}

/**
 * True when [typed], the text of the composer row [raw] (as read with its styles), is drawn the
 * way agents draw a placeholder (1.4.6, the user: "ask codex to do anything" is "the greyed out text in
 * the input pane that just appears for you to type over"): every visible character of it faint
 * (Claude Code and Codex draw theirs with SGR 2) or in a grey colour (Kiro's 158,158,158), or, for
 * Hermes, italic (its gold italic examples). Text with any character in normal type is typed,
 * so typing followed by a dim suggestion (Claude's ghost text) still holds. A row read without
 * styles is never a placeholder by this test. 2.2.13: an agent's known phrase counts only in that agent's own placeholder style (the
 * generic coloured fallback of 2.1.1 is gone: the ordinary foreground colour is not placeholder evidence), or after Kiro's cursor block.
 */
fun isPlaceholderText(raw: String, typed: String, agent: String?): Boolean {
    if (!raw.contains('\u001B') || typed.isEmpty()) return false
    val chars = styledChars(raw)
    val plain = chars.joinToString("") { it.ch.toString() }
    // The styled reading must give the same text as the plain one, or nothing is assumed.
    if (plain != raw.replace(ANSI_SEQ, "")) return false
    val leadEnd = INPUT_LEAD.find(plain)?.range?.last?.plus(1) ?: return false
    val start = plain.indexOf(typed, leadEnd)
    if (start < 0) return false
    val seen = chars.subList(start, start + typed.length).filter { !it.ch.isWhitespace() }
    if (seen.isEmpty()) return false
    if (seen.all { placeholderStyled(agent, it) } && isPlaceholderPhrase(agent, typed)) return true
    // 2.2.13 (the user, 2026-11-30, "Claude-only exception"): Claude Code draws its own free-text prompt suggestion faint
    // (SGR 2), alone on the row of an otherwise empty box; typed text is normal colour and replaces it. So for Claude only,
    // a row drawn wholly faint is empty. Any normal-colour character on the row, faint text after normal text, or a
    // multi-row box (judged by the caller, one row only) is a draft; every other agent keeps the phrase rule above.
    if (agent?.lowercase() == "claude" && seen.all { it.faint }) return true
    if (agent?.lowercase() == "grok" && seen.all { placeholderStyled(agent, it) }) return true
    // 2.2.13: an ordinary foreground colour is not placeholder evidence. Past the harness's own style, only the cursor block
    // in front of the known hint (Kiro) proves the row empty.
    return cursorBeforeHint(chars, leadEnd, start, typed, agent)
}

/**
 * 2.1.2 (the user, 2026-11-21: "Kiro just has the 'ask a question or describe a task' question in its
 * box"): Kiro can draw its hint in the default colour, after the cursor block (one reverse-video
 * space right after the marker). Typed text puts the cursor after the text, so the row is empty
 * only when the first cell after the marker is that cursor cell and the rest is exactly the
 * agent's known hint ([isComposerHint]). The same words with the cursor after them, or any other
 * text behind the cursor, are typing.
 */
private fun cursorBeforeHint(chars: List<Styled>, leadEnd: Int, start: Int, typed: String, agent: String?): Boolean {
    if (!isComposerHint(agent, typed)) return false
    // The marker's own run of spaces, which INPUT_LEAD took in: the cursor cell must be the first
    // reverse cell in it and the cell right before the hint; no other cell before it is reverse.
    val lead = chars.subList(0, leadEnd)
    val marker = lead.indexOfLast { it.ch in ">❯›»" }
    if (marker < 0 || start != leadEnd || start - 1 <= marker) return false
    val cursor = chars[start - 1]
    if (!cursor.reverse || cursor.ch != ' ') return false
    if (chars.subList(marker + 1, start - 1).any { it.reverse || !it.ch.isWhitespace() }) return false
    // Nothing after the hint is drawn as the cursor (that would be the cursor after typed words).
    return chars.subList(start, chars.size).none { it.reverse }
}

/** A choice that grants standing permission ("always allow", "don't ask again"); the card adds a caution (1.4.0). */
// 1.4.9 (the card audit): "in the future", "permanent allowlist", "allow rule ... future", "for the rest of",
// "approve all tools", "disable the sandbox", "for this repo" grant standing permission too.
private val ALWAYS_LABEL = Regex("""\balways\b|don'?t ask again|\btrust\b|remainder of this session|always-approve|for (this )?session\b|for this conversation|don'?t ask me again|(never|don'?t) show again|in the future|permanent|allowlist|allow rule|for the rest of|approve all|disable the sandbox|future similar|during this session|(from|for|in) this (project|repo)|auto-accept""", RegexOption.IGNORE_CASE)
// 1.4.1 (from a code review): a refusal ("No, don't trust this", "Never allow") grants nothing.
private val REFUSAL_LABEL = Regex("""^\W*(no|deny|reject|cancel|never|quit|don'?t (trust|allow))\b|\b(don'?t|do not|not|never) (trust|always)\b|\bdeny rule\b|^\W*block\b""", RegexOption.IGNORE_CASE)
// A curly apostrophe ("don’t ask again", Claude's MCP and skill rows) reads as a straight one (1.4.9).
/** 2.2.15: a row that refuses or cancels ("No", "Deny", "Reject", "Don't trust"): a card with one is a permission dialog. */
internal fun isRefusalLabel(label: String): Boolean = REFUSAL_LABEL.containsMatchIn(label.replace('\u2019', '\''))

fun grantsStandingPermission(label: String): Boolean = label.replace('\u2019', '\'').let { (ALWAYS_LABEL.containsMatchIn(it) || it.equals("Allow All", ignoreCase = true)) &&
        !REFUSAL_LABEL.containsMatchIn(it) }

/** A choice that means "I'll type my own answer" ("Type something.", "Other", "Something else"), 1.4.0. */
/** 2.2.8: Oh My Pi's tool approval footer, and the card's typed answer that denies the tool and steers. */
// 2.3.1: a narrow pane cuts the row with "…", also before "⎋ deny".
internal const val OMP_APPROVAL_FOOTER_PATTERN = """↑/↓ choose · ⏎ select\b.*(?:⎋ deny|…\s*│?\s*$)"""
internal val OMP_APPROVAL_FOOTER = Regex(OMP_APPROVAL_FOOTER_PATTERN)
private val OMP_APPROVAL_INNER = ThreadLocal<Boolean>()
const val OMP_STEER = "omp:steer"
const val OMP_STEER_LABEL = "Type to deny and steer"

private val OTHER_LABEL = Regex("""^(type to deny and steer|type a new \S.*|skip \(send a reply instead\)|type something(?:\.| else)?|write-in\.\.\.|other\b.*|something else.*|none of the above\b.*|chat about this|type your own.*|type your answer(?:\.\.\.|…)|enter (a |your )?custom.*|or reject with a reason|or type your own answer…)$""", RegexOption.IGNORE_CASE)
// A checkbox before it ("[ ] Type something.", 1.4.9 from Grok's review) is not part of the words.
fun isTypedAnswerChoice(label: String): Boolean = OTHER_LABEL.matches(label.trim().replace(Regex("""^(\[[ xX✓✔]\]|[☐☑☒◻◼□■])\s+"""), ""))

/**
 * 2.1.4, the user: "some question cards show type something and also chat about this as separate
 * options they seem redundant ... I'd like to merge them anytime that they would appear". Claude's
 * AskUserQuestion ends with "Type something." (a free-text answer) and "Chat about this" (leave
 * the question and talk instead); Oh My Pi's ask dialog ends with "Other (type your own)" and
 * "Chat about this". When both are offered, the card and the alert show one option,
 * [TYPED_ANSWER_LABEL], that answers through the typed row (move the highlight to that row, from
 * the live screen, then type and Enter). The "Chat about this" row is never sent from it; it stays
 * reachable through Terminal and the card's keys. [Prompt.choices] keep both rows, so keys, alert
 * identity and option checks are unchanged. With only one of the two, nothing changes.
 */
const val TYPED_ANSWER_LABEL = "Type an answer or chat about this"
private val CHAT_INSTEAD_LABEL = Regex("""^chat about this\.?$""", RegexOption.IGNORE_CASE)
private val CHOICE_BOX = Regex("""^(\[[ xX✓✔]\]|[☐☑☒◻◼□■])\s+""")

/**
 * The typed-answer row and the "Chat about this" row, when [choices] offer exactly one of each (2.1.4).
 * 2.2.15 (PR #31 re-review 3): only where the dialog draws that native pair. Copilot's ask_user has no
 * "Chat about this" row of its own ([copilotAsk]): a row with that label there is one the model wrote, an
 * ordinary option that is shown and tapped, never merged into Copilot's Other.
 */
fun typedChatPair(choices: List<Choice>, copilotAsk: Boolean = false): Pair<Choice, Choice>? {
    if (copilotAsk) return null
    val chat = choices.filter { CHAT_INSTEAD_LABEL.matches(it.label.trim().replace(CHOICE_BOX, "")) }.singleOrNull() ?: return null
    val typed = choices.filter { it != chat && isTypedAnswerChoice(it.label) }.singleOrNull() ?: return null
    return typed to chat
}

/** The rows a card or alert shows (2.1.4): [rows] without "Chat about this" when it pairs with a typed row. */
fun shownChoices(rows: List<Choice>, copilotAsk: Boolean = false): List<Choice> = typedChatPair(rows, copilotAsk)?.let { (_, chat) -> rows.filter { it != chat } } ?: rows

/** What [c] is called on a card or alert (2.1.4): the merged typed row is [TYPED_ANSWER_LABEL], a checkbox kept. */
fun shownChoiceLabel(rows: List<Choice>, c: Choice, copilotAsk: Boolean = false): String {
    if (typedChatPair(rows, copilotAsk)?.first != c) return c.label
    val box = CHOICE_BOX.find(c.label.trim())?.value.orEmpty()
    return box + TYPED_ANSWER_LABEL
}

/** A checkbox row ("[ ] Tests", "[x] Docs", "☐ Lint", "◼ Build"), 1.4.0. */
private val CHECKBOX = Regex("""^(\[[ xX✓✔]\]|[☐☑☒◻◼□■])\s+""")
fun isCheckbox(label: String): Boolean = CHECKBOX.containsMatchIn(label.trim())

internal const val CLAUDE_CHECKBOX_ACTION = "claude:checkbox-action"
private val CLAUDE_CHECKBOX_BUTTON = Regex("""^\s*([❯›])?\s+(Next|Submit)\s*$""")

/** An option whose own label says Esc answers it: "No, and tell Codex what to do differently (esc)". */
private val ESC_LABEL = Regex("""\((?:esc)\b[^)]*\)""", RegexOption.IGNORE_CASE)
private val REJECT_LABEL = Regex("""^(deny|reject|no)\b""", RegexOption.IGNORE_CASE)
/** A sentence that asks: starts with a word, three words or more, ends in "?", and no code signs in it (1.4.2). */
private val ASKING_SENTENCE = Regex("""^[\p{L}"'(][^{}=;<>`]*\s\S+\s[^{}=;<>`]*\?$""")
/** A line of code that ends in "?": a declaration keyword, or a nullable type ("name: String?"). */
private val CODE_LINE = Regex("""^(val|var|let|const|def|fun|function|func|fn|return|import|public|private|class|type)\b|:\s*[A-Z]\w*(<[^>]*>)?\?$""")
/** The line under Muse Code's approval options (1.4.7). */
private val MUSE_CARD_FOOTER = Regex("""^\s*Change approval defaults in /permissions\s*$""", RegexOption.IGNORE_CASE)
/** What Muse prints under a command it asks about: "Stage 1/2", "Current argv: [...]" (1.4.8). */
private val CMD_TRAILER = Regex("""^(Stage\s+\d+\s*/\s*\d+|Current argv:)""")
/** A working agent's own status line (Grok's "… 14m29s ⇣84.1k [↓][stop]"); not a card footer's "esc to interrupt" (1.4.9). */
private val WORKING_LINE = Regex("""\[stop]|⇣\s*[\d.]+k?""")
/** An agent's input row ("│ ❯ ", "› ", "> "), not a numbered option row (1.4.9). */
private val INPUT_ROW_UNDER = Regex("""^[\s\u00A0│┃|]*[>❯›»](?![\s\u00A0]*\d{1,2}[.)\s])""")
/**
 * Buttons on one row, with a "⇆ select" or "←→ select" hint on that row or the next (1.4.9): OpenCode's
 * permission prompt ("Allow once   Always allow   Reject") and Vibe's folder trust ("Yes   No"). The
 * first button has the focus when the prompt opens (the focus is drawn only in colour), and left and
 * right move it; Esc answers a refusal.
 */
fun detectButtonRow(text: String, numberedOk: Boolean = false): Prompt? {
    val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(14)
    // 2.2.15: Vibe 3.2.1 says "←→ navigate  Enter select" and prints the settings path under it.
    val hint = Regex("""(⇆|←→)\s*(select|navigate)""")
    fun buttons(l: String): List<String> = l.trim().trim { it in "│┃|" }.substringBefore("⇆").substringBefore("←→")
        .trim().split(Regex("""\s{3,}""")).map { it.trim() }.filter { it.isNotEmpty() }
    // Vibe 3.2.1 numbers its buttons ("1. Trust folder    2. Don't trust"); at a small size its hint is scrolled off.
    val numberedButton = Regex("""^(\d)\.\s+(\S.*)$""")
    fun numbered(b: List<String>) = b.size >= 2 && b.withIndex().all { (i, x) -> numberedButton.find(x)?.groupValues?.get(1) == "${i + 1}" }
    var at = lines.indexOfLast { hint.containsMatchIn(it) }
    if (at < 0 || at < lines.size - 7) {
        // Final review of 2.2.15 (agy finding 5): the hint-less numbered row is Vibe's dialog only ([numberedOk]);
        // two numbered columns in any other agent's output are not buttons.
        if (!numberedOk) return null
        at = lines.indexOfLast { numbered(buttons(it)) }
        if (at < 0 || at < lines.size - 4) return null
    } else if (at < lines.size - 4 && lines.drop(at + 1).none { it.contains("Setting will be saved", true) }) return null
    val here = buttons(lines[at])
    // The buttons are on the hint's row or just above it; Vibe 3.2.1 draws an empty box row between them.
    val (row, raw) = if (here.size >= 2) at to here else {
        val r = (at - 1 downTo maxOf(0, at - 2)).firstOrNull { buttons(lines[it]).size >= 2 } ?: (at - 1)
        r to (if (r >= 0) buttons(lines[r]) else emptyList())
    }
    val labels = if (numbered(raw)) raw.map { numberedButton.find(it)!!.groupValues[2].trim() } else raw
    if (labels.size !in 2..5 || labels.any { it.length > 40 || !it.first().isLetter() }) return null
    // Not when the agent went on under it (from Grok's review): an old prompt in the scrollback. Vibe 3.2.1's
    // "Setting will be saved in:" and its path under the hint are part of the dialog.
    if (agentWentOn(lines.drop(at + 1).filterNot {
            it.contains("Setting will be saved in", true) || it.trim().trim { c -> c in "│┃| " }.endsWith("trusted_folders.toml")
        })) return null
    val clean = { l: String -> l.trim().trim { it in "│┃|△ " }.trim() }
    val above = (row - 1 downTo maxOf(0, row - 10)).map { clean(lines[it]) }.filter { it.any(Char::isLetterOrDigit) }.reversed()
    val question = above.lastOrNull { it.endsWith("?") } ?: above.firstOrNull { it.contains("required", true) || it.endsWith("?") } ?: above.firstOrNull() ?: "Choose"
    val parts = questionParts(above.map { QLine(it) })
    // 2.2.15 (live Vibe 3.2.1 trust dialog, captures/hd2215-cards/vibe/trust-after-esc): Esc answers the refusal only
    // where the dialog names Esc; Vibe's trust dialog ignores it, so its refusal goes as arrows and Enter.
    val namesEsc = lines.drop(maxOf(0, row - 10)).any { Regex("""(?i)\besc\b|⎋""").containsMatchIn(it) }
    return Prompt(question, labels.mapIndexed { i, l -> Choice(l, (i + 1).toString(), false) }, "1", escRejects = namesEsc,
        parts = parts.takeIf { above.isNotEmpty() }, horizontal = true)
}

/**
 * Options answered by a letter (1.4.9): Grok's folder trust ("y  Yes, proceed" / "n  No, quit") and its plan
 * review footer ("a:approve  │  s:request changes  │  c:comment  │  …  │  q:quit plan").
 */
fun detectLetterMenu(text: String, blocked: Boolean): Prompt? {
    val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(14)
    if (lines.isEmpty()) return null
    val foot = lines.last()
    // The plan review's own whole footer row (GROK_PLAN_FOOTER_ROW, the running filter's own rule):
    // never prose that mentions its keys, and never a partial footer (Codex's per-commit review of 573e426).
    if (GROK_PLAN_FOOTER_ROW.matches(foot)) {
        val pairs = Regex("""\b([a-z]):([a-z][a-z ]*[a-z])""").findAll(foot).map { it.groupValues[1] to it.groupValues[2] }
            .filter { (k, _) -> k in setOf("a", "s", "c", "q") }.toList()
        if (pairs.size < 2) return null
        // The plan review's key line is the last line of the screen; nothing of the agent's own comes after it.
        val heading = lines.firstOrNull { it.trimStart().startsWith("#") }?.trim()?.trimStart('#')?.trim()
        return Prompt(heading?.let { "Approve the plan: $it?" } ?: "Approve the plan?",
            pairs.map { (k, l) -> Choice(l.replaceFirstChar { it.uppercase() }, k, false) }, letterKeys = true)
    }
    val row = Regex("""^\s*([a-z])\s{2,}(\S.{0,80})$""")
    val rows = lines.withIndex().filter { row.matches(it.value) }
    if (rows.size !in 2..6) return null
    // One run, near the bottom, with the letters named in the hint under it ("Enter or y to trust · n or Esc to quit").
    if (rows.zipWithNext().any { (a, b) -> b.index != a.index + 1 } || !letterMenuTail(lines.drop(rows.last().index + 1))) return null
    val letters = rows.map { row.find(it.value)!!.groupValues[1] }
    val hint = lines.drop(rows.last().index + 1).joinToString(" ")
    if (!blocked && letters.none { Regex("""\b$it\b""").containsMatchIn(hint) }) return null
    val question = lines.take(rows.first().index).lastOrNull { it.trim().endsWith("?") }?.trim() ?: "Choose"
    return Prompt(question, rows.map { r -> row.find(r.value)!!.let { m -> Choice(m.groupValues[2].trim(), m.groupValues[1], false) } }, letterKeys = true)
}

/**
 * Whether the agent went on after a card (1.4.9): its activity line, its working line or its input row
 * among [below], the lines under the card's options and hint.
 */
internal fun agentWentOn(below: List<String>): Boolean = below.any { l ->
    val c = l.trim().trim { it in "│┃|╭╰╮╯─ " }.trim()
    (c.any(Char::isLetterOrDigit) && (ACTIVITY.containsMatchIn(c) || WORKING_LINE.containsMatchIn(c))) ||
        (INPUT_ROW_UNDER.containsMatchIn(l) && !TYPED_ANSWER_HINT.containsMatchIn(c))
}

/** A key hint line ("ctrl+g to edit", "esc to cancel", "enter to submit"), 1.4.9. */
private val KEY_HINT_LINE = Regex("""^(ctrl|shift|alt|cmd|esc|enter|tab|space|↑|↓|←|→)\b|\b(to|·)\s*(cancel|select|navigate|submit|confirm|edit)\b""", RegexOption.IGNORE_CASE)
/** A whole keyboard hint, not a sentence that happens to mention an action. */
private const val CARD_HINT = """(?:(?:(?:ctrl|shift|alt|cmd)[+-][a-z0-9]+|esc|enter|tab(?:/arrow keys)?|space|arrow keys|[↑↓←→/]+)\s+(?:to\s+)?(?:cancel|reject|select|navigate|submit|confirm|toggle|edit(?: in editor)?|switch))"""
private val STANDALONE_CARD_HINT = Regex(
    """^$CARD_HINT(?:\s*[·|]\s*$CARD_HINT)*$""",
    RegexOption.IGNORE_CASE,
)
private const val CLAUDE_CARD_HINT = """(?:$CARD_HINT|ctrl\+g to edit in [a-z0-9_][a-z0-9_.+-]*)"""
private val CLAUDE_STANDALONE_CARD_HINT = Regex(
    """^$CLAUDE_CARD_HINT(?:\s*[·|]\s*$CLAUDE_CARD_HINT)*$""",
    RegexOption.IGNORE_CASE,
)
private val TYPED_ANSWER_HINT = Regex("""type your|other""", RegexOption.IGNORE_CASE)
/** At most this many lines with text under a live card's last option (1.4.9). */
private const val MAX_UNDER_CARD = 8
/** Codex's approval footer (1.4.2). */
private val CODEX_FOOTER = Regex("""Press enter to confirm or esc to cancel""", RegexOption.IGNORE_CASE)
/** An option's own one-letter key at the end of its label, "(y)" (1.4.2). */
private val SHORTCUT_LABEL = Regex("""\(([a-z])\)\s*$""")

/** The keys that pick [choice]: arrows from the highlighted option, then Enter; null to type it. */
fun menuKeys(prompt: Prompt, choice: Choice): List<String>? {
    if (prompt.terminalReview || prompt.historyReviewOnly || prompt.compactAsk != null) return null
    if (prompt.piCall != null) return piKeys(prompt, choice)
    // 2.2.15: the Hermes Telegram pane is answered by its typed command ([Choice.keys], then Enter), never by keys.
    if (prompt.hermesTelegram) return null
    // 2.2.12: Oh My Pi's form: Enter (in its one field, or on Submit) submits it; the rest is typed.
    if (prompt.ompForm != null) return if (choice.keys == OmpAsk.FORM_SUBMIT && choice in prompt.choices &&
        prompt.selected in setOf(OmpAsk.FORM_EDIT, OmpAsk.FORM_SUBMIT)) listOf("enter") else null
    // 2.2.12: in Oh My Pi's one-question Ask, Enter on an empty "Other" row submits the "◉" choice
    // instead (omp's html-form dialog): that row is only ever answered by typing into it.
    if (prompt.ompAsk?.total == 1 && isTypedAnswerChoice(choice.label)) return null
    // 2.2.15: Grok's ask dialog: a digit selects and submits its row at once; the write-in row ("z") is
    // only typed into ([com.billmongan.herdrdroid.AppViewModel.answerTyped]), and no digit goes while
    // that field is open (it would be typed into it).
    if (prompt.grokAsk) return listOf(choice.keys).takeIf {
        choice in prompt.choices && prompt.grokWriteIn == null && choice.keys.length == 1 && choice.keys[0] in '1'..'9' }
    // 2.2.15: Enter on Copilot's empty "Other" row submits the row highlighted before it: that row is
    // only ever answered by typing into the box it opens, never tapped. While that box is open, no row is
    // tapped either (review finding 5: no capture shows what the arrows and Enter do there).
    if (prompt.copilotAsk && (prompt.copilotOtherInput != null || isCopilotOtherRow(prompt, choice))) return null
    if (prompt.claudeModelControl) return claudeModelKeys(prompt, choice)
    if (prompt.claudeExitControl) return claudeExitKeys(prompt, choice)
    if (prompt.openCodeForm) {
        if (choice !in prompt.choices) return null
        if (choice.keys == "enter") return listOf("enter")
        val from = prompt.selected?.toIntOrNull() ?: return null
        val to = choice.keys.toIntOrNull() ?: return null
        return List(kotlin.math.abs(to - from)) { if (to > from) "down" else "up" } + "enter"
    }
    if (prompt.agyApproval) return listOf("ctrl+k").takeIf { choice in prompt.choices && choice.keys == "ctrl+k" }
    if (prompt.kiroOnceShortcuts && choice in prompt.choices) when (choice.label) {
        "Allow once" -> return listOf("y")
        "Deny once" -> return listOf("n")
    }
    if (prompt.claudeCheckboxAction != null) {
        val rows = prompt.answerRows()
        val from = rows.indexOfFirst { it.keys == prompt.selected }
        val to = rows.indexOf(choice)
        if (from < 0 || to < 0) return null
        val key = if (to > from) "down" else "up"
        return List(kotlin.math.abs(to - from)) { key } + if (isCheckbox(choice.label)) "space" else "enter"
    }
    // 2.2.15 (the user, 2026-12-04: "an option: arrows to the option, then Enter"): Hermes's clarify card moves the
    // highlight it was read with to the option and locks it with Enter, as at the keyboard; Other opens the answer
    // line the same way ("✎ ❯ type your answer here"), which the card then shows to type into.
    if (prompt.hermesClarify && !prompt.hermesTypedClarify && choice in prompt.choices) {
        // The tenth option's digit is "0".
        fun row(k: String?) = k?.toIntOrNull()?.let { if (it == 0) 10 else it }
        val from = row(prompt.selected) ?: return null
        val to = row(choice.keys) ?: return null
        return List(kotlin.math.abs(to - from)) { if (to > from) "down" else "up" } + "enter"
    }
    if ((prompt.numberKeys || prompt.letterKeys) && choice in prompt.choices) return listOf(choice.keys)
    // "No, and tell Copilot what to do differently (Esc to stop)": Enter on that row does nothing in
    // Copilot, and in Codex and Claude it opens a feedback box; Esc answers it in all three. Vibe's
    // card says "Esc reject", and Esc rejects wherever its (invisible) highlight is.
    if (ESC_LABEL.containsMatchIn(choice.label) || (prompt.escRejects && REJECT_LABEL.containsMatchIn(choice.label))) return listOf("esc")
    // Codex names each option's own key at the end of its label: "Yes, proceed (y)", "Yes, and don't
    // ask again for these files (a)". That key answers it directly (1.4.2).
    if (prompt.shortcuts && prompt.choices.any { it.keys == choice.keys }) SHORTCUT_LABEL.find(choice.label)?.let { return listOf(it.groupValues[1]) }
    var from = prompt.selected?.toIntOrNull() ?: return null
    var to = choice.keys.toIntOrNull() ?: return null
    if (prompt.choices.none { it.keys == choice.keys }) return null
    if (prompt.skipsRows) {
        from = prompt.choices.indexOfFirst { it.keys == prompt.selected }.takeIf { it >= 0 } ?: return null
        to = prompt.choices.indexOfFirst { it.keys == choice.keys }
    }
    val step = if (prompt.horizontal) (if (to > from) "right" else "left") else if (to > from) "down" else "up"
    // A checkbox row is toggled with Space, not picked with Enter (1.4.0); "Submit" is Enter.
    val last = if (prompt.multi && isCheckbox(choice.label)) "space" else "enter"
    return List(kotlin.math.abs(to - from)) { step } + last
}

/** The arrows that move the highlight to [choice], without the Enter (a typed answer goes there next), 1.4.0. */
fun moveKeys(prompt: Prompt, choice: Choice): List<String>? =
    // 2.2.15: Grok's write-in opens with its own "z" key, never by moving (AppViewModel.answerGrokWriteIn).
    if (prompt.grokAsk) null
    // 2.2.15: Copilot's "Other": the arrows only, from the highlight read; the text goes next, Enter after it.
    else if (isCopilotOtherRow(prompt, choice))
        menuKeys(prompt.copy(copilotAsk = false), choice)?.dropLast(1)?.takeIf { keys -> keys.all { it == "up" || it == "down" } }
    else if (prompt.ompAsk != null && isTypedAnswerChoice(choice.label)) menuKeys(prompt.copy(ompAsk = null), choice)?.dropLast(1)
    else menuKeys(prompt, choice)?.dropLast(1)?.let { keys ->
        if (prompt.codexQuestion) keys + "tab" else keys
    }

/**
 * 2.2.20: Junie's and Freehand's rows have no keys of their own, only arrows and Enter. The arrows go alone, and Enter only
 * once a new read shows the chosen row focused ([chosenRowFocused]): a lost or doubled arrow must never pick another row.
 */
internal val Prompt.movesThenConfirms: Boolean get() = junieDialog || freehandPicker || museAsk || ompAsk?.tall == true || hermesCutApproval

/** Whether [live] is the dialog [shown] with the focus on [choice]. A long Freehand list scrolls as the focus moves. */
internal fun chosenRowFocused(shown: Prompt, live: Prompt, choice: Choice): Boolean =
    live.selected == choice.keys && choice in live.choices &&
        (cardAnswerStillFits(shown, live) || shown.freehandPicker && cardAnswerStillFits(shown.copy(choices = live.choices), live))

/**
 * Looks at the bottom of a pane for a question the agent is waiting on:
 * a numbered menu ("1. Yes"), or a "(y/n)" prompt. herdr's own "blocked" status
 * means the agent is waiting even when no choices can be read from the screen.
 */
/** The footer of Claude's question dialog ("Enter to select · ↑/↓ to navigate · Esc to cancel"). */
private val QUESTION_FOOTER = Regex("""Enter to select.*(navigate|Esc to cancel)|Tab/Arrow keys to navigate|↑/↓ to navigate|\b\d+/\d+:select\b|↑/?↓(?:/jk)?\s+(?:to\s+)?navigate|press enter to confirm or esc|\bEnter to confirm\s*·\s*Esc to cancel\b|^\s*Change approval defaults in /permissions\s*$|⇆ select|←→ select|↑↓ move|↑↓ navigate\s+enter select|^\s*enter to submit\s*$|enter confirm\s+esc cancel""", RegexOption.IGNORE_CASE)

/** A line of the agent's own activity log above a card: "● Ran …", "• Running …", "◆ …", spinners. */
private val ACTIVITY = Regex("""^[●○•◆◈⏵✓✗└▸☐☒⠀-⣿]""")  // ☐ ☒: Claude's question-dialog header chips
/** A running status line: Grok's "… 7.5s 26s ⇣87.0k [↓][stop]", or "esc to interrupt". */
private val STATUS_LINE = Regex("""\[stop]|⇣\s*[\d.]+k?|\besc to interrupt\b""", RegexOption.IGNORE_CASE)

/** Grok's data-sharing banner ("Help improve Grok ... [Opt out] [Opt in]"): never part of a card's question. */
private val GROK_BANNER = Regex("""Help improve Grok|\[Opt out]\s*\[Opt in]|Opt-in to allow SpaceXAI|Read Terms and Privacy Policy|Change anytime via settings""")

/** An echoed prompt above a card ("› card", "> run it", "❯ go"); only after a blank line, since
 *  Grok's card title itself starts with "›" right above its command. */
private val PROMPT_ECHO = Regex("""^[›>❯]\s""")

/** Vibe's approval card: numbered rows, the highlight shown only by colour, "Esc reject" in its footer. */
private val VIBE_CARD_FOOTER = Regex("""↑↓/jk navigate.*(Esc reject|Enter select)""", RegexOption.IGNORE_CASE)

/** Vibe's highlighted row: reverse video (background 7), then "  N. ". */
private val VIBE_REVERSE_ROW = Regex("""\u001B\[(?:[0-9;]*;)?48;5;7m(?:\u001B\[[0-9;]*m)*\s*(\d+)\. """)
/** 2.2.15: a reverse-video run (background 7) and the text drawn in it, to the end of the row. */
private val VIBE_REVERSE_RUN = Regex("""\u001B\[(?:[0-9;]*;)?48;5;7m(.*)$""")

/**
 * 2.2.15: the label of each row Vibe draws in reverse video, as [detectUnnumberedMenu] names its rows: the
 * marker of the current model ("› ") and the frame's edge left out, columns joined with " · ".
 */
internal fun vibeReverseLabels(styled: String): List<String> = styled.lines().mapNotNull { row ->
    val run = VIBE_REVERSE_RUN.find(row)?.groupValues?.get(1) ?: return@mapNotNull null
    stripAnsi(run).trim().trimEnd('│', '┃', '|').trim().removePrefix("›").removePrefix("❯").trim()
        .split(Regex("""\s{2,}""")).filter { it.isNotBlank() }.joinToString(" · ").take(90).ifBlank { null }
}

/** Vibe's footer while its write-in row holds the keys. */
private val VIBE_WRITE_IN_FOOTER = Regex("""↑↓ navigate\s+Enter select\s+Ctrl\+J newline\s+Esc cancel""")

/**
 * 2.2.14 (captured Vibe 3.1.5): Vibe marks the highlighted row only by reverse video, so a plain read
 * can't tell which row Enter takes. From a styled read, take the reverse-video row; with the write-in
 * row focused (no reverse row, its "Ctrl+J newline" footer), that row. A styled read showing neither
 * leaves the highlight unknown rather than guessing the first row.
 */
internal fun vibeStyledSelection(styled: String, p: Prompt): Prompt {
    if ('\u001B' !in styled || p.choices.isEmpty()) return p
    val reverse = styled.lines().mapNotNull { VIBE_REVERSE_ROW.find(it)?.groupValues?.get(1) }.distinct()
        // 2.2.15 (Vibe 3.2.1's /model list): rows without numbers; the reverse-video row is named by its label.
        .ifEmpty { vibeReverseLabels(styled).mapNotNull { l -> p.choices.singleOrNull { it.label == l }?.keys }.distinct() }
    val focused = reverse.singleOrNull()
        ?: p.choices.lastOrNull()?.takeIf { reverse.isEmpty() && isTypedAnswerChoice(it.label) &&
            stripAnsi(styled).lines().any { l -> VIBE_WRITE_IN_FOOTER.containsMatchIn(l) } }?.keys
    // 2.2.15 (the user: "I can click approve but it just comes back up again"): keep the parser's dialog
    // rows. A plain copy dropped them, so the card's guard fell back to the whole screen, where Vibe's
    // spinner over the dialog changes every frame: the check refused every answer and nothing was typed.
    return p.copy(selected = focused?.takeIf { k -> p.choices.any { it.keys == k } }).withSpanOf(p)
}

fun showsQuestionDialog(text: String): Boolean {
    val nonBlank = text.lines().filter { it.isNotBlank() }.takeLast(6)
    return nonBlank.any { QUESTION_FOOTER.containsMatchIn(it) } || claudeAskFooterStart(nonBlank) >= 0
}

/** One hint of a dialog's footer: a key, then what it does ("Esc to cancel", "Tab:next option", "1/3:select"). */
internal val HINT_SEGMENT = Regex("""^(?:esc|enter|tab|space|return|↵|(?:shift|ctrl|alt|cmd)[+-]\S+|[↑↓←→/]+(?:/?jk)?|\d+/\d+)(?:\s+|:)\S""", RegexOption.IGNORE_CASE)

private val CLAUDE_PLAN_EDIT_FOOTER = Regex("""^ctrl\+g to edit in [a-z0-9_][a-z0-9_.+-]*(?:\s*·(?:\s*\S+)?)?$""", RegexOption.IGNORE_CASE)

/**
 * 2.2.2: a question dialog's own footer or hint row, read from its structure rather than one
 * harness's words: Claude's and Kiro's hint rows, Codex's "Press enter to confirm or esc to cancel",
 * Grok's "1/3:select │ Tab:next option", Vibe's and Muse's footers, a button row's "⇆ select", any
 * row of two or more key hints, or the bottom edge of the dialog's box.
 */
internal fun isDialogFooterRow(row: String, agent: String? = null): Boolean {
    val t = row.trim()
    if (t.isEmpty()) return false
    val c = t.trim('│', '┃', '|', '║', ' ').trim()
    if (QUESTION_FOOTER.containsMatchIn(t) || CODEX_FOOTER.containsMatchIn(t) || VIBE_CARD_FOOTER.containsMatchIn(t) ||
        MUSE_CARD_FOOTER.matches(c) || STANDALONE_CARD_HINT.matches(c) ||
        (agent.equals("claude", true) && (CLAUDE_PLAN_EDIT_FOOTER.matches(c) || CLAUDE_STANDALONE_CARD_HINT.matches(c))) ||
        Regex("""(⇆|←→)\s*select""").containsMatchIn(t)) return true
    if (t.first() in "╰└┗╚" && t.last() in "╯┘┛╝") return true
    // Claude's tab bar ("←  ☐ Backup  ✔ Submit  →") is the dialog's top, not its footer.
    if (parseTabBar(c) != null) return false
    return c.split(Regex("""\s*[·│┃|]\s*|\s{2,}""")).count { HINT_SEGMENT.containsMatchIn(it.trim()) } >= 2
}

/** 2.2.2: a header row that is one agent's exact dialog heading (Codex's "Would you like to run the following command?"), not a sentence that starts like one. */
internal fun isNamedDialogHeading(row: String): Boolean {
    val c = row.trim().trim('│', '┃', '|', '║', ' ').trim()
    return CODEX_COMMAND_HEADING.matches(c) || CODEX_OTHER_APPROVAL.matches(c) || COMMAND_INTRO.matches(c) ||
        CLAUDE_COMMAND_TITLE.matches(c) || TOOL_PERMISSION.matches(c) || HERMES_COMMAND_HEADING.matches(c) ||
        CODEX_QUESTION_PROGRESS.containsMatchIn(c) || c == "Select Model and Effort" || c == "Enter plan mode?"
}

/** 2.2.2: the agent's own running status row ("… 0.1s 16m4s ⇣90.2k [↓][stop]", "esc to interrupt"), drawn above its prompt. */
internal fun isAgentStatusRow(row: String): Boolean = STATUS_LINE.containsMatchIn(row.trim())

/**
 * 2.2.2: the header row a dialog opens with when it draws no edge above its question: Claude's and
 * Codex's "Do you want to …" and "Would you like to …", a command title, Vibe's "Permission for the
 * … tool", Hermes's "Dangerous Command", Codex's other approvals.
 */
internal fun isDialogHeaderRow(row: String): Boolean {
    val c = row.trim().trim('│', '┃', '|', '║', ' ').trim()
    return c.startsWith("Do you want to ") || c.startsWith("Would you like to ") || COMMAND_INTRO.matches(c) ||
        CODEX_QUESTION_PROGRESS.matches(c) || c.startsWith("Question ") && CODEX_QUESTION_PROGRESS.containsMatchIn(c) ||
        CLAUDE_COMMAND_TITLE.matches(c) || TOOL_PERMISSION.matches(c) || HERMES_COMMAND_HEADING.matches(c) ||
        CODEX_OTHER_APPROVAL.matches(c) || c.endsWith(" requires approval", ignoreCase = true) ||
        c == "Select Model and Effort" || c == "Enter plan mode?"
}

/**
 * Rows read from each Claude pane for its status (2.1.1). A short conversation in Claude Code's
 * fullscreen view leaves its question dialog high on the screen with blank rows under it; a
 * 12-row read saw only those blank rows, and the pane stayed "working". 80 covers a tall pane.
 */
internal const val CLAUDE_STATUS_READ_LINES = 80

/**
 * Why a Claude pane that herdr calls working or idle needs you, from the bottom of its screen
 * ([CLAUDE_STATUS_READ_LINES] rows), or null: its question dialog is open, or its sessions list
 * shows a session awaiting input (2.1.1).
 */
internal fun claudeNeedsYouReason(tail: String): String? {
    val plain = withoutClaudeChromeUnderDialog(stripAnsi(tail))
    return when {
        claudeExitDialog(plain) != null -> "a background-work exit dialog is open"
        // Claude's own /model picker and its switch confirmation are opened from its input, not a
        // question waiting on you; its footer ("↑/↓ to navigate · ...") would otherwise read as one.
        claudeModelCard(plain) != null -> null
        showsQuestionDialog(plain) -> "a question dialog is open"
        claudePermissionFooterAtBottom(tail) -> "a permission dialog is open"
        plain.contains("Quick safety check:") &&
            plain.lines().lastOrNull { it.isNotBlank() }?.trim() == "Enter to confirm · Esc to cancel" ->
            "a folder trust dialog is open"
        claudeSessionsAwaiting(tail) > 0 -> "Claude's sessions list shows a session awaiting input"
        else -> null
    }
}

private val COPILOT_NAV_HINT = Regex("""^↑/↓\s+(?:to\s+)?navigate\b.*\besc\b.*$""", RegexOption.IGNORE_CASE)
private val COPILOT_CHOICE_ROW = Regex("""^(❯\s*)?(\d{1,2})\.\s+\S.*$""")
private val COPILOT_BOTTOM_BORDER = Regex("""^╰─{3,}╯$""")

/**
 * 2.2.12: a Copilot permission or question box that is open now. The last non-blank row is the box's
 * complete bottom border (corner, a run of rules, closing corner); the "navigate ... esc" hint is the row
 * above it; over that sits a run of at least two numbered choices in order (1, 2, ...), one with Copilot's
 * focus marker; and over the first choice a separate question row (not a choice row) that ends in "?" or
 * starts "Do you want to". A bare "esc" footer, a clipped one-choice capture, or a box answered and
 * scrolled above newer output does not count.
 */
internal fun copilotNeedsYouReason(tail: String): String? {
    val rows = stripAnsi(tail).lines().map { it.trim().trim('│').trim() }.filter { it.isNotBlank() }
    if (rows.size < 5 || !COPILOT_BOTTOM_BORDER.matches(rows.last())) return null
    // Narrow widths wrap the hint onto a second row ("... enter to" / "select · esc to cancel"), so read
    // the last two rows above the border as one line, starting at the row that opens with the arrows.
    // Only those two rows are considered: an answered box scrolled above newer output still shows its
    // hint, but a row of the newer screen (the input box's ">") sits between it and the bottom border.
    var hintStart = -1
    for (i in maxOf(0, rows.size - 3) until rows.size - 1) {
        if (rows[i].startsWith("↑/↓")) hintStart = i
    }
    if (hintStart < 0) return null
    if (!COPILOT_NAV_HINT.matches(rows.subList(hintStart, rows.size - 1).joinToString(" "))) return null
    val body = rows.subList(0, hintStart)
    var start = body.size
    while (start > 0 && COPILOT_CHOICE_ROW.matches(body[start - 1])) start--
    val choices = body.subList(start, body.size)
    if (choices.size < 2) return null
    val numbers = choices.map { COPILOT_CHOICE_ROW.matchEntire(it)!!.groupValues[2].toInt() }
    if (numbers != (1..choices.size).toList()) return null
    if (choices.count { COPILOT_CHOICE_ROW.matchEntire(it)!!.groupValues[1].isNotEmpty() } != 1) return null
    if (start == 0) return null
    val question = body[start - 1]
    if (!(question.startsWith("Do you want to") || question.endsWith("?"))) return null
    return "a permission dialog is open"
}

/** 2.2.13: the needs-you reason for an agent's own update prompt; the pane then shows "Update waiting". */
internal const val UPDATE_PROMPT_OPEN = "an update prompt is open"

/**
 * 2.2.13: Vibe's release dialog, read as [detectVibeRelease] reads it (the complete live modal only).
 * 2.2.15 (the user: "Vibe shows Idle even though it has a question card open and should be Yellow Blocked"):
 * herdr reports Vibe done or idle while its permission or question dialog waits, so the dialog itself,
 * live at the bottom of the screen ([vibeLiveDialogAtBottom]) and read as a card, marks it as needing you.
 */
internal fun vibeNeedsYouReason(tail: String): String? {
    detectVibeRelease(tail)?.takeIf { it.vibeRelease }?.let { return UPDATE_PROMPT_OPEN }
    val plain = stripAnsi(tail)
    if (vibeScrolledAsk(plain) != null) return "a question dialog is open"
    if (!vibeLiveDialogAtBottom(plain)) return null
    val p = detectPrompt(plain, blocked = true, agent = "vibe") ?: return null
    if (p.choices.isEmpty() && !p.terminalReview) return null
    return if (plain.lines().any { VIBE_PERMISSION_TITLE.containsMatchIn(it) }) "an approval dialog is open" else "a question dialog is open"
}

private val VIBE_PERMISSION_TITLE = Regex("""^\s*│\s*Permission for the \S+ tool\b""")
private val VIBE_DIALOG_BOTTOM = Regex("""^└─+┘$""")

/**
 * 2.2.15: Vibe's dialog is open now: its key hint row ("↑↓/jk navigate  Enter select  Esc reject", or the
 * write-in row's "Ctrl+J newline" hint) inside the box's frame, the box's bottom edge right under it, and
 * under that at most Vibe's own one-row footer. An answered dialog left above newer output does not count.
 */
internal fun vibeLiveDialogAtBottom(plain: String): Boolean {
    val rows = plain.lines().map(String::trim).filter(String::isNotEmpty)
    val bottom = rows.indexOfLast { VIBE_DIALOG_BOTTOM.matches(it) }
    if (bottom < 1 || rows.size - 1 - bottom > 1) return false
    val hint = rows[bottom - 1]
    if (!hint.startsWith("│") || !hint.endsWith("│")) return false
    return VIBE_CARD_FOOTER.containsMatchIn(hint) || VIBE_WRITE_IN_FOOTER.containsMatchIn(hint)
}

internal fun codexNeedsYouReason(tail: String): String? {
    val plain = stripAnsi(tail)
    val parsed = detectPrompt(plain, blocked = false, agent = "codex") ?: return null
    return when {
        parsed.updateAvailable -> UPDATE_PROMPT_OPEN
        parsed.codexQuestion -> "a question dialog is open"
        parsed.codexHooksReview -> "a hooks review dialog is open"
        plain.lines().filter { it.isNotBlank() }.takeLast(6).any { CODEX_FOOTER.matches(it.trim()) } ->
            "an approval dialog is open"
        else -> null
    }
}

/** A row of pi's dialog border (its DynamicBorder): one run of "─" across the pane. */
internal val PI_DIALOG_RULE = Regex("""^\s*─{3,}\s*$""")
/** pi 1.6.0's footer folder row: the folder ("~/…" or "/…"), then its git branch and session name. */
internal val PI_FOOTER_FOLDER = Regex("""^(?:~|/)\S*(?:\s.*)?$""")
/** pi 1.6.0's footer stats row: "↑3.9M ↓143k R16M W2k CH99.8% 76.2%/128k (auto)  (provider) model". */
internal val PI_FOOTER_STATS = Regex(
    """^(?:(?:(?:↑|↓|R|W|CH)[0-9.]+[kM%]?|\$[0-9.]+(?:\s+\(sub\))?)\s+)*(?:\d+(?:\.\d+)?%|\?)/\d+(?:\.\d+)?[kM]?(?:\s.*)?$""")
/** The same row cut to the pane's width by pi ("truncateToWidth(..., "...")"): a stats token first, "..." last. */
internal val PI_FOOTER_STATS_CUT = Regex("""^(?:↑|↓|R\d|W\d|CH\d|\$\d|\d+(?:\.\d+)?%/)\S*(?:\s.*)?\.\.\.$""")
/** pi's select title while a timeout runs: " (30s)" is added each second (extension-selector.js). */
private val PI_COUNTDOWN = Regex("""\s*\(\d+s\)\s*$""")
private fun stripPiCountdown(s: String) = s.replace(PI_COUNTDOWN, "")

/**
 * pi's own footer under its editor or dialog: its folder row directly over its stats row (footer.js),
 * then up to three more rows (extension statuses or a widget under the editor). The caller has already
 * seen the dialog's closing rule first and no further rule below.
 */
internal fun onlyPiFooter(rows: List<String>): Boolean {
    val r = rows.map { it.trim() }.filter { it.isNotEmpty() }
    return r.size in 2..5 && PI_FOOTER_FOLDER.matches(r[0]) &&
        (PI_FOOTER_STATS.matches(r[1]) || PI_FOOTER_STATS_CUT.matches(r[1])) &&
        r.drop(2).all { it.startsWith("widget: ") || it.startsWith("status: ") }
}

private var piTailDiag = ""
private fun piTailRejected(under: List<String>) {
    val n = under.count { it.isNotBlank() }
    val line = "pi select hint seen, its footer tail rejected: rows=$n rule=${under.any { PI_DIALOG_RULE.matches(it) }}"
    if (line != piTailDiag) { piTailDiag = line; com.billmongan.herdrdroid.diag.DiagLog.log("prompt", line) }
}

/**
 * The row of pi's live select hint ("↑↓ navigate  enter select  escape/ctrl+c cancel"), or -1. It is live
 * when it is the last row with text, or (2.2.12, the user: pi's approval gate showed on neither view) when
 * under it come only blank rows, the dialog's closing rule and pi's own footer rows (its folder row
 * over its stats row): pi 1.6.0 draws an extension's dialog in place of its editor, above that footer.
 * Anything else under it (newer output, another rule) makes the hint old output.
 */
internal fun piLiveSelectHint(plain: String): Int {
    val rows = joinPiHint(plain).lines()
    val last = rows.indexOfLast { !isChrome(it) }
    if (last < 0) return -1
    if (PI_SELECT_FOOTER.matches(rows[last].trim())) return last
    val hint = rows.indexOfLast { PI_SELECT_FOOTER.matches(it.trim()) }
    if (hint < 0) return -1
    var k = hint + 1
    while (k < rows.size && rows[k].isBlank()) k++
    if (k >= rows.size || !PI_DIALOG_RULE.matches(rows[k])) return -1
    val under = rows.drop(k + 1)
    if (under.none { PI_DIALOG_RULE.matches(it) } && onlyPiFooter(under)) return hint
    piTailRejected(under)
    return -1
}

/**
 * pi 1.6.0's ExtensionSelectorComponent (2.2.12): a rule, its title text (for ctx.ui.confirm, the title,
 * then the message: "Run this shell command? (…)" over the command, "…: rm needs your OK" over "Run
 * this?" and the indented command), the options, the hint. The question is the title up to its first row
 * that ends in "?" or ")", the rest (the command or path) its command block; rows keep pi's wrapping.
 */
internal fun piDialogQuestion(plain: String, p: Prompt): Prompt? {
    val rows = plain.lines()
    val hint = rows.indexOfLast { PI_SELECT_FOOTER.matches(it.trim()) }
    if (hint < 0) return null
    // The option rows are the run of text rows just over the hint (a "(3/12)" scroll row aside); the labels
    // in [p] may be rewritten (two spaces become " · "), so the rows are not compared with them.
    var optEnd = hint - 1
    while (optEnd >= 0 && (rows[optEnd].isBlank() || Regex("""^\s*\(\d+/\d+\)\s*$""").matches(rows[optEnd]))) optEnd--
    if (optEnd < 0) return null
    var opt = optEnd
    while (opt - 1 >= 0 && rows[opt - 1].isNotBlank() && !PI_TOP_RULE.matches(rows[opt - 1])) opt--
    val top = (opt - 1 downTo maxOf(0, opt - TALL_QUESTION_ROWS)).firstOrNull { PI_TOP_RULE.matches(rows[it]) } ?: (if (opt <= TALL_QUESTION_ROWS) -1 else return null)
    val title = rows.subList(top + 1, opt).map { it.removePrefix(" ").trimEnd() }.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    if (title.isEmpty()) return null
    // pi puts a blank row between the title and a separate description; a message folded into the title
    // has none, and then the title ends at its first row ending in "?" or ")".
    // A blank row inside a folded-in command comes after the title's own "?" or ")" row, so the blank row
    // decides only when no such row comes before it.
    val punct = title.indexOfFirst { it.endsWith("?") || it.endsWith(")") }.takeIf { it >= 0 }
    val blank = title.indexOfFirst { it.isBlank() }.takeIf { it > 0 }
    val end = if (blank != null && (punct == null || punct >= blank)) blank - 1 else punct ?: (title.size - 1)
    val heading = stripPiCountdown(title.subList(0, end + 1).joinToString(" ") { it.trim() })
    val rest = title.drop(end + 1).dropWhile { it.isBlank() }
    val command = rest.takeIf { it.isNotEmpty() }?.let { r ->
        val col = r.filter { it.isNotBlank() }.minOf { l -> l.indexOfFirst { !it.isWhitespace() } }
        r.joinToString("\n") { if (it.isBlank()) "" else it.drop(col) }
    }
    val blocks = listOf(QBlock(QKind.HEADING, heading)) + listOfNotNull(command?.let { QBlock(QKind.COMMAND, it) })
    return p.copy(question = listOfNotNull(heading, command).joinToString("\n"), parts = QuestionParts(emptyList(), blocks)).withSpanOf(p)
}

/**
 * Pi's native select footer must still be at the bottom (under it only its dialog's closing rule and
 * pi's own footer, [piLiveSelectHint]); a footer in old output is not a card. herdr calls pi working
 * while an extension's dialog waits (its integration goes blocked only on a "herdr:blocked" event, which
 * the approval and rm gates never send), so this reads the screen alone.
 */
internal fun activePiQuestion(text: String, version: String?): Prompt? {
    // 2.2.7 (Grok's review): pi's Ask dialog is a live question too, whatever its footer.
    val plain = stripAnsi(text)
    OmpAsk.prompt(plain)?.let { return it }
    piCutPrompt(plain)?.let { return it }
    if (piLiveSelectHint(plain) < 0) return null
    return detectPrompt(text, blocked = false, agent = "pi", version = version)?.takeIf { it.choices.isNotEmpty() }
}

/** OpenCode's input box bottom row, "┃  Build · Hosted Coding Model  Hosted AI" (2.2.0, from 2.3.2's screen). */
private val OPENCODE_AGENT_ROW = Regex("""^\s*[┃│]\s+(Build|Plan)\s+·\s+\S""")

/**
 * The permission mode an agent shows in its footer: "plan", "accept edits", "auto" or "bypass".
 * Claude in its default mode shows none, which reads as "default"; other agents return null.
 */
fun agentMode(agent: String?, screen: String): String? {
    // 2.2.33: Claude's mode row stands right under its input box, over any list of helper agents.
    val under = if (agent.equals("claude", true)) claudeBoxRegion(screen)?.let { screen.lines().drop(it.last + 1).filter { r -> r.isNotBlank() }.take(2) } else null
    val tail = (under ?: screen.lines().filter { it.isNotBlank() }.takeLast(8)).joinToString("\n")
    // 2.2.0: OpenCode's agent ("Build" or "Plan"), on its input box's bottom row: "┃  Build · <model>".
    if (isOpenCode(agent)) return stripAnsi(screen).lines().takeLast(12)
        .asReversed().firstNotNullOfOrNull { OPENCODE_AGENT_ROW.find(it)?.groupValues?.get(1)?.lowercase() }
    when (agent?.lowercase()) {
        // Vibe's footer names its mode: "Mistral Medium 3.5[high] · auto approve ─" (Shift+Tab
        // cycles ask, accept edits, smart approve, auto approve). Auto approve runs every tool.
        "vibe" -> return Regex("""·\s+(ask|accept edits|smart approve|auto approve)\b""", RegexOption.IGNORE_CASE)
            .findAll(tail).lastOrNull()?.groupValues?.get(1)?.lowercase()?.let {
                when (it) { "ask" -> "default"; "accept edits" -> "accept edits"; "smart approve" -> "auto"; else -> "bypass" }
            }
        // Kiro: "Plan · auto · ◔ 2%" in plan mode (Shift+Tab toggles it), "Default · …" otherwise;
        // "Trust All Tools active" means every tool runs without asking.
        "kiro" -> {
            val foot = tail.lines().lastOrNull { Regex("""^\s*\w+\s+·\s+.*◔""").containsMatchIn(it) } ?: return null
            return when {
                foot.trimStart().startsWith("Plan") -> "plan"
                screen.lines().takeLast(12).any { it.contains("Trust All Tools active") } -> "bypass"
                else -> "default"
            }
        }
    }
    if (agent?.lowercase() != "claude" && footerBypass(screen)) return "bypass"
    val m = Regex("""(plan mode|accept edits|auto mode|auto-accept edits|bypass permissions) on""", RegexOption.IGNORE_CASE).findAll(tail).lastOrNull()
    val mode = m?.groupValues?.get(1)?.lowercase()?.let {
        when {
            it.startsWith("plan") -> "plan"
            it.startsWith("bypass") -> "bypass"
            it.contains("edits") -> "accept edits"
            else -> "auto"
        }
    }
    return mode ?: if (agent?.lowercase() == "claude" && tail.isNotBlank()) "default" else null
}

/**
 * Whether an agent's footer says every tool runs without asking: Grok's always-approve, Hermes's
 * --yolo, Codex's full access, Copilot's allow-all, Antigravity's skipped permissions. Display only:
 * the app never turns such a mode on (the user, 2026-11-13). Only the bottom three lines are read, key
 * hints such as "Ctrl+o:always-approve" are removed first, and an approval card's own options
 * ("1 (○) Yes, and don't ask again ... (always-approve mode)") are skipped, so neither counts.
 */
private val BYPASS_WORDS = Regex(
    """\b(always[- ]approve|yolo|full access|allow[- ]all|bypass(ing)? permissions|dangerously|skip(ping)? permissions|auto[- ]approve|approve all)\b""",
    RegexOption.IGNORE_CASE,
)
private val KEY_HINT = Regex("""\b(ctrl|shift|alt|meta|cmd)\+[\w.]+\s*:\s*[\w-]+(\s+mode)?""", RegexOption.IGNORE_CASE)
/** The gutters down the rows of a command Grok wrapped in its approval box (2.1.3). */
private const val GROK_GUTTER = GrokMeta.GUTTER

private val CARD_ROW = Regex("""^[\s│┃|]*([❯›>▶➤⟩]\s*)?\d(?:[.)]|\s+\([○●◯◉]\))\s""")

fun footerBypass(screen: String): Boolean =
    screen.lines().filter { it.isNotBlank() }.takeLast(3)
        .filterNot { CARD_ROW.containsMatchIn(it) }
        .any { BYPASS_WORDS.containsMatchIn(KEY_HINT.replace(it, " ")) }

/**
 * A menu without numbers, as Kiro's and Vibe's model pickers draw it: the current row marked with
 * ❯ or ›, the other rows indented to the same column ("❯ auto  1.00x credits" over
 * "  claude-sonnet-4.5  1.30x credits"; "│  › Mistral Medium 3.5" under "│    Default"). Each row
 * gets its position as its number, so [menuKeys] reaches it with the arrows and Enter.
 */
fun detectUnnumberedMenu(text: String): Prompt? {
    val raw = text.lines().map { it.trimEnd() }.takeLast(60)
    val border = "│┃|"
    // "⟩" marks the current row in Muse Code's lists (its /help command list, 1.4.5).
    // 2.2.15: Agy 1.5.24's model list marks its row with ">" (only under its "↑/↓ Navigate" key hint), and
    // pi 1.7's with "→ ✓" (the check is the current model, part of the marker, not of the label).
    val agyNav = raw.filter { it.isNotBlank() }.takeLast(4).any { Regex("""↑/↓ Navigate""").containsMatchIn(it) }
    val marker = Regex("""^([\s$border]*)([❯›▶➤⟩→${if (agyNav) ">" else ""}])\s+(?:✓\s+)?(\S.*)$""")
    // 2.2.15 (Hermes's model picker sits above its input box, whose placeholder row starts with "❯"): a marked
    // row between two box rules is the input box, not the menu's highlight; the menu's own row is above it.
    // 2.2.15: a picker's search row ("/  Search models" in Vibe, "Search:" in Agy) is neither a choice nor its question.
    val searchRow = Regex("""^(?:/\s+)?Search(?:\s+models?)?\s*(?::|…)?\s*$""", RegexOption.IGNORE_CASE)
    val rule = Regex("""^[\s]*[╭╰├└┌]?[─━═]{10,}""")
    fun inputBox(i: Int) = i > 0 && i + 1 < raw.size && rule.containsMatchIn(raw[i - 1]) && rule.containsMatchIn(raw[i + 1])
    val last = raw.indexOfLast { marker.matches(it) }
    // The menu above the box is framed ("│ ❯ gpt-6.2-sol" in Hermes's picker): an unframed marked row there is the
    // transcript's echo of a sent message (Codex's "› ...", Grok's "❯ ..."), never a menu (2.2.15 integration).
    fun framed(i: Int) = marker.find(raw[i])?.groupValues?.get(1)?.any { it in border } == true
    val at = if (last >= 0 && inputBox(last)) raw.indices.lastOrNull { it < last && marker.matches(raw[it]) && framed(it) } ?: -1 else last
    if (at < 0) return null
    // 2.2.19 (Claude Code 2.1.352): with the input box empty ("❯" alone between its rules), the last marked row is
    // the transcript's echo of your sent message, wrapped onto a second row ("❯ Call the tool again ... Do nothing"
    // over "  else."). An unframed marked row above an input box is that echo, never a menu.
    val emptyBox = Regex("""^\s*[❯›>]\s*$""")
    if (!framed(at) && (at + 1 until raw.size).any { j -> emptyBox.matches(raw[j]) && inputBox(j) }) return null
    val m = marker.find(raw[at])!!
    val col = raw[at].length - m.groupValues[3].length
    fun row(l: String): String? {
        // The marked row's text starts after its marker; the others are indented to the same column.
        if (l == raw[at]) return m.groupValues[3].trimEnd { it.isWhitespace() || it in border }
        if (l.length <= col) return null
        val head = l.substring(0, col)
        if (head.any { !it.isWhitespace() && it !in border }) return null
        if (l[col].isWhitespace() || l[col] in "─━═") return null
        if (marker.matches(l) && l != raw[at]) return null
        return l.substring(col).trimEnd { it.isWhitespace() || it in border }
    }
    // A description under a row ("  ❯ ◉ SQLite" over "      Single file, no server"), indented past the
    // rows' column, is part of that row, not the end of the menu (1.4.9: omp's ask dialog, Kiro's scope page).
    fun described(l: String): Boolean = l.length > col && l.substring(0, col).all { it.isWhitespace() || it in border } &&
        l[col].isWhitespace() && l.substring(col).trim().trim { it in border }.isNotEmpty()
    var top = at
    while (top - 1 >= 0) {
        var k = top - 1
        while (k >= 0 && described(raw[k])) k--
        if (k >= 0 && row(raw[k]) != null) top = k else break
    }
    var bottom = at
    while (bottom + 1 < raw.size) {
        var k = bottom + 1
        while (k < raw.size && described(raw[k])) k++
        if (k < raw.size && row(raw[k]) != null) bottom = k else break
    }
    var rows = (top..bottom).filter { !described(raw[it]) || it == at }.map { it to row(raw[it])!! }
        .filter { (i, r) -> i == at || !searchRow.matches(r.trim()) }
    // A table's header ("Model   Credit usage   Description") is not a choice.
    if (rows.size > 1 && rows.first().first != at && Regex("""^(Model|Name)(\s{2,}|$)""").containsMatchIn(rows.first().second)) rows = rows.drop(1)
    if (rows.size !in 2..30) return null
    // omp draws a radio before each label ("◉ SQLite", "○ Postgres"): the label is the words (1.4.9).
    val labels = rows.map { (_, r) -> r.split(Regex("""\s{2,}""")).filter { it.isNotBlank() }.joinToString(" · ").take(90).replace(Regex("""^[◉○●◯]\s+"""), "") }
    // 2.2.15 (Oh My Pi's /model browser): rows split by a column rule are a two-pane browser, not one menu.
    if (labels.any { Regex("""(?:^|\S\s*)[│┃┆]\s*\S""").containsMatchIn(it) }) return null
    val nearby = (top - 1 downTo maxOf(0, top - 16))
        .map { idx -> idx to raw[idx].trim().trim { c -> c in border || c.isWhitespace() } }
        .filter { (_, row) -> row.any(Char::isLetter) && !row.all { c -> c in "─━═ " } && row != "Security guide" && !searchRow.matches(row) }
    val safety = nearby.firstOrNull { (_, row) -> row.startsWith("Quick safety check") }
    var question = if (safety != null) {
        val safetyIndent = raw[safety.first].indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val para = mutableListOf<String>()
        for (idx in safety.first until top) {
            val line = raw[idx].trim().trim { c -> c in border || c.isWhitespace() }
            if (line.isBlank() || line.all { c -> c in "─━═ " } || line == "Security guide") {
                if (para.isNotEmpty()) break else continue
            }
            if (para.isNotEmpty() && line.startsWith("Claude Code")) break
            val indent = raw[idx].indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            if (para.isNotEmpty() && para.any { '?' in it } && para.last().endsWith('.') &&
                (indent > safetyIndent || !line.startsWith("If "))) break
            para += line
        }
        para.joinToString(" ").trimEnd(':').ifBlank { null } ?: "Choose"
    } else {
        val near = nearby.filter { (idx, _) -> top - idx <= 4 }
        // 2.2.12 (Kiro V3): "<what> requires approval" over "shell → <command>"; the arrow row is the
        // tool's echo, not the question, so the heading above it is.
        val echo = near.firstOrNull()?.takeIf { (_, r) -> Regex("""^\w+ → \S""").containsMatchIn(r) }
        // 2.2.33: in a narrow pane that heading wraps over several rows, down from the rule.
        val head = near.drop(1).takeWhile { (idx, _) -> (idx until (near.first().first)).none { raw[it].trim().let { r -> r.length >= 3 && r.all { c -> c in "─━═" } } } }
            .asReversed().joinToString(" ") { it.second }.takeIf { it.endsWith("requires approval") }
        if (echo != null && head != null) head
        else near.firstOrNull()?.second?.substringBefore("  ")?.trimEnd(':')?.ifBlank { null } ?: "Choose"
    }
    // Kiro: "shell requires approval" under a rule, with the tool and command just above the rule
    // ("↓ Shell mkdir -p sub && date > sub/now.txt"). The question carries the command too.
    var kiroCmd: String? = null
    // 2.2.8: a command on several rows ("↓ Shell for f in src/*.py; do" over its indented rows, down
    // to the rule): every row, its indentation kept, on the card. The question still names the first.
    var kiroRows: List<String>? = null
    val tool = Regex("""^[↓•●▸]?\s*(Shell|Write|Edit|Read|Fetch|Web\w*|\w+Tool)\s+(.+)$""")
    if (question.endsWith("requires approval")) {
        val rule = (top - 1 downTo maxOf(0, top - 4)).firstOrNull { raw[it].trim().let { r -> r.length >= 3 && r.all { c -> c in "─━═" } } }
        if (rule != null) {
            var k = rule - 1
            while (k >= 0 && k > rule - TALL_QUESTION_ROWS && raw[k].isNotBlank() && raw[k].first().isWhitespace() && tool.find(raw[k].trim()) == null) k--
            val m = if (k in 0 until rule - 1 && raw[k].isNotBlank()) tool.find(raw[k].trim()) else null
            if (m != null) {
                // The rows under the first line keep their indentation relative to the least indented.
                val col = (k + 1 until rule).minOf { j -> raw[j].indexOfFirst { !it.isWhitespace() } }
                kiroRows = listOf(m.groupValues[2].trim()) + (k + 1 until rule).map { j ->
                    val r = raw[j]; val c = r.indexOfFirst { !it.isWhitespace() }
                    " ".repeat((c - col).coerceAtLeast(0)) + r.trim()
                }
            }
        }
        if (kiroRows != null) { kiroCmd = kiroRows!!.first(); question = "$question: $kiroCmd" }
        else (top - 1 downTo maxOf(0, top - 8)).map { raw[it].trim() }
            .firstNotNullOfOrNull { tool.find(it) }
            ?.let { m -> kiroCmd = m.groupValues[2].trim(); question = "$question: $kiroCmd" }
    }
    // 2.2.15 (live Kiro V3 at 44 columns, captures/hd2215-cards/kiro/approval-echo-44x22): Kiro wraps a long option
    // ("Create allow rule to approve" over "future similar actions"); a row that goes on in lower case right under
    // another is the rest of that option, not an option of its own (it was a button that sent the wrong row).
    var shownRows = rows
    var shownLabels = labels
    if (question.contains("requires approval")) {
        val keep = mutableListOf<Pair<Int, String>>()
        val joined = mutableListOf<String>()
        rows.forEachIndexed { i, r ->
            val l = labels[i]
            if (keep.isNotEmpty() && r.first == keep.last().first + (joined.last().count { it == '\n' } + 1) && l.firstOrNull()?.isLowerCase() == true && r.first != at)
                joined[joined.size - 1] = joined.last() + "\n" + l
            else { keep += r; joined += l }
        }
        shownRows = keep
        shownLabels = joined.map { it.replace('\n', ' ') }
    }
    val selected = shownRows.indexOfFirst { it.first == at } + 1
    val parts = kiroCmd?.let { cmd ->
        val head = question.substringBefore(": ").replaceFirstChar { it.uppercase() }
        QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, head), QBlock(QKind.COMMAND, kiroRows?.joinToString("\n") ?: cmd)))
    }
    return Prompt(question, shownLabels.mapIndexed { i, l -> Choice(l, (i + 1).toString(), false) }, selected.toString(), parts = parts)
}

/**
 * [agent] and [version] (1.4.0) let a version-specific rule from [ParserRules] apply; with neither,
 * the defaults are used, as before.
 */
/**
 * An agent's error on screen (1.4.2, the user's opencode and omp panes: herdr said "blocked", the screen
 * showed a failed compaction or a rate limit, and the app showed an empty question card): a short
 * summary such as "compaction failed; model rate-limited", or null.
 *
 * Only the bottom 12 lines count, and only a line that reads as an error: one that starts with an
 * error mark (✗ ⚠ × ■ ⎿ !) or word (Error, Fatal, Failed), says "error:" or "(HTTP 5xx)", or opens
 * with one of the agents' own unmistakable messages ("You are not logged in", "Your credit balance
 * is too low"); the line after such a line counts too, for an error wrapped over two lines. Your
 * own lines (">", "❯", "›") never count, so a conversation about rate limits shows no banner. A
 * crash (a panic, a traceback, a fatal error) counts wherever it is in those lines.
 */
fun detectAgentError(text: String): String? = agentErrorLines(text)?.first

/** [detectAgentError]'s summary with the lines that named the error, or null. */
private fun agentErrorLines(text: String): Pair<String, List<String>>? {
    val all = text.lines().filter { it.isNotBlank() }.takeLast(12)
    // 2.2.13: the rows (indexes in `all`) that follow a blank row; a blank row always ends your message.
    val afterBlank = HashSet<Int>()
    run {
        val skip = (text.lines().count { it.isNotBlank() } - 12).coerceAtLeast(0)
        var n = 0; var blank = false
        for (r in text.lines()) { if (r.isBlank()) { blank = true; continue }; if (n >= skip && blank) afterBlank += n - skip; blank = false; n++ }
    }
    val found = linkedSetOf<String>()
    val lines = mutableListOf<String>()
    var carry = false
    var inYourTurn = false
    var prevLen = 0
    val screenWidth = text.lines().maxOfOrNull { it.trimEnd().length } ?: 0
    for ((idx, raw) in all.withIndex()) {
        // A row inside a box (a code view, a table) is the agent's content, never its error (1.4.2, from review).
        if (raw.trimStart().firstOrNull()?.let { it in "│┃|╭╰┌└├" } == true) { carry = false; inYourTurn = false; continue }
        val l = stripResultGutter(raw.trim().trim('│', '┃', '|', ' ').trim())
        // 2.2.13 (the user, 2026-12-03: "out of credits" typed by him raised a red card): a message of yours that wraps
        // continues on indented rows with no marker of their own; those rows are still yours, so "out of credits"
        // opening a wrapped row is not an error.
        // Only a row that is provably a wrap continuation counts: the row above reaches the screen's right edge
        // (the widest row on screen is the width) and the next word would not have fitted on it. A banner right
        // after a short user line ("> hello" then "  HTTP 429 Too Many Requests") is the agent's, not yours.
        val firstWord = l.substringBefore(' ').length
        // Round 3 (codex): a blank row ends your message, and a row that opens like a banner (a capital, a digit: "HTTP 429",
        // "402 Payment Required", "Out of credits") is never taken as the lowercase middle of your sentence.
        val continuesYours = inYourTurn && idx !in afterBlank && l.firstOrNull()?.isLowerCase() == true && YOUR_CONTINUATION.containsMatchIn(raw) && !RESULT_GUTTER.containsMatchIn(raw.trimStart()) &&
            !AGENT_GLYPH.containsMatchIn(raw.trimStart()) && prevLen + 1 + firstWord > screenWidth
        val mine = YOUR_LINE.containsMatchIn(l) || continuesYours
        inYourTurn = mine
        prevLen = raw.trimEnd().length
        val marked = !mine && (ERROR_MARK.containsMatchIn(l) || AGENT_OWN_ERROR.containsMatchIn(l) || ERROR_LEAD.containsMatchIn(l))
        var added = false
        if (marked || (carry && !mine)) for ((pattern, summary) in AGENT_ERRORS) if (pattern.containsMatchIn(l)) {
            // 2.2.0: llmproxy's own wording names it, so the notice can too.
            found += if (summary == NO_MODEL && l.contains("llmproxy", ignoreCase = true)) LLMPROXY_NO_MODEL else summary
            lines += l; added = true
        }
        // The next line continues an error only after a line that named one (1.4.2, from review).
        carry = marked && added
    }
    // A crash counts only when the shell's prompt is back at the bottom: the agent itself is gone
    // (1.4.2, from review: a traceback the agent shows from your program is not its crash).
    // The shell is back only when the screen's own last line is its prompt (1.4.2, from review);
    // the crash itself is looked for outside boxes.
    val rows = all.filter { r -> r.trimStart().firstOrNull()?.let { it in "│┃|╭╰┌└├" } != true }.map { it.trim() }
    if (all.lastOrNull()?.trim()?.let { SHELL_PROMPT.containsMatchIn(it) } == true &&
        rows.dropLast(1).any { r -> !YOUR_LINE.containsMatchIn(r) && AGENT_CRASHES.any { (p, _) -> p.containsMatchIn(r) } }) {
        found += "the agent crashed"; found += "the agent exited"
    }
    return found.takeIf { it.isNotEmpty() }?.let { it.joinToString("; ") to lines }
}

/** 2.2.0: llmproxy's "No 'flagship' models are currently available" and "No model currently qualifies". */
private val MODEL_UNAVAILABLE = Regex("""\bNo '[^']{1,80}' models? (?:is|are) currently available\b|\bNo model currently qualifies\b""", RegexOption.IGNORE_CASE)
internal const val NO_MODEL = "no model is available for this tier right now"
internal const val LLMPROXY_NO_MODEL = "llmproxy has no available model for this tier right now"

/**
 * An agent's error as its own card in the chat (2.2.0, the user: "a different kind of card not a
 * question card in the pane chat view that I can acknowledge and clear"). Never a question: no
 * choices and no keys. [identity] is what acknowledging it keys on, with the server, pane and
 * session, so the same error stays cleared and a new one shows again. [retryText] is the user's
 * message right above OpenCode's failed turn, read from the screen; the app resends it only when
 * it is the message the phone itself sent there. [message] is the agent's own text, when the app
 * read it whole.
 */
data class AgentErrorNotice(
    val title: String,
    val summary: String,
    val message: String?,
    val identity: String,
    val retryText: String? = null,
    val modelUnavailable: Boolean = false,
    /** Whether the agent's own model picker is a safe next step (OpenCode's /models, through the model dialog). */
    val switchModel: Boolean = false,
)

/** OpenCode's turn footer under each reply: "Build · <model> · 1m 25s", "Plan · <model> · 5.4s · 37.7 tok/s". */
private val OPENCODE_TURN_FOOTER = Regex("""^[A-Z][\w-]*\s+·\s+.+\s+·\s+(?:\d+h\s*)?(?:\d+m\s*)?\d+(?:\.\d+)?s(?:\s+·.*)?$""")

/** OpenCode's failed turn: its error text, the user's message above it (when wholly on screen) and its footer. */
internal class OpenCodeTurnError(val message: String, val userText: String?, val footer: String)

/**
 * OpenCode's error after a failed turn (2.2.0): in a session, right above the input box, the turn
 * footer ("Build · <model> · 1m 25s") under a paragraph that starts "Error: ", drawn in the
 * transcript, not as a dialog or a toast, so no key removes it. Rows are cut at the width of the
 * box's "╹▀▀▀" edge, so OpenCode's sidebar is not read into the error. Null for anything else.
 */
internal fun openCodeTurnError(screen: String): OpenCodeTurnError? {
    val rows = stripAnsi(screen).lines().map { it.replace("\r", "").trimEnd() }.takeLast(80)
    val tail = rows.takeLast(20)
    val modeInTail = openCodeComposerMode(tail)
    if (modeInTail < 1) return null
    val mode = rows.size - tail.size + modeInTail
    val bar = rows[mode].indexOfFirst { it == '┃' || it == '│' }
    if (bar < 0) return null
    val edge = rows.subList(mode + 1, rows.size).firstOrNull { it.trimStart().startsWith("╹") }
    val width = edge?.let { it.lastIndexOf('▀') + 1 }?.takeIf { it > bar + 1 } ?: Int.MAX_VALUE
    fun cut(r: String) = if (r.length > width) r.substring(0, width) else r
    fun boxRow(r: String) = r.length > bar && (r[bar] == '┃' || r[bar] == '│') && r.substring(0, bar).isBlank()
    var i = mode
    while (i > 0 && boxRow(rows[i - 1])) i--
    i--
    while (i >= 0 && cut(rows[i]).isBlank()) i--
    if (i < 0 || boxRow(rows[i])) return null
    val footer = cut(rows[i]).trim()
    if (!OPENCODE_TURN_FOOTER.matches(footer)) return null
    i--
    while (i >= 0 && cut(rows[i]).isBlank()) i--
    val end = i
    while (i >= 0 && cut(rows[i]).isNotBlank() && !boxRow(rows[i])) i--
    val start = i + 1
    // The paragraph's first row must be on screen, with something read above it.
    if (start > end || start == 0) return null
    val block = (start..end).map { cut(rows[it]).trim() }
    if (!block.first().startsWith("Error: ")) return null
    // The user's message: OpenCode's box of "┃" rows above the reply, only when its top is on screen too.
    while (i >= 0 && cut(rows[i]).isBlank()) i--
    var userText: String? = null
    if (i >= 0 && boxRow(rows[i])) {
        val bottom = i
        while (i >= 0 && boxRow(rows[i])) i--
        if (i >= 0) userText = (i + 1..bottom).map { cut(rows[it]).substring(bar + 1).trim() }
            .filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { null }
    }
    return OpenCodeTurnError(block.joinToString(" "), userText, footer)
}

/**
 * The error card for [screen], or null (2.2.0). OpenCode's failed turn is read whole, with its
 * text; any other error [detectAgentError] finds gets its summary. A crash, a sign-in or a full
 * context offers no retry: only the terminal.
 */
fun agentErrorNotice(screen: String, agent: String?, agentName: String): AgentErrorNotice? {
    val plain = stripAnsi(screen)
    if (isOpenCode(agent)) openCodeTurnError(plain)?.let { e ->
        val noModel = MODEL_UNAVAILABLE.containsMatchIn(e.message)
        val llmproxy = noModel && e.message.contains("llmproxy", ignoreCase = true)
        val summary = when {
            llmproxy -> LLMPROXY_NO_MODEL
            noModel -> NO_MODEL
            else -> AGENT_ERRORS.firstOrNull { it.first.containsMatchIn(e.message) }?.second ?: "its last turn failed"
        }
        return AgentErrorNotice(
            title = when { llmproxy -> "llmproxy: no model available"; noModel -> "$agentName: no model available"; else -> "$agentName error" },
            summary = summary, message = e.message,
            identity = listOf("opencode-turn", e.footer, e.message, e.userText.orEmpty()).joinToString("\n"),
            retryText = e.userText, modelUnavailable = noModel, switchModel = true,
        )
    }
    val (why, lines) = agentErrorLines(plain) ?: return null
    val noModel = why.contains(NO_MODEL) || why.contains(LLMPROXY_NO_MODEL)
    return AgentErrorNotice(
        title = if (why.contains(LLMPROXY_NO_MODEL)) "llmproxy: no model available" else "$agentName error",
        summary = why, message = null,
        identity = (listOf("screen", why) + lines).joinToString("\n"), modelUnavailable = noModel,
    )
}

/**
 * Up to three marks (a bullet, a gutter, a glyph) before an error that opens a row. 2.2.18 (the user, 2026-12-16: "Sometimes
 * a false usage-limit card appears"): never a quote mark, so a row of the agent's prose that opens by quoting an error
 * (`"usage limit reached" is the card's summary`) is not that error.
 */
private const val LEAD_MARKS = """^[^\w"'`“”‘’«»]{0,3}"""

/** A line that opens with an error itself: "Rate limit exceeded", "429 Too Many Requests", "503 Service Unavailable" (1.4.2, from review). */
private val ERROR_LEAD = Regex("""$LEAD_MARKS(Rate limit (exceeded|reached)|429 Too Many Requests|Too Many Requests|5\d\d (Internal Server Error|Service Unavailable|Bad Gateway|Gateway Time-?out)|402 Payment Required|Usage limit (reached|exceeded)|Out of credits|Insufficient (credits|balance)|Connection (lost|reset|refused|closed))\b""", RegexOption.IGNORE_CASE)

/** Your own lines: the echo of what you typed, or the input box. */
private val YOUR_CONTINUATION = Regex("""^\s{2,}\S""")
/** A row that opens one of the agent's own items (Claude's "●", codex and omp's "•", an error mark): never a continuation of your message. */
private val AGENT_GLYPH = Regex("""^(●|•|✗|⚠|×|✖|❌|■|‼|!|⏺|✻|✢)""")
private val YOUR_LINE = Regex("""^(>|❯|›|»)(\s|$)""")
/**
 * A line that is an error itself. 2.2.13 (the user, 2026-12-01: a red quota card on a Claude pane that was fine): Claude
 * Code's "⎿" is the gutter of every tool result, not an error mark, so a result row is judged by what follows it
 * ([stripResultGutter]); and "Error:" counts only near the start of the line ("Error: …", "API Error: …",
 * "stream error: …"), never inside quoted text such as "'reason': 'quota or rate-limit error: │ 402│…'".
 * Round 2 (codex review): a protocol status that opens the row is still an error ("HTTP 429", "HTTP/2 429",
 * "status 429", after the gutter too), while "status 4xx" inside a sentence ("expected status 429, got 200") is not.
 */
private val ERROR_MARK = Regex("""^(✗|⚠|×|✖|❌|■|‼|!)|$LEAD_MARKS(Error|ERROR|Fatal|FATAL|fatal|Failed|FAILED|error)\b|$LEAD_MARKS(?:[\w.-]+ ){0,2}[Ee]rror:|\((HTTP|status) [45]\d\d\)|$PROTOCOL_STATUS_ROW""")
/** A row that opens with an HTTP status: "HTTP 429", "HTTP/2 429 Too Many Requests", "HTTP/1.1 402", "status 429". */
private const val PROTOCOL_STATUS_ROW = """$LEAD_MARKS(?:HTTP(?:/\d(?:\.\d)?)?|status)\s+[45]\d\d\b"""
/** Claude Code's tool-result gutter ("  ⎿  …"), dropped before a row is judged. */
private val RESULT_GUTTER = Regex("""^⎿\s*""")
private fun stripResultGutter(line: String) = line.replace(RESULT_GUTTER, "")

/**
 * 2.2.13: an HTTP status [codes] as an error states it: after "HTTP", "status", "code" or "error" ("Error: 402",
 * "API Error: 429"), at the start of the line ("429 Too Many Requests"), or in parentheses ("Rate limited (429)");
 * never a bare number such as a line number ("│ 402│", "Read 402 lines").
 */
private fun httpStatus(codes: String) =
    """(?:$LEAD_MARKS(?:[\w.-]+ ){0,2}[Ee]rror\W{0,3}|$LEAD_MARKS(?:HTTP(?:/\d(?:\.\d)?)?|status|code)\W{0,3}|$LEAD_MARKS|\()(?:$codes)\b(?!\s*(?:lines?|rows?|bytes?|files?|items?|of)\b)"""
/** Messages the agents print on their own line (from their programs' strings, 2026-11-14). */
private val AGENT_OWN_ERROR = Regex("""$LEAD_MARKS(You are not logged in|You're not logged in|Not logged in|Please (log|sign) in|Your credit balance is too low|Quota exceeded|Grok is temporarily overloaded|prompt is too long:|Context window exceeded|Compaction failed|Rate limited|Too Many Requests|Service Unavailable|Internal Server Error|Bad Gateway|Token refresh failed|Invalid .{0,40}credentials|Billing error|You've hit your usage limit|Claude usage limit reached|A network error occurred|No model currently qualifies|No '[^']{1,80}' models? (?:is|are) currently available)""", RegexOption.IGNORE_CASE)

private val AGENT_ERRORS = listOf(
    MODEL_UNAVAILABLE to NO_MODEL,
    Regex("""✗\s*Compaction|[Cc]ompaction failed|failed to (start )?compact|compaction:?error|compaction_failed""") to "compaction failed",
    Regex("""\bAll \d+ .{0,80}candidate\(?s?\)? failed""") to "every model candidate failed",
    // omp and pi on the llmproxy stack: "Error: Retry budget exhausted after 10 retries: 502 ...".
    Regex("""Retry budget exhausted|Retry failed after \d+ attempts""", RegexOption.IGNORE_CASE) to "retries exhausted",
    Regex("""Rate limit(ed| exceeded| reached| error)?\b|rate[-_ ]limited|rate_limit_error|${httpStatus("429")}|Too Many Requests|resource.?exhausted|MODEL_CAPACITY_(EXHAUSTED|EXCEEDED)""", RegexOption.IGNORE_CASE) to "model rate-limited",
    Regex("""usage limit|hit your (usage )?limit|quota (exceeded|exhausted)|QuotaExceeded|limit reached.{0,40}reset|insufficient_quota|exceeded your current quota|message quota exceeded""", RegexOption.IGNORE_CASE) to "usage limit reached",
    Regex("""credit balance is too low|out of credits|insufficient (credits?|balance|funds)|${httpStatus("402")}|Payment Required|Billing error|billing_block""", RegexOption.IGNORE_CASE) to "out of credits",
    Regex("""API Error:?\s*(\d{3}|Overloaded|Request rejected|Connection)""") to "API error",
    Regex("""\b(Provider|Upstream) error|upstream_error|provider returned an? error|Last upstream error|\b5\d\d\b.{0,30}(error|server|gateway|unavailable)|\b(status|HTTP) 5\d\d\b|Internal Server Error|Service Unavailable|Bad Gateway|temporarily unavailable""", RegexOption.IGNORE_CASE) to "provider error",
    Regex("""\b[Oo]verloaded\b|overloaded_error|serverOverloaded""") to "model overloaded",
    Regex("""network error|connection (lost|reset|refused|closed|timed out)|ECONNRESET|ECONNREFUSED|ETIMEDOUT|ENOTFOUND|fetch failed|socket hang up|could not resolve host""", RegexOption.IGNORE_CASE) to "connection lost",
    Regex("""not logged in|please (log|sign) ?in|/login\b|re-?authenticate|log ?in again|token (has )?expired|token_expired|invalid (api[_ ]?key|credentials)|\bunauthori[sz]ed\b|${httpStatus("401|403")}|\bforbidden\b|authentication failed""", RegexOption.IGNORE_CASE) to "signed out or not allowed",
    Regex("""context (window|length) (exceeded|exceeds|is full|limit)|exceeds the context window|prompt is too long|maximum context length|context_length_exceeded|too many tokens""", RegexOption.IGNORE_CASE) to "context window full",
)

/** A crash: these read as one on their own (a panic, a traceback, a fatal error). */
private val AGENT_CRASHES = listOf(
    Regex("""thread '.{1,40}' panicked at|Traceback \(most recent call last\)|Segmentation fault|core dumped|^Killed$|FATAL ERROR:|Unhandled(Promise)?Rejection|unhandled exception|uncaught exception""", RegexOption.IGNORE_CASE) to "the agent crashed",
)

/** A shell's prompt: "tester@host:~/work$", "user@devbox2:~ %" (a bare "$" is too easily something else). */
private val SHELL_PROMPT = Regex("""^[\w.-]+@[\w.-]+(:\S*)?\s?[$#%]\s*$""")

/**
 * 2.2.7: the keys that interrupt a turn, per agent, as each program's own screen names them: Esc
 * for most ("esc to interrupt": Claude Code, Codex, Copilot "Esc to stop", Antigravity, Vibe, pi,
 * Oh My Pi, Muse Code); Esc twice for OpenCode (one Esc only arms "esc again to interrupt");
 * Ctrl+C where Esc means something else or nothing (Grok's footer: "Ctrl+c:cancel ·
 * Esc:scrollback"; Kiro; Hermes). Sent once, in one command.
 */
internal fun stopKeys(agent: String?): List<String> = when (ruleAgent(agent)) {
    "hermes", "grok", "kiro", "kiro-cli" -> listOf("ctrl+c")
    "opencode" -> listOf("esc", "esc")
    else -> listOf("esc")
}

/** OpenCode by its own name, or a named launch of it ("opencode-<name>", such as one with its own config). */
internal fun isOpenCode(agent: String?): Boolean = agent?.lowercase()?.let { it == "opencode" || it.startsWith("opencode-") } == true

/** The name the per-agent rules (panels, model footer, sessions) key on: "opencode" for any [isOpenCode] agent. */
internal fun ruleAgent(agent: String?): String? = if (isOpenCode(agent)) "opencode" else agent?.lowercase()

private val OPENCODE_DRAWER_TABS = Regex("""\bSubagents\b.*\bShell\b.*\bTerminals\b""", RegexOption.IGNORE_CASE)
private val OPENCODE_DRAWER_FOOTER = Regex("""\besc\b.*\bshow inactive\s+ctrl\+a\s+tabs\b""", RegexOption.IGNORE_CASE)

/** This drawer owns keyboard input, but offers no approval or question choices. */
internal fun openCodeBackgroundDrawer(agent: String?, screen: String): Boolean {
    if (!isOpenCode(agent)) return false
    val rows = stripAnsi(screen).lineSequence().filter { it.any(Char::isLetterOrDigit) }.toList().takeLast(20)
    return rows.lastOrNull()?.let(OPENCODE_DRAWER_FOOTER::containsMatchIn) == true &&
        rows.dropLast(1).any(OPENCODE_DRAWER_TABS::containsMatchIn)
}

internal val OPENCODE_COMMANDS = Regex("""\bctrl\+p\s+commands\b""", RegexOption.IGNORE_CASE)

/** OpenCode's getting-started panel occupies a fixed right column, even during a modal. */
internal fun openCodeGettingStartedColumn(plain: String): String {
    val rows = plain.lines()
    val marker = "⬖ Getting started"
    val title = rows.takeLast(42).indexOfLast { row ->
        row.indexOf(marker) >= 40 && row.substringAfter(marker).trim() == "✕"
    }
    if (title < 0) return plain
    val tail = rows.takeLast(42)
    val edge = displayColumn(tail[title], tail[title].indexOf(marker)) - 3
    fun partition(row: String): Pair<String, String> {
        var at = 0
        var col = 0
        while (at < row.length && col < edge) {
            val char = row.codePointAt(at)
            col = advanceDisplayColumn(col, char)
            at += Character.charCount(char)
        }
        return row.take(at) to row.drop(at).trim()
    }
    if (tail.drop(title + 1).take(14).none { partition(it).second.matches(Regex("""Connect provider\s+/connect""")) })
        return plain
    val offset = rows.size - tail.size
    return rows.mapIndexed { i, row ->
        if (i < offset + title) row else {
            val (left, right) = partition(row)
            if (left.takeLast(2).all(Char::isWhitespace) &&
                (right.isNotEmpty() || row.length >= left.length)) left.trimEnd() else row
        }
    }.joinToString("\n")
}
private val OPENCODE_MODE = Regex("""^[┃│]\s+(Build|Plan)(?:\s+·)?\s+[^┃│]+[┃│]?.*$""")
private val OPENCODE_EMPTY_HINT = Regex("""^\s*[┃│]\s+Ask anything(?:\.\.\.|…)\s*(?:[┃│].*)?$""")
private val OPENCODE_SLASH_QUERY = Regex("""^/[\w.-]*$""")
private val OPENCODE_SLASH_OPTION = Regex("""^\s*[┃│▏▎]\s+/[\w.-]+(?:\s{2,}\S.*| Exit the app\s*[┃│]?)$""")

/** The slash list is drawn directly above OpenCode's composer, at the same left rail. */
private fun openCodeSlashMenu(rows: List<String>, mode: Int, bar: Int, width: Int): Boolean {
    val textRow = mode - 2
    val query = rows[textRow].take(width).drop(bar + 1).trim()
    if (!OPENCODE_SLASH_QUERY.matches(query)) return false
    val option = (textRow - 1 downTo maxOf(0, textRow - 4)).firstOrNull { i ->
        val row = rows[i].take(width).trimEnd()
        row.isNotBlank() && row.trim() !in setOf("┃", "│") && !row.trimStart().startsWith("└")
    } ?: return false
    val row = rows[option].take(width).trimEnd()
    if (row.indexOfFirst { !it.isWhitespace() } != bar) return false
    return OPENCODE_SLASH_OPTION.matches(row)
}

/** The normal OpenCode composer draws model/mode above its commands footer, not modal controls. */
internal fun openCodeComposerMode(rows: List<String>): Int {
    val footer = openCodeFooterRow(rows)
    if (footer < 1 || !OPENCODE_COMMANDS.containsMatchIn(rows[footer])) return -1
    return (footer - 1 downTo maxOf(0, footer - 3)).firstOrNull { i ->
        OPENCODE_MODE.matches(rows[i].trim()) && rows.subList(i + 1, footer).all {
            it.isBlank() || it.trimStart().startsWith("╹")
        }
    } ?: -1
}

/**
 * Strips the validated right sidebar column from a dialog frame's rows in place. A dialog hides
 * the composer, so [openCodeChatColumn] cannot find its edge; instead the column comes from the
 * sidebar's own validated label ("Context" with tokens/% used under it, or "MCP" with a bullet
 * under it), and stripping proceeds only when every frame row has a whitespace gap before that
 * column, so dialog text is never cut.
 */
private fun stripOpenCodeDialogSidebar(rows: MutableList<String>) {
    fun splitAtWidth(row: String, width: Int): Int {
        var column = 0
        var i = 0
        while (i < row.length && column < width) {
            val codePoint = row.codePointAt(i)
            column = advanceDisplayColumn(column, codePoint)
            i += Character.charCount(codePoint)
        }
        return i
    }
    fun rightOf(row: String, width: Int) = row.drop(splitAtWidth(row, width)).trim()
    val tokens = Regex("""[0-9][0-9,.]* tokens""")
    val used = Regex("""[0-9][0-9,.]*% used""")
    fun sidebarWidth(label: String, validate: (Int, Int) -> Boolean): Int? {
        for ((idx, row) in rows.withIndex()) {
            val trimmed = row.trimEnd()
            if (!trimmed.endsWith(label)) continue
            val at = trimmed.length - label.length
            if (at > 0 && !trimmed[at - 1].isWhitespace()) continue
            val col = displayColumn(row, at)
            if (col < 30) continue
            if (validate(idx, col)) return col
        }
        return null
    }
    val width = sidebarWidth("Context") { idx, col ->
        val tail = rows.drop(idx + 1).take(3).map { rightOf(it, col) }
        tail.any(tokens::matches) && tail.any(used::matches)
    } ?: sidebarWidth("MCP") { idx, col ->
        rows.drop(idx + 1).take(3).any { rightOf(it, col).startsWith("• ") }
    } ?: return
    // Shared whitespace gap: no frame row may carry dialog text right up to the sidebar column.
    for (r in rows) {
        if (!r.trimStart().startsWith("┃")) continue
        val at = splitAtWidth(r, width)
        if (at >= r.length) continue
        if (r[at] == ' ' || r[at - 1] == ' ') continue
        return
    }
    for (i in rows.indices) rows[i] = rows[i].take(splitAtWidth(rows[i], width)).trimEnd()
}

/** 2.3.5: a dialog's rows without OpenCode's sidebar beside them, for a reader of the [plain] screen itself. */
internal fun withoutOpenCodeSidebar(plain: String): String =
    openCodeGettingStartedColumn(plain).lines().toMutableList().also(::stripOpenCodeDialogSidebar).joinToString("\n")

/** Strip the right column only from a session frame whose composer and sidebar both identify it. */
internal fun openCodeChatColumn(screen: String): String {
    val rows = stripAnsi(screen).lines()
    val tail = rows.takeLast(20)
    val mode = openCodeComposerMode(tail)
    if (mode < 0) return screen
    val edge = tail.drop(mode + 1).firstOrNull { it.trimStart().startsWith("╹▀") } ?: return screen
    val end = edge.lastIndexOf('▀') + 1
    val width = displayColumn(edge, end)
    if (width < 30 || edge.substring(end).isNotBlank()) return screen

    fun split(row: String): Int {
        var column = 0
        var i = 0
        while (i < row.length && column < width) {
            val codePoint = row.codePointAt(i)
            column = advanceDisplayColumn(column, codePoint)
            i += Character.charCount(codePoint)
        }
        return i
    }

    val columns = rows.map { row -> split(row).let { row.take(it) to row.drop(it).trim() } }
    val sidebar = columns.map { it.second }
    val context = sidebar.indexOf("Context")
    val usage = Regex("""[0-9][0-9,.]*% used""")
    val tokens = Regex("""[0-9][0-9,.]* tokens""")
    val hasContext = context >= 0 && sidebar.drop(context + 1).take(3).any(tokens::matches) &&
        sidebar.drop(context + 1).take(3).any(usage::matches)
    val mcp = sidebar.indexOf("MCP")
    val hasMcp = mcp >= 0 && sidebar.drop(mcp + 1).take(3).any { it.startsWith("• ") }
    return if (hasContext || hasMcp) columns.joinToString("\n") { it.first } else screen
}

/** A positively identified empty composer, required before typing despite stale blocked metadata. */
internal fun openCodeEmptyComposer(screen: String): Boolean {
    val rows = stripAnsi(screen).lines().takeLast(20)
    val mode = openCodeComposerMode(rows)
    if (mode < 1) return false
    return (mode - 1 downTo maxOf(0, mode - 4)).any { i ->
        OPENCODE_EMPTY_HINT.matches(rows[i]) && rows.subList(i + 1, mode).all {
            it.isBlank() || it.trim().let { row -> row == "┃" || row == "│" }
        }
    }
}

/**
 * OpenCode's box with nothing typed in it inside a session (2.1.5, the user: "herdrdroid couldn't send
 * the other OpenCode the cross server info 5 times"). There OpenCode shows no placeholder: the box is
 * its top padding row, its one text row and a gap row, all a bare "┃", over the "Build · <model>"
 * row. The rows are cut at the width of the box's "╹▀▀▀" bottom edge, so OpenCode's sidebar beside
 * it is not read as typing. Typed text fills the text row, and a draft of line feeds makes the box
 * taller, so either one is not empty. Spaces typed alone can't be seen on the screen. On the home
 * screen the text row shows OpenCode's "Ask anything… \"<example>\"" placeholder, which counts as
 * empty only when it is drawn wholly in grey or faint, on a read with styles.
 */
internal fun openCodeSessionComposerEmpty(screen: String): Boolean {
    val rawRows = screen.lines().map { it.replace("\r", "") }.takeLast(40)
    val rows = rawRows.map { it.replace(ANSI_SEQ, "") }
    return openCodeBoxEmpty(rawRows, rows, openCodeComposerMode(rows))
}

private val OPENCODE_SHELL_MODE = Regex("""^\s*[┃│]\s+Shell(?:\s{2,}.*|\s*)$""")

/** 2.2.20: what OpenCode's box holds while it is in its shell mode ("┃  Shell" under it, "esc exit shell mode" in the footer), "" when it is empty; null in another mode. */
internal fun openCodeShellText(screen: String): String? {
    val rawRows = screen.lines().map { it.replace("\r", "") }.takeLast(40)
    val rows = rawRows.map { it.replace(ANSI_SEQ, "") }
    val mode = rows.indexOfLast { OPENCODE_SHELL_MODE.matches(it) }
    if (mode < 0 || rows.drop(mode + 1).none { "exit shell mode" in it }) return null
    if (openCodeBoxEmpty(rawRows, rows, mode)) return ""
    val bar = rows[mode].indexOfFirst { it == '┃' || it == '│' }
    val width = rows.drop(mode + 1).firstOrNull { it.trimStart().startsWith("╹") }?.let { it.lastIndexOf('▀') + 1 } ?: rows[mode].length
    return rows.take(mode).takeLastWhile { it.getOrNull(bar) == rows[mode][bar] && it.take(bar).isBlank() }
        .joinToString("\n") { it.take(width).drop(bar + 1).trim() }.trim().ifEmpty { "\u2026" }
}

/** The box over the row [mode], as [openCodeSessionComposerEmpty] describes it. */
private fun openCodeBoxEmpty(rawRows: List<String>, rows: List<String>, mode: Int): Boolean {
    if (mode < 3) return false
    val bar = rows[mode].indexOfFirst { it == '┃' || it == '│' }
    val edge = rows.subList(mode + 1, rows.size).firstOrNull { it.trimStart().startsWith("╹") } ?: return false
    val width = edge.lastIndexOf('▀') + 1
    if (bar < 0 || width <= bar + 1 || edge.indexOf('╹') != bar) return false
    fun inBox(r: String) = r.length > bar && r[bar] == rows[mode][bar] && r.substring(0, bar).isBlank()
    var top = mode
    while (top > 0 && inBox(rows[top - 1])) top--
    if (mode - top != 3) return false
    // The text row may show OpenCode's own placeholder, drawn wholly in grey (home screen).
    fun empty(i: Int): Boolean {
        val text = rows[i].take(width).drop(bar + 1)
        if (text.isBlank()) return true
        if (i != mode - 2 || !OPENCODE_PLACEHOLDER.matches(text.trim())) return false
        val chars = styledChars(rawRows[i])
        if (chars.joinToString("") { it.ch.toString() } != rows[i]) return false
        return chars.subList(bar + 1, minOf(width, chars.size)).all { it.ch.isWhitespace() || it.grey || it.faint }
    }
    return (top until mode).all(::empty)
}
/**
 * 2.2.8: the text typed in OpenCode's box, read the way [openCodeSessionComposerEmpty] finds the box
 * (the "Build · <model>" row, its bar column and its bottom edge), or null when the box is empty,
 * shows only its grey placeholder, has an open slash list, or isn't found. Only the box's own
 * columns count. A draft of more than one row makes the box taller.
 */
internal fun openCodeComposerDraft(screen: String): String? {
    val rawRows = screen.lines().map { it.replace("\r", "") }.takeLast(40)
    val rows = rawRows.map { it.replace(ANSI_SEQ, "") }
    val mode = openCodeComposerMode(rows)
    if (mode < 3) return null
    val bar = rows[mode].indexOfFirst { it == '┃' || it == '│' }
    val edge = rows.subList(mode + 1, rows.size).firstOrNull { it.trimStart().startsWith("╹") } ?: return null
    val width = edge.lastIndexOf('▀') + 1
    if (bar < 0 || width <= bar + 1 || edge.indexOf('╹') != bar) return null
    if (openCodeSlashMenu(rows, mode, bar, width)) return null
    fun inBox(r: String) = r.length > bar && r[bar] == rows[mode][bar] && r.substring(0, bar).isBlank()
    var top = mode
    while (top > 0 && mode - top <= MAX_DRAFT_ROWS && inBox(rows[top - 1])) top--
    if (mode - top < 3) return null
    if (openCodeSessionComposerEmpty(screen)) return null
    val text = (top until mode).map { i ->
        val cut = rows[i].take(width).drop(bar + 1)
        // The grey placeholder on the home screen is no text.
        if (OPENCODE_PLACEHOLDER.matches(cut.trim())) {
            val chars = styledChars(rawRows[i])
            val plain = chars.joinToString("") { it.ch.toString() } == rows[i]
            if (plain && chars.subList(bar + 1, minOf(width, chars.size)).all { it.ch.isWhitespace() || it.grey || it.faint }) "" else cut.trim()
        } else cut.trim()
    }.joinToString("\n").trim('\n', ' ')
    return text.ifBlank { null }
}

/**
 * OpenCode's composer placeholder (the 2026-11-30 binary, table `uu`): "Ask anything" with one of its three normal examples,
 * or "Run a command" with one of its three shell examples (shell mode), each with `...` or an ellipsis; the bare words
 * show too. Any other quoted text is typing.
 */
private val OPENCODE_PLACEHOLDER = Regex(
    """^(?:Ask anything(?:\.\.\.|\u2026)(?: "(?:Fix a TODO in the codebase|What is the tech stack of this project\?|Fix broken tests)")?""" +
        """|Run a command(?:\.\.\.|\u2026)(?: "(?:ls -la|git status|pwd)")?)$""",
)

/**
 * An OpenCode box with nothing typed in it, on the home screen (its grey placeholder) or in a session
 * (2.1.5). Only [openCodeSessionComposerEmpty] decides: the older [openCodeEmptyComposer] ignores
 * colour, so the words "Ask anything…" typed in a session box would read as empty (Grok's review).
 */
internal fun openCodeComposerEmpty(screen: String): Boolean = openCodeSessionComposerEmpty(screen)

private val OPENCODE_WEB_SEARCH_FOOTER =
    Regex("""^↑/?↓\s+select\s+enter\s+submit\s+esc\s+dismiss$""", RegexOption.IGNORE_CASE)

private val OPENCODE_PERMISSION_TITLE = Regex("""^(?:△\s+)?(?:Permission required|Reject permission)$""")
private val OPENCODE_PERMISSION_BUTTONS = Regex("""(Allow once)\s{3,}(?:(Always allow)\s{3,})?(Reject)$""")
private val OPENCODE_PERMISSION_HINT = Regex("""(?:⇆|←→)\s+select\s+enter\s+confirm$""")
/** OpenCode 2.3.2 puts its fullscreen toggle ("ctrl+f fullscreen", "ctrl+f minimize") before "⇆ select" (2.1.2). */
private val OPENCODE_PERMISSION_FULLSCREEN = Regex("""(?:^|\s+)(?:\S+\s+)?(?:fullscreen|minimize)$""")

private val OPENCODE_PERMISSION_GUTTER = Regex("""^ *[┃│|]""")
private val OPENCODE_BACKGROUND_HINT =
    Regex("""^\s*Press ctrl\+b to move running work to the background\s*$""", RegexOption.IGNORE_CASE)
private val OPENCODE_TOOL_SPINNER = Regex("""^ *[┃│] +[⠁-⣿] +\S""")
private val OPENCODE_INLINE_TOOL_SPINNER = Regex("""^ +[⠁-⣿] +\S""")

/** The native running-tool footer, optionally followed by OpenCode's empty composer. */
internal fun openCodePermissionRan(screen: String): Boolean {
    val rows = stripAnsi(screen).lines().takeLast(20)
    val mode = openCodeComposerMode(rows)
    if (mode >= 3 && (openCodeSessionComposerEmpty(screen) || openCodeEmptyComposer(screen))) {
        val hint = (mode - 4 downTo maxOf(0, mode - 7)).firstOrNull { rows[it].isNotBlank() } ?: return false
        if (!OPENCODE_BACKGROUND_HINT.matches(rows[hint])) return false
        val spinner = (hint - 1 downTo maxOf(0, hint - 4)).firstOrNull { rows[it].isNotBlank() } ?: return false
        return OPENCODE_INLINE_TOOL_SPINNER.containsMatchIn(rows[spinner]) &&
            rows[spinner].indexOfFirst { !it.isWhitespace() } == rows[hint].indexOfFirst { !it.isWhitespace() }
    }

    val hint = rows.indexOfLast { it.trim().trim('┃', '│').isNotBlank() }
    if (hint < 0 || !OPENCODE_BACKGROUND_HINT.matches(rows[hint])) return false
    val spinner = (hint - 1 downTo maxOf(0, hint - 12)).firstOrNull { OPENCODE_TOOL_SPINNER.containsMatchIn(rows[it]) }
        ?: return false
    val gutter = OPENCODE_PERMISSION_GUTTER.find(rows[spinner])?.value ?: return false
    return rows.subList(spinner + 1, hint).all {
        if (it.isBlank()) return@all true
        if (!it.startsWith(gutter)) return@all false
        val body = it.removePrefix(gutter).trim()
        !OPENCODE_PERMISSION_TITLE.matches(body) && !OPENCODE_PERMISSION_HINT.containsMatchIn(body)
    }
}

private fun joinOpenCodePermissionCommand(lines: List<String>): String = buildString {
    append(lines.first().trimEnd())
    lines.zipWithNext().forEach { (row, next) ->
        val left = row.trimEnd()
        val right = next.trimStart()
        // The native TUI can wrap after shell punctuation. Join the two split forms
        // seen in the pane, and keep other word boundaries separated.
        val optionSplit = left.endsWith(" -") && right.startsWith("-") && right.getOrNull(1)?.isLetter() == true
        val punctuationSplit = left.lastOrNull() in listOf('.', '-') && left.getOrNull(left.lastIndex - 1)?.isLetterOrDigit() == true &&
            right.firstOrNull()?.isLetterOrDigit() == true
        if (!optionSplit && !punctuationSplit) append(' ')
        append(right.trimEnd())
    }
}

internal fun detectOpenCodePermission(styled: String, text: String): Prompt? {
    fun clean(row: String) = row.replaceFirst(OPENCODE_PERMISSION_GUTTER, "").trim()
    val rows = text.lines()
    var footer = rows.indexOfLast { clean(it).isNotEmpty() }
    if (footer < 0) return null
    // A status row under the dialog ("~/dir  12K (6%)  ctrl+p commands") is not part of it (2.1.2).
    if (footer > 0 && rows[footer].none { it in "┃│" } && OPENCODE_COMMANDS.containsMatchIn(rows[footer]) &&
        OPENCODE_PERMISSION_HINT.find(clean(rows[footer])) == null) {
        footer = (footer - 1 downTo 0).firstOrNull { clean(rows[it]).isNotEmpty() } ?: return null
    }
    // A wider terminal can continue drawing the right sidebar below the permission
    // controls. Accept that trailing gutter row only when its text starts to the
    // right of the complete controls, never when there is later text in the dialog.
    var sidebarEdge: Int? = null
    var sidebarTextColumn: Int? = null
    if (footer > 0 && OPENCODE_PERMISSION_HINT.find(clean(rows[footer])) == null) {
        val candidate = (footer - 1 downTo maxOf(0, footer - 6)).firstOrNull {
            val control = clean(rows[it])
            val keyHint = OPENCODE_PERMISSION_HINT.find(control) ?: return@firstOrNull false
            val controls = control.substring(0, keyHint.range.first).trimEnd()
                .replace(OPENCODE_PERMISSION_FULLSCREEN, "").trimEnd()
            OPENCODE_PERMISSION_BUTTONS.matches(controls)
        }
        if (candidate != null) {
            val gutter = OPENCODE_PERMISSION_GUTTER.find(rows[candidate])?.value
            val controlsEnd = rows[candidate].trimEnd().length
            val below = rows.subList(candidate + 1, footer + 1)
            if (gutter != null && below.all { row ->
                    row.isBlank() || row.startsWith(gutter) &&
                        row.drop(gutter.length).indexOfFirst { !it.isWhitespace() }.let {
                            it < 0 || it + gutter.length > controlsEnd
                        }
                }) {
                footer = candidate
                sidebarEdge = controlsEnd
                sidebarTextColumn = below.mapNotNull { row ->
                    row.drop(gutter.length).indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 }
                        ?.plus(gutter.length)
                }.minOrNull()
            }
        }
    }
    // The proven sidebar can begin on the same row as the command or its context.
    // Strip across the column gap only; adjacent shell text keeps its original bytes.
    fun bodyRow(i: Int): String {
        val row = rows[i]
        val edge = sidebarEdge ?: return row
        if (edge >= row.length || !row[edge].isWhitespace()) return row
        val left = row.take(edge).trimEnd()
        val right = row.drop(edge).indexOfFirst { !it.isWhitespace() }
        val column = sidebarTextColumn ?: return row
        return if (right >= 0 && edge + right >= column && edge + right - left.length >= 4) left else row
    }
    fun cleanBody(i: Int) = clean(bodyRow(i))
    val control = clean(rows[footer])
    val hint = OPENCODE_PERMISSION_HINT.find(control) ?: openCodeClippedPermissionHint(rows, footer, control)
    val title = (footer downTo maxOf(0, footer - TALL_QUESTION_ROWS)).firstOrNull {
        OPENCODE_PERMISSION_TITLE.matches(clean(rows[it]))
    }?.takeIf { start ->
        footer - start <= 60 || (start until footer).all {
            OPENCODE_PERMISSION_GUTTER.containsMatchIn(rows[it]) && !OPENCODE_PERMISSION_HINT.containsMatchIn(rows[it])
        }
    }
    if (hint == null && (title == null || openCodePermissionRan(text))) return null
    // A shell command wrapped inside the dialog can start a row with ">" (">/dev/null 2>&1"): it is
    // the command being asked about, not an input row under the dialog (2.1.2).
    val command = title?.let { t -> (t + 1..footer).firstOrNull { cleanBody(it).startsWith("$ ") } }
    val commandEnd = command?.let { c -> (c + 1..footer).firstOrNull { cleanBody(it).isEmpty() } ?: (footer + 1) }
    if (title != null && agentWentOn((title + 1..footer).filter { command == null || it !in command until checkNotNull(commandEnd) }.map(::bodyRow))) return null
    val region = rows.subList(title ?: footer, footer + 1)
    val heading = title?.let { clean(rows[it]).removePrefix("△ ") } ?: "Permission required"
    fun review() = Prompt(heading, emptyList(), region = region.map(::clean), terminalReview = true,
        openCodePermission = true)
    if (title == null || heading != "Permission required" || hint == null) return review()
    val onFooter = clean(rows[footer]).substring(0, hint.range.first).trimEnd().replace(OPENCODE_PERMISSION_FULLSCREEN, "").trimEnd()
    // Narrow panes stack the hints under the buttons, with a blank row between them (2.3.2).
    val buttonRow = if (onFooter.isNotBlank() && onFooter.contains("Allow once")) footer
        else (footer - 1 downTo maxOf(0, footer - 2)).firstOrNull { clean(rows[it]).isNotEmpty() } ?: return review()
    if (buttonRow <= title) return review()
    val buttons = OPENCODE_PERMISSION_BUTTONS.find(if (buttonRow == footer) onFooter else clean(rows[buttonRow])) ?: return review()
    val body = (title + 1 until buttonRow).map(::cleanBody).filter(String::isNotEmpty)
    if (body.isEmpty() || body.any { '…' in it || "..." in it } || body.last().trim() in listOf("$", "# Shell command")) return review()
    val bodyCommandEnd = commandEnd?.coerceAtMost(buttonRow)
    val details = if (command != null && bodyCommandEnd != null && bodyCommandEnd - command > 1) {
        // OpenCode word-wraps after punctuation as well as whitespace. The pane read can
        // omit row-end spaces, so a join could change an option or a path. Keep the complete
        // run in one code block with its original row boundaries, as in the terminal.
        val end = bodyCommandEnd
        val first = bodyRow(command)
        val gutter = first.substringBefore("$ ")
        if (end > buttonRow || !gutter.matches(Regex("""^\s*[┃│|] +$""")) ||
            (end until buttonRow).any { cleanBody(it).isNotEmpty() }) return review()
        val continuation = (command + 1 until end).map(::bodyRow)
        if (continuation.any { !it.startsWith(gutter) || it.removePrefix(gutter).trimStart().startsWith("$ ") }) return review()
        val context = (title + 1 until command).map(::cleanBody).filter(String::isNotEmpty)
        val parsed = questionParts((listOf(heading) + context).map { QLine(it) })
        val commandLines = listOf(first.removePrefix(gutter).removePrefix("$ ")) + continuation.map { it.removePrefix(gutter) }
        val joined = commandLines.size >= 4
        val display = if (joined) joinOpenCodePermissionCommand(commandLines) else commandLines.joinToString("\n")
        val wrapNote = if (joined) "Wrapped lines were joined for display. Check Terminal for exact spacing."
            else "Line breaks follow the terminal display."
        parsed.copy(blocks = parsed.blocks + QBlock(QKind.COMMAND, display) + QBlock(QKind.TEXT, wrapNote))
    } else questionParts((listOf(heading) + body).map { QLine(it) })
    val labels = listOfNotNull(buttons.groups[1]?.value, buttons.groups[2]?.value, buttons.groups[3]?.value)
    val styledRow = styled.lines().getOrNull(buttonRow).orEmpty()
    val chars = styledChars(styledRow)
    val plain = chars.joinToString("") { it.ch.toString() }
    val fills = labels.map { label ->
        val at = plain.indexOf(label)
        if (at < 0 || plain.lastIndexOf(label) != at) null
        else chars.subList(at, at + label.length).map { it.background }.distinct().singleOrNull()
    }
    // OpenCode highlights with background color, not a glyph. Only trust a unique fill
    // against two matching unselected buttons; plain or ambiguous frames cannot approve.
    val focused = if (fills.size == 3 && fills.none { it == null } && fills.distinct().size == 2)
        fills.indexOfFirst { fill -> fills.count { it == fill } == 1 }.takeIf { it >= 0 }?.let { (it + 1).toString() }
        else openCodePermissionTwoButtonFocus(chars, fills)
    return Prompt(heading, labels.mapIndexed { i, label -> Choice(label, (i + 1).toString(), false) }, focused,
        escRejects = openCodePermissionEscRejects(control, hint), parts = details,
        horizontal = true, approvalIdentity = rows.subList(title, buttonRow).joinToString("\n"), openCodePermission = true).also { p ->
        // 2.2.12 (the user: a tap on OpenCode's permission said the question changed): the send guard reads the
        // dialog's own rows, the title down to the buttons, not the spinner, the background hint or the footer.
        p.dialogRows = DialogRows(rows.subList(title, buttonRow + 1).map(::cardRegionRow), emptyList())
    }
}
private val OPENCODE_WEB_SEARCH_OPTION = Regex("""^(?:[❯›>]\s*)?([1-3])[.]\s+(.+)$""")

private val OPENCODE_QUESTION_FOOTER = Regex("""(⇆\s+tab\s+)?(↑↓\s+select\s+)?enter\s+(submit|confirm|toggle)\s+esc\s+dismiss""")
private val OPENCODE_QUESTION_OPTION = Regex("""([1-9])\. (\S.*)""")
/** A checkbox in front of a multi-select option ("1. [ ] Docs", "1. [✓] Docs"), 2.3.2. */
private val OPENCODE_QUESTION_CHECKBOX = Regex("""^\[[ ✓]\]\s+""")
/** OpenCode 2.3.2's question form, in edit mode on its own answer row: "enter submit  esc close". */
private val OPENCODE_QUESTION_EDIT_FOOTER = Regex("""enter\s+submit\s+esc\s+close""")
private const val OPENCODE_CUSTOM = "Type your own answer"
private const val OPENCODE_FORM_CUSTOM = "opencode:form-custom"

/**
 * The rows of an OpenCode question frame with the pane's inset taken off (2.1.2): OpenCode 2.3.2
 * draws its dialogs two columns in from the pane edge ("  ┃  …"), v1.19.6 at the edge. [footer]
 * is the last row with text inside the border. A status row under the dialog
 * ("~/dir  12K (6%)  ctrl+p commands") is not part of it. Null when the bottom is no bordered frame.
 */
private class OpenCodeFrame(val rows: List<String>, val footer: Int, val offset: Int)

private fun openCodeQuestionRows(rows: List<String>): List<String> {
    val raw = rows.map(String::trimEnd).dropLastWhile(String::isBlank)
    val last = raw.lastOrNull() ?: return raw
    return if ('┃' !in last && OPENCODE_COMMANDS.containsMatchIn(last)) raw.dropLast(1).dropLastWhile(String::isBlank)
        else raw
}

private fun openCodeFrame(text: String): OpenCodeFrame? {
    val lines = text.lines()
    // A dialog shown beside OpenCode's sidebar hides the composer, so [openCodeChatColumn] does
    // not strip it. Strip the sidebar on raw rows before removing the frame inset so transcript
    // rows above the dialog and framed dialog rows share the same terminal column coordinates.
    val raw = openCodeQuestionRows(lines.takeLast(80)).toMutableList()
    stripOpenCodeDialogSidebar(raw)
    var last = raw.indexOfLast { it.trim() != "┃" }
    if (last < 0) return null
    val inset = raw[last].indexOf('┃')
    if (inset < 0 || raw[last].substring(0, inset).isNotBlank()) return null
    val pad = " ".repeat(inset)
    // Rows of another column (the transcript beside it) are not the frame's: mark them unusable.
    val rows = raw.map { if (it.startsWith("$pad┃")) it.substring(inset) else "\u0000$it" }.toMutableList()
    // 2.2.15 (the user: "It still doesn't render all questions"): on a narrow pane OpenCode wraps each footer
    // hint's word under its key ("↑↓ select  enter        esc dismiss" over "             submit"), so the
    // footer spans two rows and no footer matched. Put each wrapped word back after the key above it.
    if (last > 0) openCodeWrappedFooter(rows[last - 1], rows[last])?.let { rows[last - 1] = it; rows[last] = "┃"; last-- }
    // 2.2.13 (the user: OpenCode's question "says wait for a verified read" and never became a card): OpenCode
    // 2.4.3 draws the working folder at the right of the frame's last row, under the dialog's footer
    // hint ("┃      ~/dir"). Without the getting-started column (whose folder row is stripped with it)
    // that row was taken as the footer, so the question was never read. A row holding only a folder,
    // right of the gutter, directly under a footer hint is not the dialog's.
    val above = (last - 1 downTo 0).firstOrNull { rows[it].trim() != "┃" }
    if (above != null && OPENCODE_FOLDER_ROW.matches(rows[last]) && rows[above].startsWith("┃  ") &&
        rows[above].removePrefix("┃  ").let { OPENCODE_QUESTION_FOOTER.matches(it) || OPENCODE_QUESTION_EDIT_FOOTER.matches(it) }) last = above
    return OpenCodeFrame(rows, last, (lines.size - 80).coerceAtLeast(0))
}

/**
 * [upper] and [lower] joined when [lower] holds only the wrapped words of [upper]'s footer hints, each starting in
 * the column of a hint in [upper]; the joined row matches the question footer. Null otherwise.
 */
private fun openCodeWrappedFooter(upper: String, lower: String): String? {
    if (!upper.startsWith("┃  ") || !lower.startsWith("┃ ") || lower.isBlank()) return null
    val items = Regex("""\S+(?: \S+)*""").findAll(upper, 1).map { it.range.first to it.value }.toMutableList()
    val words = Regex("""\S+""").findAll(lower, 1).toList()
    if (words.isEmpty() || items.size < 2) return null
    for (w in words) {
        val i = items.indexOfFirst { it.first == w.range.first }
        if (i < 0) return null
        items[i] = items[i].first to items[i].second.let { v -> if (' ' in v) return null else "$v ${w.value}" }
    }
    val joined = "┃  " + items.joinToString("  ") { it.second }
    return joined.takeIf { OPENCODE_QUESTION_FOOTER.matches(it.removePrefix("┃  ")) }
}

/** OpenCode 2.4.3's folder row inside a dialog frame: the gutter, then only a folder far to the right. */
private val OPENCODE_FOLDER_ROW = Regex("""^┃ {20,}(?:~|…|/)\S*$""")

private fun openCodeFormTabs(row: String): List<String>? =
    row.removePrefix("┃  ").split(Regex("""\s{2,}""")).takeIf {
        row.startsWith("┃  ") && it.size in 3..7 && it.last() == "Submit" &&
            it.distinct().size == it.size && it.all(String::isNotBlank)
    }

internal fun clippedOpenCodeForm(text: String): Prompt? {
    val rows = openCodeQuestionRows(text.lines().takeLast(80))
    val box = rows.takeLastWhile { it.trimStart().startsWith("┃") }.map(String::trim)
    val title = box.indexOf("┃  Questions")
    if (title < 0 || box.getOrNull(title + 2)?.let(::openCodeFormTabs) == null ||
        box.none { it.removePrefix("┃  ").matches(OPENCODE_QUESTION_OPTION) }) return null
    return Prompt("OpenCode has a question. Open Terminal to see the controls.", emptyList(),
        region = box, terminalReview = true, openCodeForm = true, topOffScreen = true)
}

private fun openCodeTabbedQuestion(frame: OpenCodeFrame, styled: String, action: String): Prompt? {
    val rows = frame.rows
    val footer = frame.footer
    val head = rows.take(footer).indexOfLast { it == "┃  Questions" }
    if (head < 0 || rows.getOrNull(head + 1) != "┃") return null
    val bar = head + 2
    val titles = rows.getOrNull(bar)?.let(::openCodeFormTabs) ?: return null
    val source = styled.lines()
    fun prominence(row: Int, labels: List<String>): List<Boolean>? {
        val chars = styledChars(source.getOrNull(row + frame.offset) ?: return null)
        val words = chars.joinToString("") { it.ch.toString() }
        val gutter = words.indexOf('┃')
        if (gutter < 0) return null
        var cursor = gutter + 1
        return labels.map { label ->
            val at = words.indexOf(label, cursor)
            if (at < 0 || words.substring(cursor, at).any { !it.isWhitespace() }) return null
            cursor = at + label.length
            val letters = chars.subList(at, cursor).filter { !it.ch.isWhitespace() }
            if (letters.isEmpty() || letters.any { !it.colored }) return null
            letters.all { !it.grey && !it.faint }
        }
    }
    val tabStyles = prominence(bar, titles) ?: return null
    val active = tabStyles.indices.singleOrNull { tabStyles[it] } ?: return null
    if ((active == titles.lastIndex) != (action == "submit")) return null
    val tabs = titles.mapIndexed { i, title -> QTab(title, false, i == active, i == titles.lastIndex) }
    val body = rows.subList(bar + 1, footer)
    if (body.firstOrNull() != "┃" || body.lastOrNull() != "┃") return null
    val identity = rows.subList(head, footer + 1).joinToString("\n")
    if (action == "submit") {
        val summaries = body.filter { it != "┃" }.map { it.removePrefix("┃  ") }
        if (summaries.size != titles.size - 1 || summaries.indices.any { !summaries[it].startsWith(titles[it] + ": ") }) return null
        val ready = summaries.none { it.endsWith("(not answered)") }
        return Prompt("Review answers", if (ready) listOf(Choice("Submit answers", "enter", false)) else emptyList(),
            region = summaries, parts = QuestionParts(tabs, summaries.map { QBlock(QKind.TEXT, it) }),
            openCodeForm = true, openCodeQuestionFrame = identity)
    }
    val split = (bar + 2 until footer - 1).firstOrNull { rows[it] == "┃" } ?: return null
    val question = rows.subList(bar + 2, split).joinToString(" ") { it.removePrefix("┃  ").trim() }
    if (question.isBlank()) return null
    val options = mutableListOf<Choice>()
    val focuses = mutableListOf<Boolean>()
    var custom = false
    for (index in split + 1 until footer - 1) {
        val row = rows[index]
        if (custom) return null
        if (row.startsWith("┃     ") && options.isNotEmpty()) {
            val last = options.last()
            val description = listOfNotNull(last.description, row.removePrefix("┃").trim()).joinToString(" ")
            options[options.lastIndex] = last.copy(description = description)
            continue
        }
        val option = OPENCODE_QUESTION_OPTION.matchEntire(row.removePrefix("┃  ")) ?: return null
        val (digit, label) = option.destructured
        if (digit.toInt() != options.size + 1 || OPENCODE_QUESTION_CHECKBOX.containsMatchIn(label) != (action == "toggle")) return null
        custom = label.replace(OPENCODE_QUESTION_CHECKBOX, "") == OPENCODE_CUSTOM
        options += Choice(label, if (custom) OPENCODE_FORM_CUSTOM else digit, false)
        focuses += prominence(index, listOf("$digit."))?.single() ?: return null
    }
    if (!custom || options.size < 2) return null
    val focused = focuses.indices.singleOrNull { focuses[it] }?.let { (it + 1).toString() } ?: return null
    return Prompt(question, options, selected = focused, multi = action == "toggle",
        parts = QuestionParts(tabs, listOf(QBlock(QKind.HEADING, question))),
        openCodeForm = true, openCodeQuestionFrame = identity)
}

/** Native QuestionPrompt (OpenCode v1.19.6, packages/tui/src/routes/session/question.tsx) and
 * OpenCode 2.3.2's question form (the "question" tool, title "Questions", 2.1.2).
 * A digit selects directly, without depending on color-only focus. Only a complete single-select
 * frame (no tabs, review, or custom editor) has that digit-to-submit contract; the others are
 * shown as a card answered in Terminal.
 */
internal fun detectOpenCodeQuestion(text: String, styled: String = text): Prompt? {
    val frame = openCodeFrame(text) ?: return null
    val rows = frame.rows
    val footer = frame.footer
    if (!rows[footer].startsWith("┃  ")) return null
    // 2.2.15: the frame's option rows ("1. Cat" and the rows under it), listed on a review card so the question
    // reads whole in the chat even when it is answered in Terminal.
    fun shownOptions(): List<QBlock> {
        val inner = rows.take(footer).map { if (it.startsWith("┃")) it.removePrefix("┃").removePrefix("  ") else "" }
        val first = inner.indexOfFirst { OPENCODE_QUESTION_OPTION.matches(it) }
        if (first < 0) return emptyList()
        val out = mutableListOf<String>()
        for (r in inner.drop(first)) {
            if (OPENCODE_QUESTION_OPTION.matches(r)) out += r.trim() else if (r.isNotBlank() && out.isNotEmpty()) out[out.lastIndex] += " - " + r.trim()
        }
        return out.map { QBlock(QKind.TEXT, it) }
    }
    // An open answer row ("enter submit  esc close"): the typed text goes through Terminal; the question, to read.
    if (OPENCODE_QUESTION_EDIT_FOOTER.matches(rows[footer].removePrefix("┃  "))) {
        val inner = rows.take(footer).map { if (it.startsWith("┃")) it.removePrefix("┃").trim() else "" }
        val title = inner.indexOfLast { it == "Questions" }
        val firstOpt = inner.indexOfFirst { OPENCODE_QUESTION_OPTION.matches(it) }
        if (title < 0 || firstOpt <= title) return null
        val question = inner.subList(title + 1, firstOpt).filter(String::isNotEmpty).joinToString(" ").ifBlank { return null }
        return Prompt(question, emptyList(), terminalReview = true, openCodeForm = true,
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.TEXT, question)) + shownOptions()))
    }
    val (tabs, selection, enter) = OPENCODE_QUESTION_FOOTER.matchEntire(rows[footer].removePrefix("┃  "))
        ?.destructured ?: return null
    // Keep legacy, glyph-focused confirm fixtures on their existing arrow/Enter path.
    if (tabs.isEmpty() && selection.isNotEmpty() && enter == "confirm") return null
    var whole: QuestionParts? = null
    fun review(question: String = "OpenCode has a question") = Prompt(question, emptyList(), terminalReview = true, openCodeForm = true,
        parts = (whole ?: QuestionParts(emptyList(), listOf(QBlock(QKind.TEXT, question)))).let { w ->
            shownOptions().takeIf { it.isNotEmpty() && w.blocks.none { b -> OPENCODE_QUESTION_OPTION.matches(b.text.trim()) } }
                ?.let { w.copy(blocks = w.blocks + it) } ?: w
        })
    // A tabbed form whose tab and focus are not proven is still a card with its question (below).
    if (tabs.isNotEmpty()) openCodeTabbedQuestion(frame, styled, enter)?.let { return it }

    // The renderer has a spacer above the question, between it and the options, and before the
    // footer. Require all three: otherwise the viewport may start partway through the question.
    val panel = rows.take(footer).takeLastWhile { it.startsWith("┃") }
    val end = panel.indexOfLast { it != "┃" } + 1
    val multiTitle = (0 until end).firstOrNull {
        (panel[it] == "┃  # Questions" || panel[it] == "┃  Questions") && panel.getOrNull(it + 1) == "┃"
    } ?: -1
    fun fullReview(fallback: String = "OpenCode has a question"): Prompt {
        val parts = if (multiTitle >= 0 && multiTitle + 2 < end) openCodeQuestionParts(panel.subList(multiTitle + 2, end)) else null
        return if (parts != null) Prompt(parts.heading ?: fallback, emptyList(), terminalReview = true, openCodeForm = true, parts = parts)
        else review(fallback)
    }
    if (end == 0 || end == panel.size) return fullReview()
    val divider = (end - 1 downTo 0).firstOrNull { panel[it] == "┃" } ?: return fullReview()
    val top = (divider - 1 downTo 0).firstOrNull { panel[it] == "┃" } ?: return fullReview()
    val heading = panel.subList(top + 1, divider)
    if (heading.isEmpty() || heading.any { !it.startsWith("┃  ") || OPENCODE_QUESTION_OPTION.matches(it.removePrefix("┃  ")) }) return fullReview()
    // 2.3.2 titles its form "Questions" above the question; the question tool always adds the
    // "Type your own answer" row there, last. 2.2.12 (the user: "long question cards must show the whole
    // question"): the title marks where the question starts, so a question of several paragraphs, a
    // code block or a table is read whole, not only its last paragraph.
    val title = openCodeQuestionsTitle(panel, top)
    val titled = title >= 0
    // A tabbed form's tab bar and its spacer sit under the title; the question starts below them.
    // A tabbed form drawn any other way keeps its last paragraph, as before.
    val questionStart = when {
        tabs.isEmpty() -> title + 2
        panel.getOrNull(title + 2)?.let(::openCodeFormTabs) != null && panel.getOrNull(title + 3) == "┃" -> title + 4
        else -> -1
    }
    if (titled && questionStart in 0 until divider) whole = openCodeQuestionParts(panel.subList(questionStart, divider))
    val question = whole?.heading ?: heading.joinToString(" ") { it.removePrefix("┃  ").trimStart() }
    // A tabbed form reaching here is never answered by digit: its tab is not proven.
    val terminalOnly = tabs.isNotEmpty() || selection.isEmpty() || enter != "submit"
    val choices = mutableListOf<Choice>()
    var custom: String? = null
    for (row in panel.subList(divider + 1, end)) {
        // Even an empty focused custom editor displays a placeholder below the custom row.
        // Do not send digits to a textarea or accept any unrecognized continuation there.
        if (custom != null) return review(question)
        if (row.startsWith("┃     ") && choices.isNotEmpty()) continue // option description
        val option = OPENCODE_QUESTION_OPTION.matchEntire(row.removePrefix("┃  "))
            ?: return if (choices.isEmpty()) fullReview(question) else review(question)
        val (digit, shown) = option.destructured
        if (digit.toInt() != choices.size + 1) return review(question)
        val label = if (terminalOnly) shown.replace(OPENCODE_QUESTION_CHECKBOX, "") else shown
        if (label == OPENCODE_CUSTOM) custom = digit
        // A ✓ after a label marks an answer already picked: the frame is not a fresh question.
        else if (label.endsWith(" ✓") && !terminalOnly) return review(question)
        else choices += Choice(label, digit, false)
    }
    if (choices.isEmpty()) return review(question)
    // Several questions or answers: the card shows the question, Terminal answers it (2.1.2).
    if (terminalOnly) return review(question)
    // The 2.3.2 form always ends in the custom row; one that ends elsewhere has typed text in it.
    if (titled && custom == null) return review(question)
    // The send guard is the whole frame from its title: any change to the question is another card.
    return Prompt(question, choices, numberKeys = true, openCodeCustom = custom, parts = whole,
        openCodeQuestionFrame = (panel.subList(if (titled) title else top, panel.size) + rows[footer]).joinToString("\n")).also { p ->
        // 2.2.12: the send guard reads the question's own rows (its title or header down to its footer hint).
        // [frame] rows are the screen's last 80 rows, in step (see [openCodeFrame]).
        val screen = text.lines().takeLast(80)
        val first = footer - panel.size + (if (titled) title else top)
        if (first in 0 until footer && footer < screen.size) p.dialogRows = DialogRows(screen.subList(first, footer + 1).map(::cardRegionRow), emptyList())
    }
}

/**
 * The row of 2.3.2's "Questions" title in [panel] (a spacer under it) above row [before], or -1.
 * The first such row: the question under it may hold a line that reads "Questions" too.
 */
private fun openCodeQuestionsTitle(panel: List<String>, before: Int): Int =
    (0 until before).firstOrNull { panel[it] == "┃  Questions" && panel.getOrNull(it + 1) == "┃" } ?: -1

/** A markdown table row as OpenCode draws a question's text ("| 60x21 | short |"). */
private val OPENCODE_TABLE_ROW = Regex("""^\|.*\|$""")

/**
 * 2.2.12: the question rows of an OpenCode question form (between its title and its options) as the
 * card shows them: paragraphs joined, a fenced code block and a markdown table row by row.
 */
private fun openCodeQuestionParts(rows: List<String>): QuestionParts? {
    val lines = dialogQuestionLines(rows) { rowBody(it).second }.map {
        if (!it.fence && OPENCODE_TABLE_ROW.matches(it.text.trim())) it.copy(text = it.text.trim(), fence = true) else it
    }
    if (lines.isEmpty()) return null
    return questionParts(lines).takeIf { it.blocks.isNotEmpty() }
}

/** 2.2.12: what a card says when OpenCode's dialog runs past the bottom of the terminal. */
internal const val OPENCODE_BELOW_SCREEN_NOTE =
    "The rest of this dialog is below the bottom of the terminal. Open Terminal to see all of it."

/** The foreground colour each character of a styled row is drawn in (its SGR parameters), or null for the default. */
private fun foregrounds(row: String): List<Pair<Char, String?>> {
    val out = ArrayList<Pair<Char, String?>>(row.length)
    var fg: String? = null
    var i = 0
    while (i < row.length) {
        val m = if (row[i] == '\u001B') ANSI_SEQ.find(row, i)?.takeIf { it.range.first == i } else null
        if (m != null) {
            val seq = m.value
            if (seq.startsWith("\u001B[") && seq.endsWith("m")) {
                val ps = seq.substring(2, seq.length - 1).split(';')
                var k = 0
                while (k < ps.size) {
                    when (ps[k].toIntOrNull() ?: 0) {
                        0, 39 -> fg = null
                        in 30..37, in 90..97 -> fg = ps[k]
                        38 -> when (ps.getOrNull(k + 1)) {
                            "2" -> { fg = ps.subList(k, minOf(ps.size, k + 5)).joinToString(";"); k += 4 }
                            "5" -> { fg = ps.subList(k, minOf(ps.size, k + 3)).joinToString(";"); k += 2 }
                        }
                        48 -> when (ps.getOrNull(k + 1)) { "2" -> k += 4; "5" -> k += 2 }
                    }
                    k++
                }
            }
            i = m.range.last + 1
            continue
        }
        out += row[i] to fg
        i++
    }
    return out
}

/**
 * 2.2.12 (the user: "do what you need to do to scroll and read the whole question"): OpenCode 2.3.2's
 * single-question form when it is taller than the terminal. OpenCode draws it from its top down and
 * cuts it at the bottom of the screen: no footer, often no options, and nothing of it in scrollback,
 * and no key scrolls it (the agent lab tried arrows, Page Down, End and the mouse wheel). The card
 * shows the whole question as far as it is drawn. The options drawn whole are answerable with their
 * digit (the form takes a digit as the answer whatever has focus, as the lab confirmed with the
 * footer off-screen), only on a styled read that proves they are the form's options and not a list
 * in the question: an option's number is grey under the label's colour, or the focused one's number
 * and label share a colour the question text does not have. Anything else is a terminal review card.
 * Null unless the bottom of [plain] is such a form ([styled]: the same screen with its styles).
 */
internal fun clippedOpenCodeQuestion(plain: String, styled: String = plain): Prompt? {
    val frame = openCodeFrame(plain) ?: return null
    val rows = frame.rows
    val footer = frame.footer
    // The frame runs to the bottom row of the screen: nothing under it, no footer, no status row.
    if (frame.offset + footer != plain.lines().map(String::trimEnd).dropLastWhile(String::isBlank).lastIndex) return null
    val bottom = rows[footer].removePrefix("┃  ")
    if (OPENCODE_QUESTION_FOOTER.containsMatchIn(bottom) || OPENCODE_QUESTION_EDIT_FOOTER.containsMatchIn(bottom)) return null
    val panel = rows.take(footer + 1).takeLastWhile { it.startsWith("┃") }
    val title = openCodeQuestionsTitle(panel, panel.size)
    if (title < 0) return null
    val body = panel.subList(title + 2, panel.size)
    if (body.isEmpty() || body.first() == "┃" || openCodeFormTabs(body.first()) != null) return null
    if (body.any { it != "┃" && !it.startsWith("┃  ") }) return null
    val panelAt = frame.offset + footer - (panel.size - 1)
    val divider = body.indexOfLast { it == "┃" }
    val listed = if (divider >= 0) body.subList(divider + 1, body.size) else emptyList()
    val optionsShown = listed.firstOrNull()?.removePrefix("┃  ")?.let { OPENCODE_QUESTION_OPTION.matchEntire(it)?.groupValues?.get(1) } == "1"
    val questionRows = if (optionsShown) body.subList(0, divider) else body
    val asked = openCodeQuestionParts(questionRows) ?: return null
    val note = QBlock(QKind.TEXT, OPENCODE_BELOW_SCREEN_NOTE)
    val frameText = panel.subList(title, panel.size).joinToString("\n")
    fun review(): Prompt {
        // A question cut off before its end has no heading of its own yet: its text as far as it goes.
        val heading = if (optionsShown) asked.heading else null
        val blocks = if (heading != null) asked.blocks else
            listOf(QBlock(QKind.HEADING, "OpenCode has a question")) + asked.blocks.map { it.copy(kind = QKind.TEXT) }
        return Prompt(heading ?: "OpenCode has a question", emptyList(), terminalReview = true, openCodeForm = true,
            parts = QuestionParts(emptyList(), blocks + note))
    }
    if (!optionsShown) return review()
    // Each option's rows: its label row, then its description rows (indented past the number).
    val choices = mutableListOf<Choice>()
    val labelRows = mutableListOf<Int>()
    for ((i, row) in listed.withIndex()) {
        if (row.startsWith("┃     ") && choices.isNotEmpty()) continue
        val option = OPENCODE_QUESTION_OPTION.matchEntire(row.removePrefix("┃  ")) ?: return review()
        val (digit, label) = option.destructured
        if (digit.toInt() != choices.size + 1 || OPENCODE_QUESTION_CHECKBOX.containsMatchIn(label)) return review()
        // The custom answer row is last; anything drawn under it is its editor.
        if (label == OPENCODE_CUSTOM) { if (i != listed.lastIndex) return review(); break }
        if (label.endsWith(" ✓")) return review()
        choices += Choice(label, digit, false)
        labelRows += i
    }
    // A label on the screen's last row may go on below it.
    if (labelRows.lastOrNull() == listed.lastIndex) { choices.removeAt(choices.lastIndex); labelRows.removeAt(labelRows.lastIndex) }
    if (choices.isEmpty()) return review()
    // The styles prove the rows are the form's options (a plain read cannot).
    val source = styled.lines()
    fun colours(row: Int): List<Pair<Char, String?>>? {
        val chars = foregrounds(source.getOrNull(row) ?: return null)
        val gutter = chars.indexOfFirst { it.first == '┃' }
        return if (gutter < 0) null else chars.drop(gutter + 1).dropWhile { it.first == ' ' }
    }
    val text = colours(panelAt + title + 2)?.firstOrNull()?.second ?: return review()
    var focused: String? = null
    for ((k, at) in labelRows.withIndex()) {
        val chars = colours(panelAt + title + 2 + divider + 1 + at) ?: return review()
        val number = chars.take(2).map { it.second }.distinct().singleOrNull() ?: return review()
        val label = chars.drop(2).filter { !it.first.isWhitespace() }.map { it.second }.distinct().singleOrNull() ?: return review()
        val grey = styledChars(source[panelAt + title + 2 + divider + 1 + at]).let { s ->
            val g = s.indexOfFirst { it.ch == '┃' }
            s.drop(g + 1).dropWhile { it.ch == ' ' }.take(2).all { it.grey && it.colored }
        }
        when {
            grey && label == text -> Unit
            !grey && number == label && label != text && focused == null -> focused = choices[k].keys
            else -> return review()
        }
    }
    val parts = QuestionParts(emptyList(), asked.blocks + note)
    return Prompt(asked.heading ?: "OpenCode has a question", choices, selected = focused, numberKeys = true,
        parts = parts, openCodeQuestionFrame = frameText)
}

/**
 * The question of a native OpenCode single-select question whose own answer row is open for
 * typing (2.1.2): the frame right after its "Type your own answer" digit. Null for anything else.
 */
internal fun openCodeQuestionEditing(text: String): String? {
    val frame = openCodeFrame(stripAnsi(text)) ?: return null
    val rows = frame.rows
    if (!rows[frame.footer].startsWith("┃  ") || !OPENCODE_QUESTION_EDIT_FOOTER.matches(rows[frame.footer].removePrefix("┃  "))) return null
    val panel = rows.take(frame.footer).takeLastWhile { it.startsWith("┃") }
    val end = panel.indexOfLast { it != "┃" } + 1
    if (end == 0) return null
    val divider = (end - 1 downTo 0).firstOrNull { panel[it] == "┃" } ?: return null
    val top = (divider - 1 downTo 0).firstOrNull { panel[it] == "┃" } ?: return null
    val heading = panel.subList(top + 1, divider)
    if (heading.isEmpty() || heading.any { !it.startsWith("┃  ") }) return null
    // The open row is the last one, with the placeholder or nothing typed yet after its digit.
    val open = OPENCODE_QUESTION_OPTION.matchEntire(panel[end - 1].removePrefix("┃  "))
    val emptyOpen = open?.groupValues?.get(2) == OPENCODE_CUSTOM || Regex("""[1-9]\.""").matches(panel[end - 1].removePrefix("┃  ").trim())
    if (!emptyOpen) return null
    return heading.joinToString(" ") { it.removePrefix("┃  ").trimStart() }
}

/** OpenCode highlights this picker with color alone. Its numbered keys select and submit directly. */
private fun detectOpenCodeWebSearch(text: String): Prompt? {
    val lines = text.lineSequence().toList().takeLast(20).map { it.trim().trim('│', '┃', '|').trim() }
        .filter { it.isNotBlank() }
        .dropLastWhile { it.startsWith("~/") || it.startsWith("/") }
    val footer = lines.lastOrNull() ?: return null
    if (!OPENCODE_WEB_SEARCH_FOOTER.matches(footer)) return null

    val header = lines.indexOfLast { it.equals("Web Search", ignoreCase = true) }
    if (header < 0) return null
    val body = lines.subList(header + 1, lines.lastIndex)
    val question = body.firstOrNull() ?: return null
    if (!question.startsWith("Allow OpenCode to search the web", ignoreCase = true) || !question.endsWith("?")) return null
    val choices = body.drop(1).map { line ->
        val match = OPENCODE_WEB_SEARCH_OPTION.matchEntire(line) ?: return null
        Choice(match.groupValues[2], match.groupValues[1], pressEnter = false)
    }
    if (choices.map { it.keys } != listOf("1", "2", "3") ||
        !choices[0].label.startsWith("Allow ", ignoreCase = true) ||
        !choices[1].label.equals("Choose another provider", ignoreCase = true) ||
        !choices[2].label.equals("Disable web search", ignoreCase = true)
    ) return null
    return Prompt(question, choices, numberKeys = true)
}

private val HERMES_APPROVAL_FOOTER =
    Regex("""^↑/↓ to select, Enter to confirm(?:\s*\(\d+s\))?$""", RegexOption.IGNORE_CASE)
/**
 * The "⚠ ❯" input row under a live approval or confirm panel, empty. 2.2.12 (the user, 2026-11-28: the
 * "Switch anyway" confirm after a /model switch showed in neither view): under a slash-command confirm
 * Hermes fills the row with its own hint, locales/en.yaml cli.tui.placeholder_choice ("type 1/2/3, or
 * use ↑/↓ then Enter"), which a plain read can't tell from typing; that exact hint is the empty row too.
 */
private val HERMES_EMPTY_INPUT = Regex("""^⚠(?:️)?\s*[❯›](?:\s+type [0-9/]+, or use ↑/↓ then Enter)?$""")
private val HERMES_HIDDEN_COMMAND = Regex("""^[.…]+\s*\(choose Show full command\)$""", RegexOption.IGNORE_CASE)
/**
 * hd236 (the user, 2026-12-26: Hermes "has a question it can't render and won't let me answer"):
 * after Show full command Hermes may STILL cut the command. The box then has four options, no
 * Show full command row, no reason text, and this cut line instead of the one above.
 */
private val HERMES_TRUNCATED_COMMAND =
    Regex("""^[.…]+\s*\(command truncated\b.*for full text\)$""", RegexOption.IGNORE_CASE)
/** The panel's "Show full command" row: the fifth of five, or (2.2.15) the third of Hermes's three-row form. */
private val HERMES_SHOW_COMMAND = Regex("""^(?:[❯›>]\s*)?[35]\. Show full command$""", RegexOption.IGNORE_CASE)
private val HERMES_COMMAND_HEADING = Regex("""^(?:⚠️?\s*)?Dangerous Command$""")
private val CODEX_COMMAND_HEADING = Regex("""^Would you like to run the following command\?$""", RegexOption.IGNORE_CASE)
private val CODEX_OTHER_APPROVAL = Regex(
    """^(?:Would you like to (?:make the following edits|run the following tool|allow network access|grant these permissions)|Do you want to approve network access to .+|Approve app tool call)\?$""",
    RegexOption.IGNORE_CASE,
)
internal fun isCodexApprovalHeading(text: String) = CODEX_COMMAND_HEADING.matches(text) || CODEX_OTHER_APPROVAL.matches(text)
private val HIDDEN_CODEX_COMMAND = Regex(
    """^(?:…|\.{3})(?:\s|$)|^(?:\[|\()?(?:\d+\s+(?:lines?|characters?)\s+(?:omitted|hidden)|command (?:truncated|hidden))\b|(?:…|\.{3})$""",
    RegexOption.IGNORE_CASE,
)

// https://github.com/openai/codex/blob/rust-v0.169.0/codex-rs/tui/src/bottom_pane/request_user_input/mod.rs
private val CODEX_QUESTION_COUNT = Regex("""^Question ([1-9]\d*)/([1-9]\d*)\b""")
private val CODEX_QUESTION_NUMBERED = Regex("""^(\s*)([›❯]?)\s*(\d{1,2})\.\s+(\S.*)$""")
private val CODEX_QUESTION_PROGRESS = Regex("""Question [1-9]\d*/[1-9]\d*(?: \([1-9]\d* unanswered\))?(?: · auto-resolves in .+)?""")
private val CODEX_QUESTION_SUBMIT = Regex("""[^\s|]+(?: [^\s|]+){0,2} to submit (?:answer|all)""")
private val CODEX_QUESTION_CONTINUATION = Regex("""←/→ to navigate questions|⌃p / ⌃n change question|\S+ to interrupt""")
/** A Codex question footer hint on its own row (a narrow pane): "tab to add notes", "esc to interrupt". */
private val CODEX_QUESTION_HINT_ROW = Regex("""^(?:tab|n|\S+) to (?:add notes|interrupt|clear notes)$|^←/→ to navigate questions$""")
private val CODEX_QUESTION_OPTION = Regex("""(?:›\s+|[0-9]+\.\s).*""")
private const val CODEX_UNANSWERED_TITLE = "Submit with unanswered questions?"
private const val CODEX_UNANSWERED_FOOTER = "Press enter to confirm or esc to go back"

/** Codex's `$ ` introduces the command, not a paragraph of its explanation. */
private fun codexCommandParts(rows: List<String>): QuestionParts? {
    val start = rows.indexOfFirst { it.trimStart().startsWith("$ ") }
    if (start < 1) return null
    val first = rows[start].trimStart().removePrefix("$ ")
    if (first.isBlank()) return null
    val inset = rows[start].takeWhile { it.isWhitespace() }
    val command = listOf(first) + rows.drop(start + 1).dropLastWhile { it.isBlank() }
        .map { it.removePrefix(inset) }
    val intro = questionParts(rows.take(start).map { QLine(it) })
    return intro.copy(blocks = intro.blocks.take(1) + QBlock(QKind.COMMAND, command.joinToString("\n")) + intro.blocks.drop(1))
}

private fun terminalCommandReview(command: String?): Prompt = Prompt(
    question = "Review the full command",
    choices = emptyList(),
    parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, "Review the full command")) +
        listOfNotNull(command?.takeIf { it.isNotBlank() }?.let { QBlock(QKind.COMMAND, it) })),
    region = listOf("Open the terminal to review the full command."),
    terminalReview = true,
)

private fun detectHermesCommandPreview(text: String): Prompt? {
    val lines = text.lines().takeLast(80)
    val footer = lines.indexOfLast { HERMES_APPROVAL_FOOTER.matches(it.trim()) }
    if (footer < 0) return null
    val bottom = (footer - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    if (!lines[bottom].trimStart().startsWith("╰")) return null
    val top = (bottom - 1 downTo 0).firstOrNull { lines[it].trimStart().startsWith("╭") } ?: return null
    val rows = lines.subList(top + 1, bottom).map { it.trim() }
    if (rows.any { !it.startsWith("│") || !it.endsWith("│") }) return null
    val body = rows.map { it.removePrefix("│").removeSuffix("│").trimEnd().removePrefix(" ") }
    if (!HERMES_COMMAND_HEADING.matches(body.firstOrNull()?.trim().orEmpty())) return null
    val hidden = body.indexOfFirst { HERMES_HIDDEN_COMMAND.matches(it.trim()) }
    val truncated = body.indexOfFirst { HERMES_TRUNCATED_COMMAND.matches(it.trim()) }
    if (hidden < 1 && truncated < 1) return null
    val cutAt = if (hidden >= 1) hidden else truncated
    val hasShowRow = body.drop(cutAt + 1).any { HERMES_SHOW_COMMAND.matches(it.trim()) }
    val shownCommand = body.subList(1, cutAt).dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    val preview = terminalCommandReview(shownCommand.joinToString("\n"))
    val optionRows = body.drop(cutAt + 1).mapNotNull { row -> HERMES_APPROVAL_OPTION.matchEntire(row) }
    val focus = optionRows.singleOrNull { it.groupValues[1].isNotEmpty() } ?: return preview
    val labels = optionRows.map { it.groupValues[3].trim() }
    // hd236: the four-option box whose command stays cut even after Show full command. A real card
    // with the text Hermes shows; the check below only ever saw the whole box and the cut boxes
    // with a Show full command row, so it stays exactly as it was for those. Staleness is enforced
    // later: the identity comparison before every send.
    if (truncated >= 1 && !hasShowRow) {
        if (optionRows.map { it.groupValues[2] } == (1..labels.size).map { "$it" } && labels == HERMES_CUT_APPROVAL_LABELS) {
            return hermesCutApprovalCard(body, shownCommand, optionRows, focus, truncated)
        }
        return preview
    }
    if (lines.drop(footer + 1).filter { it.isNotBlank() }.let { tail ->
            tail.size > 1 || tail.any { !HERMES_EMPTY_INPUT.matches(it.trim()) }
        }) return null
    if (optionRows.map { it.groupValues[2] } != (1..labels.size).map { "$it" } || labels !in HERMES_APPROVAL_LABELS) return preview
    // 2.2.15 (the user, 2026-12-04: "For hermes sometimes it just says show full command as a button"): the card offers
    // every option the panel does, Allow once first; Show full command is one of them, never the only one. The
    // cut command is shown as Hermes shows it, its "… (choose Show full command)" row included.
    val reason = body.drop(body.indexOfLast { HERMES_APPROVAL_OPTION.matches(it) } + 1).map { it.trim() }.filter { it.isNotEmpty() }
    val heading = body.first().trim()
    // Final review round 2 (codex R1-8): the cut command's hidden part is in no screen row and Hermes's panel carries no
    // request id, so two different commands with the same visible start would draw the same card, and a stale tap
    // could approve the newer one. A cut command is therefore never approved from the card: Allow once, Allow for this
    // session and Add to permanent allowlist are withheld; Deny and Show full command stay. Show full command expands
    // the panel, and the whole command then gets the usual card with every option (docs/refusals.md, Withheld).
    val approves = setOf("Allow once", "Allow for this session", "Add to permanent allowlist")
    val blocks = listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.COMMAND, (shownCommand + body[cutAt].trim()).joinToString("\n"))) +
        listOfNotNull(reason.takeIf { it.isNotEmpty() }?.let { QBlock(QKind.TEXT, it.joinToString(" ")) }) +
        QBlock(QKind.TEXT, HERMES_CUT_COMMAND_NOTE)
    return Prompt(
        question = (listOf(heading) + shownCommand.map { it.trim() } + body[cutAt].trim()).joinToString(" "),
        choices = optionRows.map { Choice(it.groupValues[3].trim(), it.groupValues[2], false) }.filter { it.label !in approves },
        selected = focus.groupValues[2],
        parts = QuestionParts(emptyList(), blocks),
        approvalIdentity = body.joinToString("\n"),
    )
}

/**
 * hd236: the four-option box whose command stays cut even after Show full command. A real card
 * with the text Hermes shows, Deny and Allow once; the two standing approvals stay withheld
 * with the reason on the card. Allow once asks once more on the card's confirmation.
 */
private fun hermesCutApprovalCard(
    body: List<String>,
    shownCommand: List<String>,
    optionRows: List<MatchResult>,
    focus: MatchResult,
    truncated: Int,
): Prompt {
    val heading = body.first().trim()
    val deny = optionRows.single { it.groupValues[3].trim() == "Deny" }
    val once = optionRows.single { it.groupValues[3].trim() == "Allow once" }
    val blocks = listOf(QBlock(QKind.HEADING, heading), QBlock(QKind.COMMAND, (shownCommand + body[truncated].trim()).joinToString("\n"))) +
        QBlock(QKind.TEXT, HERMES_CUT_APPROVAL_NOTE) +
        QBlock(QKind.TEXT, HERMES_CUT_WITHHELD_NOTE)
    // The identity skips the option rows: the marker moves with the highlight, so a card
    // whose identity kept them would stop fitting after any move. Heading, command and cut
    // line still tell a changed command or box from this one; the send rechecks the command too.
    val identity = (listOf(heading) + shownCommand.map { it.trim() } + body[truncated].trim()).joinToString("\n")
    return Prompt(
        question = (listOf(heading) + shownCommand.map { it.trim() } + body[truncated].trim()).joinToString(" "),
        choices = listOf(
            Choice("Deny", deny.groupValues[2], false),
            Choice("Allow once", once.groupValues[2], false),
        ),
        selected = focus.groupValues[2],
        parts = QuestionParts(emptyList(), blocks),
        approvalIdentity = identity,
        hermesCutApproval = true,
    )
}

/** The card's note on a Hermes approval whose command is cut ([detectHermesCommandPreview]). */
internal const val HERMES_CUT_COMMAND_NOTE =
    "The command is cut. The app is showing the whole command; Allow once, Always and Deny come with it."

/** One option row of Hermes's Dangerous Command panel: "❯ 1. Allow once", "  4. Deny". */
private val HERMES_APPROVAL_OPTION = Regex("""^\s*(❯\s+)?([1-9])\.\s+(.+)$""")
/** hd236: the four-option box whose command stays cut: no Show full command row, no reason text. */
private val HERMES_CUT_APPROVAL_LABELS =
    listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny")

/** The option lists Hermes draws on its Dangerous Command panel: five rows (v0.23.6), or three (captures/hd2215/hermes/20-approval-try). */
private val HERMES_APPROVAL_LABELS = setOf(
    listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny", "Show full command"),
    listOf("Allow once", "Deny", "Show full command"),
    HERMES_CUT_APPROVAL_LABELS,
)

/** The card's plain note on a Hermes approval whose command stays cut ([hermesCutApprovalCard]). */
internal const val HERMES_CUT_APPROVAL_NOTE = "Hermes shows only the first part of this command."

/** Why the two standing approvals are missing from a cut-command card ([hermesCutApprovalCard]). */
internal const val HERMES_CUT_WITHHELD_NOTE =
    "Allow for this session and Add to permanent allowlist are withheld while the command is cut."

/** Hermes's slash-command confirm hint, under its panel as the approval hint is (2.2.7). */
private val HERMES_CONFIRM_HINT =
    Regex("""^type [0-9/]+, or ↑/↓ to select, Enter to confirm(?:\s*\(\d+s\))?$""", RegexOption.IGNORE_CASE)

/**
 * 2.2.7: Hermes's live approval or confirm panel, its box rows only, when the panel's hint row is
 * right under it and only the empty "⚠ ❯" input row follows ([hermesWaitingScreen] has already cut
 * the modern layout's rules and footer). The generic parser reads the box as it reads the panel
 * alone (screens/hermes/derived-1.4.9), so the tool rows above and the hint below change nothing.
 */
internal fun hermesLiveApprovalBox(text: String): String? {
    val lines = text.lines().takeLast(80)
    val footer = lines.indexOfLast { HERMES_APPROVAL_FOOTER.matches(it.trim()) || HERMES_CONFIRM_HINT.matches(it.trim()) }
    if (footer < 0) return null
    val tail = lines.drop(footer + 1).filter { it.isNotBlank() }
    if (tail.size != 1 || !HERMES_EMPTY_INPUT.matches(tail.single().trim())) return null
    val bottom = (footer - 1 downTo 0).firstOrNull { lines[it].isNotBlank() } ?: return null
    if (!lines[bottom].trimStart().startsWith("╰")) return null
    val top = (bottom - 1 downTo 0).firstOrNull { lines[it].trimStart().startsWith("╭") } ?: return null
    return lines.subList(top, bottom + 1).joinToString("\n")
}

/**
 * Native Codex queue rows can contain arbitrary user text, including numbered menu options.
 * Keep their positions but take them out of prompt parsing. A wrapped input is four-space
 * indented, and the compositor returns to its own row when the queue ends.
 */
internal fun codexFollowUpRows(text: String): Set<Int> {
    val rows = stripAnsi(text).lines()
    val masked = mutableSetOf<Int>()
    fun inputRow(row: String): Boolean = row.startsWith("  ↳ ")
    fun continuation(row: String): Boolean = row.isNotBlank() && row.startsWith("    ")
    for ((index, row) in rows.withIndex()) {
        when {
            row.trimEnd() == CODEX_QUEUED_FOLLOW_UP_TITLE -> {
                // A redraw can leave the title and an indented continuation while the
                // arrow or entire first input row is absent. Stop before the next UI row.
                val first = (index + 1 until rows.size).firstOrNull { rows[it].isNotBlank() }
                if (first != null && (inputRow(rows[first]) || continuation(rows[first]) &&
                        !CODEX_COMMAND_HEADING.matches(rows[first].trim()) &&
                        !CODEX_OTHER_APPROVAL.matches(rows[first].trim()))) {
                    val end = (first until rows.size).firstOrNull { !inputRow(rows[it]) && !continuation(rows[it]) }
                        ?: rows.size
                    masked += index until end
                }
            }
            row.trimEnd() == "    shift+← edit last queued message" -> {
                // A recent read may start below the heading. Require at least one input
                // marker before treating its indented text as a clipped queue.
                val start = (index - 1 downTo 0).firstOrNull { !inputRow(rows[it]) && !continuation(rows[it]) }
                    ?.plus(1) ?: 0
                val firstInput = (start until index).firstOrNull { inputRow(rows[it]) } ?: continue
                masked += firstInput..index
            }
        }
    }
    return masked
}

private val CODEX_ACTIVE_BACKGROUND = Regex(
    """^(?:• .+\(.*esc to interrupt\).* · |• )?[1-9]\d* background terminals? running · /ps to view(?: · .*)?$""",
)
private const val CODEX_QUEUED_FOLLOW_UP_TITLE = "• Queued follow-up inputs"
private val CODEX_BACKGROUND_INTERACTION = Regex("""^• Interacted with `[^`]+`$""")
private val CODEX_EMPTY_ACTIVITY_COMPOSER = Regex("""^› (?:Ask Codex to do anything|Ask a follow-up question)$""")

/** Native queue or background activity that can explain a lagging NEEDS_YOU status. */
internal fun hasCodexInputActivity(text: String): Boolean {
    if (codexFollowUpRows(text).isNotEmpty()) return true
    val tail = stripAnsi(text).lines().takeLast(32).map(String::trimEnd)
    return tail.any(CODEX_EMPTY_ACTIVITY_COMPOSER::matches) &&
        tail.any {
            it == CODEX_QUEUED_FOLLOW_UP_TITLE ||
                CODEX_ACTIVE_BACKGROUND.matches(it.trimStart()) || CODEX_BACKGROUND_INTERACTION.matches(it)
        }
}

private val COPILOT_PENDING_INPUT_ROW = Regex("""^\s+└ \[pending · ↑ recall]\s*$""")

/**
 * The card for [text]. 2.2.15 (the user: "It still doesn't render all questions"): a Claude card answered in Terminal
 * that has no options of its own lists the numbered rows Claude draws under its question ([withDrawnOptions]).
 */
fun detectPrompt(text: String, blocked: Boolean, agent: String? = null, version: String? = null): Prompt? =
    // 2.2.33: blank rows padded to the pane's width read as blank, whatever parser takes them ([emptyBlankRows]).
    PromptMemo.of(text, blocked, agent, version) {
        detectPromptNow(emptyBlankRows(text, agent), blocked, agent, version)
    }

private fun detectPromptNow(text: String, blocked: Boolean, agent: String?, version: String?): Prompt? =
    // 2.2.19: a Claude Ask bar wrapped over two rows reads as one ([unwrapClaudeAskBar]).
    // 2.2.19 (the user: "These questions did not render"): the background-agent list Claude Code keeps under a dialog
    // while subagents run is not part of the dialog; with it the Ask parsers missed the footer.
    (if (agent.equals("claude", true)) claudeDialogText(text) else text).let { screen ->
        // 2.2.33: whatever parser read it, an option shows whole and a dialog only part drawn is no card ([wholeOptions]).
        val p = suppressPromptForStuckDraft(screen, agent, detectPromptCore(screen, blocked, agent, version)) ?: return@let null
        val plain = stripAnsi(screen)
        if (partDrawn(plain, p, agent)) null else wholeOptions(plain, p, agent)
    }

private fun detectPromptCore(text: String, blocked: Boolean, agent: String? = null, version: String? = null): Prompt? {
    // 2.2.15: the herdr "Hermes Telegram" pane has no agent herdr knows; its own prompt blocks are its cards.
    if (agent.isNullOrBlank()) HermesTelegramPrompt.detect(text)?.let { return it }
    // 2.2.15: Upgrade/Buy rows: Dismiss card or none.
    if (agent.equals("grok", true) && grokLimitOffersShown(stripAnsi(text))) return grokLimitNotice(stripAnsi(text), agent)
    if (agent.equals("vibe", true)) {
        // 2.2.15 (the user, 2026-12-05: "Vibe thinks there is a question but I don't see one in chat view or terminal view"):
        // an "Asked" block Vibe already answered (its subagent's ask refused with "Only the main agent can ask the user
        // a question", or the agent went on after it) is history, never a card.
        val plain = stripAnsi(text)
        val history = vibeAnsweredAsks(plain)
        if (history != plain) return detectPrompt(history, blocked, agent, version)
        vibeWaitingSessionCard(plain, blocked)?.let { return it }
        val p = detectPromptDrawn(text, blocked, agent, version)
        // Herdr says Vibe waits on you, the main view shows only "Waiting for N subagent": never a status without a card.
        if (p == null || p.terminalReview && p.choices.isEmpty() && !p.vibeRelease) vibeSubagentWait(plain, blocked)?.let { return it }
        return p
    }
    val p = detectPromptDrawn(text, blocked, agent, version) ?: return null
    return if (agent.equals("claude", true) && p.terminalReview && p.choices.isEmpty() && !p.topOffScreen)
        withDrawnOptions(p, stripAnsi(sanitizeLivePaneText(text))).withSpanOf(p) else p
}

private fun detectPromptDrawn(text: String, blocked: Boolean, agent: String? = null, version: String? = null): Prompt? {
    if (isLiveApprovalReconstruction(text)) return rebuiltLiveApproval(text, blocked, agent, version)
    rebuiltClippedDialog(text, blocked, agent, version)?.let { return it }
    val unstyled = stripAnsi(text).let { if (isOpenCode(agent)) openCodeGettingStartedColumn(it) else it }
    if (agent.equals("codex", true)) CodexQueuedQuestion.detect(unstyled)?.let { return it }
    if (agent.equals("pi", true)) piCutPrompt(unstyled, blocked)?.let { return it }
    val queueRows = if (agent.equals("codex", true)) codexFollowUpRows(unstyled) else emptySet()
    val plain = when {
        agent.equals("pi", true) -> joinPiHint(unstyled)
        queueRows.isNotEmpty() -> unstyled.lines().mapIndexed { index, row ->
            if (index in queueRows) "" else row
        }.joinToString("\n")
        // 2.2.32: a running or finished tool's box is never a prompt ([ompWithoutToolBoxes]).
        agent.equals("omp", true) -> ompWithoutToolBoxes(unstyled)
        // A pending Copilot follow-up has an indented recall hint under its echoed input.
        // This row is queue chrome and must not become an unnumbered menu choice.
        agent?.let(::canonicalAgent) == "copilot" -> unstyled.lines().joinToString("\n") { row ->
            if (COPILOT_PENDING_INPUT_ROW.matches(row)) "" else row
        }
        else -> unstyled
    }
    // Unlike an empty read, a clipped viewport containing only queue rows is readable.
    if (queueRows.isNotEmpty() && plain.isBlank()) return null
    if (agent.equals("codex", true)) {
        codexHooksPrompt(plain)?.let { return it }
        if (codexHooksBrowserPassive(plain)) return null
    }
    if (agent.equals("claude", true)) {
        claudeExitDialog(plain)?.let { return it }
        claudeModelCard(plain)?.let { return it }
        rebuiltClaudeAsk(plain, styled = text)?.let { return it }
        // 2.2.19: before the question parsers, which read the review's summary rows as a question.
        claudePlainSubmitReview(plain)?.let { return it }
        // 2.2.19: Claude Code 2.1.352's compact view, before the generic parsers misread its visible rows as a list.
        claudeCompactAskReview(plain)?.let { return it }
        claudeGutteredTabAsk(plain, styled = text)?.let { return it }
        claudeGutteredVisibleAsk(plain, styled = text)?.let { return it }
        claudeLiveCheckboxWriteIn(plain, styled = text)?.let { return it }
        claudeVisibleCheckboxAsk(plain, styled = text)?.let { return it }
        claudeVisibleSubmitReview(plain)?.let { return it }
        claudeVisibleClippedSubmit(plain)?.let { return it }
        claudeClippedAskReview(plain)?.let { return it }
    }
    if (agent?.let(::canonicalAgent) == "copilot") {
        copilotPermissionMode(plain)?.let { return it }
        copilotAfterPermissionMode(plain)?.let { return detectPlainPrompt(it, blocked, agent, version) }
        // 2.2.15: the ask_user dialog, also with the highlight on "Other" and its input box drawn under it.
        copilotAskUser(plain)?.let { return it.prompt }
        // Codex's review 1: a dialog of this kind in a shape the parser does not take (a new wrap, a new row)
        // gets no card keys at all, never the generic menu's guessed arrows and Enter.
        if (copilotAskShapeUnread(plain)) return null
    }
    if (agent.equals("grok", true)) grokPrivacyOverlay(plain)?.let { return it }
    if (agent.equals("agy", true)) {
        agyFileAccess(plain)?.let { return it }
        agySubagentQuestion(plain)?.let { return it }
        agySubagentApproval(plain)?.let { return it }
        agyClippedShellCommand(plain)?.let { return terminalCommandReview(it) }
    }
    if (ruleAgent(agent) in setOf("kiro", "kiro-cli")) {
        kiroV3Startup(plain)?.let { return it }
        kiroApprovalShortcuts(plain)?.let { return it }
    }
    if (agent.equals("hermes", true)) hermesUsageEnd(plain)?.let { end ->
        // A report supersedes any old question above it, not a new card below it. A close
        // hint alone is not a question, even when herdr still reports that it is blocked.
        val after = plain.lines().drop(end + 1).joinToString("\n")
        return detectPlainPrompt(after, false, agent, version)?.takeIf { it.choices.isNotEmpty() || it.terminalReview }
    }
    // Before the styles are stripped: they are the only mark of Muse's highlighted option (2.1.0).
    if (agent.equals("muse", true)) detectMuseQuotaDialog(text)?.let { return it }
    if (agent.equals("muse", true)) (detectMuseTrustDialog(plain) ?: detectMuseAsk(plain))?.let { return it }
    if (agent == null || agent.equals("vibe", true)) detectVibeRelease(text, allowGenericReview = true)?.let { return it }
    // 2.2.7 (the user: "show the whole question"): Oh My Pi's and pi's boxed multi-question Ask dialog.
    if (agent?.lowercase() in setOf("omp", "pi")) OmpAsk.prompt(plain)?.let { return it }
    if (agent?.lowercase() in setOf("omp", "pi")) OmpAsk.form(plain)?.let { return it }
    // 2.2.12: pi's extension dialogs (the approval and rm gates' confirm, any select): the card's question
    // is the dialog's whole title and message, not only the row above its options.
    if (agent.equals("pi", true) && plain.lines().any { PI_SELECT_FOOTER.matches(it.trim()) }) {
        val p = detectPlainPrompt(plain, blocked, agent, version)
        if (p != null && p.choices.isNotEmpty() && !p.terminalReview) return piDialogQuestion(plain, p) ?: p.copy(question = stripPiCountdown(p.question))
    }
    // 2.2.8 (the user: "OMP popped up another question it won't let me answer"): Oh My Pi's tool approval
    // box ("Allow tool: bash", "↑/↓ choose · ⏎ select · … · ⎋ deny · … · type to deny and steer") waits
    // for you whatever herdr reports (it runs the tool, so herdr may call it working, and the spinner
    // under the box read as the agent going on). Its card also takes a typed answer that denies and
    // steers, as the box's own hint offers.
    // 2.2.12 (the user: approving from the card "says question updated or already sent"): the box read
    // whole, by its own rows only, so its card and guard never depend on the rows ticking around it.
    if (agent?.lowercase() in setOf("omp", "pi")) ompToolApproval(plain)?.let { return it }
    if (agent?.lowercase() in setOf("omp", "pi") && OMP_APPROVAL_INNER.get() != true &&
        plain.lines().takeLast(14).any { OMP_APPROVAL_FOOTER.containsMatchIn(it) }) {
        OMP_APPROVAL_INNER.set(true)
        try {
            val p = detectPrompt(text, true, agent, version) ?: return null
            val steer = plain.lines().takeLast(14).any { it.contains("type to deny and steer") }
            return if (steer && p.choices.isNotEmpty() && !p.terminalReview) p.copy(choices = p.choices + Choice(OMP_STEER_LABEL, OMP_STEER, false)).withSpanOf(p) else p
        } finally {
            OMP_APPROVAL_INNER.set(false)
        }
    }
    if (isOpenCode(agent)) {
        if (openCodeBackgroundDrawer(agent, plain) || openCodeComposerMode(plain.lines().takeLast(20)) >= 0) return null
        detectOpenCodeQuestion(plain, text)?.let { return it }
        clippedOpenCodeForm(plain)?.let { return it }
        clippedOpenCodeQuestion(plain, text)?.let { return it }
        detectOpenCodePermission(text, plain)?.let { permission ->
            if (permission.terminalReview && isClippedDialogViewport(plain, agent))
                return clippedDialogReview(plain, agent) ?: permission
            return permission
        }
        if (openCodePermissionRan(plain)) return null
    }
    // 2.2.8 (the user: "grok is stuck on a question I can't answer"): Grok working under its own rows.
    // 2.2.15: Grok's ask dialog is the screen's bottom (its own bottom row last), so a working row above it
    // ("◆ Waiting for answers ...") does not hide it.
    if (agent.equals("grok", true)) (grokAskQuestion(plain) ?: grokAskReview(plain))?.let { return it }
    // Junie 26.12.1's permission dialog ("Allow running this command?") and trust prompt
    // ("Do you trust the contents of this project?"), read whole from their rows.
    if (agent.equals("junie", true)) detectJunieDialog(plain)?.let { return it }
    // 2.2.18 (the user: "Junie had a phantom question card"): an answered picker keeps its footer and
    // its "○ Label" rows in scrollback, and the generic parser below would still read them as a
    // menu. The footer only exists for Junie's ask_user picker, so it is history when the picker is
    // not live at the bottom ([detectJunieQuestion] already refused it).
    if (agent.equals("junie", true) && plain.contains("enter / space to select")) return null
    if (agent.equals("grok", true) && grokWorkingBelowAnyQuestion(plain)) return null
    // 2.2.15: Grok's ask dialog, its numbered rows and its "z" write-in row.
    if (agent.equals("grok", true)) (grokAskQuestion(plain) ?: grokAskReview(plain))?.let { return it }
    if (agent.equals("freehand", true)) {
        detectFreehandPicker(plain)?.let { return it }
        // 2.2.20: a picker footer above newer rows ends an answered picker; only the rows under it can ask anything.
        val old = plain.lines().indexOfLast { FREEHAND_PICKER_FOOTER.matches(it) }
        val under = plain.lines().drop(old + 1)
        if (old >= 0) return if (under.all { it.isBlank() }) null else detectPrompt(under.joinToString("\n"), blocked, agent, version)
    }
    val p = detectPlainPrompt(
        if (agent.equals("grok", true)) grokWithoutThinkingPanel(plain) else plain,
        blocked,
        agent,
        version,
        styled = if (agent.equals("claude", true)) text else null,
    )
    if (p != null && agent.equals("grok", true)) return grokApproval(plain, p)
    if (p != null && agent.equals("agy", true) && !p.terminalReview) agyClippedQuestion(plain)?.let { return it }
    if (p != null && agent.equals("vibe", true) && !p.vibeRelease) return vibeStyledSelection(text, p)
    if (p != null && agent.equals("claude", true) && claudeAskFooterStart(withoutClaudeChromeUnderDialog(plain).lines().dropLastWhile(String::isBlank)) < 0 &&
        p.terminalReview && p.choices.isEmpty()) return withDrawnOptions(p, plain).withSpanOf(p)
    if (p != null && agent.equals("claude", true)) {
        val askRows = withoutClaudeChromeUnderDialog(plain).lines().dropLastWhile(String::isBlank)
        val askFooter = claudeAskFooterStart(askRows)
        val ask = askFooter >= 0
        val clippedTop = claudeAskTopClipped(askRows, askFooter)
        if (ask) return if (clippedTop || (p.selected == null && !claudeAskHasFocusedAction(askRows)))
            (if (clippedTop) p.copy(choices = emptyList(), claudeCheckboxAction = null, terminalReview = true) else p.reviewKeepingOptions(askRows.take(askFooter)))
                .copy(topOffScreen = clippedTop || p.topOffScreen, region = p.region ?: plain.lines(), claudeAsk = true).withSpanOf(p)
        else (if (p.terminalReview && p.choices.isEmpty()) p.reviewKeepingOptions(askRows.take(askFooter)) else p)
            .copy(claudeAsk = true).withSpanOf(p)
    }
    return p ?: if (agent.equals("claude", true)) null
        else (if (agent.equals("vibe", true)) vibeScrolledAsk(plain) else null) ?: clippedDialogReview(plain, agent)
}

private val GROK_THINKING_PANEL = Regex("""^\s*┃\s*◆\s+Thinking(?:…|\.\.\.)?\s*$""")
private val GROK_SELECT_FOOTER = Regex("""^\s*\d+/\d+:select\b""")
/** A row in the "┃" gutter (the thinking panel's body, an approval box's rows). */
private val GROK_GUTTER_ROW = Regex("""^\s*┃""")
/**
 * Grok's running row however narrow the pane or early the turn (agy's GROKTHINK review): a spinner,
 * then text, then "[stop]" at the row's end, with any spacing and before "⇣<tokens>" appears.
 */
private val GROK_RUNNING_ROW = Regex("""^\s*[\u2800-\u28FF]\s*\S.*\[stop]\s*$""")
private val GROK_PRIVACY_BUTTONS = Regex("""\[Opt out]\s*\[Opt in]""")
/** An entire radio row, with the frame drawn by /privacy when it fits. */
private val GROK_PRIVACY_ROW = Regex("""^\s*[│┃|]?\s*([○●◯◉])\s+(Opt in|Opt out)\s*[│┃|]?\s*$""")
/**
 * Grok's plan review footer as the screen's last row: "a:approve  │  s:request changes  │ … │  q:quit
 * plan", its keys between "│" bars ([detectLetterMenu] takes the same row). Prose that mentions the
 * keys ("press a:approve or s:request changes") is not it (Codex's per-commit review).
 */
internal val GROK_PLAN_FOOTER_ROW = Regex("""^\s*a:approve\s+│\s+s:request changes\s+│.*\bq:quit plan\b.*$""")
private val GROK_TRUST_HINT = Regex("""^\s*Enter or y to trust\b.*$""")
private val GROK_TRUST_YES = Regex("""^\s*y\s{2,}Yes\b.*$""")
private val GROK_TRUST_NO = Regex("""^\s*n\s{2,}No\b.*$""")

/**
 * The rows with text under a letter menu's options (its hint, and at most one more row of its own UI,
 * such as a footer), with nothing of the agent's going on in them: no activity or working line, input
 * row or running row. [detectLetterMenu] and [grokPlanOrTrustBottom] share it (Codex's per-commit
 * review of 573e426).
 */
internal fun letterMenuTail(under: List<String>): Boolean {
    val rows = under.filter { it.isNotBlank() }
    return rows.size <= 2 && !agentWentOn(rows) && rows.none { GrokMeta.statusRow(it) != null || GROK_RUNNING_ROW.matches(it) }
}

/**
 * The last row of a whole plan review or folder trust prompt at the bottom of [rows], or -1: the plan
 * footer as the last row that holds text; or "y  Yes …" and "n  No …" with the trust hint right under
 * them and only the menu's own rows after ([letterMenuTail], the card parser's rule). A mention of
 * either anywhere else is not one.
 */
internal fun grokPlanOrTrustBottom(rows: List<String>): Int {
    val last = rows.indexOfLast { it.isNotBlank() }
    if (last < 0) return -1
    if (GROK_PLAN_FOOTER_ROW.matches(rows[last])) return last
    val no = rows.indexOfLast { GROK_TRUST_NO.matches(it) }
    if (no < 1 || !GROK_TRUST_YES.matches(rows[no - 1])) return -1
    val hint = (no + 1..last).firstOrNull { rows[it].isNotBlank() } ?: return -1
    if (!GROK_TRUST_HINT.matches(rows[hint]) || !letterMenuTail(rows.subList(no + 1, rows.size))) return -1
    return last
}
/**
 * Grok's live thinking panel in [rows] from its title row [top]: down its "┃" gutter to a dialog's own
 * boundary in the same gutter (Codex's per-commit review of 7d6950b: a box title, a radio row, a
 * highlighted option run), and, when it stops at a menu with no box title, back to its last blank "┃" row, so a question
 * line right above the dialog's options is the dialog's, not thought (review of 894e44b). No footer
 * elsewhere on the screen decides it: a select footer under the panel is a question row of its own.
 */
internal fun grokThinkingPanel(rows: List<String>, top: Int): IntRange {
    var end = top
    while (end + 1 < rows.size && GROK_GUTTER_ROW.containsMatchIn(rows[end + 1]) && !grokDialogBoundary(rows, end + 1)) end++
    // A menu with no box title of its own: its question is the rows after the panel's last blank row.
    if (end + 1 < rows.size && MENU_OPTION_ROW.find(rows[end + 1]) != null && !GROK_RADIO_ROW.containsMatchIn(rows[end + 1])) {
        (end downTo top + 1).firstOrNull { GROK_BLANK_GUTTER.matches(rows[it]) }?.let { end = it }
    }
    return top..end
}
private val GROK_BLANK_GUTTER = Regex("""^\s*┃\s*$""")

/**
 * [plain] with Grok's live thinking panel above a dialog in the same gutter blanked out (its rows kept,
 * empty), so the card's question is the dialog's own rows, never the thought above them.
 */
internal fun grokWithoutThinkingPanel(plain: String): String {
    val rows = plain.lines()
    val top = rows.indexOfLast { GROK_THINKING_PANEL.matches(it) }
    if (top < 0) return plain
    val panel = grokThinkingPanel(rows, top)
    if (panel.last + 1 >= rows.size || !GROK_GUTTER_ROW.containsMatchIn(rows[panel.last + 1])) return plain
    return rows.drop(panel.last + 1).joinToString("\n")
}

/** A Grok approval or question title in the same gutter as its radio rows. */
private val GROK_BOX_TITLE = Regex("""^\s*[│┃|]?\s*([›?])\s+\S""")

/**
 * Whether [rows] at [i] starts a Grok dialog in the thinking panel's gutter (never thought text): a box
 * title, a radio row, the always row, or a highlighted option row with the next option right under it
 * (one highlighted row alone, as thought may quote it, is not a menu).
 */
private fun grokDialogBoundary(rows: List<String>, i: Int): Boolean {
    val r = rows[i]
    if (GROK_BOX_TITLE.containsMatchIn(r) || GROK_RADIO_ROW.containsMatchIn(r) || GROK_UNNUMBERED_ALWAYS.matches(r)) return true
    val m = MENU_OPTION_ROW.find(r) ?: return false
    if (m.groupValues[1].isBlank()) return false
    val next = rows.getOrNull(i + 1)?.let { MENU_OPTION_ROW.find(it) } ?: return false
    return menuOptionKey(next).toIntOrNull() == menuOptionKey(m).toIntOrNull()?.plus(1)
}

private val GROK_COMPOSER_TOP = Regex("""^\s*╭─+╮\s*$""")
private val GROK_COMPOSER_ROW = Regex("""^\s*│\s*❯""")
private val GROK_COMPOSER_BOTTOM = Regex("""^\s*╰""")
/** A row inside the message box's frame: its "│" edge on the left. */
private val GROK_COMPOSER_FRAME = Regex("""^\s*│""")

/**
 * 2.2.8 (the user: "grok is stuck on a question I can't answer"): Grok draws its live thinking panel in the
 * same "┃" gutter as its approval box ("┃  ◆ Thinking…", "┃  …", its thought text), with its running
 * row under it ("⠧ Thinking… 44s   22m58s ⇣121k [stop]") and the message box below. That is Grok at
 * work, not a question: a card there could not be answered. True when Grok's running row, or the bottom
 * of its thinking panel, is lower on the screen than every row a Grok question is made of (an option
 * row, the "N/M:select" footer, the privacy banner's own rows, a whole plan review or folder trust
 * prompt at the screen's bottom, [grokPlanOrTrustBottom]), so a stale approval box scrolled above the work isn't a card either. A waiting approval draws
 * its running row above the box, never below. agy's GROKTHINK review: the thinking panel's own text
 * (a numbered point in it) and a draft in the message box ("│ ❯ 1. check foo │") are never question
 * rows, and a plan approval or folder trust prompt under a running row still is one.
 */
internal fun grokWorkingBelowAnyQuestion(plain: String): Boolean {
    val rows = plain.lines()
    var running = rows.indexOfLast { GrokMeta.statusRow(it) != null || GROK_RUNNING_ROW.matches(it) || GROK_THINKING_PANEL.matches(it) }
    if (running < 0) return false
    // The thinking panel runs on down its "┃" gutter: its body is Grok's thought, not a question
    // (up to an approval box's own radio rows, should one follow in the same gutter).
    // Its rows are never question rows.
    val composer = BooleanArray(rows.size)
    if (GROK_THINKING_PANEL.matches(rows[running])) {
        val panel = grokThinkingPanel(rows, running)
        for (i in panel) composer[i] = true
        running = panel.last
    }
    // The message box: its top edge, the "│ ❯" row, the rest of a draft, its bottom edge; never past
    // the first row outside its frame (Codex's per-commit review: a box drawn without its bottom edge
    // must not hide a live prompt under it).
    for (i in rows.indices) {
        if (!GROK_COMPOSER_TOP.matches(rows[i]) || i + 1 >= rows.size || !GROK_COMPOSER_ROW.containsMatchIn(rows[i + 1])) continue
        composer[i] = true
        var j = i + 1
        while (j < rows.size && (GROK_COMPOSER_FRAME.containsMatchIn(rows[j]) || GROK_COMPOSER_BOTTOM.containsMatchIn(rows[j]))) {
            composer[j] = true
            if (GROK_COMPOSER_BOTTOM.containsMatchIn(rows[j])) break
            j++
        }
    }
    val question = rows.indices.lastOrNull { i ->
        val r = rows[i]
        !composer[i] && (MENU_OPTION_ROW.find(r) != null || GROK_RADIO_ROW.containsMatchIn(r) || GROK_UNNUMBERED_ALWAYS.matches(r) ||
            GROK_SELECT_FOOTER.containsMatchIn(r) || GROK_PRIVACY_BUTTONS.containsMatchIn(r) || GROK_PRIVACY_ROW.matches(r))
    } ?: -1
    // A whole plan review or folder trust prompt at the bottom (Codex's per-commit review: never a
    // mention of their keys, and never one with Grok's running output under it).
    return running > maxOf(question, grokPlanOrTrustBottom(rows))
}

/** 2.3.0: Grok 1.0.116 can leave a number out of its approval rows ("1 (○)", "3 (●)"): two radio rows close by still make one menu. */
private fun grokRowSkipped(lines: List<String>, at: Int, number: Int, nextAt: Int, next: Int): Boolean =
    next > number && nextAt - at <= 2 && GROK_RADIO_ROW.containsMatchIn(lines[at]) && GROK_RADIO_ROW.containsMatchIn(lines[nextAt])

/** A row of Grok's box cut short with its "… Ctrl+F" mark at the right edge, the command's own expand hint aside. */
private val GROK_CUT_ROW = Regex("""^\s*┃.*…\s+Ctrl\+F\s*$""")
private val GROK_COMMAND_ROW = Regex("""^\s*┃\s+[│┆]""")
internal const val GROK_CUT_NOTE = "Grok cut a line above short (…). Ctrl+F in Terminal shows all of it."

/** 2.2.8: Grok's "… Ctrl+F to expand" row inside its approval box: the command is cut there. */
internal val GROK_EXPAND_HINT = Regex("""^(?:…|\.\.\.)\s*ctrl[-+]f to expand$""", RegexOption.IGNORE_CASE)
private val GROK_RADIO_ROW = Regex("""^\s*[│┃|]?\s*\d{1,2}\s+\([○●]\)\s+\S""")
internal val GROK_UNNUMBERED_ALWAYS = Regex("""^\s*[│┃|]?\s*\([○●]\)\s+(\S.*\(always-approve mode\))\s*[│┃|]?\s*$""")

/** 2.2.8: the card's key for Grok's unnumbered always-approve row, which the card shows but never sends. */
const val GROK_ALWAYS_APPROVE = "grok:always-approve"

/**
 * 2.2.8: why a choice is shown but can't be tapped, or null. Grok's "Yes, and don't ask again for
 * anything (always-approve mode)" switches Grok to approve every tool from then on, which is never
 * done without the user's say (the shared rules): the card shows it disabled, alerts and voice leave it
 * out, and an answer for it is refused.
 */
/**
 * The column [s] draws its character at [index] in, as a terminal lays it out: a tab moves to the next
 * multiple of 8, a wide character (CJK, an emoji) takes two columns, every other character one.
 */
internal fun displayColumn(s: String, index: Int): Int {
    var col = 0
    var i = 0
    while (i < index && i < s.length) {
        val cp = s.codePointAt(i)
        col = advanceDisplayColumn(col, cp)
        i += Character.charCount(cp)
    }
    return col
}

private fun advanceDisplayColumn(column: Int, codePoint: Int): Int = when {
    codePoint == '\t'.code -> (column / 8 + 1) * 8
    wideCodePoint(codePoint) -> column + 2
    else -> column + 1
}

private fun wideCodePoint(cp: Int): Boolean = cp in 0x1100..0x115F || cp in 0x2E80..0xA4CF || cp in 0xAC00..0xD7A3 ||
    cp in 0xF900..0xFAFF || cp in 0xFE30..0xFE4F || cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 || cp in 0x1F300..0x1FAFF ||
    cp in 0x20000..0x3FFFD

/** An option's own key hint at the end of its label: "(p)", "(esc)", "(y)". */
private val OPTION_KEY_TAIL = Regex("""\((?:[a-z]|esc)\)$""")

/** A radio row of its own ("(○) Yes, and don't ask again …"), never the label tail above it. */
private val WRAP_RADIO_ROW = Regex("""^\([○●◯◉]\)""")
/** Grok's always-approve option in full. */
private const val GROK_ALWAYS_FULL = "Yes, and don't ask again for anything (always-approve mode)"

/**
 * Codex's per-commit review of fe63209 (HIGH): a label the pane cut off anywhere inside Grok's
 * always-approve option ("Yes, and", "Yes, and don't ask again f") can't show what it approves, so it
 * is blocked too; a label that goes on past that point with its own scope ("… for mkdir commands in
 * /tmp/t") is not a cut-off one and stays usable.
 */
private fun grokAlwaysCutOff(label: String): Boolean =
    label.trim().trimEnd('…', '.').trim().length >= "Yes, and".length && grokCouldBeAlways(label)

/** Why [c] could be Grok's always-approve option cut off: a start of its label, short of the whole of it. */
internal fun grokCouldBeAlways(label: String): Boolean {
    val l = label.trim().trimEnd('…', '.').trim()
    return l.isNotEmpty() && l.length < GROK_ALWAYS_FULL.length && GROK_ALWAYS_FULL.startsWith(l, ignoreCase = true)
}

internal const val AMBIGUOUS_CHOICE_REASON =
    "Not sent: the pane cut this option's label off, so it could be the one that approves everything. Widen the pane, or use the terminal."

/**
 * Why [c] is never sent from the app, or null. The user (2026-11-25): an approve-from-now-on option is
 * offered behind its own confirmation ([approveAllAsk]); only what the app can't show or reach is
 * never sent: a label cut off so it could be the approve-everything option ([Choice.ambiguous], or a
 * cut-off start of Grok's), and Grok's unnumbered always-approve row, which no key the app sends selects.
 */
fun blockedChoiceReason(c: Choice): String? = when {
    c.keys == OPENCODE_FORM_CUSTOM -> "Open Terminal to type a custom answer."
    c.ambiguous || grokAlwaysCutOff(c.label) -> AMBIGUOUS_CHOICE_REASON
    c.keys == GROK_ALWAYS_APPROVE ->
        "Not sent: the app can't select this row with keys. It switches the agent to approve everything; use the terminal if you really mean to."
    else -> null
}

/**
 * the user (2026-11-25): an option that approves from now on, on any agent (Grok's "Yes, and don't ask
 * again for anything", Claude's and Codex's "don't ask again", "always", Oh My Pi's "for this session",
 * OpenCode's "Always allow", Hermes's allowlist), and any option the app won't send: a tap opens
 * "Approve everything from now on?" with its full label first. 2.2.20: an option that [Choice.changes] something counts too.
 */
fun approvesFromNowOn(c: Choice): Boolean =
    c.changes || c.ambiguous || c.keys == GROK_ALWAYS_APPROVE || grantsStandingPermission(c.label) || blockedChoiceReason(c) != null

/** The confirmation for [c] on [p]: its full label, the keys Confirm sends, or why it can't be sent. */
data class ApproveAllAsk(val label: String, val keys: List<String>?, val reason: String?)

/** [approvesFromNowOn]'s confirmation for [c] on the card [p], or null when [c] needs none. */
fun approveAllAsk(p: Prompt, c: Choice): ApproveAllAsk? {
    if (!approvesFromNowOn(c)) return null
    val keys = if (blockedChoiceReason(c) == null) menuKeys(p, c) else null
    // OpenCode's chat card is drawn without ANSI. The confirm action reads its live focus
    // before choosing any movement keys, just as for Allow once.
    val canReadLiveFocus = p.openCodePermission && !p.terminalReview && !p.historyReviewOnly && c in p.choices
    val reason = blockedChoiceReason(c) ?: if (keys == null && !canReadLiveFocus)
        "Not sent: the app can't tell which keys pick this option. Use the terminal." else null
    return ApproveAllAsk(c.label, keys, reason)
}

private val GROK_APPROVAL_SELECT = Regex("""^\s*\d{1,2}/\d{1,2}:select(?:\s+│|\s*$)""")
private val GROK_ANSWER_FOOTER = Regex("""^\s*\d{1,2}/\d{1,2}:answer\b""")
private val GROK_APPROVAL_FRAME = Regex("""^\s*[│┃|]""")

/**
 * 2.2.8 (the user: "grok has a question but keeps saying it changed and won't send"): Grok 4.7's approval
 * box as it draws it now: numbered radio rows ("2 (●) Yes, proceed", "3 (○) No, reject (type to add
 * feedback)") and, under them, an unnumbered "(○) Yes, and don't ask again for anything
 * (always-approve mode)" row, which the card shows disabled ([blockedChoiceReason]). A box whose
 * command is cut ("… Ctrl+F to expand") gives a [Prompt.clipped] card.
 */
internal fun grokApproval(plain: String, parsed: Prompt): Prompt {
    if (parsed.choices.isEmpty() || parsed.terminalReview) return parsed
    val rows = plain.lines()
    val dialog = parsed.dialogRows ?: return parsed
    val options = dialog.options.map { dialog.rows[it] }
    if (options.isEmpty() || options.any { !GROK_RADIO_ROW.containsMatchIn(it) }) return parsed
    val plainRows = rows.map(::cardRegionRow)
    // The dialog parser selected the newest option run. An identical older copy in scrollback
    // still forces the whole-screen send guard, but must not hide the live clipping indicator.
    val start = (0..rows.size - dialog.rows.size).lastOrNull { i ->
        dialog.rows.indices.all { j -> dialog.rows[j] == plainRows[i + j] }
    } ?: return parsed
    val first = start + dialog.options.first()
    val last = start + dialog.options.last()
    val heading = rows.take(first).asReversed().take(20)
        .takeWhile { !GROK_RADIO_ROW.containsMatchIn(it) && GrokMeta.statusRow(it) == null }
        .firstNotNullOfOrNull { GROK_BOX_TITLE.find(it)?.groupValues?.get(1) }
    // A wrapped label or closing border can stand between the last radio row and the footer.
    // A question's own answer footer wins over any select hint lower on the screen.
    val footer = rows.drop(last + 1).take(8)
        .takeWhile { !GROK_BOX_TITLE.containsMatchIn(it) && GrokMeta.statusRow(it) == null }
        .firstOrNull { GROK_APPROVAL_SELECT.containsMatchIn(it) || GROK_ANSWER_FOOTER.containsMatchIn(it) }
    val approval = heading != "?" && footer?.let(GROK_ANSWER_FOOTER::containsMatchIn) != true &&
        (heading == "›" || footer?.let(GROK_APPROVAL_SELECT::containsMatchIn) == true)
    // The shortest prefixes are ambiguous only in approval menus. A regular question can ask Yes/No.
    val p = if (!approval || parsed.choices.none { grokCouldBeAlways(it.label) }) parsed
        else parsed.copy(choices = parsed.choices.map { if (grokCouldBeAlways(it.label)) it.copy(ambiguous = true) else it }).withSpanOf(parsed)
    var out = p
    rows.getOrNull(start + dialog.rows.size)?.let { GROK_UNNUMBERED_ALWAYS.matchEntire(it) }?.let { m ->
        val label = m.groupValues[1].trim()
        if (out.choices.none { it.label == label }) out = out.copy(choices = out.choices + Choice(label, GROK_ALWAYS_APPROVE, false)).withSpanOf(p)
    }
    // Walk only the approval frame when looking above the options for clipped command text.
    var i = first - 1
    var clipped = false
    var cut = false
    while (i >= 0 && GROK_APPROVAL_FRAME.containsMatchIn(rows[i])) {
        if (GROK_CUT_ROW.matches(rows[i])) {
            cut = true
            // A cut row of the command itself: Approve needs the whole command. A cut reason only gets the note.
            if (GROK_COMMAND_ROW.containsMatchIn(rows[i])) clipped = true
        }
        if (GROK_EXPAND_HINT.matches(rows[i].trimStart().drop(1).trim().trimEnd('│', '┃', '|').trimEnd())) clipped = true
        i--
    }
    if (approval) {
        val shown = out.shownParts()
        out = out.copy(grokBox = true, parts = if (!cut) out.parts else shown.copy(blocks = shown.blocks + QBlock(QKind.TEXT, GROK_CUT_NOTE))).withSpanOf(p)
    }
    return if (clipped) out.copy(clipped = true).withSpanOf(p) else out
}

/**
 * Claude Code's sessions list (2.1.1, the user: "Claude might have had a question in chat that was not a
 * card but I couldn't see it in terminal view"). Left on an empty composer ("← for agents") moves the
 * session to the background and fills the screen with the list, and a question the session asks
 * then waits there ("Needs input", "1 awaiting input") without its dialog on screen. Captured from
 * Claude Code 2.1.329 in a throwaway container.
 */
private val CLAUDE_BACKGROUND_HINT = Regex("""^Your session moved to the background\b.*\besc returns to it\b""", RegexOption.IGNORE_CASE)
private val CLAUDE_AWAITING = Regex("""(?:^|\s)(\d{1,3}) awaiting input$""")

/**
 * How many sessions Claude's sessions list shows as awaiting input ("1 awaiting input"), 0 when
 * the list shows none, or the screen is not that list or a question dialog has replaced it (2.1.1).
 */
private fun liveClaudeBackgroundHint(rows: List<String>): Int {
    val hint = rows.indexOfLast { CLAUDE_BACKGROUND_HINT.containsMatchIn(it) }
    if (hint < 0) return -1
    val tail = rows.drop(hint + 1)
    if (tail.any { QUESTION_FOOTER.containsMatchIn(it) || isClaudePermissionFooter(it) }) return -1
    // The sessions list has its own composer and footer. Do not confuse that composer with
    // the foreground Claude conversation's composer or a later assistant turn.
    val listFooter = tail.indexOfLast { "enter to return · space to reply · ctrl+x to remove" in it }
    if (agentWentOn(tail.drop(listFooter + 1).filterNot { it == "❯ describe a task for a new session" })) return -1
    return hint
}

internal fun claudeSessionsAwaiting(text: String): Int {
    val rows = text.lines().takeLast(80).map { it.trim() }
    val hint = liveClaudeBackgroundHint(rows)
    if (hint < 0) return 0
    return rows.take(hint).firstNotNullOfOrNull { CLAUDE_AWAITING.find(it) }?.groupValues?.get(1)?.toIntOrNull() ?: 0
}

internal fun claudeBackgroundList(text: String): Prompt? {
    val rows = text.lines().takeLast(80).map { it.trim() }
    val hint = liveClaudeBackgroundHint(rows)
    if (hint < 0) return null
    val count = rows.take(hint).firstNotNullOfOrNull { CLAUDE_AWAITING.find(it) }
    val waiting = count?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val question = if (waiting > 0) "Claude's session is in the background, and its sessions list shows " +
        (if (waiting == 1) "a session" else "$waiting sessions") + " waiting for your input. Its question shows once you return to it."
        else "Claude's session is in the background, so its sessions list fills the screen. Return to it before sending anything."
    // Only lines that stay the same between reads, so the card's Esc passes the fresh-read check.
    val region = listOfNotNull(rows[hint], count?.value?.trim())
    return Prompt(question, emptyList(), region = region, claudeBackground = true)
}

/** A clipped Codex 0.172.0 request_user_input question whose wrapped question fills the 60x21 viewport above option 1. */
private fun detectClippedCodexQuestion(rows: List<String>): Prompt? {
    val trimmed = rows.dropLastWhile(String::isBlank)
    if (trimmed.size < 3) return null
    val optLine = trimmed.last()
    if (!optLine.startsWith("  ")) return null
    val om = CODEX_QUESTION_NUMBERED.matchEntire(optLine) ?: return null
    if (om.groupValues[2].isEmpty() || om.groupValues[3] != "1") return null
    val body = om.groupValues[4].trimEnd()
    if ("  " !in body && "(Recommended)" !in body) return null
    val prefix = trimmed.dropLast(1)
    if (prefix.any { r ->
            val t = r.trimStart()
            t.startsWith("› Ask Codex") || CODEX_COMMAND_HEADING.matches(t) || CODEX_OTHER_APPROVAL.matches(t)
        }) return null
    val prose = prefix.reversed().takeWhile { r ->
        r.isNotBlank() && r.startsWith("  ") &&
            r.trimStart().firstOrNull()?.let { ch -> ch !in "•›❯└─" } == true
    }.reversed()
    if (prose.size < 2) return null
    val qLines = dialogQuestionLines(prose) { it.trim() }
    val question = qLines.joinToString(" ") { it.text }.trim().ifBlank { return null }
    val parts = questionParts(qLines)
    return Prompt(question, emptyList(), terminalReview = true, topOffScreen = true, codexQuestion = true, parts = parts)
}

/** Claude Code's cue for a question held back while text is typed in its input box (2.1.329 bundle). */
private const val CLAUDE_DRAFT_CUE = "Claude has a question for you. It shows once you send or clear what you're typing."

/**
 * 2.2.19: Claude Code 2.1.352 draws the held question itself, with no highlight, over the input box and this footer
 * ("Send or clear your message to answer · ctrl+s to stash"); the one-line cue above is gone.
 */
private const val CLAUDE_DRAFT_FOOTER = "Send or clear your message to answer"

/** Whether Claude shows that a question waits behind the draft in its input box. */
internal fun claudeQuestionBehindDraft(text: String): Boolean =
    stripAnsi(text).lines().takeLast(80).any {
        val row = it.trim().trim('│', '┃', '|').trim()
        row == CLAUDE_DRAFT_CUE || row == CLAUDE_DRAFT_FOOTER || row.startsWith("$CLAUDE_DRAFT_FOOTER · ")
    }

// The cards of detectPlainPrompt, built out here: a call of Prompt takes a register for each of its fields, and that method
// has none to spare (tools/dex-register-check.sh).
private fun menuCard(question: String, choices: List<Choice>, selected: String?, escRejects: Boolean, parts: QuestionParts?, multi: Boolean,
    shortcuts: Boolean, approvalIdentity: String?, action: Choice?, topOff: Boolean, rebuiltTall: Boolean, region: List<String>?) =
    Prompt(question, choices, selected, escRejects = escRejects, parts = parts, multi = multi, shortcuts = shortcuts,
        approvalIdentity = approvalIdentity, claudeCheckboxAction = action, topOffScreen = topOff, rebuiltTallDialog = rebuiltTall, region = region)
private fun openCard(question: String?, region: List<String>) = Prompt(question ?: "This agent is waiting for you.", emptyList(), region = region)
private fun terminalCard(question: String, parts: QuestionParts?, region: List<String>) =
    Prompt(question, emptyList(), terminalReview = true, parts = parts, region = region)

private fun detectPlainPrompt(
    text: String,
    blocked: Boolean,
    agent: String?,
    version: String?,
    styled: String? = null,
): Prompt? {
    // 2.1.4: Claude's mode row and helper list under a dialog are not the agent going on after it.
    @Suppress("NAME_SHADOWING") val text = if (agent.equals("claude", true)) withoutClaudeChromeUnderDialog(text) else text
    if ((agent == null || agent.equals("claude", true)) && claudeUsageOpen(text)) return null
    // 2.1.4: Claude's /btw panel is a side answer, not a question.
    if ((agent == null || agent.equals("claude", true)) && claudeBtwOverlay(text) != null) return null
    if (agent.equals("claude", true)) claudeBackgroundList(text)?.let { return it }
    if (agent.equals("codex", true)) codexUpdatePrompt(text)?.let { return it }
    if (agent.equals("codex", true)) codexResumePickerPrompt(text)?.let { return it }
    if (agent.equals("codex", true)) {
        val rows = text.lines().takeLast(80)
        fun hints(row: String) = row.split('|').map(String::trim)
        val head = rows.indexOfLast { CODEX_QUESTION_PROGRESS.matches(it.trim()) || it.trim() == CODEX_UNANSWERED_TITLE }
        val footer = (head + 1..rows.lastIndex).lastOrNull { at ->
            rows[at].trim() == CODEX_UNANSWERED_FOOTER || hints(rows[at]).any(CODEX_QUESTION_SUBMIT::matches)
        } ?: -1
        if (head >= 0 || footer >= 0) {
            val confirmation = (head >= 0 && rows[head].trim() == CODEX_UNANSWERED_TITLE) ||
                (footer >= 0 && rows[footer].trim() == CODEX_UNANSWERED_FOOTER)
            val newer = if (footer >= 0) (footer + 1..rows.lastIndex).firstOrNull { at ->
                !isChrome(rows[at]) && !hints(rows[at]).all(CODEX_QUESTION_CONTINUATION::matches)
            } else (head + 1..rows.lastIndex).firstOrNull { at ->
                CODEX_COMMAND_HEADING.matches(rows[at].trim()) || CODEX_OTHER_APPROVAL.matches(rows[at].trim()) ||
                    (INPUT_ROW_UNDER.containsMatchIn(rows[at]) && !TYPED_ANSWER_HINT.containsMatchIn(rows[at]))
            }
            // Leave newer UI to the ordinary parser. A clipped native overlay must not
            // fall through as a generic actionable menu based on its numbered rows.
            if (newer != null) return detectPlainPrompt(rows.drop(newer).joinToString("\n"), false, agent, version)
            if (footer < 0 && !confirmation) return null
            val firstOpt = if (confirmation || head < 0) footer
                else (head + 1 until footer).firstOrNull { CODEX_QUESTION_OPTION.matches(rows[it].trim()) } ?: footer
            val question = when {
                confirmation -> CODEX_UNANSWERED_TITLE
                head < 0 -> "Codex has a question"
                else -> rows.subList(head + 1, firstOpt).map(String::trim)
                    .takeWhile { it.isNotBlank() && !CODEX_QUESTION_OPTION.matches(it) }
                    .joinToString(" ").ifBlank { "Codex has a question" }
            }
            // 2.2.8 (the user: "make sure all the question text is visible"): the card shows the whole
            // question, every paragraph and code block up to its options, not only its first paragraph.
            val qLines = if (confirmation || head < 0) emptyList()
                else dialogQuestionLines(rows.subList(head + 1, firstOpt)) { it.trim() }
            var parts = qLines.takeIf { it.isNotEmpty() }?.let(::questionParts)
            if (!confirmation && head >= 0 && firstOpt < footer) {
                val parsedOpts = mutableListOf<Triple<Int, Int, String>>()
                var focusedNum: Int? = null
                var focusedCount = 0
                var lastContentCol = -1
                var valid = true
                // 2.2.15 (the user: "It still doesn't render all questions"): on a narrow pane Codex puts each footer
                // hint on its own row ("tab to add notes" over "enter to submit answer"); hint rows above the
                // submit row end the options, they are not option text.
                val optEnd = (firstOpt until footer).firstOrNull { at ->
                    (at until footer).all { rows[it].isBlank() || CODEX_QUESTION_HINT_ROW.matches(rows[it].trim()) } &&
                        rows[at].isNotBlank()
                } ?: footer
                for (rIdx in firstOpt until optEnd) {
                    val line = rows[rIdx]
                    if (line.isBlank()) continue
                    val om = CODEX_QUESTION_NUMBERED.matchEntire(line)
                    if (om != null) {
                        val num = om.groupValues[3].toInt()
                        val body = om.groupValues[4].trimEnd()
                        val label = body.split(Regex("""\s{2,}"""), limit = 2).first().trim()
                        if (om.groupValues[2].isNotEmpty()) { focusedCount++; focusedNum = num }
                        lastContentCol = line.length - body.length
                        parsedOpts += Triple(rIdx, num, label)
                    } else {
                        val indent = line.indexOfFirst { !it.isWhitespace() }
                        val trimmed = line.trimStart()
                        if (parsedOpts.isEmpty() || lastContentCol < 0 || indent < lastContentCol + 2 ||
                            trimmed.startsWith("›") || trimmed.startsWith("❯") || trimmed.startsWith("•")) {
                            valid = false; break
                        }
                    }
                }
                if (valid && parsedOpts.size in 2..12 && focusedCount == 1 &&
                    parsedOpts.map { it.second } == (1..parsedOpts.size).toList()) {
                    val countMatch = CODEX_QUESTION_COUNT.find(rows[head].trim())
                    val curIdx = countMatch?.groupValues?.get(1)?.toIntOrNull()
                    val total = countMatch?.groupValues?.get(2)?.toIntOrNull()
                    val canMove = (footer..rows.lastIndex).any { rows[it].contains("←/→ to navigate questions") }
                    val tabs = if (curIdx != null && total != null && total >= 2 && canMove && curIdx in 1..total) {
                        (1..total).map { n -> QTab("Q$n", done = false, current = n == curIdx) }
                    } else emptyList()
                    val builtParts = (parts ?: questionParts(listOf(QLine(question)))).let {
                        if (tabs.isNotEmpty()) it.copy(tabs = tabs) else it
                    }
                    val identityRows = rows.subList(head, footer + 1).mapIndexed { offset, line ->
                        val rIdx = head + offset
                        if (rIdx in firstOpt until footer) {
                            CODEX_QUESTION_NUMBERED.matchEntire(line)?.let { om ->
                                "${om.groupValues[3]}. ${om.groupValues[4].trimEnd()}"
                            } ?: line
                        } else line
                    }
                    val identity = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(identityRows.joinToString("\n").toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) }
                    return Prompt(
                        question,
                        parsedOpts.map { (_, num, label) -> Choice(label, num.toString(), false) },
                        selected = focusedNum.toString(),
                        parts = builtParts,
                        codexQuestion = true,
                        shortcuts = false,
                        approvalIdentity = identity,
                    ).also { p ->
                        p.dialogRows = DialogRows(rows.subList(head, footer + 1).map(::cardRegionRow), parsedOpts.map { it.first - head })
                    }
                }
            }
            // 2.2.15: the review still lists the option rows Codex shows, so the question reads whole in the chat.
            val shownOptions = if (confirmation || head < 0) emptyList() else (firstOpt until footer).map { rows[it].trim() }
                .filter { it.isNotEmpty() && !CODEX_QUESTION_HINT_ROW.matches(it) }
            val listed = shownOptions.takeIf { o -> o.any { CODEX_QUESTION_NUMBERED.matches(it) } }
                ?.let { o -> (parts ?: questionParts(listOf(QLine(question)))).let { it.copy(blocks = it.blocks + o.map { r -> QBlock(QKind.TEXT, r.removePrefix("› ")) }) } }
            return Prompt(question, emptyList(), terminalReview = true, codexQuestion = true, parts = listed ?: parts)
        }
        detectClippedCodexQuestion(rows)?.let { return it }
    }
    val openCode = isOpenCode(agent)
    if (openCode) {
        detectOpenCodeWebSearch(text)?.let { return it }
    }
    if (agent.equals("hermes", true)) {
        // 2.2.18: a clarify panel stacked under a live approval (HermesClarify.kt): the approval is the card, with
        // the waiting question shown in it; the clarify gets its own card once the approval closes.
        hermesClarifyUnderApproval(text)?.let { stacked ->
            val approval = detectPlainPrompt(stacked.approvalScreen, blocked, agent, version) ?: return null
            val parts = approval.shownParts()
            return approval.copy(parts = parts.copy(blocks = parts.blocks + stacked.waiting.map { QBlock(QKind.TEXT, it) }))
                .withSpanOf(approval)
        }
        // 2.2.7: the modern layout's rules, session title and footer under a live prompt are chrome,
        // and the "⚠ ❯" input row says Hermes waits whatever herdr reports (HermesComposer.kt).
        hermesWaitingScreen(text)?.let {
            return hermesClassicClarify(it, verifiedCompactInput = true) ?: detectPlainPrompt(it, true, agent, version)
        }
        // 2.2.8: the classic CLI's clarify panel (HermesClarify.kt), proven by its hint and input rows.
        hermesClassicClarify(text)?.let { return it }
        if (hermesStaleClassicPanel(text)) return null
        hermesClarifyFrame(text)?.let { frame ->
            return frame.card ?: detectPlainPrompt(frame.remainder, false, agent, version)
        }
        detectHermesCommandPreview(text)?.let { return it }
        val rows = text.lines().takeLast(80)
        fun body(row: String) = row.trim().trim('│').trim()
        val hidden = rows.indexOfLast { HERMES_HIDDEN_COMMAND.matches(body(it)) }
        if (hidden >= 0) {
            // A clipped or stale preview must not reach the generic numbered-menu parser.
            val footer = (hidden + 1..rows.lastIndex).firstOrNull { HERMES_APPROVAL_FOOTER.matches(rows[it].trim()) }
                ?: return null
            val latest = rows.drop(footer + 1).joinToString("\n")
            if (latest.isNotBlank() && !HERMES_EMPTY_INPUT.matches(latest.trim())) {
                return detectPrompt(latest, blocked, agent, version)
            }
            // If the heading or frame was clipped, the truncation marker, reveal option and
            // live footer still identify a preview. Don't guess at the missing command text.
            return if (rows.subList(hidden + 1, footer).any { HERMES_SHOW_COMMAND.matches(body(it)) }) {
                terminalCommandReview(null)
            } else null
        }
        hermesLiveApprovalBox(text)?.let { box ->
            detectPlainPrompt(box, true, agent, version)?.takeIf { it.choices.isNotEmpty() }?.let { return it }
        }
    }
    val rules = ParserRules.forAgent(agent, version)
    // A question dialog on screen means the agent waits, whatever herdr reported.
    // 2.1.4: Claude's permission dialog, its hint row at the bottom, waits whatever herdr reported.
    @Suppress("NAME_SHADOWING") val blocked = blocked || showsQuestionDialog(text) ||
        (agent.equals("claude", true) && claudePermissionFooterAtBottom(text)) ||
        (rules.extraFooter?.let { f -> text.lines().takeLast(6).any { f.containsMatchIn(it) } } == true)
    var raw = claudeDialogWindow(text.lines(), agent)
    var pastDialog = false
    if (agent.equals("codex", true)) {
        val footer = raw.indexOfLast { CODEX_FOOTER.matches(it.trim()) }
        if (footer >= 0 && raw.drop(footer + 1).any { !isChrome(it) }) {
            raw = raw.drop(footer + 1)
            pastDialog = true
        }
    }
    if (agent.equals("agy", true)) agyAfterFileDialog(raw)?.let { after ->
        raw = raw.drop(after)
        pastDialog = true
    }
    var lines = raw.filter { it.isNotBlank() }.takeLast(40)
    if (lines.isEmpty()) return if (blocked) openCard(null, listOf(UNREAD_SCREEN)) else null

    val clean = { s: String -> s.trim().trim('│', '┃', '|', '╭', '╰', '╮', '╯', '─', ' ').trim() }
    if (agent.equals("codex", true) && CODEX_FOOTER.matches(lines.last().trim())) {
        val heading = lines.indexOfLast { CODEX_COMMAND_HEADING.matches(clean(it)) }
        if (heading >= 0 && lines.drop(heading + 1).none { clean(it).contains("Yes, proceed", ignoreCase = true) }) {
            return terminalCommandReview(null)
        }
    }
    // End each old dialog at its footer, then inspect any newer UI below it.
    val claudeFooterPattern = Regex(QUESTION_FOOTER.pattern + "|\\bEsc to (cancel|reject)\\s*[│┃|]*\\s*$", RegexOption.IGNORE_CASE)
    while (raw.isNotEmpty()) {
        val tab = lastLiveTabBar(raw, clean)
        if (tab >= 0) raw = raw.drop(
            if (tab > 0 && plainAskBar(clean(raw[tab])) && CLAUDE_DIALOG_TOP_RULE.matches(raw[tab - 1])) tab - 1 else tab,
        )
        if (tab < 0 && agent?.lowercase() != "claude") break
        val footer = raw.indices.firstOrNull { claudeFooterPattern.containsMatchIn(raw[it]) || claudeAskFooterAt(raw, it) } ?: break
        val span = claudeAskFooterSpan(raw, footer)
        val footerEnd = if (span > 1) footer + span - 1 else footer
        val tail = raw.drop(footerEnd + 1)
        val newer = tail.withIndex().any { (i, l) ->
            val input = INPUT_ROW_UNDER.containsMatchIn(l)
            val typedAnswer = input && TYPED_ANSWER_HINT.containsMatchIn(clean(l))
            // A plain-bar look-alike is not new UI (delta review M2).
            !typedAnswer && !proseBarAt(tail, i, clean) && (input || (clean(l).any(Char::isLetterOrDigit) &&
                !isChrome(l) && !(if (agent.equals("claude", true)) CLAUDE_STANDALONE_CARD_HINT else STANDALONE_CARD_HINT).matches(clean(l))))
        }
        if (!newer) { raw = raw.take(footerEnd + 1); break }
        raw = tail
        pastDialog = true
    }
    if (agent.equals("claude", true)) raw = withoutClaudeAskPreview(raw)
    lines = raw.filter { it.isNotBlank() }.takeLast(40)
    // 2.2.8 (Codex's review 4B): the row of raw each of lines is, so the guard gets the parser's own rows.
    val rawAt = raw.indices.filter { raw[it].isNotBlank() }.takeLast(40)
    val claudeAskScreen = agent.equals("claude", true) && claudeAskFooterStart(raw) >= 0
    val styledRaw = if (claudeAskScreen) alignStyledWindow(styled, raw) else null
    val hasClaudeGreyAnsi = styledRaw != null && styledRaw.any { '\u001B' in it && isClaudeGreyStyledRow(it) }
    val activeText = raw.joinToString("\n")
    val dialogAt = lastLiveTabBar(raw, clean)
    // "❯ 1. Yes", "  2. Yes, and don't ask again for …" (labels can be long; up to 200 characters).
    // Grok draws radio buttons instead: "1 (○) Yes, and don't ask again", "2 (●) Yes, proceed", with
    // (●) on the highlighted option, which ↑/↓ move and Enter picks (checked in Grok 4.7, 2026-11-13).
    // One or two digits (1.4.0, from a code review: option 10 and longer menus never became a card).
    // Muse Code marks the highlighted row with "⟩" (1.4.7: "⟩ 1. Allow this stage once (y)").
    // 1.4.9 (the card audit): Hermes's "❯ [ ] 1. pytest" (a checkbox before the number) and "❯ [1] Approve
    // Once" (a number in brackets), and pi's "→" highlight.
    val option = MENU_OPTION_ROW
    fun key(m: MatchResult) = menuOptionKey(m)
    fun label(m: MatchResult) = menuOptionLabel(m)
    val marked = mutableSetOf<Int>()
    val optionRows = lines.withIndex().mapNotNull { (i, l) ->
        option.find(l)?.let { m ->
            if (m.groupValues[1].isNotBlank() || m.groupValues[4] in setOf("(●)", "(◉)")) marked += i
            Triple(i, key(m), label(m))
        }
    }
    // Keep the last run of consecutive numbers (1, 2, 3 …), so a numbered list earlier on the
    // screen isn't mixed into the menu.
    val run = mutableListOf<Triple<Int, String, String>>()
    for (o in optionRows) {
        if (run.isNotEmpty() && o.second.toInt() != run.last().second.toInt() + 1 &&
            !(agent.equals("grok", true) && grokRowSkipped(lines, run.last().first, run.last().second.toInt(), o.first, o.second.toInt()))) run.clear()
        run += o
    }
    // 2.2.33: a list in the agent's last message is not the menu of the dialog drawn under it (Pi's "Yes" and "No",
    // Vibe's folder trust): a tap there would have answered the dialog with words that it does not show.
    if (run.isNotEmpty() && !agent.equals("claude", true) && ownMenuUnder(raw.drop(rawAt[run.last().first] + 1), agent, blocked)) run.clear()
    // An option's label wrapped onto the next line goes on there (1.4.9, from Grok's review: Copilot's
    // "(Manual" over "Approval for this session; …)"): the next line, when it is not an option row, while a
    // "(" is still open or it starts in lower case. A description under it (capitalised, its own sentence) is not.
    // The last option's last row (its label wrapped), in lines: the bottom of the dialog the guard checks.
    val claudeWrapWidth = if (claudeAskScreen) claudeAskWrapWidth(raw) else 0
    var lastOptionEnd = -1
    val numbered = run.map { (i, k, label) ->
        var full = label
        var prevLabelRowLen = lines[i].trimEnd().length
        var j = i + 1
        // Where the label starts on its row, as the terminal draws it: a wrapped row of it starts in the same column.
        val labelCol = option.find(lines[i])?.let { m -> (m.groups[2] ?: m.groups[6])?.range?.first?.let { displayColumn(lines[i], it) } } ?: -1
        while (j < lines.size && option.find(lines[j]) == null) {
            val next = clean(lines[j])
            // A radio row of its own ("(○) Yes, and don't ask again …") is never part of the label above
            // it, whatever else holds (Codex's per-commit review of fe63209).
            if (next.isEmpty() || WRAP_RADIO_ROW.containsMatchIn(next) || GROK_UNNUMBERED_ALWAYS.matches(lines[j])) break
            // A key hint under the last option ("ctrl+g to edit in editor") is not part of it.
            // 2.2.8 (agy's corpus): or it is the label's own "(…)" tail, wrapped onto its own row in a
            // narrow pane: Grok's "(always-approve mode)", Antigravity's "(Persist to settings.json)",
            // and only when it starts in the label's own column (Codex's per-commit review: a "(…)"
            // row of other output is not the label's).
            // Codex's per-commit review of 5672ba8: on every path, a "(…)" row joins only in the label's
            // column, counted as the terminal draws it (a tab to the next multiple of 8).
            val nextCol = lines[j].indexOfFirst { it !in " \t│┃|" }.let { if (it < 0) -1 else displayColumn(lines[j], it) }
            val parenRow = next.startsWith("(")
            // agy's re-review (MEDIUM): Codex's narrow pane wraps an option before its own key hint
            // ("2. Yes, and don't ask again for commands that start with" over "`python3 -` in … (p)"):
            // a row in the label's column that ends with the key hint the label still lacks is its rest.
            val keyTail = labelCol >= 0 && nextCol == labelCol && OPTION_KEY_TAIL.containsMatchIn(next) && !OPTION_KEY_TAIL.containsMatchIn(full)
            if (claudeAskScreen) {
                val structuralStop = labelCol < 0 || nextCol < labelCol ||
                    CLAUDE_DIALOG_TOP_RULE.matches(lines[j]) ||
                    CLAUDE_CHECKBOX_BUTTON.matches(lines[j]) ||
                    CLAUDE_SINGLE_CLIP_COUNT.matches(lines[j].trim()) ||
                    claudeAskFooterAt(lines, j) ||
                    KEY_HINT_LINE.containsMatchIn(next) ||
                    next.startsWith("Notes:")
                if (structuralStop || !isClaudeLabelContinuation(
                        plainRow = lines[j],
                        styledRow = styledRaw?.getOrNull(rawAt[j]),
                        hasAnsi = hasClaudeGreyAnsi,
                        currentLabel = full,
                        inDescription = false,
                        prevRowLen = prevLabelRowLen,
                        wrapWidth = claudeWrapWidth,
                    )) break
            } else {
                // 2.2.33: Claude's "Yes, and …" has no description, so a row in its label's column is what it allows
                // ("Skill(name)", "/folder", "(auto-approve file edits and"); cut off, the option did not say it.
                val grants = agent.equals("claude", true) && labelCol >= 0 && nextCol == labelCol && full.startsWith("Yes, and ")
                if (KEY_HINT_LINE.containsMatchIn(next) || !grants && (parenRow && (labelCol < 0 || nextCol != labelCol) ||
                    !(full.count { it == '(' } > full.count { it == ')' } || next.first().isLowerCase() ||
                        (parenRow && next.endsWith(")")) || keyTail))) break
            }
            full = "$full $next"
            prevLabelRowLen = lines[j].trimEnd().length
            j++
        }
        var d = j
        val descParts = mutableListOf<String>()
        if (claudeAskScreen && labelCol >= 0 && !isTypedAnswerChoice(full)) {
            while (d < lines.size && option.find(lines[d]) == null) {
                val row = lines[d]
                val dText = clean(row)
                val dCol = row.indexOfFirst { it !in " \t│┃|" }.let { if (it < 0) -1 else displayColumn(row, it) }
                if (dText.isEmpty() || dCol < labelCol ||
                    CLAUDE_DIALOG_TOP_RULE.matches(row) ||
                    CLAUDE_CHECKBOX_BUTTON.matches(row) ||
                    CLAUDE_SINGLE_CLIP_COUNT.matches(row.trim()) ||
                    claudeAskFooterAt(lines, d) ||
                    KEY_HINT_LINE.containsMatchIn(dText) ||
                    dText.startsWith("Notes:")) break
                descParts += dText
                d++
            }
        }
        lastOptionEnd = j - 1
        Choice(full, k, false, description = descParts.joinToString(" ").trim().takeIf { it.isNotEmpty() })
    }.distinctBy { it.keys }
    // The question: the text just above the first choice (up to four lines, skipping frame
    // lines), or else the last line on screen that ends with "?".
    // The whole question: every line above the first choice up to a blank line, the top of the
    // question's box or a rule (at most 20 lines), so a long question isn't cut.
    val firstOption = run.firstOrNull()?.let { raw.lastIndexOf(lines[it.first]) } ?: -1
    // Claude wraps a long single question inside its own vertical gutter. It may have no
    // question mark at the end of a row, and the single tab is not a multi-question tab bar.
    val singleClaudeBar = if (agent.equals("claude", true) && dialogAt < 0 && run.firstOrNull()?.second == "1" &&
        claudeAskFooterStart(raw) >= 0) {
        (firstOption - 1 downTo 0).firstOrNull { claudeAskTab(raw[it]) }?.takeIf { tab ->
            val questionRows = raw.subList(tab + 1, firstOption).filter { it.isNotBlank() }
            questionRows.isNotEmpty() && questionRows.all { it.startsWith("│ ") }
        }
    } else null
    // Grok's command rows ("│ git …·", "┆ …"), read whatever frame its box has (2.1.4): Grok's
    // screen, or any screen with a row in Grok's "┆" gutter.
    val grokRows = agent.equals("grok", true) || raw.any { r -> GrokMeta.commandRow(r, null)?.cont == true }
    var topOff = false
    // 2.2.8 (Grok's review 4): the top row of the question block the walk below read, so the card's
    // guard hashes exactly that block through the options ([Prompt.questionSpan]); -1 when none.
    var walkTop = -1
    val above = run.firstOrNull()?.let {
        val at = firstOption
        if (at <= 0) null else {
            // Each line, and whether it is a Grok command line ("┃  │ grok usage ..."), which follows
            // its title after ": " ("Print plan usage with no session id: grok usage ...").
            val got = mutableListOf<QLine>()
            // Claude's multi-question dialog: everything from its tab bar down to the options is the
            // question, including the review step's "● Close 537" / "→ Close it" rows (1.2.9).
            // 2.2.8: however tall the question is (it was 30 rows), and its fenced code kept row by row.
            val barAt = singleClaudeBar ?: (at - 1 downTo maxOf(0, at - TALL_QUESTION_ROWS))
                .firstOrNull { parseTabBar(clean(raw[it])) != null }
            if (barAt != null) {
                val questionStart = if (singleClaudeBar != null) barAt + 1 else barAt
                got += dialogQuestionLines(raw.subList(questionStart, at), clean)
                walkTop = barAt
                return@let got.takeIf { it.isNotEmpty() }
            }
            // 2.2.4: Claude's permission dialog, read by its frame however tall its command is.
            val framed = if (grokRows) null else claudeFramedDialog(raw, at, isRebuiltDialog(raw))
            if (framed != null) { topOff = framed.topOffScreen; walkTop = maxOf(framed.top, 0); return@let framed.lines }
            var i = at - 1
            // Blank lines inside a card are crossed (Antigravity puts one between "Requesting
            // permission for:", the command, and "Run this command?"), up to two of them; a rule, the
            // top of a box, or the agent's own activity lines above the card end the question.
            var gaps = 0
            var edgeRow = -1
            var gap = false
            // 2.2.8 (the user: "make sure all the question text is visible and well formatted especially
            // code"): a long question with code blocks was cut at its third blank line or 20th line.
            // A fenced block ("```" … "```") is read row by row, its rows and the blank lines around
            // it never end the question; inside a dialog drawn in a frame (the option rows start with
            // "│" or "┃": Grok, Copilot, OpenCode, Vibe, Hermes), a blank row of the frame does not
            // either, and the question ends where the frame does. Everything else ends it as before.
            val frame = raw[at].indexOfFirst { it != ' ' }.takeIf { it >= 0 && raw[at][it] in "│┃" }?.let { it to raw[at][it] }
            fun inFrame(r: String) = frame != null && r.length > frame.first && r[frame.first] == frame.second
            var inFence = false
            var freeGaps = 0
            // At most 20 lines, or 60 while none of them asks yet (1.4.8: a Muse card with a long command
            // put its "Would you like to run the following command?" more than 20 lines up); 2.2.8: up
            // to TALL_QUESTION_ROWS once the question holds a code block or crossed a blank row of its frame.
            while (i >= 0 && (got.size < 20 || (got.size < 60 && got.none { it.text.trimEnd().endsWith("?") }) ||
                    ((freeGaps > 0 || got.any { it.fence }) && got.size < TALL_QUESTION_ROWS))) {
                val l = raw[i]
                val c = clean(l)
                // 2.2.8: past the end of the dialog's frame, once the frame let the question run on.
                if (frame != null && freeGaps > 0 && l.isNotBlank() && !inFrame(l)) break
                val (bodyCol, bodyText) = rowBody(l)
                if (inFence || isFenceRow(bodyText)) {
                    if (l.trimStart().startsWith("╭") || l.trimStart().startsWith("┌") || l.trim().matches(Regex("""^[─━═]{3,}$"""))) break
                    got.add(0, QLine(bodyText.trimEnd(), fence = true, indent = bodyCol))
                    if (isFenceRow(bodyText)) inFence = !inFence
                    gap = false
                    i--; continue
                }
                // Grok's data-sharing banner can sit right above a card; it is its own question.
                if (got.isNotEmpty() && GROK_BANNER.containsMatchIn(c)) break
                // A rule on its own line ("──────") ends the question; clean() would empty it.
                if (got.isNotEmpty() && l.trim().matches(Regex("""^[─━═]{3,}$"""))) break
                // The top of Grok's light box ("╭───╮") ends its question; clean() would empty it and
                // the walk would cross it like a blank line into the reply above (2.1.4).
                if (grokRows && got.isNotEmpty() && l.trimStart().startsWith("╭")) {
                    val edgeTitle = l.trim().trim('╭', '╮', '─', ' ')
                    if (got.any { it.row } && edgeTitle.any(Char::isLetter)) { got.add(0, QLine(edgeTitle)); edgeRow = i }
                    break
                }
                // 2.2.8 (agy's corpus, 054): the bottom edge of the frame the options are drawn in, above
                // them, closes an older dialog: the question starts under it (never that dialog's footer).
                if (got.isNotEmpty() && frame != null && l.indexOfFirst { it != ' ' } == frame.first &&
                    l.trimStart().firstOrNull()?.let { it == '╰' || it == '└' || it == '┗' } == true) break
                if (l.isBlank() || c.isEmpty()) {
                    if (got.isNotEmpty() && !gap) {
                        gap = true
                        // 2.2.8: next to a code block, or a blank row inside the dialog's frame.
                        val above = raw.getOrNull(i - 1)?.let(::rowBody)
                        val byFence = (got[0].fence && isFenceRow(got[0].text)) || above?.second?.let(::isFenceRow) == true
                        // Code drawn as Markdown, indented past the text next to it, with no fences.
                        val byIndent = above != null && above.first >= 0 && got[0].indent >= 0 && kotlin.math.abs(got[0].indent - above.first) >= 4
                        if (byFence || byIndent || inFrame(l)) freeGaps++ else gaps++
                        if (gaps > 2) break
                        got[0] = got[0].copy(gapBefore = true)
                    }
                    i--; continue
                }
                if (l.trimStart().startsWith("╭") || l.trimStart().startsWith("┌") || c.matches(Regex("""^[─━═\-_\s]+$"""))) break
                // The agent's activity always ends the question; an echoed prompt does after a blank
                // line (1.2.7: before, Codex's card took in the conversation above it).
                // A status line (Grok's "… 7.5s 26s ⇣87.0k [↓][stop]", "esc to interrupt") ends it too,
                // wherever its marker is (1.2.7, the user: "make sure you parse it correctly").
                // Grok's "›" title inside its box's frame is not an echoed prompt, blank row or not (2.1.4).
                val framedTitle = grokRows && l.trimStart().firstOrNull()?.let { it == '┃' || it == '│' } == true
                if (got.isNotEmpty() && (ACTIVITY.containsMatchIn(c) || STATUS_LINE.containsMatchIn(c) ||
                        (agent.equals("codex", true) && (c.startsWith("■ ") || got.any { it.text == "Select Model and Effort" } && gap)) ||
                        (gap && PROMPT_ECHO.containsMatchIn(c) && !framedTitle))) break
                gap = false
                // Grok's command rows (2.1.4, the user: "Herdrdroid still shows vertical bars for grok questions
                // like this, parse then nicely maybe as newlines?"): read in any frame, each without its
                // gutter and wrap mark; a "┆" row joins the row above it only when that row wrapped.
                val cmdRow = if (grokRows) GrokMeta.commandRow(l, raw.getOrNull(i + 1)) else null
                if (cmdRow != null) {
                    if (cmdRow.text.isNotBlank()) got.add(0, QLine(cmdRow.text, cmd = true, row = true, cont = cmdRow.cont, wraps = cmdRow.wraps))
                    i--; continue
                }
                // A box inside the card's frame holds the command: Grok's "┃  │ grok usage", Copilot's
                // "│ │ mkdir -p sub" (1.2.9: Copilot's too, so it shows as a command).
                val tl = l.trimStart()
                val inner = tl.drop(1).trimStart()
                // Grok's wrapped command goes on over rows with a "┆" gutter and a "·" at the end of each
                // wrapped row (2.1.3, the user: "Notice the vertical pipe glyphs coming through"): command rows
                // too, without the gutter or the marks, so the card shows one command under its title.
                val gutter = tl.startsWith("┃") && inner.firstOrNull()?.let { it in GROK_GUTTER } == true
                val isCmd = (tl.startsWith("┃") || tl.startsWith("│")) && inner.startsWith("│") || gutter
                // Grok's "← → narrow scope" hint sits between the command and its options.
                // A dashed line with no words (the edges of Claude's diff box) separates paragraphs (1.4.9).
                if (!c.any(Char::isLetterOrDigit) && got.isNotEmpty()) got[0] = got[0].copy(gapBefore = true)
                // Grok's question card starts its question with a "?" icon (1.4.9).
                val row = if (gutter) c.trimStart { it in GROK_GUTTER || it == ' ' }.trimEnd().removeSuffix("·").trimEnd()
                    else if (isCmd && tl.startsWith("┃")) c.trimEnd().removeSuffix("·").trimEnd() else c
                if (row.any(Char::isLetterOrDigit) && !row.contains("narrow scope") && !row.contains("widen scope") && !(grokRows && GROK_EXPAND_HINT.matches(row.trim()))) got.add(0, QLine(row.trimStart('›', '❯', ' ').replace(Regex("""^\?\s+"""), ""), isCmd, bar = !isCmd && tl.startsWith("│"), indent = bodyCol))
                i--
                // 2.2.33: an approval starts at its own heading; a list or a reply right above it is the chat's.
                if (approvalHeadAt(agent, got)) break
            }
            walkTop = if (edgeRow >= 0) edgeRow else i + 1
            // A "┆" row goes on the line above only when that row ends in Grok's "·" wrap mark; else
            // it is a line of its own (2.1.4). The command reads in its true order, one line per row.
            val joined = mutableListOf<QLine>()
            for (q in got) {
                val prev = joined.lastOrNull()
                if (q.row && q.cont && prev != null && prev.row && prev.wraps && !q.gapBefore)
                    joined[joined.size - 1] = prev.copy(text = prev.text.trimEnd() + " " + q.text.trimStart(), wraps = q.wraps)
                else joined += q
            }
            withFenceIndent(joined).takeIf { it.isNotEmpty() }
        }
    }
    // The question's text (notifications, matching) leaves out Claude's tab bar; the app shows it as steps.
    val aboveText = above?.let { got ->
        val body = got.mapNotNull { l ->
            val bar = parseTabBar(l.text)
            when {
                bar == null -> l
                bar.second.isEmpty() -> null
                else -> QLine(bar.second)
            }
        }
        buildString {
            body.forEachIndexed { k, l ->
                if (k > 0) append(if (l.cmd && !body[k - 1].cmd) ": " else " ")
                append(l.text)
            }
        }.replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }
    }
    val question = aboveText ?: lines.lastOrNull { clean(it).endsWith("?") }?.let(clean)
    var parts = above?.let(::questionParts).takeIf { aboveText != null }
    val beforeOptions = lines.take(run.firstOrNull()?.first ?: lines.size)
    // 2.1.4: Claude Code 2.1.329's titles ("Bash command · from the general-purpose agent", and "Run
    // command" in its fitted dialog, which draws no "Do you want to proceed?").
    val approvalHeader = beforeOptions.any { clean(it).startsWith("Do you want to ") || COMMAND_INTRO.matches(clean(it)) ||
        (agent?.lowercase() != "codex" && (CLAUDE_COMMAND_TITLE.matches(clean(it)) || CLAUDE_REQUEST_SOURCE.containsMatchIn(clean(it)))) }
    val questionHeader = beforeOptions.any {
        !PROMPT_ECHO.containsMatchIn(it.trimStart()) && clean(it).endsWith("?") && !CODE_LINE.containsMatchIn(clean(it))
    }
    val plainEcho = raw.firstOrNull { it.isNotBlank() }?.trimStart()?.startsWith("❯ ") == true
    val rejectEcho = dialogAt < 0 && singleClaudeBar == null && !approvalHeader && !questionHeader &&
        (agent?.lowercase() == "claude" || (agent == null && plainEcho)) &&
        raw.any { PROMPT_ECHO.containsMatchIn(it.trimStart()) }


    // A numbered list is a menu only when the screen shows a real one: a highlight on one of its
    // rows (❯ › > ▶, or a filled radio), a question dialog's footer, or Vibe's card footer. A reply
    // that lists steps and ends with "?" is prose, not a question card (1.2.7, the user: "choices like
    // first, second, then, but they weren't mutually exclusive options").
    // Claude Code 2.1.326 renders Next/Submit separately from the numbered inputs. Down from
    // the final checkbox focuses it; Enter activates only the focused button. The label in the
    // tab bar and the generic Enter hint do not identify that button.
    val checkboxCount = numbered.takeWhile { isCheckbox(it.label) }.size
    val writeInLabel = numbered.getOrNull(checkboxCount)?.label
    val hasUncheckedWriteIn = dialogAt >= 0 && writeInLabel != null &&
        ((plainAskBar(clean(raw[dialogAt])) && isClaudeTypeSomethingLabel(writeInLabel)) ||
            writeInLabel.equals("Type something else", ignoreCase = true))
    val beforeActionCount = checkboxCount + if (hasUncheckedWriteIn) 1 else 0
    val actionButton = if (agent.equals("claude", true) && dialogAt >= 0 && checkboxCount >= 2 &&
        numbered.take(beforeActionCount).map { it.keys.toIntOrNull() } == (1..beforeActionCount).toList() &&
        numbered.drop(beforeActionCount).let { it.isEmpty() || it.singleOrNull()?.label == "Chat about this" }) {
        val end = run[beforeActionCount - 1].first
        val footer = claudeAskFooterStart(lines)
        val validFooter = footer > end && CLAUDE_STANDALONE_CARD_HINT.matches(
            lines.drop(footer).dropLastWhile(String::isBlank).joinToString(" ") { clean(it) },
        )
        if (!validFooter) null else {
            val buttons = (end + 1 until footer).mapNotNull { i ->
                CLAUDE_CHECKBOX_BUTTON.matchEntire(lines[i])?.let { i to it }
            }
            buttons.singleOrNull()?.takeIf { (i, button) ->
                // A number after the button may only be Claude's optional Chat row. No unknown
                // intervening controls or second focus marker can authorize an action.
                (end + 1 until footer).all { j -> j == i || isChrome(lines[j]) ||
                    j < i && lines[j].startsWith("     ") && !INPUT_ROW_UNDER.containsMatchIn(lines[j]) ||
                    j > i && beforeActionCount < run.size && j == run.last().first } &&
                    run.count { it.first in marked } + (if (button.groupValues[1].isNotEmpty()) 1 else 0) == 1
            }
        }
    } else null
    if (dialogAt >= 0 && run.none { it.first in marked } && actionButton == null) {
        return openCard(question, raw.takeLast(16))
    }
    val vibeCard = lines.takeLast(6).any { VIBE_CARD_FOOTER.containsMatchIn(it) }
    val realMenu = run.any { it.first in marked } || actionButton != null || showsQuestionDialog(activeText) || vibeCard
    // A card is at the bottom of the screen: under its last option only a few lines (a description,
    // a footer, the card's frame). A card with more under it is an old one left in the scrollback
    // after it was answered (1.4.9, the user: "Grok is stuck on another fake question box"): Grok's
    // "(●)" stays drawn there, so it looked like a live question while Grok was back at work.
    val below = run.lastOrNull()?.let { (at, _, _) ->
        lines.drop(maxOf(at, actionButton?.first ?: at) + 1)
    } ?: emptyList()
    val underCard = below.count { clean(it).any(Char::isLetterOrDigit) }
    // The agent's own activity ("● …", a spinner, a status line) or its input row under the options means
    // the agent went on after the card, however few lines that took (from Grok's review).
    // A box's own corner ("└────") is not activity: only a line with words counts.
    val wentOn = agentWentOn(below)
    val codex = agent.equals("codex", true)
    val beforeMenu = raw.take(firstOption.coerceAtLeast(0))
    val approvalRows = if (codex) beforeMenu.drop(beforeMenu.indexOfLast { CODEX_FOOTER.matches(it.trim()) } + 1)
        else beforeMenu
    val approvalStart = approvalRows.indexOfLast { row ->
        val body = clean(row)
        when (agent?.lowercase()) {
            "codex" -> CODEX_COMMAND_HEADING.matches(body) || CODEX_OTHER_APPROVAL.matches(body)
            "hermes" -> HERMES_COMMAND_HEADING.matches(body)
            else -> false
        }
    }
    val approvalIdentity = if (approvalStart < 0) null else java.security.MessageDigest.getInstance("SHA-256")
        .digest(approvalRows.drop(approvalStart).joinToString("\n").toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    if (codex && !wentOn) {
        val activeFooter = below.lastOrNull { !isChrome(it) }?.trim()?.let(CODEX_FOOTER::matches) == true
        val heading = approvalStart >= 0 && CODEX_COMMAND_HEADING.matches(clean(approvalRows[approvalStart]))
        val commandRows = if (heading) approvalRows.drop(approvalStart) else emptyList()
        val commandParts = codexCommandParts(commandRows)
        // Inspect the raw rows: an ellipsis can be both standalone and the only sign of clipping.
        val hidden = commandRows.drop(1).any { HIDDEN_CODEX_COMMAND.containsMatchIn(clean(it)) }
        val explicitKeys = numbered.all { SHORTCUT_LABEL.containsMatchIn(it.label) || ESC_LABEL.containsMatchIn(it.label) }
        val approvalChoices = numbered.any {
            it.label.startsWith("Yes, proceed", ignoreCase = true) ||
                it.label.startsWith("No, and tell Codex what to do differently", ignoreCase = true)
        }
        val otherApproval = approvalStart >= 0 && !heading
        if (realMenu && ((heading && (!activeFooter || numbered.size < 2 || commandParts == null || !explicitKeys || hidden)) ||
                (activeFooter && approvalChoices && !otherApproval && !heading))) {
            return if (activeFooter || blocked) terminalCommandReview(commandParts?.command) else null
        }
        if (commandParts != null) parts = commandParts
    }
    if (numbered.size in 2..20 && realMenu && underCard <= MAX_UNDER_CARD && !wentOn && !rejectEcho) {
        if (agent.equals("hermes", true) && approvalIdentity == null &&
            numbered.any { it.label.equals("Allow once", true) } &&
            numbered.any { it.label.equals("Deny", true) }) return terminalCommandReview(null)
        // Vibe draws no marker on the highlighted row; a fresh card highlights the first one.
        val selected = if (actionButton?.second?.groupValues?.get(1)?.isNotEmpty() == true) CLAUDE_CHECKBOX_ACTION
            else run.firstOrNull { it.first in marked }?.second ?: if (vibeCard) "1" else null
        val multi = numbered.count { isCheckbox(it.label) } >= 2
        val checkboxAction = actionButton?.let { Choice(it.second.groupValues[2], CLAUDE_CHECKBOX_ACTION, false) }
        // Codex (by name, or by its "Press enter to confirm or esc to cancel" footer) answers an
        // option by the key in its label; other agents keep arrows and Enter (1.4.2, from review).
        // Muse Code (1.4.7) does the same ("Allow this stage once (y)", "... (p)", "Abort the entire
        // command (esc)"), known by name or by its "Change approval defaults in /permissions" line.
        val shortcuts = agent?.lowercase() in setOf("codex", "muse") ||
            lines.takeLast(4).any { CODEX_FOOTER.containsMatchIn(it) || MUSE_CARD_FOOTER.containsMatchIn(it) }
        val rebuiltTall = agent.equals("claude", true) && isRebuiltDialog(text.lines())
        val codexPicker = codex && lines.any { clean(it) == "Select Model and Effort" } &&
            lines.takeLast(3).any { clean(it) == "enter select · esc back" }
        val finalChoices = if (codexPicker) numbered.map { c ->
            c.copy(label = c.label.split(Regex("""\s{2,}"""), limit = 2).first().trim())
        } else numbered
        if (codexPicker && below.any { clean(it) in setOf("↓", "↑", "↕") }) {
            val heading = question ?: "Select Model and Effort"
            val blocks = listOf(QBlock(QKind.HEADING, heading)) +
                finalChoices.map { QBlock(QKind.TEXT, "${it.keys}. ${it.label}") } +
                QBlock(QKind.TEXT, "More models are available in Terminal.")
            return terminalCard(heading, QuestionParts(emptyList(), blocks), raw)
        }
        return menuCard(question ?: "Choose an option", finalChoices, selected, vibeCard, parts, multi, shortcuts && !codexPicker,
            approvalIdentity, checkboxAction, topOff, rebuiltTall, if (topOff || rebuiltTall) raw else null)
            .also { p ->
                // 2.2.8 (Codex's review 4B): the parser's exact rows, the question block it read down to the
                // last option's last row, with each option's own row; none when they can't be mapped.
                val bottom = rawAt.getOrNull(lastOptionEnd) ?: -1
                val at = run.map { rawAt.getOrNull(it.first) ?: -1 }
                p.dialogRows = if (aboveText != null && walkTop in 0..firstOption && firstOption == at.firstOrNull() &&
                    bottom >= firstOption && at.all { it in walkTop..bottom } && run.size == numbered.size)
                    DialogRows(raw.subList(walkTop, bottom + 1).map { cardRegionRow(it) }, at.map { it - walkTop }) else null
            }
    }

    val yn = Regex("""[(\[]\s*[yY](?:es)?\s*/\s*[nN]o?\s*[)\]]""")
    val ynIndex = lines.indexOfLast { yn.containsMatchIn(it) }
    if (ynIndex >= 0 && ynIndex >= lines.size - 3) {
        return Prompt(clean(lines[ynIndex]), listOf(Choice("Yes", "y", true), Choice("No", "n", true)))
    }

    // Grok's privacy dialog (from /privacy): "○  Opt in" / "●  Opt out", the filled circle is the
    // current choice and the cursor; ↑/↓ and Enter answer it.
    detectGrokPrivacyDialog(text)?.let { return it }

    // A menu without numbers, as Kiro draws its approval card ("❯ Yes, single permission" over
    // "  Trust, always allow in this session" and "  No (Tab to edit)"); arrows and Enter answer it.
    if (blocked && agent?.let(::canonicalAgent) == "agy") agyUpgradeMenu(raw)?.let { return it }
    if (blocked) detectUnnumberedMenu(activeText)?.takeUnless { p ->
        rejectEcho && p.choices.any { Regex("""^\d{1,2}[.)]\s""").containsMatchIn(it.label) }
    }?.let { return it }

    // Buttons side by side (OpenCode's permission prompt, Vibe's folder trust) and options answered by a
    // letter (Grok's folder trust and plan review), 1.4.9.
    if (!openCode) detectButtonRow(activeText, numberedOk = agent.equals("vibe", true))?.let { return it }
    detectLetterMenu(activeText, blocked)?.let { return it }

    // Grok's data-sharing banner, when nothing else is being asked: answered through /privacy.
    if (showsGrokBanner(text)) return GROK_PRIVACY_PROMPT

    // Looks like a question (herdr says it waits, or a question footer shows) but nothing above
    // understood it (1.4.0): the fallback card shows the bottom of the screen and generic keys.
    val footer = lines.takeLast(6).any { claudeFooterPattern.containsMatchIn(it) }
    // A line near the bottom that asks: a sentence ending in "?", not code ("val name: String?",
    // "// why?") and not inside a box (omp's code view) (1.4.2, from review).
    val askingLine = raw.withIndex().filter { it.value.isNotBlank() }.takeLast(6).lastOrNull { (i, l) ->
        val t = l.trimStart()
        val echoAt = (i downTo 0).firstOrNull { PROMPT_ECHO.containsMatchIn(raw[it].trimStart()) }
        var continuationColumn = Int.MAX_VALUE
        val echoLine = rejectEcho && echoAt != null && (echoAt..i).all { at ->
            val row = raw[at]
            val match = option.matchEntire(row)
            when {
                row.isBlank() -> false
                match != null -> { continuationColumn = match.groups[6]!!.range.first; true }
                else -> row.takeWhile { it.isWhitespace() }.length >= continuationColumn
            }
        }
        val askingText = if (rejectEcho && !echoLine) option.matchEntire(l)?.let { label(it) } ?: clean(l) else clean(l)
        !echoLine && t.firstOrNull()?.let { it in "│┃|╭╰" } != true &&
            ASKING_SENTENCE.matches(askingText) && !CODE_LINE.containsMatchIn(askingText)
    }
    val asks = askingLine != null
    // An agent's error (a failed compaction, a rate limit) is not a question, whatever herdr says:
    // no card; the pane shows it as an error banner (1.4.2). A sentence that asks still gets its card.
    if (!asks && detectAgentError(text) != null) return null
    // herdr's "blocked" alone is not a question (1.4.2: opencode's plugin kept a pane blocked after
    // a failed compaction, even on a fresh session, and the app showed an empty card). The fallback
    // card needs something question-like on screen too: a question footer, or a sentence near the
    // bottom that asks. After a dialog has scrolled into history, herdr can still report it as
    // blocked; don't let that status turn subsequent prose into a new card. A current footer or
    // other recognized prompt controls still work without waiting for the status to change.
    if ((footer && !rejectEcho) || (blocked && asks && !pastDialog && !openCode)) {
        val region = raw.dropLastWhile { it.isBlank() }.takeLast(16).map { clean(it) }.dropWhile { it.isEmpty() }
        val fallbackQuestion = if (rejectEcho) askingLine?.value?.let(clean) else question
        return openCard(fallbackQuestion, region.takeIf { r -> r.any { it.isNotBlank() } } ?: listOf(UNREAD_SCREEN))
    }
    return null
}

/** The choice keys of Grok's data-sharing question; [AppViewModel] answers them through /privacy. */
const val GROK_PRIVACY_OUT = "grok-privacy:out"
const val GROK_PRIVACY_IN = "grok-privacy:in"
val GROK_PRIVACY_PROMPT = Prompt(
    "Help improve Grok: share coding data with SpaceXAI?",
    listOf(Choice("Opt out (keep it off)", GROK_PRIVACY_OUT, false), Choice("Opt in", GROK_PRIVACY_IN, false)),
)

/** Grok's "Help improve Grok ... [Opt out] [Opt in]" banner is on screen (2026-11-13, Grok 4.7). */
fun showsGrokBanner(text: String): Boolean {
    val tail = text.lines().takeLast(40).joinToString("\n")
    return tail.contains("Help improve Grok") && Regex("""\[Opt out]\s*\[Opt in]""").containsMatchIn(tail)
}

private const val GROK_PRIVACY_TITLE = "Coding data, retention, and training"
private val GROK_PRIVACY_OVERLAY_FOOTER =
    Regex("""↑/↓ nav\s*\|\s*Enter select\s*\|\s*double-click select\s*\|\s*Esc cancel""")

/** A settings overlay can retain the old composer and transcript outside its rectangular frame. */
internal fun grokPrivacyOverlay(text: String): Prompt? {
    val rows = text.lines().dropLastWhile(String::isBlank).takeLast(60)
    val title = "┌─ Settings › $GROK_PRIVACY_TITLE "
    val top = rows.indexOfLast { title in it }
    if (top < 0 || rows.size - top < 5) return null
    val left = rows[top].indexOf(title)
    val right = rows[top].indexOf('┐', left + title.length)
    if (right < 0) return null
    val bottom = rows.last()
    if (bottom.getOrNull(left) != '└' || bottom.getOrNull(right) != '┘' ||
        !bottom.substring(left + 1, right).all { it == '─' }) return null
    val body = rows.subList(top + 1, rows.lastIndex)
    if (body.any { it.getOrNull(left) != '│' || it.getOrNull(right) != '│' }) return null
    if (rows.drop(top).none { it.take(left).isNotBlank() || it.drop(right + 1).isNotBlank() }) return null
    val frame = rows.drop(top).map { it.substring(left, right + 1) }
    if (body.none { it.substring(left + 1, right).trim() == GROK_PRIVACY_TITLE } ||
        !GROK_PRIVACY_OVERLAY_FOOTER.matches(body.last().substring(left + 1, right).trim())) return null
    val choices = frame.mapNotNull(GROK_PRIVACY_ROW::matchEntire)
    if (choices.map { it.groupValues[2] } != listOf("Opt in", "Opt out") ||
        choices.count { it.groupValues[1] in setOf("●", "◉") } != 1) return null
    return Prompt("Review Grok's privacy settings", emptyList(), region = frame, terminalReview = true)
}

/**
 * Grok's /privacy dialog: a box headed "Settings › Coding data, retention, and training" with rows
 * "○  Opt in" and "●  Opt out" (the filled circle is the current choice and the cursor) and the
 * footer "↑/↓ nav | Enter select | ... | Esc cancel".
 */
fun detectGrokPrivacyDialog(text: String): Prompt? {
    grokPrivacyOverlay(text)?.let { return it }
    val lines = text.lines().takeLast(40)
    if (lines.none { it.contains("Coding data, retention, and training") }) return null
    val rows = lines.mapNotNull(GROK_PRIVACY_ROW::matchEntire)
    if (rows.size != 2) return null
    val choices = rows.mapIndexed { i, m -> Choice(m.groupValues[2], (i + 1).toString(), false) }
    val selected = rows.indexOfFirst { it.groupValues[1] in setOf("●", "◉") }.takeIf { it >= 0 }?.let { (it + 1).toString() }
    return Prompt("Grok: share coding data with SpaceXAI (Coding data, retention, and training)?", choices, selected)
}

/**
 * What Grok's input box holds, from its bottom box ("│ ❯ text │"); null when no input line is
 * found (a dialog is open, say). Used to make sure it is empty before typing /privacy: on
 * 2026-11-13 the app's own usage check had left "/usage" there and "/privacy" went to the model
 * as "/usage/privacy".
 */
fun grokInputText(text: String): String? {
    if (grokPrivacyOverlay(text) != null) return null
    val m = text.lines().takeLast(12).asReversed().firstNotNullOfOrNull { Regex("""^\s*[│┃|]\s*❯ ?(.*?)\s*[│┃|]?\s*$""").find(it) }
    return m?.groupValues?.get(1)?.trim()
}

/** Links and sign-in codes on an agent's screen, for one-tap Open and Copy (a /login flow, say). */
data class ScreenLinks(val urls: List<String>, val codes: List<String>)

fun screenLinks(text: String): ScreenLinks {
    val tail = text.lines().takeLast(60).joinToString("\n")
    val urls = Regex("""https?://[A-Za-z0-9.-]+(?::\d+)?(?:/[^\s│┃|"'<>)\]]*)?""").findAll(tail)
        .map { it.value.trimEnd('.', ',', ';', ':') }.distinct().toList().takeLast(3)
    // Device codes such as "ABCD-1234" (GitHub, Microsoft) or "ABCD-EFGH-IJKL".
    val codes = Regex("""(?<![A-Za-z0-9-])[A-Z0-9]{4}(?:-[A-Z0-9]{4}){1,2}(?![A-Za-z0-9-])""").findAll(tail)
        .map { it.value }.filter { c -> c.any { it.isDigit() } || c.any { it.isLetter() } }.distinct().toList().takeLast(2)
    return ScreenLinks(urls, codes)
}

/**
 * The app's name for an agent kind. herdr versions and integrations name some agents differently
 * (Antigravity's integration is "antigravity-cli"), and every per-agent rule in the app (footer
 * models, usage checks, commands, log readers) keys on these names.
 */
fun canonicalAgent(name: String): String {
    val n = name.trim().lowercase()
    // Muse Code's launcher execs "muse-bin-<version>", the program name herdr-core reports (1.4.5,
    // from Grok's review); a path to either counts too.
    if (Regex("""(^|/)muse(-bin-[\w.+-]+)?$""").containsMatchIn(n)) return "muse"
    return canonicalKind(n)
}

private fun canonicalKind(n: String): String = when (n) {
    "agy", "antigravity", "antigravity-cli", "antigravity_cli", "gemini-antigravity" -> "agy"
    "claude-code", "claude_code", "claudecode" -> "claude"
    "codex-cli", "openai-codex" -> "codex"
    "grok-cli", "grok-build" -> "grok"
    "copilot-cli", "github-copilot", "gh-copilot" -> "copilot"
    "oh-my-pi", "ohmypi" -> "omp"
    "pi-agent", "pi-coding-agent" -> "pi"
    "kiro-cli", "kiro-cli-chat" -> "kiro"
    "vibe-rs", "mistral-vibe", "vibe-acp" -> "vibe"
    "muse-code", "meta-muse", "muse-cli" -> "muse"
    "freehand-ai", "free-hand", "microsoft-freehand" -> "freehand"
    "junie-cli", "jetbrains-junie", "junie_cli" -> "junie"
    else -> n
}

/**
 * Agents whose own key moves a running command to the background, and that key. Checked in each
 * program on 2026-11-13: Claude Code (task:background, Ctrl+B), OpenCode (session.background, "Background
 * blocking session tools", Ctrl+B), Grok ("Ctrl+B sends the running foreground command to the
 * background") and Antigravity ("Press ctrl+b to send a long task to the background"). Not offered
 * elsewhere: in pi and Oh My Pi Ctrl+B moves the cursor left, in Hermes it is push-to-talk, and
 * Codex, Copilot, Kiro and Vibe have no such key. Muse Code 1.4.20 has it ("ctrl + b to send to background", 1.4.5).
 */
object Backgrounding {
    // Muse Code 1.4.20's /help: "ctrl + b to send to background" (1.4.5).
    // Freehand 0.1.5 has no background key (no Ctrl+B), so it is not offered here.
    private val agents = setOf("claude", "opencode", "grok", "agy", "muse")
    const val KEY = "ctrl+b"
    fun supported(agent: String?): Boolean = ruleAgent(agent) in agents
}

/** The program that runs an agent kind, where it differs from the kind's name. */
fun agentExecutable(kind: String): String = when (kind) {
    "kiro" -> "kiro-cli"
    else -> kind
}

/** The agent kinds `herdr agent start --kind` accepts among those the app can start. */
/**
 * 2.2.15: agents herdr detects but does not run, so `herdr agent prompt` refuses them with
 * "agent_not_ready" before any input (Vibe 3.2.1, checked live in a throwaway pane on 2026-12-04;
 * Kiro and Muse Code took the same prompt there). Their prompts are typed instead ([Herdr.agentPromptOrTyped]).
 */
internal val TYPED_PROMPT_AGENTS = setOf("vibe")

internal fun typedPromptFallback(agent: String?): Boolean = agent?.lowercase() in TYPED_PROMPT_AGENTS

// Freehand and Junie are absent: herdr 0.9.5 rejects `--kind freehand` and `--kind junie`
// ("unsupported interactive agent kind"), so both start as plain commands, the way Vibe does.
val HERDR_KINDS = setOf("claude", "codex", "opencode", "omp", "pi", "hermes", "grok", "copilot", "agy", "gemini", "kiro", "muse")

/**
 * An agent herdr doesn't recognize, known by the title its program gives the terminal.  Mistral
 * Vibe has no herdr integration and isn't detected, but it titles its terminal "Vibe".
 */
fun titleAgent(title: String): String? =
    if (Regex("""^vibe(\b|$)""", RegexOption.IGNORE_CASE).containsMatchIn(title.trim())) "vibe" else null

/** The agent a tab label names when herdr reports none: Vibe's, Freehand's and Junie's own label rules. */
internal fun agentFromTabLabel(tabLabel: String): String? {
    val label = tabLabel.trim()
    if (Regex("""^vibe(?:-\d+)?$""", RegexOption.IGNORE_CASE).matches(label)) return "vibe"
    if (Regex("""^freehand(?:-tmp\d+|-\d+)?$""", RegexOption.IGNORE_CASE).matches(label)) return "freehand"
    if (Regex("""^junie(?:-tmp\d+|-\d+)?$""", RegexOption.IGNORE_CASE).matches(label)) return "junie"
    return null
}

/** Freehand's or Junie's own banner or footer, used only when herdr reports no agent and the tab label and title give nothing. */
internal fun screenAgent(screen: String): String? {
    val plain = stripAnsi(screen)
    if (Regex("""^\s*Freehand\s+v\d""", RegexOption.IGNORE_CASE).containsMatchIn(plain)) return "freehand"
    if (Regex("""^\s*Junie\s+v\.\d""", RegexOption.IGNORE_CASE).containsMatchIn(plain)) return "junie"
    val lines = plain.lines().map { it.trim() }
    if (lines.any { it.endsWith("? for shortcuts") } && lines.any { it.contains("Ask anything · / commands · @ files") }) return "freehand"
    if (lines.any { it.startsWith("~ junie") } && lines.any { it.contains("Junie") }) return "junie"
    return null
}

/**
 * The keys row of Freehand's picker. A list that filters adds " · type to filter", or what was typed. A narrow pane cuts
 * the row anywhere from "↑↓ move · ent…" on; only a cut of exactly these words counts, so another program's keys do not.
 */
internal val FREEHAND_PICKER_FOOTER_PATTERN = "er select · esc cancel · type to filter".foldRight("") { c, rest -> "(?:$c$rest)?" }
    .let { cut -> """^\s*↑↓ move · ent(?:er select · esc cancel(?: · type to filter| · f(?:ilter: .*|[ilter:]*…))?|$cut…)\s*$""" }
internal val FREEHAND_PICKER_FOOTER = Regex(FREEHAND_PICKER_FOOTER_PATTERN)

/** The agents the app knows by name; any other program in a herdr-core terminal is a plain shell. */
private val KNOWN_AGENTS = setOf("claude", "codex", "pi", "omp", "grok", "agy", "copilot", "hermes", "opencode", "gemini", "cursor", "amp", "kiro", "vibe", "muse", "freehand", "junie")

/** The agent programs the New session sheet offers, in the order they are checked. */
internal val INSTALLED_AGENT_NAMES = listOf("claude", "codex", "opencode", "omp", "pi", "hermes", "grok", "copilot", "agy", "gemini", "kiro", "vibe", "muse", "freehand", "junie")

/**
 * herdr-core's terminal list (`hc ls --json`) as panes. Each terminal is its own tab; there are no
 * workspaces. A program that reports its state (OSC 7501) gives the status; one that doesn't shows
 * as unknown, and its "agent" is the program's name.
 */
fun corePanes(json: String): List<Pane> {
    val text = json.trim()
    val o = runCatching { JSONObject(text) }.getOrElse { JSONObject(text.lines().firstOrNull { it.trimStart().startsWith("{") } ?: "{}") }
    val arr = o.optJSONArray("terminals") ?: org.json.JSONArray()
    val list = (0 until arr.length()).mapNotNull { i ->
        val t = arr.optJSONObject(i) ?: return@mapNotNull null
        if (t.optString("state") == "finished") return@mapNotNull null
        val id = t.optString("address").ifBlank { return@mapNotNull null }
        val program = t.optString("agent")
        val agent = canonicalAgent(program).takeIf { it in KNOWN_AGENTS }
        Pane(
            id = id,
            tabId = id,
            workspaceId = "core",
            agent = agent,
            status = when (t.optString("status")) {
                "blocked" -> Status.NEEDS_YOU
                "working" -> Status.WORKING
                "done" -> Status.DONE
                "idle" -> Status.IDLE
                "error" -> Status.NEEDS_YOU
                else -> Status.UNKNOWN
            },
            title = t.optString("title").ifBlank { if (agent == null) program else "" },
            cwd = t.optString("cwd"),
            tabLabel = t.optString("name"),
        )
    }
    val order = listOf(Status.NEEDS_YOU, Status.WORKING, Status.DONE, Status.IDLE, Status.UNKNOWN)
    return list.sortedWith(compareBy({ order.indexOf(it.status) }, { it.id }))
}

/**
 * Finds which herdr a computer has, without starting anything: the TUI's `herdr status server`
 * says whether its server runs, and herdr-core counts as running when its socket and process are
 * both there (`hc server status` would start a core, so it isn't used).
 */
/** 2.2.6: the read is named "probe" in the diagnostic log. */
suspend fun detectBackend(ssh: HerdrSsh, herdrPath: String): Detected =
    kotlinx.coroutines.withContext(com.billmongan.herdrdroid.diag.ReadLabel("probe")) { detectBackendRead(ssh, herdrPath) }

private suspend fun detectBackendRead(ssh: HerdrSsh, herdrPath: String): Detected {
    val h = programPath(herdrPath.trim().ifBlank { "herdr" })
    val script = """
h=${'$'}(command -v $h 2>/dev/null || command -v herdr 2>/dev/null || { [ -x "${'$'}HOME/.local/bin/herdr" ] && echo "${'$'}HOME/.local/bin/herdr"; })
c=${'$'}(command -v hc 2>/dev/null || { [ -x "${'$'}HOME/.local/bin/hc" ] && echo "${'$'}HOME/.local/bin/hc"; })
tr=0; [ -n "${'$'}h" ] && "${'$'}h" status server 2>/dev/null | grep -q "status: running" && tr=1
cr=0; [ -S "${'$'}HOME/.local/state/herdr-core/default/default.sock" ] && pgrep -u "${'$'}(id -u)" -f herdr-core >/dev/null 2>&1 && cr=1
echo "@@detect ${'$'}{h:+1} ${'$'}tr ${'$'}{c:+1} ${'$'}cr ${'$'}c"
""".trimIndent()
    val out = ssh.exec(script).out.lines().firstOrNull { it.startsWith("@@detect") } ?: return Detected(true, false, false, false, null)
    return parseDetect(out)
}

fun parseDetect(line: String): Detected {
    // "@@detect <1 or empty> <0|1> <1 or empty> <0|1> <hc path>"; empty fields collapse, so read by position.
    val f = line.removePrefix("@@detect").split(' ')
    fun at(i: Int) = f.getOrNull(i).orEmpty()
    return Detected(at(1) == "1", at(2) == "1", at(3) == "1", at(4) == "1", at(5).ifBlank { null })
}

/**
 * The status a pane shows once what runs under it is known: an agent herdr calls idle, done or
 * unknown (Vibe) while its subagents, background tasks or shells still run is working. Used for
 * the open server and, since 1.2.8, every watched one (the user: "showing an agent as idle when it has
 * active shells running", the Claude pane on another server).
 */
fun withBusy(list: List<Pane>, busy: Map<String, Int>): List<Pane> = list.map { p ->
    if ((p.status == Status.IDLE || p.status == Status.DONE || p.status == Status.UNKNOWN) && (busy[p.id] ?: 0) > 0) p.copy(status = Status.WORKING, backgroundBusy = true) else p
}

/** 2.2.7: a file the computer has, checked: its path there, size and SHA-256 (hex; empty when only the size could be checked). */
data class UploadReceipt(val path: String, val size: Long, val sha256: String)

/** 2.2.7: the file on the computer didn't match what the phone sent, after one retry. */
class UploadMismatch(why: String) : Exception("The file didn't arrive whole ($why).")

/** 2.2.7: the upload itself failed; [permanent] when trying again won't help (a full disk, a refused folder). */
class UploadFailed(why: String, val permanent: Boolean) : Exception(why)

/**
 * 2.2.7: the remote command for one inbox upload of [size] bytes to [rel] (under the home folder).
 */
internal fun inboxUploadCommand(rel: String, size: Int): String {
    val f = "\"\$HOME\"/${shq(rel)}"
    val t = "\"\$HOME\"/${shq("$rel.part")}"
    // Written to a temporary name, then moved into place without replacing anything (mv -n); a
    // name already taken fails. The results follow a marker line, so a shell banner is skipped.
    // With no checksum tool there, only the size is checked, and said so.
    // 2.2.7 (Codex's review): moved into place only once it holds every byte, so a link cut
    // mid-upload (cat then sees an early end and exits 0) leaves only the ".part" file.
    return "mkdir -p \"\$HOME/.herdrdroid/inbox\" && cat > $t && " +
        "{ [ \$(wc -c < $t) -eq $size ] || { echo 'Only part of the file arrived, so it was not saved.' >&2; exit 5; }; } && { [ ! -e $f ] && mv -n $t $f && [ ! -e $t ]; } && " +
        "printf '%s\\n' $UPLOAD_MARKER $f && wc -c < $f && " +
        "{ sha256sum $f 2>/dev/null || shasum -a 256 $f 2>/dev/null || echo nosum; } | cut -d' ' -f1"
}

/** 2.2.7 (the user, "check right before send"): what a card's answer types. */
internal sealed class CardInput {
    data class Keys(val keys: List<String>) : CardInput()
    data class Text(val text: String, val enter: Boolean) : CardInput()
    data class Submit(val text: String) : CardInput()
}

/** The pane's occupant digest and its screen digest, as the card's last read saw them (hex SHA-256). */
internal data class CardGuard(val occupant: String, val screen: String)

/** Nothing was typed: the card's pane, or its screen, changed after the card's last read. */
internal class CardChanged : Exception("The question changed; not sent.")
/** Nothing was typed: the check on the computer couldn't run or couldn't read the pane. */
internal class CardCheckFailed(message: String = "Not sent. The check on the computer failed.", val busy: Boolean = false) : Exception(message)

internal const val CARD_CHANGED_EXIT = 3

/** 2.2.20: how often a "!" command is read and checked again while the screen keeps moving. */
internal const val BANG_TRIES = 3
/** Printed by the card check command when python3 was missing and the shell check ran instead. */
internal const val SHELL_CHECK_MARK = "@@herdrdroid-shell-check@@"

/** 2.2.7: [CARD_SEND_CHECK] in POSIX sh and awk, for a computer without python3 (resources/herdrdroid/card-check.sh). */
internal val CARD_SEND_CHECK_SH: String by lazy {
    checkNotNull(Herdr::class.java.getResourceAsStream("/herdrdroid/card-check.sh")) { "card-check.sh is missing" }
        .use { it.readBytes().toString(Charsets.UTF_8) }
}
internal const val CARD_CHECK_FAILED_EXIT = 4
/** 2.2.20: between the pane's details and its screen in [Herdr.cardReadCommand]'s output. */
internal const val CARD_READ_MARK = "@@herdrdroid-card-read@@"

/** The details and the screen, byte for byte, of one [Herdr.cardReadCommand]; null when the mark is missing. */
internal fun splitCardRead(out: String): Pair<String, String>? {
    val at = out.indexOf("$CARD_READ_MARK\n").takeIf { it >= 0 } ?: return null
    return out.substring(0, at) to out.substring(at + CARD_READ_MARK.length + 1)
}
/** 2.2.8: the occupant-only check ([occupantCheckCommand]) found another occupant: nothing was typed. */
internal const val OCCUPANT_CHANGED_EXIT = 5

/** 2.2.8: a message bound to a pane's occupant found another one there, checked on the computer; nothing was typed. */
internal class OccupantChanged : Exception("the pane changed")

/**
 * 2.2.8 (Codex's re-review 3): printed by the occupant-only check when it refuses (exit 5), and by the
 * command once the check passed, just before the first write. The two tell a refusal (nothing typed)
 * from a write that failed after it began (it may have gone in).
 */
internal const val OCCUPANT_REFUSED_MARK = "@@herdrdroid-occupant-refused@@"
internal const val OCCUPANT_PASSED_MARK = "@@herdrdroid-occupant-passed@@"
/** 2.2.8 (Codex's re-review 6): the card check's own refusal line (before exit 3), and the line just before the keys. */
internal const val CARD_REFUSED_MARK = "@@herdrdroid-card-refused@@"
internal const val CARD_PASSED_MARK = "@@herdrdroid-card-passed@@"

private const val PASTED_MARK = "@@herdrdroid-text-pasted@@"

/** A write began, but its result does not prove whether it reached the agent. */
internal class DeliveryUncertain(message: String) : Exception(message)

private val CARD_OCCUPANT_FIELDS = listOf("pane_id", "tab_id", "workspace_id", "agent", "foreground_cwd", "cwd", "terminal_id")
private val CARD_SESSION_FIELDS = listOf("kind", "agent", "value")

/**
 * The occupant digest of one `herdr pane get` pane: the fields [Occupant.of] is built from, raw
 * (pane, tab, workspace, agent, folders, terminal and the agent session), the same way
 * [CARD_SEND_CHECK] computes it on the computer.
 */
internal fun cardOccupantDigest(p: JSONObject): String {
    val out = java.io.ByteArrayOutputStream()
    // Each field framed by its UTF-8 length ("<bytes>:<value>\n"); "-\n" for a field that is
    // missing, null or not a string or whole number. No separator a value could contain.
    fun put(x: Any?) {
        val b = when (x) {
            is String -> x.toByteArray(Charsets.UTF_8)
            is Int, is Long, is java.math.BigInteger -> x.toString().toByteArray(Charsets.US_ASCII)
            else -> null
        }
        if (b == null) out.write("-\n".toByteArray()) else { out.write("${b.size}:".toByteArray()); out.write(b); out.write('\n'.code) }
    }
    val session = p.optJSONObject("agent_session")
    CARD_OCCUPANT_FIELDS.forEach { put(p.opt(it)) }
    CARD_SESSION_FIELDS.forEach { put(session?.opt(it)) }
    return sha256Hex(out.toByteArray())
}

/**
 * 2.2.7 (Codex's review): a running countdown changes nothing about the question, but only the
 * agent's own timer: the last "(Ns)" of a line that is, once its CSI styles are dropped, its
 * ASCII case folded and its ends trimmed, Hermes's approval or confirm hint and nothing else
 * ("↑/↓ to select, Enter to confirm (57s)", "type 1/2, or ↑/↓ to select, Enter to confirm (57s)").
 * The same "(12s)" anywhere else, a command's text included, is part of the question.
 * [CARD_SEND_CHECK] and card-check.sh apply exactly this rule.
 */
private val CARD_TIMER_LINE = Regex("""^(?:(type [0-9/]+, or )?↑/↓ to select, enter to confirm|↑/↓ to select, enter to lock, tab next question|type your answer and press enter)[ \t\r\u000B\u000C]*\([0-9]+s\)$""")
/** Hermes's hint row under a live prompt, with or without its countdown (a clarify with no deadline has none). */
private val CARD_HERMES_HINT = Regex("""^(?:(type [0-9/]+, or )?↑/↓ to select, enter to confirm|↑/↓ to select, enter to lock, tab next question|type your answer and press enter)(?:[ \t\r\u000B\u000C]*\([0-9]+s\))?$""")
/**
 * 2.2.15 (the user, 2026-12-04: "Hermes has a question it won't let me answer in herdrdroid the button does nothing"):
 * a long question's title on the rule is cut by Hermes with "..." where the rule's last "─" would be, so the
 * rule ends in "─", "..." or "…". Without that, the rule's spinner and running time made every check refuse.
 */
private val CARD_HERMES_RULE = Regex("""^──.*(?:─|\.\.\.|…)$""")
private val CARD_HERMES_INPUT = Regex("""^(?:⚠|\?|✎|🔐|🔑|⚙)\uFE0F?[ \t]*[❯›](?:[ \t].*)?$""")
private val CARD_HERMES_BOTTOM = Regex("""^─+$""")
/** Hermes's footer as [cardShown] gives it: "☤ <model> · ~188k/500k · …" (the model, then the context gauge). */
private val CARD_HERMES_FOOTER = Regex("""^☤ [^ ]+ · ~?[0-9][0-9.,]*[km]?/[0-9][0-9.,]*[km]?(?: · .*)?$""")
private val CARD_TIMER = Regex("""^(.*)\([0-9]+s\)""", RegexOption.DOT_MATCHES_ALL)
private val CARD_CSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

private fun asciiFold(s: String) = buildString(s.length) { for (c in s) append(if (c in 'A'..'Z') c + 32 else c) }

/** A digest no screen has: a screen with a NUL byte never matches. */
private val CARD_NO_MATCH = "0".repeat(64)

/**
 * 2.2.8 (the user: "OMP popped up another question it won't let me answer"): two rows Oh My Pi redraws every
 * second while its approval box waits, neither part of the question: its status row (a spinner and a
 * running time: "⠙ 4m > ⬢ <model> > 📁 <folder> ▶────"), which stands for itself as one fixed row, and a
 * tool box's bottom edge with its running time ("╰─── elapsed 3m46s ───╯"), whose time is left out.
 * 2.2.8 (Codex's reviews): only where Oh My Pi draws them, around one approval box proven by
 * [ompApprovalRegion]: the status row only as the row right under the box, and an elapsed edge only as
 * the bottom of the tool box just above it. Every row of the box itself counts as it is, so a command
 * row that looks like a status row is still part of the question. With no approval box, or one that
 * isn't proven (two box tops, a row inside it that isn't the box's, no bottom edge), no row is left out.
 * [CARD_SEND_CHECK] and card-check.sh apply exactly these rules.
 */
private val CARD_OMP_STATUS = Regex("""^[^ ]+ ([^ ]+ )?> (.* > )?📁 [^ ]+ (> .* )?▶─.*$""", RegexOption.DOT_MATCHES_ALL)
/**
 * 2.2.13 (Codex review): only the status row's two changing cells (the spinner and the running time) are left
 * out; the model, folder, Git segment (branch and dirty counts) and the gauge stay in the digest, so a changed
 * branch or dirty count refuses the send. The second cell is present only while the agent is working. The
 * same steps in [CARD_SEND_CHECK] and card-check.sh.
 * 2.3.1: the gauge fills the row, so it is a "─" shorter once the time goes from "9m" to "10m": a run of "─" counts as one.
 */
private val CARD_OMP_GAUGE = Regex("─+")
internal fun cardOmpStatusRow(row: String): String {
    var rest = row.substringAfter(' ')
    if (!rest.startsWith("> ")) rest = rest.substringAfter(' ')
    return "<status> " + CARD_OMP_GAUGE.replace(rest, "─")
}
private val CARD_OMP_ASK_TOP = Regex("""^╭─+[ \t]*ask([ \t]*·[ \t]*[0-9]+[ \t]+of[ \t]+[0-9]+[ \t]+answered)?([ \t]*\([0-9]+s\))?[ \t]*─*╮$""")
private val CARD_OMP_ASK_STATUS = Regex("""^❓ [0-9]+[hms]( ?[0-9]+[hms]){0,2} > ((⬢|⦸|◑) [^>]+ > )?📁 [^ \t]+ ▶─(─|[0-9.%kKmM]|╎|┃)*$""")
private val CARD_ELAPSED_ROW = Regex("""^╰─+ elapsed [0-9hms.]+ ─+╯$""")
private val CARD_ELAPSED = Regex("""elapsed [0-9hms.]+""")
private val CARD_OMP_BOX_TOP = Regex("""^╭─ allow tool: .*╮$""", RegexOption.DOT_MATCHES_ALL)
private val CARD_BOX_BOTTOM = Regex("""^╰─+╯$""")

/** A row as the checks match it: CSI styles dropped, ASCII case folded, ends trimmed. */
private fun cardShown(line: String): String =
    asciiFold(CARD_CSI.replace(line, "")).trim { it == ' ' || it == '\t' || it == '\r' || it == '\u000B' || it == '\u000C' }

/** Hermes's countdown only (see [CARD_TIMER_LINE]); every other row as it is. */
internal fun cardTimerLine(line: String): String =
    if (CARD_TIMER_LINE.matches(cardShown(line))) CARD_TIMER.replaceFirst(line, "$1(Ns)") else line

/**
 * 2.2.8 (Codex's re-review): the one approval box the digest may look around, or null when it isn't
 * proven. [shown] rows as [cardShown] gives them. The box: exactly one "╭─ allow tool: … ╮" top on the
 * screen, then only the box's own rows ("│…", "├…") down to its "╰───╯" bottom, the only such edge
 * under the top. The elapsed edge
 * (-1 for none): the nearest "╰─ elapsed … ─╯" within the three rows above the top, with no other box
 * edge between, and only as the bottom of a tool box ("╭…", then only "│…" rows). The same rule in
 * [CARD_SEND_CHECK] and card-check.sh.
 */
internal data class OmpRegion(val top: Int, val bottom: Int, val elapsed: Int)

internal fun ompApprovalRegion(shown: List<String>): OmpRegion? {
    val tops = shown.indices.filter { CARD_OMP_BOX_TOP.matches(shown[it]) }
    if (tops.size != 1) return null
    val top = tops.single()
    var bottom = -1
    for (i in top + 1 until shown.size) {
        val t = shown[i]
        if (CARD_BOX_BOTTOM.matches(t)) { bottom = i; break }
        if (!t.startsWith("│") && !t.startsWith("├")) return null
    }
    if (bottom < 0) return null
    // A second bottom-shaped edge anywhere under the top: which one closes the box isn't proven.
    if ((bottom + 1 until shown.size).any { CARD_BOX_BOTTOM.matches(shown[it]) }) return null
    var elapsed = -1
    for (i in top - 1 downTo maxOf(0, top - 3)) {
        val t = shown[i]
        if (CARD_ELAPSED_ROW.matches(t)) { elapsed = i; break }
        if (t.startsWith("╭") || t.startsWith("╰") || t.startsWith("│") || t.startsWith("├")) break
    }
    if (elapsed >= 0) {
        var j = elapsed - 1
        while (j >= 0 && shown[j].startsWith("│")) j--
        if (j < 0 || !shown[j].startsWith("╭")) elapsed = -1
    }
    return OmpRegion(top, bottom, elapsed)
}

/**
 * 2.2.8 (the user: "Hermes will ask a question occasionally that does not render in chat"): the two rows of
 * Hermes's modern composer that it redraws every second while a prompt waits, neither part of the
 * question: the composer's top rule (a spinner frame and the turn's running time on its left) and the
 * footer under it (the model, context gauge and timers). Only when they are proven to be the composer
 * under a live prompt, on a pane whose agent is Hermes: the last row on the screen with text is the
 * footer in Hermes's own shape ([CARD_HERMES_FOOTER]: "☤ <model> · ~188K/500K · …"), right under the composer's
 * bottom rule, right under a waiting input row ("⚠ ❯", "? ❯", "✎ ❯ …"), right under the top rule, right
 * under Hermes's hint row ([CARD_HERMES_HINT]). Each stands for itself as one fixed row; the hint, the
 * input row and every row of the prompt above count as they are. Returns the two indices, or null, and
 * when the layout can't be established every row keeps its bytes. Review 3 (Codex): the checks on the
 * computer take the agent from the occupant they read ("agent": "hermes", herdr's own name); the app
 * passes the pane's agent, so a pane whose name the app maps to Hermes but herdr does not reads
 * differently and the answer is refused, never sent. [CARD_SEND_CHECK] and card-check.sh apply exactly this rule.
 */
private fun hermesComposerRows(shown: List<String>): Pair<Int, Int>? {
    val footer = shown.indexOfLast { it.isNotEmpty() }
    if (footer < 4) return null
    val ok = CARD_HERMES_FOOTER.matches(shown[footer]) && CARD_HERMES_BOTTOM.matches(shown[footer - 1]) && CARD_HERMES_INPUT.matches(shown[footer - 2]) &&
        CARD_HERMES_RULE.matches(shown[footer - 3]) && CARD_HERMES_HINT.matches(shown[footer - 4])
    return if (ok) (footer - 3) to footer else null
}

/**
 * Oh My Pi's Ask status is volatile while the rest of the question is unchanged. Only normalize
 * the status directly above the final editor corner and below the hint of a complete Ask box.
 * Other text, every row of the box, the hint, and a different occupant all remain part of the check.
 * Keep this proof in step with the Python and POSIX checks.
 */
private fun ompAskStatusRow(shown: List<String>): Int? {
    val corner = shown.indexOfLast { it.isNotEmpty() }
    if (corner < 4 || shown[corner] != "╰─" || !CARD_OMP_ASK_STATUS.matches(shown[corner - 1]) ||
        !shown[corner - 2].startsWith("⎋ ")) return null
    var bottom = corner - 3
    while (bottom >= 0 && shown[bottom].isEmpty()) bottom--
    if (bottom < 2 || !CARD_BOX_BOTTOM.matches(shown[bottom])) return null
    var top = bottom - 1
    while (top >= 0 && shown[top].startsWith("│") && shown[top].endsWith("│")) top--
    return (corner - 1).takeIf { top >= 0 && top < bottom - 1 && CARD_OMP_ASK_TOP.matches(shown[top]) }
}

/**
 * 2.2.12 (the user: tapping a button on OpenCode's question said it changed and sent nothing): OpenCode keeps
 * redrawing under a live dialog (its status footer "~/dir  12K (6%)  ctrl+p commands", the right sidebar's
 * counters, a path). Under the dialog's own last hint row ("⇆ select  enter confirm" on a permission,
 * "enter submit  esc dismiss" on a question) only identified chrome rows are normalized ([openCodeChromeRow]). The dialog's rows, down to
 * and including that hint, keep their bytes. The first row to fix, or -1. Only on a pane whose agent
 * herdr names "opencode" or "opencode-…". [CARD_SEND_CHECK] and card-check.sh apply exactly this rule.
 */
private val CARD_OPENCODE_HINT = Regex("""(?:⇆|←→)[ \t]+select[ \t]+enter[ \t]+confirm$|enter[ \t]+(?:submit|confirm|toggle)[ \t]+esc[ \t]+dismiss$""")
internal fun isOpenCodeGuardAgent(agent: String?) = agent != null && (agent == "opencode" || agent.startsWith("opencode-"))
private fun openCodeUnderStart(shown: List<String>): Int {
    val hint = shown.indexOfLast { CARD_OPENCODE_HINT.containsMatchIn(it) }
    return if (hint < 0) -1 else hint + 1
}

/**
 * 2.2.12 round 2 (Codex BLOCK: a blanket sentinel hid new output that replaced a row under the dialog): of the
 * rows under the hint only POSITIVELY identified OpenCode chrome is normalized, each to its own sentinel; every
 * other row stays verbatim, so any other change refuses. C is a row with its ANSI, ends, leading "┃" bar and
 * spaces removed and ASCII lowercased. The patterns (defined once per language; [CARD_SEND_CHECK] and
 * card-check.sh hold the same text):
 *  - "" (blank, or the bar alone) and the status footer ("~/dir", "~/dir  14.2K (7%)  ctrl+p commands"): "<opencode-quiet>"
 *  - "press ctrl+b to move running work to the background": "<opencode-bg>"
 *  - sidebar counters ("1,234 tokens", "1% used", "$0.12 spent"): "<opencode-side>"
 *  - the running-tool spinner row (a braille glyph, a space, text): its first glyph becomes "*", the rest stays
 */
private val CARD_OC_FOOTER = Regex("""^(?:~(?:/[^ ]*)?|/[^ /]+/[^ ]*)(?: +[0-9][0-9.,]*[km]?(?: \([0-9]+%\))?)? +ctrl\+p commands$""")
private val CARD_OC_SIDE = Regex("""^(?:[0-9][0-9.,]*[km]? tokens|[0-9]+% used|\$[0-9][0-9.,]* spent)$""")
private val CARD_OC_SPIN = Regex("""^[\u2800-\u28ff] .""")
private val CARD_OC_SPIN_GLYPH = Regex("""[\u2800-\u28ff]""")
private fun openCodeChromeRow(line: String, shown: String): String? {
    val c = shown.removePrefix("\u2503").trimStart { it == ' ' || it == '\t' || it == '\r' || it == '\u000B' || it == '\u000C' }
    return when {
        c.isEmpty() || CARD_OC_FOOTER.matches(c) -> "<opencode-quiet>"
        c == "press ctrl+b to move running work to the background" -> "<opencode-bg>"
        CARD_OC_SIDE.matches(c) -> "<opencode-side>"
        CARD_OC_SPIN.containsMatchIn(c) -> CARD_OC_SPIN_GLYPH.replaceFirst(line, "*")
        else -> null
    }
}

/** The screen's rows as the digest takes them: [cardTimerLine] on each, Oh My Pi's two running rows and Hermes's composer rows. */
internal fun cardScreenRows(lines: List<String>, agent: String? = null): List<String> {
    val shown = lines.map { cardShown(it) }
    val ocUnder = if (isOpenCodeGuardAgent(agent)) openCodeUnderStart(shown).takeIf { it >= 0 } else null
    val r = ompApprovalRegion(shown)
    // Review 3 (Codex): only on a Hermes pane, as herdr names its agent in the occupant the checks read.
    val hermes = if (agent == "hermes") hermesComposerRows(shown) else null
    val ompAsk = if (agent == "omp") ompAskStatusRow(shown) else null
    return lines.mapIndexed { i, line ->
        when {
            i == hermes?.first -> "<hermes-rule>"
            i == hermes?.second -> "<hermes-footer>"
            i == ompAsk -> "<omp-ask-status>"
            ocUnder != null && i >= ocUnder && openCodeChromeRow(line, shown[i]) != null -> openCodeChromeRow(line, shown[i])!!
            r == null -> cardTimerLine(line)
            i in r.top..r.bottom -> line
            i == r.elapsed -> CARD_ELAPSED.replaceFirst(line, "elapsed N")
            i == r.bottom + 1 && CARD_OMP_STATUS.matches(shown[i]) -> cardOmpStatusRow(shown[i])
            else -> cardTimerLine(line)
        }
    }
}

/**
 * The screen digest of a card's raw `pane read --source visible --format ansi`, as [CARD_SEND_CHECK]
 * computes it. A screen that is not UTF-8, or holds a NUL, reads differently here and on the
 * computer, so it never matches: the check fails closed (exit 3), never open.
 */
internal fun cardScreenDigest(raw: String, agent: String? = null): String {
    // A NUL is refused by both checks on the computer (a shell can't hold one): never a match here either.
    if ('\u0000' in raw) return CARD_NO_MATCH
    // Every line ends in a newline (the last one too), as a line-by-line awk prints it.
    val t = cardScreenRows(raw.split("\n"), agent).joinToString("\n").let { if (it.isNotEmpty() && !it.endsWith("\n")) it + "\n" else it }
    return sha256Hex(t.toByteArray(Charsets.UTF_8))
}

/**
 * 2.2.8 (the user: "I don't like the 'question changed, won't send' in general; just render the question
 * and then give the buttons so that can't happen"): the guard compares the dialog, not the screen.
 * The dialog's rows are the rows from its question down to its last option, found in the very read
 * the card was checked against ([cardRegion]); the check on the computer takes the same rows of its
 * own read (the same count, the same number of rows under them: a pane's screen keeps its height) and
 * compares them, each with only its ends trimmed. Rows above
 * the dialog (a spinner, running times, a token counter, a header) never count, for any agent. The
 * rows under it count by their shape only ([cardUnderRow], Codex's review 4B): a new dialog drawn
 * under the old one changes them, a ticking counter or spinner there doesn't.
 * The rows are first taken as [cardScreenRows] gives them, so the rules kept there still hold inside.
 * When the dialog's rows can't be found, the whole screen is compared as before ([cardScreenDigest]).
 */
internal data class CardRegion(val below: Int, val count: Int)

/** A read's rows as the checks count them: split at each newline, with no empty row after the last one. */
internal fun cardRows(raw: String): List<String> = unwrapClaudeAskBarRows(cardRawRows(raw))

/** [cardRows] as they are on the screen: the digests' rows, since the check on the computer never joins a wrapped tab bar. */
private fun cardRawRows(raw: String): List<String> = raw.split("\n").let { if (raw.endsWith("\n")) it.dropLast(1) else it }

/**
 * One dialog row as the region digest takes it: only its ends trimmed, every space inside kept (Grok's
 * review 4: `ls  -la` and `ls -la` are different commands), styles kept.
 */
internal fun cardRegionRow(row: String): String = row.trim { it == ' ' || it == '\t' || it == '\r' || it == '\u000B' || it == '\u000C' }

/** 2.2.8: a numbered menu row, as the generic parser reads it ("❯ 1. Yes", "2 (●) Yes, proceed", "[1] Approve"). */
internal val MENU_OPTION_ROW = Regex("""^[\s│┃|]*([❯›>▶➤⟩→]\s*)?(\[[ xX✓✔]\]\s+)?(?:(\d{1,2})(?:[.)]|\s+(\([○●◯◉]\)))|\[(\d{1,2})\])\s+(.{1,200}?)[\s│┃|]*$""")
internal fun menuOptionKey(m: MatchResult) = m.groupValues[3].ifEmpty { m.groupValues[5] }
internal fun menuOptionLabel(m: MatchResult) = (m.groupValues[2] + m.groupValues[6]).trim()

/**
 * 2.2.8 (Codex's review 4B): the dialog as the parser read it. [rows]: each screen row from the
 * question's first row down to the last option's last row, as [cardRegionRow] gives it (no styles);
 * [options]: where each of the card's options is among them.
 */
internal data class DialogRows(val rows: List<String>, val options: List<Int>)

/**
 * The dialog's rows in [raw] for the card [p] (2.2.8, Grok's review 4; Codex's review 4B): exactly
 * the rows the parser read ([Prompt.dialogRows]), found once and only once on the screen, each
 * option row there the card's own option by its key. Null (the whole screen is compared) when they
 * aren't there, are there twice (an older copy of the same dialog), or a row isn't the card's option.
 */
internal fun cardRegion(raw: String, p: Prompt): CardRegion? {
    if ('\u0000' in raw || p.terminalReview || p.readingQuestion || p.unreadQuestion) return null
    val d = p.dialogRows ?: return null
    if (d.rows.isEmpty()) return null
    val rows = cardRows(raw)
    // 2.2.12: Oh My Pi's approval box by its rows only where the checks prove it the one box on the
    // screen (their status-row rule needs that); with an older box still showing, the whole screen counts.
    if (p.ompApproval && ompApprovalRegion(rows.map { cardShown(it) }) == null) return null
    val plain = rows.map { cardRegionRow(stripAnsi(it)) }
    // Options the dialog draws (the card's own rows, such as Oh My Pi's typed steer, have a ":" key).
    val options = p.choices.filter { ':' !in it.keys }
    // 2.2.12: Oh My Pi's Ask and form guard by the box's rows alone: their buttons are the card's own keys.
    // 2.2.12: OpenCode's permission and question guard by the dialog's rows alone too (their buttons are the card's own keys).
    val boxOnly = p.ompAsk != null || p.ompForm != null || p.openCodePermission || p.openCodeQuestionFrame != null
    if (!boxOnly && (options.isEmpty() || options.size != d.options.size)) return null
    if (boxOnly && d.options.isNotEmpty()) return null
    val n = d.rows.size
    val at = (0..plain.size - n).filter { i -> (0 until n).all { plain[i + it] == d.rows[it] } }
    val top = at.singleOrNull() ?: return null
    for ((o, c) in d.options.zip(options)) {
        // 2.2.15: Copilot's ask_user rows carry no numbers either: the row is the option's own label.
        if (p.copilotAsk) {
            if (copilotOptionLabel(plain[top + o]) != c.label) return null
            continue
        }
        // 2.2.20: Junie's rows carry no numbers either; its parser names the rows, and they matched exactly above.
        if (p.junieDialog || p.museAsk) continue
        // 2.2.12: Oh My Pi's approval options carry no numbers: the row is the option's own label.
        if (p.ompApproval) {
            if (ompApprovalOptionLabel(plain[top + o]) != c.label) return null
            continue
        }
        val row = plain[top + o]
        val m = MENU_OPTION_ROW.find(row)
        // Codex's update prompt draws "› 1. Update now" (CODEX_UPDATE_OPTION), the same numbers.
        val k = m?.let(::menuOptionKey) ?: CODEX_UPDATE_KEY.find(row)?.groupValues?.get(1)
            ?: if (p.claudeAsk && c.label == "Chat about this" && CLAUDE_CARD_UNNUMBERED_CHAT.matches(row)) c.keys else null
        if (k != c.keys) return null
    }
    val bottom = top + n - 1
    return CardRegion(rows.size - 1 - bottom, n)
}

private val CODEX_UPDATE_KEY = Regex("""^(?:›\s*)?(\d)\.\s+\S""")

/**
 * 2.2.8 (Codex's review 4B): a row under the dialog as the guard takes it. Those rows decide which
 * dialog owns the keys (a new dialog drawn under the old one takes them), so they count too.
 * Codex's per-commit review of 8c0125d: each counts exactly as it is (styles and all, only its ends
 * trimmed: a changed shortcut or a highlight shown only in colour is a change), except a running
 * status row ([CARD_STATUS_ROW]), where only its moving parts are read as tokens (Codex's per-commit
 * review of d2895b5): its spinner's glyph (the first one) as "*", each whole running time ("9s", "10s",
 * "1m 0s", "22m58s"; never part of a word or a number) as "T", and each token counter's number
 * ("⇣1.2k", "↓ 999k") as "N". Every other character and every style stays as it is.
 */
private val CARD_UNDER_GLYPH = Regex("[\u2800-\u28FF·✢✳✶✻✽◐◓◑◒◆◇◈•]")
/**
 * A running status row as each agent draws it (Codex's per-commit review of dce009c: never any row that
 * merely starts with a glyph): Grok's ("⠧ Thinking… 44s   22m58s ⇣121k [stop]", "◆ List … [↓][stop]"),
 * Claude's, Codex's and Antigravity's ("✻ Working… (14s · esc to interrupt)", "• Working (12s • esc to
 * interrupt)", "◇ Calling tools (21s · esc to interrupt)") and Hermes's ("── ⠹ Working… · 1m 2s ──── …").
 * Matched on the row with its styles dropped and its ends trimmed; the same three shapes in
 * [CARD_SEND_CHECK] and card-check.sh.
 */
internal val CARD_STATUS_ROW = Regex("^(?:(?:[\u2800-\u28FF]|◆|◇|◈) .*\\[stop]$|(?:[\u2800-\u28FF]|✻|✶|✳|✢|·|✽|◇|◆|•) .*\\(.*esc to interrupt\\)$|─+ [\u2800-\u28FF] Working)")
private val CODEX_QUEUE_AGE = Regex("""^(\? [1-9][0-9]* questions?)(?: · (?:[0-9]+[dhms] ?)+)?$""")

private val CODEX_QUEUE_WORKING = Regex(
    """^([•◦] .+ \()(?:[0-9]+h )?(?:[0-9]+m )?[0-9]+s( • esc to interrupt\) · [0-9]+ background terminals? running · /ps to view · /stop to close)$"""
)

internal fun cardUnderRow(row: String, agent: String? = null): String {
    val trimmed = cardRegionRow(row)
    val shown = cardRegionRow(CARD_CSI.replace(row, ""))
    if (agent == "codex") {
        CODEX_QUEUE_AGE.matchEntire(shown)?.let { return it.groupValues[1] }
        CODEX_QUEUE_WORKING.matchEntire(shown)?.let { return it.groupValues[1] + "T" + it.groupValues[2] }
    }
    if (!CARD_STATUS_ROW.containsMatchIn(shown)) return trimmed
    // Each run of text between two styles on its own: the styles stay where they are.
    val out = StringBuilder()
    var spun = false
    var pos = 0
    fun text(t: String) {
        var x = t
        if (!spun) CARD_UNDER_GLYPH.find(x)?.let { m -> x = x.replaceRange(m.range, "*"); spun = true }
        x = cardTokens(x, CARD_COUNTER, false) { m -> m.value.takeWhile { !it.isDigit() } + "N" }
        x = cardTokens(x, CARD_RUN_TIME, true) { "T" }
        out.append(x)
    }
    for (m in CARD_CSI.findAll(trimmed)) {
        text(trimmed.substring(pos, m.range.first))
        out.append(m.value)
        pos = m.range.last + 1
    }
    text(trimmed.substring(pos))
    return out.toString()
}
private val CARD_COUNTER = Regex("[⇣↓] ?[0-9]+(\\.[0-9]+)?[kKM]?")
private val CARD_RUN_TIME = Regex("([0-9]+h ?)?([0-9]+m ?)?[0-9]+(\\.[0-9]+)?[smh]")
private fun cardWordChar(c: Char) = c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z'

/**
 * [t] with each match of [re] that stands on its own (no letter or digit right after it, and with
 * [before], none or a "." right before it) replaced by [to]. One left-to-right scan: a match that
 * doesn't stand on its own keeps its first character and the scan goes on from the next one, exactly
 * as [CARD_SEND_CHECK] and card-check.sh scan.
 */
private fun cardTokens(t: String, re: Regex, before: Boolean, to: (MatchResult) -> String): String {
    val out = StringBuilder()
    var i = 0
    while (true) {
        val m = re.find(t, i)
        if (m == null) { out.append(t, i, t.length); break }
        val st = m.range.first
        val en = m.range.last + 1
        val ok = (en == t.length || !cardWordChar(t[en])) && (!before || st == 0 || !(cardWordChar(t[st - 1]) || t[st - 1] == '.'))
        if (ok) { out.append(t, i, st).append(to(m)); i = en } else { out.append(t, i, st + 1); i = st + 1 }
    }
    return out.toString()
}

/** The line between the dialog's rows and the rows under it in the digest. */
internal const val CARD_UNDER_MARK = "@@under@@"

/** The digest of [r]'s rows in [raw], as [CARD_SEND_CHECK] and card-check.sh compute it; null when they aren't there. */
internal fun cardRegionDigest(raw: String, r: CardRegion, agent: String? = null): String? {
    if ('\u0000' in raw) return null
    val rows = cardScreenRows(cardRawRows(raw), agent)
    val start = rows.size - r.below - r.count
    if (r.count < 1 || r.below < 0 || start < 0) return null
    val t = rows.subList(start, rows.size - r.below).joinToString("") { cardRegionRow(it) + "\n" } +
        CARD_UNDER_MARK + "\n" + rows.subList(rows.size - r.below, rows.size).joinToString("") { cardUnderRow(it, agent) + "\n" }
    return sha256Hex(t.toByteArray(Charsets.UTF_8))
}

/** Guard the dialog rows when known, otherwise the whole screen. */
internal fun cardGuardScreen(raw: String, p: Prompt?, agent: String? = null): String {
    val r = when {
        p?.piCall != null -> null
        p?.codexPickerOpen == true -> CodexQueuedQuestion.pickerRegion(raw)
        p?.codexQueued == true -> CodexQueuedQuestion.queuedRegion(raw)
        else -> p?.let { cardRegion(raw, it) }
    }
    return r?.let { cardGuardScreen(raw, it, agent) } ?: cardScreenDigest(raw, agent)
}

internal fun cardGuardScreen(raw: String, r: CardRegion, agent: String?): String? =
    cardRegionDigest(raw, r, agent)?.let { "r:${r.below}:${r.count}:$it" }

/** Whether [raw] still matches a guard's [screen] argument, as the checks on the computer decide it. */
internal fun cardGuardScreenMatches(raw: String, screen: String, agent: String? = null): Boolean {
    // 2.2.34 (LongCat sweep): a NUL read digests to the no-match sentinel, so two different
    // unreadable screens compared equal. A screen with a NUL byte never matches, as the comment
    // on [CARD_NO_MATCH] and card-check.sh both say.
    if ('\u0000' in raw) return false
    val m = Regex("""^r:([0-9]{1,6}):([1-9][0-9]{0,5}):([0-9a-f]{64})$""").matchEntire(screen) ?: return cardScreenDigest(raw, agent) == screen
    return cardRegionDigest(raw, CardRegion(m.groupValues[1].toInt(), m.groupValues[2].toInt()), agent) == m.groupValues[3]
}

/** 2.2.7: the line before an upload's results, so text a shell prints at login is skipped. */
internal const val UPLOAD_MARKER = "@@herdrdroid-upload@@"

/** Host-side byte compare without sending draft or command text back to the host. */
internal val EXACT_VIEWPORT_CHECK = """
    import hashlib, json, subprocess, sys
    herdr, pane, expected = sys.argv[1:4]
    flags = sys.argv[4:]
    def at_bottom():
        data = json.loads(subprocess.check_output([herdr, 'pane', 'get', pane], timeout=5))
        record = data['result']['pane']
        if record.get('pane_id') != pane:
            return False
        # 2.2.13 (codex REVIEW2213LW bd37b2fd BLOCK 2): with the 'idle' flag the pane's own status is read here too,
        # right before the send, so a transition to Working after the app's read refuses the command.
        if 'idle' in flags and record.get('agent_status') not in ('idle', 'done'):
            return False
        # 2.2.19: 'screenidle' refuses only a pane herdr says is working; a status herdr left at blocked after a
        # dialog was dismissed is judged by the app's fresh read of the screen, which this check byte-compares.
        if 'screenidle' in flags and record.get('agent_status') == 'working':
            return False
        return (record.get('scroll') or {}).get('offset_from_bottom') == 0

    try:
        if flags and not at_bottom():
            print('$CARD_REFUSED_MARK', flush=True)
            sys.exit($CARD_CHANGED_EXIT)
        screen = subprocess.check_output(
            [herdr, 'pane', 'read', pane, '--source', 'visible', '--format', 'ansi'],
            timeout=5,
        )
        if flags and not at_bottom():
            print('$CARD_REFUSED_MARK', flush=True)
            sys.exit($CARD_CHANGED_EXIT)
    except Exception:
        sys.exit(4)
    if not screen.strip() or b'\x00' in screen:
        sys.exit(4)
    if hashlib.sha256(screen).hexdigest() != expected:
        print('$CARD_REFUSED_MARK', flush=True)
        sys.exit($CARD_CHANGED_EXIT)
""".trimIndent()

internal fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
