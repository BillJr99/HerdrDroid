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
    val wire: List<String>, val rows: List<String>, val viewport: List<String>?,
    /** When the read behind it began, on this phone's clock ([android.os.SystemClock.elapsedRealtime]), or a little before. */
    val at: Long,
    /** The agent as herdr reports it, blank when it reports none. */
    val agent: String = "",
    /** From the copy on the phone (2.2.33): to look at only, however new [at] seems. The stream's next word on the pane ends it. */
    val kept: Boolean = false,
) {
    val chars: Int = rows.sumOf { it.length + 1 }
    /** Whether [p], as listed now, is still the program these rows came from. A session not listed yet is no other one. */
    fun fits(p: Pane) = p.id == pane && p.terminalId.orEmpty() == terminal && (p.sessionId ?: session) == session &&
        (agent.isBlank() || canonicalAgent(agent) == p.agent)
    /** herdr's status when the rows were read. */
    val listedStatus: Status get() = when (status) {
        "blocked" -> Status.NEEDS_YOU
        "working" -> Status.WORKING
        "done" -> Status.DONE
        "idle" -> Status.IDLE
        else -> Status.UNKNOWN
    }
}

/** One line of the stream. */
internal sealed interface PaneNews {
    data class Screen(val pane: String, val terminal: String, val session: String, val status: String, val digest: String,
        val from: Int, val keep: Int, val rest: List<String>, val visible: Int?, val view: List<String>?, val same: Boolean,
        /** When the read began, in milliseconds since the program on the computer started. */
        val ms: Long = 0, val agent: String = "") : PaneNews {
        fun viewport(wire: List<String>) = view ?: visible?.let(wire::takeLast)
    }
    data class Gone(val panes: List<String>) : PaneNews
    data class Ready(val panes: Int) : PaneNews
    /** Every pane was looked at in its time up to [ms]. */
    data class Alive(val ms: Long) : PaneNews

    companion object {
        private fun JSONArray.strings() = List(length()) { getString(it) }

        /** Null for a line that is not the stream's (a login banner, a cut line). */
        fun parse(line: String): PaneNews? = runCatching {
            val o = JSONObject(line)
            when {
                o.has("p") -> Screen(o.getString("p"), o.getString("t"), o.getString("a"), o.getString("s"), o.getString("d"),
                    o.optInt("f"), o.optInt("k"), o.optJSONArray("r")?.strings().orEmpty(), if (o.has("h")) o.getInt("h") else null,
                    o.optJSONArray("v")?.strings(), o.optBoolean("same"), o.optLong("n"), o.optString("g"))
                o.has("gone") -> Gone(o.getJSONArray("gone").strings())
                o.has("ready") -> Ready(o.getInt("ready"))
                else -> Alive(o.optLong("n"))
            }
        }.getOrNull()
    }
}

/**
 * 2.2.20: the last rows of every pane, for showing only. What is asked
 * and every answer are still decided by a fresh read. Never logged or backed up; saved only sealed ([com.billmongan.herdrdroid.keepScreens]). Main thread.
 */
internal class PaneScreens(private val maxRows: Int = 2_000, private val maxChars: Int = 6_000_000) {
    private val held = LinkedHashMap<String, PaneScreen>()
    private fun key(server: String, pane: String) = "$server|$pane"

    /** A pane was dropped here that the running stream believes the phone holds: only a new stream sends it again. */
    var lost = false

    fun get(server: String, pane: String): PaneScreen? = held[key(server, pane)]
    fun get(server: String, pane: Pane): PaneScreen? = get(server, pane.id)?.takeIf { it.fits(pane) }

    /** Every pane of [server], one that waits first; without the rows that scrolled off. For the copy kept on the phone (2.2.33). */
    fun toKeep(server: String): List<PaneScreen> =
        held.filterKeys { it.startsWith("$server|") }.values.sortedBy { it.status != "blocked" }.map { it.copy(rows = it.wire) }

    /** Takes back a [kept] screen, unless something newer is here. */
    fun putBack(server: String, kept: PaneScreen) { held.putIfAbsent(key(server, kept.pane), kept); fit() }

    /** The rows the phone holds, for the next stream to leave out. */
    fun known(server: String): Map<String, String> =
        held.filterKeys { it.startsWith("$server|") }.values.associate { it.pane to it.digest }

