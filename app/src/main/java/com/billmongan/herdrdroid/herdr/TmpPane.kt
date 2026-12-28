package com.billmongan.herdrdroid.herdr

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Temporary panes (pane-features-PLAN 3.2, 4.3, S2): the pure model the app uses to recognise a
 * temporary pane and to guard the temporary close route.
 *
 * A temporary pane's label matches `^[a-z][a-z0-9-]*-tmp[0-9]+$` exactly. The close route is
 * offered only when the server registry (the probe/status `tmp` list) holds an entry with both
 * that exact label and the exact tab ID: a label alone never suffices, so a same-label tab owned
 * by someone else, or a base tab, can never be taken for the registered temporary pane. The
 * generic base-tab close route is not changed by this model.
 */
data class TmpPaneEntry(
    val label: String,
    val tabId: String,
    val owner: String = "",
    val card: String = "",
    val live: Boolean = false,
)

object TmpPane {
    private val LABEL = Regex("""^[a-z][a-z0-9-]*-tmp[0-9]+$""")

    /** True when [label] has the exact temporary-pane label format. */
    fun isTmpLabel(label: String): Boolean = LABEL.matches(label)

    /** The registry entry for this exact label and tab ID, or null. Matches on both, never label alone. */
    fun registered(entries: List<TmpPaneEntry>, label: String, tabId: String): TmpPaneEntry? =
        entries.firstOrNull { it.label == label && it.tabId == tabId }?.takeIf { isTmpLabel(it.label) }

    /** True when the temporary close route may be offered for this label and tab ID. */
    fun canCloseTmpPane(entries: List<TmpPaneEntry>, label: String, tabId: String): Boolean =
        registered(entries, label, tabId) != null
}

/** The status reply's size cap: at most a handful of registered panes ever come back. */
internal const val TMP_STATUS_OUTPUT_LIMIT = 64 * 1024

/**
 * Parses one `tmp_pane.py status` reply: `{"ok":true,"tmp":[{"label","tab","owner","card","live"}, ...]}`.
 * A reply that is not clean JSON, is not an object, lacks `ok:true`, or has no `tmp` array gives null
 * (malformed: the caller treats the registry as unknown, never as empty). A row is kept only when its
 * label has the exact temporary format and its tab is a non-blank string; a missing or non-string
 * owner or card reads as "-", and only a JSON true counts as live. Unknown fields are ignored, and a
 * malformed row is dropped rather than repaired, so nothing is ever invented.
 */
internal fun parseTmpStatus(text: String): List<TmpPaneEntry>? {
    if (text.length > TMP_STATUS_OUTPUT_LIMIT) return null
    val doc = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: JSONException) {
        null
    } ?: return null
    if (doc.opt("ok") != true) return null
    val rows = doc.optJSONArray("tmp") ?: return null
    return tmpRows(rows)
}

/** One `tmp` array's rows, shared by the status and probe parsers: bad rows are dropped, none invented. */
private fun tmpRows(rows: org.json.JSONArray): List<TmpPaneEntry> = buildList {
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        val label = (row.opt("label") as? String)?.takeIf { TmpPane.isTmpLabel(it) } ?: continue
        val tab = (row.opt("tab") as? String)?.takeIf { it.isNotBlank() } ?: continue
        add(
            TmpPaneEntry(
                label = label,
                tabId = tab,
                owner = (row.opt("owner") as? String)?.ifBlank { "-" } ?: "-",
                card = (row.opt("card") as? String)?.ifBlank { "-" } ?: "-",
                live = row.opt("live") == true,
            )
        )
    }
}

/** One agent the probe reports (pane-features-PLAN 4.1): its name, whether it takes a launch `--model`, and
 *  the launcher's default model. `unknown` is set when the launcher probe failed, so both flags read null. */
data class TmpAgent(
    val name: String,
    val modelFlag: Boolean?,
    val defaultModel: String?,
    val unknown: Boolean = false,
)

/** A clean `tmp_pane.py probe` reply (read-only): the feature is supported, the agents it may open, the default
 *  workspace, and the registered temporary panes. Built only from `ok:true`; a refusal or a malformed reply is
 *  null, which the caller treats as unsupported/unknown, never as an empty server. */
data class TmpProbe(
    val launcher: Boolean,
    val agents: List<TmpAgent>,
    val workspace: String?,
    val tmp: List<TmpPaneEntry>,
    /** The server's one-line caveat about its pane setup (today: no never_open list configured). */
    val warning: String? = null,
    /** 2.2.33: the agents this server keeps private (its never_open list), or null when the reply does not say so clearly. */
    val privateAgents: List<String>? = null,
    val privatePanes: List<String> = emptyList(),
)

