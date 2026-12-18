package com.billmongan.herdrdroid.herdr

import org.json.JSONObject

/**
 * 2.2.19 (Bill: "Make sure I can scroll up in terminal view as far as I want"): the Terminal view's
 * history above its live tail.
 *
 * The live tail is the last [TERMINAL_TAIL_ROWS] rows (`pane read --source recent`, which herdr 0.9.5
 * also stops at 1,000 rows, with no way to ask for older ones). herdr itself keeps far more: each pane
 * holds up to `[advanced] scrollback_limit_bytes` of scrollback (10,000,000 bytes by default, about
 * 11,500 rows of a 93-column pane). Its socket API reads any range of those rows through
 * `pane.selection.read`, which reads text between two points and moves nothing at the computer. The
 * view loads that history a page at a time as Bill scrolls up, and keeps at most [MAX_PAGES] pages,
 * letting go of pages at the far end and reading them again when he scrolls back to them.
 *
 * Full-screen programs (Claude Code, Codex, OpenCode, pi) draw on the terminal's alternate screen,
 * where the terminal keeps no scrollback at all: herdr holds only their current screen
 * ([TerminalScrollback.noScrollback]). Their history is in the chat view, read from their session log.
 */

/** The rows the Terminal view reads for its live tail. */
internal const val TERMINAL_TAIL_ROWS = 200

/**
 * One read of herdr's scrollback: rows [first] until [end], counted from the oldest row herdr still
 * holds (row 0), of [total] rows. [lines] are logical lines: herdr joins a soft-wrapped line's rows.
 * [before] and [after] are the single rows just outside the range, which tie the page to its
 * neighbours (null at either end of what herdr holds).
 */
internal data class HistoryPage(
    val total: Int,
    val viewport: Int,
    val cols: Int,
    val first: Int,
    val end: Int,
    val lines: List<String>,
    val before: String?,
    val after: String?,
)

/** [TERMINAL_HISTORY_READ]'s answer, or null when it isn't one. */
internal fun parseHistoryPage(out: String): HistoryPage? = try {
    val o = JSONObject(out.trim())
    val first = o.getInt("first")
    val end = o.getInt("end")
    val text = o.getString("text")
    HistoryPage(
        total = o.getInt("total"), viewport = o.getInt("viewport"), cols = o.getInt("cols"), first = first, end = end,
        lines = if (end <= first) emptyList() else text.split('\n'),
        before = o.optString("before").takeUnless { o.isNull("before") },
        after = o.optString("after").takeUnless { o.isNull("after") },
    )
} catch (_: Exception) {
    null
}

/**
 * The history the Terminal view holds: contiguous pages of herdr's rows, oldest first. Immutable, so
 * the view model swaps in each new state whole.
 */
internal data class TerminalScrollback(
    val pages: List<Page> = emptyList(),
    val total: Int = 0,
    val viewport: Int = 0,
    val cols: Int = 0,
) {
    data class Page(val first: Int, val end: Int, val lines: List<String>)

    /** The rows above the live tail as they show and nothing joined yet; [gap] when rows between them aren't read. */
    data class Shown(val rows: List<String>, val gap: Boolean)

    val loaded: Boolean get() = pages.isNotEmpty()
    val first: Int get() = pages.firstOrNull()?.first ?: total
    val end: Int get() = pages.lastOrNull()?.end ?: total

    /** Whether herdr holds rows above the oldest one read (true until the first read says). */
    val olderAvailable: Boolean get() = !loaded || first > 0

    /** Only the current screen: a full-screen program on the alternate screen, with no scrollback. */
    val noScrollback: Boolean get() = loaded && total <= viewport

    /** The next older page to read, or null when there is none or nothing is read yet (read [INITIAL_ROWS] from the bottom). */
    fun olderRange(): IntRange? = if (!loaded || first <= 0) null else maxOf(0, first - PAGE_ROWS) until first

    /** The next newer page to read (herdr stops it at its last row). */
    fun newerRange(): IntRange? = if (!loaded) null else end until end + PAGE_ROWS

    /** Every row held, soft-wrapped lines split at the pane's width as the terminal shows them. */
    fun rows(): List<String> = pages.flatMap { p -> p.lines.flatMap(::wrap) }

    private fun wrap(line: String): List<String> =
        if (cols <= 0 || line.length <= cols) listOf(line) else line.chunked(cols)

    /**
     * This state with [page] added: the first read, a page that ends where the oldest row starts, or
     * one that starts after the newest. Null when the page doesn't join, as when herdr let go of its
     * oldest rows (its byte cap) and every row index moved, so the caller starts again from the bottom.
     */
    fun withPage(page: HistoryPage): TerminalScrollback? {
        val p = Page(page.first, page.end, page.lines)
        val meta = copy(total = page.total, viewport = page.viewport, cols = page.cols)
        if (!loaded) return meta.copy(pages = listOf(p))
        val held = rows()
        return when {
            page.end == first && page.first < first -> {
                if (!same(page.after, held.firstOrNull())) return null
                var pages = listOf(p) + pages
                while (pages.size > MAX_PAGES) pages = pages.dropLast(1)
                meta.copy(pages = pages)
            }
            page.first == end -> {
                if (!same(page.before, held.lastOrNull())) return null
                if (page.end == page.first) return meta.copy(pages = pages)
                var pages = pages + p
                while (pages.size > MAX_PAGES) pages = pages.drop(1)
                meta.copy(pages = pages)
            }
            else -> null
        }
    }

    private fun same(a: String?, b: String?) = a != null && b != null && a.trimEnd() == b.trimEnd()

    /**
     * The held rows that come before [tail] (the live tail's text). The two overlap when the history
     * was read up to the bottom; the rows the tail repeats are cut. Rows are cut only when the tail
     * agrees with every held row it overlaps: output often repeats, so a few matching rows alone could
     * hide rows that show nowhere else. When no such overlap is found, [Shown.gap] says rows may be
     * missing in between.
     */
    fun display(tail: String): Shown {
        val rows = rows()
        if (rows.isEmpty()) return Shown(rows, gap = false)
        // Blank rows below the last output are the empty part of the screen: the tail may leave them out.
        val r = rows.map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
        val t = tail.split('\n').map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
        val least = minOf(ANCHOR_ROWS, r.size, t.size)
        if (least == 0) return Shown(rows, gap = true)
        // The held rows end inside the tail: the longest overlap first, so a repeated row isn't shown twice.
        // Or the tail was read just before the history and all of it is held: its next read catches up.
        val first = maxOf(0, r.size - t.size)
        val at = (first..r.size - least).firstOrNull { joins(r, it, t) } ?: (first - 1 downTo 0).firstOrNull { joins(r, it, t) }
        return if (at == null) Shown(rows, gap = true) else Shown(rows.subList(0, at), gap = false)
    }

    /** Whether the tail [t] starts at held row [i] and agrees with the held rows [r] to the end of the shorter one. */
    private fun joins(r: List<String>, i: Int, t: List<String>): Boolean {
        val n = minOf(r.size - i, t.size)
        return (0 until n).any { t[it].isNotEmpty() } && (0 until n).all {
            t[it] == r[i + it] ||
                // The tail's first row may be the end of a line cut at the top.
                (it == 0 && t[it].isNotEmpty() && r[i].endsWith(t[it])) ||
                // The last held row may have had more typed on it since (a prompt).
                (i + it == r.lastIndex && r[i + it].isNotEmpty() && t[it].startsWith(r[i + it]))
        }
    }

    companion object {
        /** Rows in one read. */
        const val PAGE_ROWS = 500

        /** Pages held at once: the memory bound (about [PAGE_ROWS] x [MAX_PAGES] rows), not a limit on how far back. */
        const val MAX_PAGES = 6

        /** The first read, from the bottom: one page above the live tail, plus the tail's rows to join on. */
        const val INITIAL_ROWS = PAGE_ROWS + TERMINAL_TAIL_ROWS

        /** The fewest rows that count as an overlap. */
        private const val ANCHOR_ROWS = 3
    }
}