    /** Takes one message in. Null when it builds on rows the phone doesn't hold: the pane is dropped, and [lost] says so. */
    fun take(server: String, n: PaneNews.Screen, at: Long): PaneScreen? {
        val k = key(server, n.pane)
        val old = held.remove(k)?.takeIf { it.terminal == n.terminal && it.session == n.session && it.agent == n.agent }
        val next = when {
            n.same -> old?.takeIf { it.digest == n.digest }?.let { it.copy(status = n.status, viewport = n.viewport(it.wire), at = at, kept = false) }
            n.keep == 0 && old != null && old.rows.isNotEmpty() -> {
                // Nothing ties these rows to the older ones: the app says rows may be missing between.
                val rows = (rowsBefore(old, n.rest) ?: (old.rows + PANE_ROWS_GAP)) + n.rest
                old.copy(status = n.status, digest = n.digest, wire = n.rest, rows = rows.takeLast(maxOf(maxRows, n.rest.size)),
                    viewport = n.viewport(n.rest), at = at, kept = false)
            }
            n.keep == 0 || old == null -> if (n.keep != 0) null else
                PaneScreen(n.pane, n.terminal, n.session, n.status, n.digest, n.rest, n.rest.takeLast(maxRows), n.viewport(n.rest), at, n.agent)
            n.from < 0 || n.from + n.keep > old.wire.size -> null
            else -> {
                val kept = old.wire.subList(n.from, n.from + n.keep)
                val wire = kept + n.rest
                val above = (old.rows.size - old.wire.size).coerceAtLeast(0)
                // Rows above the kept run scrolled off. A run of a few blank or equal rows proves no scrolling: a redraw.
                val scrolled = if (kept.filter { it.isNotBlank() }.distinct().size >= MIN_RUN) n.from else 0
                val rows = old.rows.subList(0, above) + old.wire.subList(0, scrolled) + wire
                old.copy(status = n.status, digest = n.digest, wire = wire, rows = rows.takeLast(maxOf(maxRows, wire.size)), viewport = n.viewport(wire), at = at, kept = false)
            }
        }
        if (next == null) { lost = true; return null }
        held[k] = next
        fit()
        return held[k]
    }

    /**
     * The rows of [old] that stay above [next], whose top row is not in the old screen; null when nothing ties them. A
     * full-screen program redraws a top row with a count or a clock in it: that is the same screen, not more output.
     */
    private fun rowsBefore(old: PaneScreen, next: List<String>): List<String>? {
        val above = (old.rows.size - old.wire.size).coerceAtLeast(0)
        for (top in 0..TOP_ROWS) {
            val back = resumesAt(old.rows, next.drop(top), above) ?: continue
            // The old top rows go when nothing scrolled, or when the new ones are the same but for their numbers.
            val replaced = top > 0 && old.wire.size >= top && (back == above + top || back > above + top && (0 until top).all { COUNTS.replace(old.wire[it], "") == COUNTS.replace(next[it], "") })
            return if (replaced) old.rows.subList(0, above) + old.rows.subList(above + top, back) else old.rows.subList(0, back)
        }
        val rows = next.indices.filter { next[it].isNotBlank() }
        val still = rows.count { next[it] == old.wire.getOrNull(it) }
        return if (next.size == old.wire.size && still * 2 > rows.size) old.rows.subList(0, above) else null
    }

    /** Down to [maxChars]: first the rows that scrolled off, then whole panes, the one not read for longest first and one that waits last. */
    private fun fit() {
        var over = held.values.sumOf { it.chars } - maxChars
        if (over <= 0) return
        val order = held.entries.sortedBy { it.value.status == "blocked" }.map { it.key }
        for (k in order) {
            val s = held.getValue(k)
            if (s.rows.size <= s.wire.size) continue
            val less = s.copy(rows = s.wire)
            held[k] = less
            over -= s.chars - less.chars
            if (over <= 0) return
        }
        for (k in order.dropLast(1)) {
            over -= held.remove(k)?.chars ?: 0
            lost = true
            if (over <= 0) return
        }
    }

    /** Panes the first look of a new stream did not name are closed. */
    fun keepOnly(server: String, panes: Set<String>) {
        held.entries.removeAll { it.key.startsWith("$server|") && it.value.pane !in panes }
    }

    fun drop(server: String, pane: String) { held.remove(key(server, pane)) }
    fun dropServer(server: String) { held.keys.removeAll { it.startsWith("$server|") } }
    fun clear() = held.clear()

    private companion object {
        const val MIN_RUN = 3
        const val TOP_ROWS = 2
        val COUNTS = Regex("""[\d.,:]+[kKmM]?""")
    }
}

/** Stands between rows the app could not tie together. */
internal const val PANE_ROWS_GAP = "⋯ rows may be missing here ⋯"

private const val RESUME_RUN = 5

/**
 * Where [next] takes up [rows] again, as when a menu that covered the screen closes; null when nothing proves it.
 * The rows from [screen] on were on the screen: there the first place counts, the least scrolling, as a log may
 * print the same lines over and over. Above it the latest place counts.
 */
internal fun resumesAt(rows: List<String>, next: List<String>, screen: Int = rows.size): Int? {
    // As far as it takes to hold enough different written rows; blank ones between them must match in place too.
    val seen = HashSet<String>()
    val last = next.indexOfFirst { it.isNotBlank() && seen.add(it) && seen.size == RESUME_RUN }
    if (last < 0) return null
    val run = next.subList(0, last + 1)
    val end = rows.size - run.size
    return ((screen..end) + (minOf(end, screen - 1) downTo 0)).firstOrNull { rows.subList(it, it + run.size) == run }
}

/** The kept rows above the screen [shown], or none when nothing proves where it belongs. */
internal fun rowsAbove(rows: List<String>, shown: String): List<String> =
    resumesAt(rows, shown.lines().map { it.trimEnd() })?.let { rows.subList(0, it) }.orEmpty()

/** Whether two texts end in the same [least] or more rows, as many as the shorter one has, styles and blank ends aside. */
internal fun sameRows(a: String, b: String, least: Int): Boolean {
    fun rows(t: String) = stripAnsi(t).lines().map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
    val x = rows(a); val y = rows(b)
    val n = minOf(x.size, y.size)
    return n >= maxOf(1, least) && x.takeLast(n) == y.takeLast(n)
}