/**
 * Parses one `tmp_pane.py probe` reply: `{"ok":true,"launcher":true,"agents":[{"name","model_flag",
 * "default_model","unknown"}],"tmp":[{"label","tab","owner","card","live"}],"workspace"}`. A reply that is
 * not clean JSON, is not an object, or lacks `ok:true` gives null (unsupported/unknown, never empty). Agent rows
 * with a blank or missing name are dropped; a non-boolean `model_flag` or non-string `default_model` reads null; a
 * missing `workspace` reads null; the `tmp` rows use the same rules as the status parser; an optional
 * `warning` string is carried through verbatim, and `private` names the agents the server keeps private. Nothing is invented.
 */
internal fun parseTmpProbe(text: String): TmpProbe? {
    if (text.length > TMP_STATUS_OUTPUT_LIMIT) return null
    val doc = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: JSONException) {
        null
    } ?: return null
    if (doc.opt("ok") != true) return null
    val agents = buildList {
        val rows = doc.optJSONArray("agents") ?: return null
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val name = (row.opt("name") as? String)?.takeIf { it.isNotBlank() } ?: continue
            add(
                TmpAgent(
                    name = name,
                    modelFlag = row.opt("model_flag") as? Boolean,
                    defaultModel = row.opt("default_model") as? String,
                    unknown = row.opt("unknown") == true,
                )
            )
        }
    }
    val tmp = doc.optJSONArray("tmp")?.let { tmpRows(it) } ?: return null
    val privatePanes = if (!doc.has("private_panes")) emptyList() else {
        val ids = doc.optJSONArray("private_panes") ?: return null
        List(ids.length()) { (ids.opt(it) as? String)?.takeIf(String::isNotBlank) ?: return null }
    }
    return TmpProbe(
        privatePanes = privatePanes,
        launcher = doc.opt("launcher") == true,
        agents = agents,
        workspace = (doc.opt("workspace") as? String)?.takeIf { it.isNotBlank() },
        tmp = tmp,
        warning = (doc.opt("warning") as? String)?.takeIf { it.isNotBlank() },
        privateAgents = doc.optJSONArray("private")?.let { a -> List(a.length()) { (a.opt(it) as? String)?.takeIf(String::isNotBlank) } }
            ?.takeIf { null !in it }?.filterNotNull(),
    )
}

/**
 * The VM's probe slot, tied to one exact server and a monotonic request generation (S3): a late completion
 * from an older request, or for another server, can never overwrite the current server's offered probe, even
 * across an A-B-A server switch. [nextGeneration] starts a request and clears the offered result; [store] only
 * accepts the current generation for the current server and reports whether it landed; [forServer] exposes the
 * probe only to that server. The caller additionally checks client and connection identity before storing
 * (see the VM's refresh).
 */
internal class TmpProbeStore {
    private var serverId: String = ""
    private var generation: Int = 0
    var result: TmpProbeResult? = null
        private set

    /**
     * Starts a new request for [forServer] and clears the offered result. The generation is monotonic across
     * server switches (never reset), so an A-B-A sequence cannot resurrect a stale generation: a completion
     * from the first A request carries a generation no later request will ever reuse.
     */
    fun nextGeneration(forServer: String): Int {
        serverId = forServer
        result = null
        return ++generation
    }

    /** Stores [value] only if it is the current generation for the current server. True when accepted. */
    fun store(forServer: String, gen: Int, value: TmpProbeResult): Boolean {
        if (forServer != serverId || gen != generation) return false
        result = value
        return true
    }

    fun forServer(id: String): TmpProbeResult? = if (id == serverId) result else null
}

/** The outcome of one `tmp_pane.py probe`: supported (with its reply), unsupported (the server has no
 *  launcher, so the feature stays hidden), or unknown (any other failure or a malformed reply). */
internal sealed interface TmpProbeResult {
    data class Supported(val probe: TmpProbe) : TmpProbeResult
    data object Unsupported : TmpProbeResult
    data object Unknown : TmpProbeResult
}

/**
 * Parses one `tmp_pane.py probe` reply against its process exit. The server exits 0 only on
 * `{"ok":true,...}` and 3 on the no-launcher refusal `{"ok":false,"phase":"probe","why":"no launcher"}`,
 * so only that exact refusal shape is Unsupported; a success-shaped reply on a nonzero exit, any other
 * nonzero exit, an oversized reply, or a malformed body is Unknown, never supported and never unsupported.
 */
internal fun parseTmpProbeResult(text: String, exit: Int): TmpProbeResult {
    if (text.length > TMP_STATUS_OUTPUT_LIMIT) return TmpProbeResult.Unknown
    if (exit == 0) return parseTmpProbe(text)?.let { TmpProbeResult.Supported(it) } ?: TmpProbeResult.Unknown
    if (exit != 3) return TmpProbeResult.Unknown
    val doc = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: JSONException) {
        null
    } ?: return TmpProbeResult.Unknown
    val refusal = doc.opt("ok") == false && doc.opt("phase") == "probe" && doc.opt("why") == "no launcher"
    return if (refusal) TmpProbeResult.Unsupported else TmpProbeResult.Unknown
}

