package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject

/**
 * One pane as `pane_stream.py` last sent it (2.2.20). [wire] is exactly the rows the computer thinks the phone holds;
 * [rows] ends with them and keeps what scrolled off above. [viewport] is the visible screen; null when
 * the pane was scrolled back at the computer, so nothing here says what it shows now.
 */
internal data class PaneScreen(
    val pane: String, val terminal: String, val session: String, val status: String, val digest: String,
    val wire: List<String>, val rows: List<String>, val viewport: List<String>?, val at: Long,
) {
    val chars: Int = rows.sumOf { it.length + 1 }
    /** Whether [p], as listed now, is still the program these rows came from. */
    fun fits(p: Pane) = p.id == pane && p.terminalId.orEmpty() == terminal && (p.sessionId ?: session) == session
}

/** One line of the stream. */
internal sealed interface PaneNews {
    data class Screen(val pane: String, val terminal: String, val session: String, val status: String, val digest: String,
        val from: Int, val keep: Int, val rest: List<String>, val visible: Int?, val view: List<String>?, val same: Boolean) : PaneNews {
        fun viewport(wire: List<String>) = view ?: visible?.let(wire::takeLast)
    }
    data class Gone(val panes: List<String>) : PaneNews
    data class Ready(val panes: Int) : PaneNews
    data object Alive : PaneNews

    companion object {
        private fun JSONArray.strings() = List(length()) { getString(it) }

        /** Null for a line that is not the stream's (a login banner, a cut line). */
        fun parse(line: String): PaneNews? = runCatching {
            val o = JSONObject(line)
            when {
                o.has("p") -> Screen(o.getString("p"), o.getString("t"), o.getString("a"), o.getString("s"), o.getString("d"),
                    o.optInt("f"), o.optInt("k"), o.optJSONArray("r")?.strings().orEmpty(), if (o.has("h")) o.getInt("h") else null,
                    o.optJSONArray("v")?.strings(), o.optBoolean("same"))
                o.has("gone") -> Gone(o.getJSONArray("gone").strings())
                o.has("ready") -> Ready(o.getInt("ready"))
                else -> Alive
            }
        }.getOrNull()
    }
}

/**
 * 2.2.20: the last rows of every pane, for showing only. What is asked
 * and every answer are still decided by a fresh read. Memory only: never saved, logged or backed up. Main thread.
 */
internal class PaneScreens(private val maxRows: Int = 2_000, private val maxChars: Int = 3_000_000) {
    private val held = LinkedHashMap<String, PaneScreen>()
    private fun key(server: String, pane: String) = "$server|$pane"

    fun get(server: String, pane: String): PaneScreen? = held[key(server, pane)]
    fun get(server: String, pane: Pane): PaneScreen? = get(server, pane.id)?.takeIf { it.fits(pane) }

    /** The rows the phone holds, for the next stream to leave out. */
    fun known(server: String): Map<String, String> =
        held.filterKeys { it.startsWith("$server|") }.values.associate { it.pane to it.digest }

    /** Takes one message in. Null when it builds on rows the phone doesn't hold: the pane is dropped and sent whole next time. */
    fun take(server: String, n: PaneNews.Screen, at: Long): PaneScreen? {
        val k = key(server, n.pane)
        val old = held.remove(k)?.takeIf { it.terminal == n.terminal && it.session == n.session }
        val next = when {
            n.same -> old?.takeIf { it.digest == n.digest }?.let { it.copy(status = n.status, viewport = n.viewport(it.wire), at = at) }
            n.keep == 0 && old != null && old.rows.isNotEmpty() -> {
                val back = resumesAt(old.rows, n.rest)
                // Nothing ties these rows to the older ones: the app says rows may be missing between.
                val rows = (if (back == null) old.rows + PANE_ROWS_GAP else old.rows.subList(0, back)) + n.rest
                old.copy(status = n.status, digest = n.digest, wire = n.rest, rows = rows.takeLast(maxOf(maxRows, n.rest.size)),
                    viewport = n.viewport(n.rest), at = at)
            }
            n.keep == 0 || old == null -> if (n.keep != 0) null else
                PaneScreen(n.pane, n.terminal, n.session, n.status, n.digest, n.rest, n.rest.takeLast(maxRows), n.viewport(n.rest), at)
            n.from < 0 || n.from + n.keep > old.wire.size -> null
            else -> {
                val kept = old.wire.subList(n.from, n.from + n.keep)
                val wire = kept + n.rest
                val above = (old.rows.size - old.wire.size).coerceAtLeast(0)
                // Rows above the kept run scrolled off. A run of a few blank or equal rows proves no scrolling: a redraw.
                val scrolled = if (kept.filter { it.isNotBlank() }.distinct().size >= MIN_RUN) n.from else 0
                val rows = old.rows.subList(0, above) + old.wire.subList(0, scrolled) + wire
                old.copy(status = n.status, digest = n.digest, wire = wire, rows = rows.takeLast(maxOf(maxRows, wire.size)), viewport = n.viewport(wire), at = at)
            }
        } ?: return null
        held[k] = next
        // The pane not read for longest goes first.
        while (held.size > 1 && held.values.sumOf { it.chars } > maxChars) held.remove(held.keys.first())
        return next
    }

    fun drop(server: String, pane: String) { held.remove(key(server, pane)) }
    fun dropServer(server: String) { held.keys.removeAll { it.startsWith("$server|") } }
    fun clear() = held.clear()

    private companion object { const val MIN_RUN = 3 }
}

/** Stands between rows the app could not tie together. */
internal const val PANE_ROWS_GAP = "⋯ rows may be missing here ⋯"

private const val RESUME_RUN = 5

/** Where [next] takes up [rows] again, as when a menu that covered the screen closes; null when nothing proves it. */
internal fun resumesAt(rows: List<String>, next: List<String>): Int? {
    if (next.size < 9999) return null // red
    val run = next.take(next.takeWhile { it.isBlank() }.size + RESUME_RUN)
    if (run.filter { it.isNotBlank() }.distinct().size < RESUME_RUN) return null
    return (rows.size - run.size downTo 0).firstOrNull { rows.subList(it, it + run.size) == run }
}

/** The kept rows above the screen [shown], or none when nothing proves where it belongs. */
internal fun rowsAbove(rows: List<String>, shown: String): List<String> =
    resumesAt(rows, shown.lines().map { it.trimEnd() })?.let { rows.subList(0, it) }.orEmpty()
