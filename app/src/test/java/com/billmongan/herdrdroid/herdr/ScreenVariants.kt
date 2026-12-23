package com.billmongan.herdrdroid.herdr

/**
 * 2.2.32: synthetic screens made from a captured one, as a terminal of another size or theme would draw it. Every
 * character keeps the colours it was drawn with, so the parsers that read styles still have them.
 */
internal object ScreenVariants {
    class Cell(val c: Char, val sgr: String)

    private val CSI = Regex("""\u001B\[([0-9;:]*)([A-Za-z])""")

    /** [raw] as rows of styled characters. Only colours are kept of the escape codes. */
    fun cells(raw: String): List<List<Cell>> {
        val rows = mutableListOf<MutableList<Cell>>(mutableListOf())
        val style = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val m = if (raw[i] == '\u001B') CSI.matchAt(raw, i) else null
            when {
                m != null -> {
                    if (m.groupValues[2] == "m") {
                        val code = m.groupValues[1]
                        if (code.isEmpty() || code == "0") style.clear()
                        else { if (code.startsWith("0;")) style.clear(); style.append(m.value) }
                    }
                    i = m.range.last + 1
                    continue
                }
                raw[i] == '\u001B' -> {
                    // A link or a title: up to its terminator.
                    val end = Regex("\u0007|\u001B\\\\").find(raw, i + 1)
                    i = if (raw.getOrNull(i + 1) == ']' && end != null) end.range.last + 1 else i + 2
                    continue
                }
                raw[i] == '\n' -> rows += mutableListOf<Cell>()
                raw[i] != '\r' -> rows.last() += Cell(raw[i], style.toString())
            }
            i++
        }
        return rows
    }

    fun text(rows: List<List<Cell>>): String = rows.joinToString("\n") { row ->
        buildString {
            var now = ""
            for (cell in row) {
                if (cell.sgr != now) { if (now.isNotEmpty()) append("\u001B[0m"); append(cell.sgr); now = cell.sgr }
                append(cell.c)
            }
            if (now.isNotEmpty()) append("\u001B[0m")
        }
    }

    private fun plain(row: List<Cell>) = String(CharArray(row.size) { row[it].c })
    private val TWO_COLUMNS = Regex("""^(\s*(?:❯ )?\S+(?: \S+)*)\s{2,}(\S.*)$""")
    private const val RULES = "─━═▔▁╌▀▄"
    private val MARKER = Regex("""^[\s│┃]*(?:[❯›>→▶▸➤●○◉◯•*]\s*)?(?:\(?\d{1,2}[.)]\s+)?(?:\[[ xX✓✔]]\s+|[☐☒✔✓◉○●◯]\s+)?""")

    /** Two columns side by side (a preview beside options, a sidebar): no terminal redraws them by plain wrapping. */
    fun sideBySide(raw: String): Boolean = cells(raw).any { row ->
        val t = plain(row).trimEnd()
        val inner = t.trim().trim('│', '┃', '║', '|')
        inner.any { it in "│┃┌┐└┘╭╮╰╯█" } && !inner.trim().let { b -> b.firstOrNull()?.let { it in "╭┌╰└│┃" } == true }
    }

    private fun wrap(body: List<Cell>, width: Int, indent: Int): List<List<Cell>> {
        val pad = List(indent) { Cell(' ', "") }
        val out = mutableListOf<List<Cell>>()
        var rest = body
        var first = true
        while (true) {
            val room = if (first) width else width - indent
            if (rest.size <= room) { out += if (first) rest else pad + rest; return out }
            val cut = (room downTo 1).firstOrNull { rest[it].c == ' ' && it > (if (first) indent else 0) } ?: room
            out += (if (first) emptyList() else pad) + rest.take(cut)
            rest = rest.drop(cut).dropWhile { it.c == ' ' }
            if (rest.isEmpty()) return out
            first = false
        }
    }

    /** Whether [raw] can be redrawn at [width]: rows that were wrapped already can't be joined again for a wider terminal. */
    fun canBe(raw: String, width: Int): Boolean {
        val rows = cells(raw).map { plain(it).trimEnd() }
        val had = rows.maxOf { it.length }
        return width <= had || rows.none { r -> r.length > had * 7 / 10 && r.count { it in RULES } < 12 }
    }

    private val CORNERS = setOf('╭', '╰', '┌', '└')

    /**
     * 2.2.33: how far a dialog in the middle of its screen (Vibe's) moves to the left when it no longer fits in [width]: its
     * margins go first, and its own rows stay in the middle of it. Null when there is no such dialog.
     */
    private fun centredBox(rows: List<List<Cell>>, width: Int): Int? {
        val top = rows.firstOrNull { r -> r.firstOrNull { it.c != ' ' }?.c in CORNERS } ?: return null
        val lead = top.indexOfFirst { it.c != ' ' }
        return lead.takeIf { it >= 8 && top.size > width }
    }

    /** [raw] in a terminal [width] columns wide: its rules and boxes redrawn, its long rows wrapped under their text. */
    fun atWidth(raw: String, width: Int, twoColumns: Boolean = false): String {
        val drawn = cells(raw).map { it.dropLastWhile { c -> c.c == ' ' } }
        val middle = centredBox(drawn, width)
        val rows = if (middle == null) drawn else drawn.map { row -> row.drop(row.indexOfFirst { it.c != ' ' }.coerceIn(0, middle)) }
        val had = if (middle == null) rows.maxOf { it.size } else rows.filter { it.firstOrNull()?.c in CORNERS }.maxOf { it.size }
        val out = mutableListOf<List<Cell>>()
        for (row in rows) {
            val t = plain(row)
            val s = t.trim()
            val lead = t.length - t.trimStart().length
            if (s.isEmpty()) { out += emptyList<Cell>(); continue }
            val ruled = s.count { it in RULES }
            // 2.2.33: a box narrower than its screen, and that still fits, is drawn as it was.
            val boxRow = s.first() in "╭╰┌└" && ruled >= 12 || s.first() in "│┃║" && s.length > 1 && s.last() == s.first()
            if (boxRow && t.length <= width && t.length < had) { out += row; continue }
            // Hermes cuts its status row and its footer at the edge ("⏱..."), it never wraps them.
            if (t.length > width && (s.startsWith("☤ ") || s.startsWith("── ") && ruled < 12)) { out += row.take(width - 3) + List(3) { Cell('.', "") }; continue }
            // A box on the left of a wider screen is as wide as the terminal once it no longer fits.
            val was = if (boxRow && t.length < had || middle != null) t.length else had
            if (ruled >= 12 && (t.length >= had * 6 / 10 || t.length > width)) {
                // A rule, or a box's edge with a title in it: its longest run of rule marks takes up the change.
                var best = 0 to 0
                var i = 0
                while (i < row.size) {
                    var j = i
                    while (j < row.size && row[j].c == row[i].c && row[i].c in RULES) j++
                    if (j - i > best.second - best.first) best = i to j
                    i = maxOf(j, i + 1)
                }
                val len = maxOf(3, best.second - best.first + (width - was))
                out += row.take(best.first) + List(len) { row[best.first] } + row.drop(best.second)
                continue
            }
            val edge = s.first().takeIf { it in "│┃║" }
            val closed = edge != null && s.length > 1 && s.last() == edge
            if (edge != null) {
                val left = row.take(lead + 1)
                val inner = (if (closed) row.drop(lead + 1).dropLast(1) else row.drop(lead + 1)).dropLastWhile { it.c == ' ' }
                    .let { if (middle != null) it.dropWhile { c -> c.c == ' ' } else it }
                val room = maxOf(12, width - (if (closed) (was - t.length).coerceAtLeast(0) else 0) - left.size - if (closed) 2 else 0)
                val hang = MARKER.find(plain(inner))!!.value.length.coerceAtMost(room / 2)
                for (r in wrap(inner, room, if (middle != null) 0 else hang).map { if (middle != null) List((room - it.size) / 2) { Cell(' ', "") } + it else it })
                    out += if (closed) left + r + List((room + 1 - r.size).coerceAtLeast(0)) { Cell(' ', "") } + row.last() else left + r
                continue
            }
            if (row.size <= width) { out += row; continue }
            // 2.2.33: a menu with its descriptions in a second column puts them under the option when the pane is narrow
            // (Freehand, screens/freehand/captured-2.2.20/trust-narrow).
            val columns = if (twoColumns) TWO_COLUMNS.matchEntire(t) else null
            if (columns != null) {
                out += row.take(columns.groups[1]!!.range.last + 1)
                val from = columns.groups[2]!!.range.first
                out += wrap(List(4) { Cell(' ', "") } + row.drop(from), width, 4)
                continue
            }
            if (lead > had / 3 && s.length < width) { out += row.takeLast(s.length).let { b -> List(width - b.size) { Cell(' ', "") } + b }; continue }
            out += wrap(row, width, MARKER.find(t)!!.value.length.coerceAtMost(width / 2))
        }
        return text(out)
    }

    /** The same screen in a light theme: each true or 256-palette colour with its lightness turned over, black for white. */
    fun light(raw: String): String = Regex("""\u001B\[([0-9;]+)m""").replace(raw) { m ->
        val p = m.groupValues[1].split(';').map { it.toIntOrNull() ?: 0 }
        val out = mutableListOf<Int>()
        var i = 0
        while (i < p.size) {
            if (p[i] in listOf(38, 48) && p.getOrNull(i + 1) == 2 && i + 4 < p.size) {
                val (r, g, b) = p.subList(i + 2, i + 5)
                val turn = 255 - maxOf(r, g, b) - minOf(r, g, b)
                out += listOf(p[i], 2, (r + turn).coerceIn(0, 255), (g + turn).coerceIn(0, 255), (b + turn).coerceIn(0, 255)); i += 5
            } else if (p[i] in listOf(38, 48) && p.getOrNull(i + 1) == 5 && i + 2 < p.size) {
                val n = p[i + 2]
                out += listOf(p[i], 5, if (n in 232..255) 487 - n else n); i += 3
            } else {
                out += when (p[i]) { 37 -> 30; 97 -> 30; 30 -> 37; 40 -> 47; 100 -> 47; 47 -> 40; else -> p[i] }; i++
            }
        }
        "\u001B[" + out.joinToString(";") + "m"
    }
}