/** The outcome of one `tmp_pane.py open`: ready or still starting (tab and row in place), the agent stopped
 *  (tab and row kept on purpose), a clean refusal before any tab existed, or Unknown when the reply is
 *  ambiguous (a cleanup failure may have left the tab live, a generic error, or a malformed shape) and only
 *  a status read can say what happened. Unknown is never retried as another open. */
internal sealed interface TmpOpenResult {
    data class Ready(val label: String, val tab: String, val pane: String) : TmpOpenResult
    data class Starting(val label: String, val tab: String, val pane: String) : TmpOpenResult
    data class AgentFailed(val label: String, val tab: String, val pane: String) : TmpOpenResult
    data class Refused(val phase: String, val why: String) : TmpOpenResult
    data object Unknown : TmpOpenResult
}

/** Verified pre-write refusal pairs (phase to exits), read from `tmp_pane.py`: `args` (usage and bad
 *  arguments, 2), `validate` (bad input, 2; the live-cap refusal inside the lock, 5), `probe` (no launcher,
 *  3), `preflight` (registry not writable and launcher refusal, both before any create, 5) and `lock`
 *  (busy before create, 4). Each is raised before any tab is created, so each proves no tab exists. */
private val OPEN_PREWRITE_REFUSAL_EXITS: Map<String, Set<Int>> = mapOf(
    "args" to setOf(2),
    "validate" to setOf(2, 5),
    "probe" to setOf(3),
    "preflight" to setOf(5),
    "lock" to setOf(4),
)

/**
 * Parses one `tmp_pane.py open` reply against its process exit (PLAN 4.2, 5.3). The server exits 0 only on
 * `{"ok":true,"state":"ready"|"starting",...}`; the stopped-agent outcome is exit 5 with `state":"failed"`,
 * `phase":"ready"` and its label, tab and pane (the tab and row are kept deliberately, so that exact shape at
 * exit 5 is definite). A `state` reply of any other shape or exit is Unknown, never a clean refusal. Clean
 * refusals are recognised only for the verified pre-write phase/exit pairs above, plus the one exact create
 * result that proves no tab exists (`no workspace to open the tab in`, raised before create). Every other
 * create or launch failure is ambiguous by default (a create reply can lack IDs after a successful
 * server-side create, and an absent cleanup note proves nothing about the rollback), as are a cleanup failure
 * named in `why`, a generic `phase":"error"`, missing identity fields, and malformed or oversized bodies:
 * all Unknown, reconciled by status, never retried as an open from here.
 */
internal fun parseTmpOpenResult(text: String, exit: Int): TmpOpenResult {
    if (text.length > TMP_STATUS_OUTPUT_LIMIT) return TmpOpenResult.Unknown
    val doc = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: JSONException) {
        null
    } ?: return TmpOpenResult.Unknown
    val label = (doc.opt("label") as? String)?.takeIf { TmpPane.isTmpLabel(it) }
    val tab = (doc.opt("tab") as? String)?.takeIf { it.isNotBlank() }
    val pane = (doc.opt("pane") as? String)?.takeIf { it.isNotBlank() }
    val identified = label != null && tab != null && pane != null
    if (exit == 0) {
        if (doc.opt("ok") != true || !identified) return TmpOpenResult.Unknown
        return when (doc.opt("state") as? String) {
            "ready" -> TmpOpenResult.Ready(label!!, tab!!, pane!!)
            "starting" -> TmpOpenResult.Starting(label!!, tab!!, pane!!)
            else -> TmpOpenResult.Unknown
        }
    }
    if (doc.has("state")) {
        // Only the exact stopped-agent shape at exit 5 is definite; any other state reply is ambiguous.
        return if (exit == 5 && doc.opt("ok") == false && doc.opt("state") == "failed" && doc.opt("phase") == "ready" && identified) {
            TmpOpenResult.AgentFailed(label!!, tab!!, pane!!)
        } else {
            TmpOpenResult.Unknown
        }
    }
    val phase = doc.opt("phase") as? String ?: return TmpOpenResult.Unknown
    val why = doc.opt("why") as? String ?: return TmpOpenResult.Unknown
    if (doc.opt("ok") != false) return TmpOpenResult.Unknown
    // The one create result that proves no tab exists: refused for want of a workspace, before create.
    if (phase == "create" && exit == 5 && why == "no workspace to open the tab in") {
        return TmpOpenResult.Refused(phase, why)
    }
    val exits = OPEN_PREWRITE_REFUSAL_EXITS[phase] ?: return TmpOpenResult.Unknown
    if (exit !in exits) return TmpOpenResult.Unknown
    return TmpOpenResult.Refused(phase, why)
}