/**
 * Run on the computer with `<pane> bottom <count> 0` or `<pane> range <first> <end>`: reads rows of the
 * pane's scrollback over herdr's socket (`pane.get` for the row count, `pane.layout` for the width,
 * `pane.selection.read` for the text) and prints one JSON object (see [parseHistoryPage]). Read-only:
 * it never scrolls the pane, selects anything or sends input. Exits 3 when herdr can't answer (an
 * older herdr, herdr-core, no socket).
 */
internal val TERMINAL_HISTORY_READ = """
    import json, os, socket, sys
    pane, mode, a, b = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
    path = os.environ.get('HERDR_SOCKET_PATH') or os.path.join(
        os.environ.get('XDG_CONFIG_HOME') or os.path.expanduser('~/.config'), 'herdr', 'herdr.sock')
    def call(method, params):
        s = socket.socket(socket.AF_UNIX)
        s.settimeout(5)
        try:
            s.connect(path)
            s.sendall((json.dumps({'id': 'herdrdroid-history', 'method': method, 'params': params}) + '\n').encode())
            buf = b''
            while not buf.endswith(b'\n'):
                d = s.recv(1 << 20)
                if not d:
                    break
                buf += d
        finally:
            s.close()
        r = json.loads(buf.decode('utf-8', 'replace'))
        if 'error' in r:
            raise LookupError(r['error'].get('code'))
        return r['result']
    try:
        scroll = call('pane.get', {'pane_id': pane})['pane']['scroll']
        view = int(scroll['viewport_rows'])
        total = int(scroll['max_offset_from_bottom']) + view
        width = 0
        for p in call('pane.layout', {'pane_id': pane})['layout']['panes']:
            if p['pane_id'] == pane:
                width = int(p['rect']['width'])
    except Exception:
        sys.exit(3)
    if mode == 'bottom':
        a, b = total - a, total
    a = max(0, min(a, total))
    b = max(a, min(b, total))
    cols = []
    def sel(r0, r1):
        # The last column: herdr's layout width can include a border, and a column past the terminal's
        # last one is refused, so try the width and a few narrower until one is accepted.
        for c in (cols or list(range(width - 1, max(width - 6, 0), -1)) + [0]):
            try:
                t = call('pane.selection.read', {'pane_id': pane, 'anchor': {'row': r0, 'col': 0},
                                                 'cursor': {'row': r1, 'col': c}})['text']
            except LookupError:
                continue
            if not cols and c > 0:
                cols.append(c)
            return t
        raise LookupError('selection')
    try:
        text = sel(a, b - 1) if b > a else ''
        before = sel(a - 1, a - 1) if a > 0 else None
        after = sel(b, b) if b < total else None
    except Exception:
        sys.exit(3)
    print(json.dumps({'total': total, 'viewport': view, 'cols': (cols[0] + 1) if cols else width,
                      'first': a, 'end': b, 'text': text, 'before': before, 'after': after}))
""".trimIndent()
