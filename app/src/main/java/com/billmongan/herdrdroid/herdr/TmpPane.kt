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
    return buildList {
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
    val actualConnection = connection ?: connectionIdentity
    checkNotNull(actualConnection)
    val command = "HERDR_BIN_PATH=$herdr $PY -I -B - close --tab " + shq(tab) + " --label " + shq(label)
    val result = kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.WriteCommand.MARK) {
        commands?.input(command, script, actualConnection) ?: transport.execInputNow(command, script, 30, actualConnection)
    }
    return parseTmpClose(result.out, result.exit, label, tab)
}

/**
 * The pinned status snapshot the guarded close route checks against; null = unknown registry.
 * Every call is a fresh read over [connection]: the guarded route never acts on a snapshot taken
 * earlier, so a label registered or removed since then cannot be misread.
 */
internal suspend fun Herdr.tmpEntries(connection: Any?, script: ByteArray): List<TmpPaneEntry>? =
    tmpStatus(connection ?: this.connectionIdentity, script)

/**
 * The guarded close over the pinned connection. Transport exceptions propagate (an ambiguous
 * write): the caller wraps them in [TmpCloseAmbiguous] and reconciles by status. A clean
 * non-closed result is likewise ambiguous for the caller, never a licence to retry or fall back.
 */
internal suspend fun Herdr.closeTmp(
    tabId: String,
    label: String,
    connection: Any?,
    script: ByteArray,
    entries: List<TmpPaneEntry>,
): TmpCloseResult {
    val actualConnection = connection ?: connectionIdentity
    checkNotNull(actualConnection)
    val outcome = tmpClose(entries, label, tabId, actualConnection, script)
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
internal suspend fun Herdr.tmpStatusGone(label: String, tabId: String, connection: Any?, script: ByteArray): Boolean {
    val actualConnection = connection ?: connectionIdentity
    checkNotNull(actualConnection)
    val live = panesOn(actualConnection)
    return live.none { it.tabId == tabId }
}