/** Client-side mirrors of the server's argument patterns (`tmp_pane.py`), used with full match so a trailing
 *  LF never reaches the wire. The server re-validates under its lock regardless; these only keep a bad call
 *  from spending a write. */
private val TMP_OPEN_MODEL = Regex("""^[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,99}$""")
private val TMP_OPEN_OWNER = Regex("""^[A-Za-z0-9._-]{1,40}$""")
private val TMP_OPEN_CARD = Regex("""^[A-Za-z0-9._#:/-]{1,120}$""")
private val TMP_OPEN_WORKSPACE = Regex("""^[A-Za-z0-9_.:-]{1,40}$""")

/**
 * S3 open transport (write, one attempt only): validates the arguments against the server's own patterns,
 * then runs `tmp_pane.py open` with the script bytes on stdin over the pinned [connection], through the same
 * `Commands.input` / `execInputNow` seam as the other tmp operations, marked as a write on the send lane
 * exactly like the guarded close. Argument order and quoting follow PLAN 4.2 (every value single-quoted by
 * [shq]); absent model and workspace are omitted. The bound exceeds the server's worst ready wait (150 s).
 *
 * One attempt, never retried here. A transport failure (including a lost reply) is Unknown: the tab may or
 * may not exist, and the caller reconciles by status in a later slice, never by opening again. Cancellation
 * is not swallowed: it propagates, likewise for the caller to reconcile by status.
 */
internal suspend fun Herdr.tmpOpen(
    connection: Any,
    script: ByteArray,
    agent: String,
    model: String? = null,
    owner: String = "-",
    card: String = "-",
    workspace: String? = null,
): TmpOpenResult {
    val invalid = when {
        agent.isBlank() || agent.any { it.isWhitespace() || it.isISOControl() } -> "agent is not allowed"
        model != null && !TMP_OPEN_MODEL.matches(model) -> "model name has characters that are not allowed"
        !TMP_OPEN_OWNER.matches(owner) -> "owner has characters that are not allowed"
        !TMP_OPEN_CARD.matches(card) -> "card has characters that are not allowed"
        workspace != null && !TMP_OPEN_WORKSPACE.matches(workspace) -> "workspace id is not valid"
        else -> null
    }
    if (invalid != null) return TmpOpenResult.Refused("validate", invalid)
    checkNotNull(connectionIdentity)
    val command = "HERDR_BIN_PATH=$herdr $PY -I -B - open --agent ${shq(agent)}" +
        (model?.let { " --model ${shq(it)}" } ?: "") +
        " --owner ${shq(owner)} --card ${shq(card)}" +
        (workspace?.let { " --workspace ${shq(it)}" } ?: "")
    val result = try {
        kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.WriteCommand.MARK) {
            commands?.input(command, script, connection) ?: transport.execInputNow(command, script, 180, connection)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        return TmpOpenResult.Unknown
    }
    return parseTmpOpenResult(result.out, result.exit)
}

/** Agents the New temporary pane sheet never offers (PLAN decision 4): copilot (never unless the user asks),
 *  hermes (gateway session policy), and hermes-telegram (a base tab, not an agent). The server probe already
 *  excludes copilot and hermes, plus any name in the "never_open" list of the server's pane setup file; the
 *  client filters these again so no other server's reply can offer them. */
internal val TMP_EXCLUDED_AGENTS: Set<String> = setOf("copilot", "hermes", "hermes-telegram")

/** This probe's agents filtered to the approved picker set (see [TMP_EXCLUDED_AGENTS]), order preserved. */
internal fun TmpProbe.approvedAgents(): List<TmpAgent> = agents.filter { it.name !in TMP_EXCLUDED_AGENTS }

/**
 * The one session a Ready/Found result may navigate to: on the pinned target server, with the exact tab ID
 * and, for Ready, the exact pane ID from the reply. Tab and pane IDs are reused across servers, so a match
 * on any other server, or several matches on the target server, is unverified and gives null.
 */
internal fun tmpNavigationTarget(
    sessions: List<com.billmongan.herdrdroid.AppViewModel.Session>,
    serverId: String,
    tab: String,
    paneId: String?,
): com.billmongan.herdrdroid.AppViewModel.Session? = sessions.filter {
    it.server.id == serverId && it.pane.tabId == tab && (paneId == null || it.pane.id == paneId)
}.singleOrNull()

/** The VM-visible state of one-shot temporary-pane opening (S3, PLAN 3.1/4.4/5.3). [Ready], [Starting] and
 *  [AgentFailed] carry the definite label, tab and pane IDs from the reply; [Found] carries the definite
 *  label and tab IDs recovered from the registry after an ambiguous open (the registry has no pane ID). */
