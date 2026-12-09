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
internal suspend fun Herdr.tmpStatus(connection: Any, script: ByteArray, label: String? = null): List<TmpPaneEntry>? {
    checkNotNull(connectionIdentity)
    val command = "HERDR_BIN_PATH=$herdr $PY -I -B - status" + (label?.let { " --label ${shq(it)}" } ?: "")
    val result = commands?.input(command, script, connection) ?: transport.execInputNow(command, script, 15, connection)
    return if (result.exit != 0) null else parseTmpStatus(result.out)
}