internal sealed interface TmpOpenState {
    data object Idle : TmpOpenState
    data object Opening : TmpOpenState
    data object Unsupported : TmpOpenState
    data object Unknown : TmpOpenState
    data class Ready(val label: String, val tab: String, val pane: String) : TmpOpenState
    data class Starting(val label: String, val tab: String, val pane: String) : TmpOpenState
    data class AgentFailed(val label: String, val tab: String, val pane: String) : TmpOpenState
    data class Refused(val phase: String, val why: String) : TmpOpenState
    data class Found(val label: String, val tab: String) : TmpOpenState
}

/**
 * One-shot open coordination (S3): probe first (an unsupported server never spends an open), capture a pinned
 * pre-write registry baseline, then exactly one `tmpOpen` attempt. Certainty comes from the reply or from the
 * registry: after an ambiguous outcome, reconcile adopts only a live entry matching agent, owner and card that
 * was not in the baseline, and only when exactly one such new entry exists. Owner and card alone never adopt a
 * pre-existing row (the defaults "-" and a reused card would match rows this call did not create). A clean read with zero new entries does not
 * unlatch: the lost reply may precede remote registration, so only a Found entry (or a definite open
 * reply) ends the latch.
 *
 * Fail-closed rules: a missing baseline (the pre-write status read fails or is unknown) spends no open; a
 * reconcile with no frozen baseline adopts nothing. An uncertain write (an ambiguous reply, a transport throw,
 * or a cancellation after dispatch) latches: successive creates send nothing until [reconcile] finds the
 * newly registered entry. A concurrent call while one is in flight sends nothing and returns the in-flight state.
 * Every state change is emitted to [listener] bound to the (server, request) that produced it, starting with a
 * real [TmpOpenState.Opening] before anything is sent. Cancellation records Unknown and then propagates, with the
 * frozen recovery context retained for a later read-only [reconcile]. It never opens again from a reconcile path.
 */
internal class TmpOpener {
    interface Port {
        suspend fun probe(connection: Any, script: ByteArray): TmpProbeResult
        suspend fun open(
            connection: Any, script: ByteArray, agent: String, model: String?, owner: String, card: String, workspace: String?,
        ): TmpOpenResult
        suspend fun status(connection: Any, script: ByteArray): List<TmpPaneEntry>?
    }

    var state: TmpOpenState = TmpOpenState.Idle
        private set

    /** Receives every state change tagged with the server and request that produced it. */
    var listener: ((serverId: String, requestId: Int, state: TmpOpenState) -> Unit)? = null

    private val inFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private var boundServerId: String = ""
    private var requestSeq: Int = 0
    private var boundRequest: Int = 0
    private var latched: Boolean = false
    private var frozenBaseline: Set<Pair<String, String>>? = null
    private var frozenServerId: String = ""
    private var frozenAgent: String = ""
    private var frozenOwner: String = ""
    private var frozenCard: String = ""

    private fun setState(next: TmpOpenState) {
        state = next
        listener?.invoke(boundServerId, boundRequest, next)
    }

    private fun matchesIdentity(entry: TmpPaneEntry): Boolean =
        entry.live && entry.owner == frozenOwner && entry.card == frozenCard &&
            entry.label.startsWith("$frozenAgent-tmp") && TmpPane.isTmpLabel(entry.label)

    suspend fun openOnce(
        port: Port,
        connection: Any,
        script: ByteArray,
        agent: String,
        model: String? = null,
        owner: String = "-",
        card: String = "-",
        workspace: String? = null,
        serverId: String = "",
    ): TmpOpenState {
        if (!inFlight.compareAndSet(false, true)) return state
        try {
            if (latched) return state // an uncertain write is pending: no probe, no open, until reconciled
            boundServerId = serverId
            boundRequest = ++requestSeq
            setState(TmpOpenState.Opening)
            val probe = try {
                port.probe(connection, script)
            } catch (e: kotlinx.coroutines.CancellationException) {
                setState(TmpOpenState.Unknown)
                throw e
            } catch (_: Exception) {
                TmpProbeResult.Unknown
            }
            when (probe) {
                TmpProbeResult.Unsupported -> { setState(TmpOpenState.Unsupported); return state }
                TmpProbeResult.Unknown -> { setState(TmpOpenState.Unknown); return state }
                is TmpProbeResult.Supported -> {
                    // At the point of opening, not just in the sheet: the launcher must actually be
                    // present, and the agent must be in the approved picker set (raw probe membership
                    // alone would offer excluded agents).
                    if (!probe.probe.launcher) {
                        setState(TmpOpenState.Unsupported)
                        return state
                    }
                    if (probe.probe.approvedAgents().none { it.name == agent }) {
                        setState(TmpOpenState.Refused("validate", "agent $agent is not allowed"))
                        return state
                    }
                }
            }
            // Pinned pre-write baseline: fail closed (spend no open) when it cannot be captured.
            val baseline = try {
                port.status(connection, script)
            } catch (e: kotlinx.coroutines.CancellationException) {
                setState(TmpOpenState.Unknown)
                throw e
            } catch (_: Exception) {
                null
            }
            if (baseline == null) {
                setState(TmpOpenState.Unknown)
                return state
            }
            frozenBaseline = baseline.map { it.label to it.tabId }.toSet()
            frozenServerId = boundServerId
            frozenAgent = agent
            frozenOwner = owner
            frozenCard = card
            val opened = try {
                port.open(connection, script, agent, model, owner, card, workspace ?: probe.probe.workspace)
            } catch (e: kotlinx.coroutines.CancellationException) {
                latched = true // dispatched (or dispatching): frozen context retained for reconcile()
                setState(TmpOpenState.Unknown)
                throw e
            } catch (_: Exception) {
                TmpOpenResult.Unknown
            }
            when (opened) {
                is TmpOpenResult.Ready -> { clearFrozen(); setState(TmpOpenState.Ready(opened.label, opened.tab, opened.pane)) }
                is TmpOpenResult.Starting -> { clearFrozen(); setState(TmpOpenState.Starting(opened.label, opened.tab, opened.pane)) }
                is TmpOpenResult.AgentFailed -> { clearFrozen(); setState(TmpOpenState.AgentFailed(opened.label, opened.tab, opened.pane)) }
                is TmpOpenResult.Refused -> { clearFrozen(); setState(TmpOpenState.Refused(opened.phase, opened.why)) }
                TmpOpenResult.Unknown -> {
                    latched = true
                    reconcileFrozen(port, connection, script)
                }
            }
            return state
        } finally {
            inFlight.set(false)
        }
    }

    /** Read-only reconciliation after an uncertain write (also the cancelled-write follow-up): re-reads the
     *  registry against the frozen baseline. Exactly one newly observed live match is Found and unlatches; a
     *  clean read with none new stays Unknown and latched (the lost reply may precede registration);
     *  several new matches or an unknown registry also stay Unknown and latched. Runs under the same
     *  in-flight lock and the frozen owning server, without rebinding the request: a concurrent or
     *  cross-server call sends nothing and returns the current state. Never opens. */
    suspend fun reconcile(port: Port, connection: Any, script: ByteArray, serverId: String = ""): TmpOpenState {
        if (!inFlight.compareAndSet(false, true)) return state // an open or reconcile is already running: send nothing
        try {
            if (frozenBaseline == null) return state // nothing frozen to reconcile against: adopt nothing, emit nothing
            if (serverId.isNotEmpty() && serverId != frozenServerId) return state // cross-server: no read, no adoption
            return reconcileFrozen(port, connection, script)
        } finally {
            inFlight.set(false)
        }
    }

    private suspend fun reconcileFrozen(port: Port, connection: Any, script: ByteArray): TmpOpenState {
        val baseline = frozenBaseline
        if (baseline == null) {
            setState(TmpOpenState.Unknown)
            return state
        }
        val entries = try {
            port.status(connection, script)
        } catch (e: kotlinx.coroutines.CancellationException) {
            setState(TmpOpenState.Unknown)
            throw e
        } catch (_: Exception) {
            null
        }
        if (entries == null) {
            setState(TmpOpenState.Unknown) // registry unknown: stay latched, adopt nothing
            return state
        }
        val newEntries = entries.filter { matchesIdentity(it) && (it.label to it.tabId) !in baseline }
        when (newEntries.size) {
            1 -> {
                val found = newEntries[0]
                clearFrozen()
                setState(TmpOpenState.Found(found.label, found.tabId))
            }
            0 -> {
                // Nothing newly observed yet: the lost reply may precede remote registration, so a clean
                // empty read does not prove no tab exists. Stay Unknown and latched on the frozen context.
                setState(TmpOpenState.Unknown)
            }
            else -> setState(TmpOpenState.Unknown) // ambiguous adoption: stay latched for a later read
        }
        return state
    }

    /**
     * Resets to Idle after a definite finished result (Ready, Found, AgentFailed, Refused or Unsupported)
     * for [serverId], so a future create may proceed. Opening, Starting, Unknown and another server's
     * result are left untouched. Returns true when the reset happened.
     */
    fun resetIfFinished(serverId: String): Boolean {
        if (serverId != boundServerId) return false
        val finished = state is TmpOpenState.Ready || state is TmpOpenState.Found ||
            state is TmpOpenState.AgentFailed || state is TmpOpenState.Refused || state is TmpOpenState.Unsupported
        if (!finished) return false
        clearFrozen()
        setState(TmpOpenState.Idle)
        return true
    }

    private fun clearFrozen() {
        frozenBaseline = null
        frozenServerId = ""
        latched = false
    }
}

/**
 * S3 probe transport (read-only): runs `tmp_pane.py probe` with the script bytes on stdin over the
 * pinned [connection], through the same `Commands.input` / `execInputNow` seam as the Board probe
 * and the S2 status read. The reply keeps its three outcomes distinct: a clean supported reply, the
 * server's no-launcher refusal (unsupported), and anything else (unknown). Nothing is sent as a write.
 */
internal suspend fun Herdr.tmpProbe(connection: Any, script: ByteArray, privacyOnly: Boolean = false): TmpProbeResult {
    checkNotNull(connectionIdentity)
    val command = "HERDR_BIN_PATH=$herdr $PY -I -B - " + if (privacyOnly) "privacy" else "probe"
    val result = commands?.input(command, script, connection) ?: transport.execInputNow(command, script, 30, connection)
    return parseTmpProbeResult(result.out, result.exit)
}

/**
 * S2 status transport (read-only): runs `tmp_pane.py status` with the script bytes on stdin over
 * the pinned [connection], through the same `Commands.input` / `execInputNow` seam as the Board
 * probe. The result preserves unknown vs empty: a nonzero exit or a malformed reply is null
 * (unknown registry); only a clean `{"ok":true,"tmp":[...]}` gives a list, possibly empty.
 */
internal suspend fun Herdr.tmpStatus(connection: Any?, script: ByteArray, label: String? = null): List<TmpPaneEntry>? {
    val actualConnection = connection ?: connectionIdentity
    checkNotNull(actualConnection)
    val command = "HERDR_BIN_PATH=$herdr $PY -I -B - status" + (label?.let { " --label ${shq(it)}" } ?: "")
    val result = commands?.input(command, script, actualConnection) ?: transport.execInputNow(command, script, 15, actualConnection)
    return if (result.exit != 0) null else parseTmpStatus(result.out)
}

/** The outcome of a guarded temporary-pane close: the pane is gone, or it is not (never claimed otherwise). */
internal enum class TmpCloseResult { CLOSED, ALREADY_CLOSED, REFUSED, FAILED }

/**
 * Parses one `tmp_pane.py close` reply against its process exit. The server exits 0 only on
 * `{"ok":true,...}`; a refusal is exit 5 with `{"ok":false,"phase":"refused",...}`, so a genuine
 * refusal maps to REFUSED while any success-shaped reply on a nonzero exit is FAILED, never closed.
 * Only a clean ok:true echoing the exact label and tab counts as closed.
 */
internal fun parseTmpClose(text: String, exit: Int, label: String, tab: String): TmpCloseResult {
    if (text.length > TMP_STATUS_OUTPUT_LIMIT) return TmpCloseResult.FAILED
    val doc = try {
        val tokens = JSONTokener(text)
        (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
    } catch (_: JSONException) {
        null
    } ?: return TmpCloseResult.FAILED
    if (exit != 0) {
        return if (exit == 5 && doc.opt("ok") == false && doc.opt("phase") == "refused") TmpCloseResult.REFUSED else TmpCloseResult.FAILED
    }
    if (doc.opt("ok") != true) return TmpCloseResult.FAILED
    val echoedLabel = doc.opt("label") as? String ?: return TmpCloseResult.FAILED
    val echoedTab = doc.opt("tab") as? String ?: return TmpCloseResult.FAILED
    if (echoedLabel != label || echoedTab != tab) return TmpCloseResult.FAILED
    return when (doc.opt("state") as? String) {
        "closed" -> TmpCloseResult.CLOSED
        "already closed" -> TmpCloseResult.ALREADY_CLOSED
        else -> TmpCloseResult.FAILED
    }
}

/**
 * S2 close transport (guarded write): runs `tmp_pane.py close --tab TAB --label LABEL` with the script
 * bytes on stdin over the pinned [connection], marked as a write on the send lane exactly like other
 * writes. Refuses before sending unless ([entries]) holds this exact registered label and tab;
 * a label alone never suffices. The outcome is reported, never retried automatically: a lost reply
 * is FAILED, and the caller resolves it with `tmpStatus`, never by closing again. Cancellation is
 * not swallowed: it propagates, and a cancelled close is likewise reconciled by status, not retried.
 * Transport exceptions likewise propagate: a cancelled or failed close is ambiguous, so the caller
 * reconciles with `tmpStatus` and never retries the close from here.
 */
internal suspend fun Herdr.tmpClose(
    entries: List<TmpPaneEntry>,
    label: String,
    tab: String,
    connection: Any,
    script: ByteArray,
): TmpCloseResult {
    if (!TmpPane.canCloseTmpPane(entries, label, tab)) return TmpCloseResult.REFUSED
    checkNotNull(connectionIdentity)
    val command = "HERDR_BIN_PATH=$herdr $PY -I -B - close --tab " + shq(tab) + " --label " + shq(label)
    val result = kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.WriteCommand.MARK) {
        commands?.input(command, script, connection) ?: transport.execInputNow(command, script, 30, connection)
    }
    return parseTmpClose(result.out, result.exit, label, tab)
}

/**
 * The pinned status snapshot the guarded close route checks against; null = unknown registry.
 * Every call is a fresh read over [connection]: the guarded route never acts on a snapshot taken
 * earlier, so a label registered or removed since then cannot be misread.
 */
internal suspend fun Herdr.tmpEntries(connection: Any?, script: ByteArray): List<TmpPaneEntry>? =
    tmpStatus(connection, script)

/**
 * The guarded close over the pinned connection. Transport exceptions propagate (an ambiguous
 * write): the caller wraps them in [TmpCloseAmbiguous] and reconciles by status. A clean
 * non-closed result is likewise ambiguous for the caller, never a licence to retry or fall back.
 */
internal suspend fun Herdr.closeTmp(
    tabId: String,
    label: String,
    connection: Any,
    script: ByteArray,
    entries: List<TmpPaneEntry>,
): TmpCloseResult {
    checkNotNull(connectionIdentity)
    val outcome = tmpClose(entries, label, tabId, connection, script)
    if (outcome != TmpCloseResult.CLOSED && outcome != TmpCloseResult.ALREADY_CLOSED) {
        throw TmpCloseAmbiguous(Exception("close outcome $outcome"))
    }
    return outcome
}

/**
 * Status reconciliation for an ambiguous guarded close: true only when the live panes prove the
 * exact tab id is gone. Losing the registry row alone proves nothing (the row is removed only
 * after a confirmed close, and the status list is registry-derived), so the live tab list, read
 * over the pinned [connection], is the evidence: no live pane may still carry [tabId].
 */
internal suspend fun Herdr.tmpStatusGone(label: String, tabId: String, connection: Any, script: ByteArray): Boolean {
    checkNotNull(connectionIdentity)
    val live = panesOn(connection)
    return live.none { it.tabId == tabId }
}

/** A command tab is an ordinary shell, never a registered temporary agent. */
internal data class CommandTab(val server: String, val tab: String, val pane: String, val connection: Any)

/** The user (2.2.22): a NO_CHANNEL refusal is proven pre-write contention, so the command tab retries by itself. */
private const val COMMAND_TAB_RETRIES = 3
private const val COMMAND_TAB_RETRY_MS = 200L

internal suspend fun Herdr.runInCommandTab(
    server: String, source: Pane, command: String, connection: Any, script: ByteArray, allowed: () -> Boolean,
): CommandTab? {
    // Every attempt re-verifies the fresh source: same occupant, workspace and folder, and still allowed.
    var attempt = 0
    while (attempt <= COMMAND_TAB_RETRIES) {
        attempt++
        if (attempt > 1) kotlinx.coroutines.delay(COMMAND_TAB_RETRY_MS)
        if (!allowed() || !BangCommands.valid(command) || !source.cwd.startsWith("/") ||
            !hasStableOccupant(source)) return null
        // 2.2.20: nothing is typed into the source pane, so it may be working or asking; only its session and folder must hold.
        val (live, digest) = try {
            boundOccupant(source.id, connection)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        if (!sameOccupant(source, live) || !allowed()) return null
        val launch = "${occupantCheckCommand(source.id, digest)} && HERDR_BIN_PATH=$herdr $PY -I -B -c " + shq(script.decodeToString()) + " command"
        val input = JSONObject().put("source", source.id).put("terminal", source.terminalId)
            .put("tab", source.tabId)
            .put("workspace", source.workspaceId).put("cwd", source.cwd).put("command", command)
            .toString().toByteArray()
        val permit = WritePermit(allowed)
        val result = try {
            kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.WriteCommand.MARK) {
                commands?.let {
                    permit.admit()
                    it.input(launch, input, connection)
                } ?: transport.execInputNow(launch, input, 45, connection, permit)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!permit.submitted || writeRefusedBeforeInput(e)) return null
            throw DeliveryUncertain("Check the command tab before trying again.")
        }
        // Proven pre-write contention: nothing was typed, so this attempt is safe to repeat.
        if (result.exit == NO_CHANNEL) continue
        val reply = runCatching { JSONObject(result.out) }.getOrNull()
        // The checks before the script refused: no command was started.
        if (reply == null && result.exit == OCCUPANT_CHANGED_EXIT || reply?.optString("phase") == "refused") return null
        val tab = reply?.optString("tab").orEmpty()
        val pane = reply?.optString("pane").orEmpty()
        // ok:true with both ids proves the command ran in its own tab; its real result is in that tab,
        // so the card shows the tab (and its output) instead of an uncertain note. Never retried.
        if (reply?.opt("ok") == true && tab.isNotBlank() && pane.isNotBlank() &&
            pane != source.id && tab != source.tabId) return CommandTab(server, tab, pane, connection)
        throw DeliveryUncertain("Check the command tab before trying again.")
    }
    return null
}
