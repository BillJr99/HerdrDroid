package com.billmongan.herdrdroid.herdr

/**
 * 2.2.15: a capture's own screen as a dialog, for [CardMatrix2215]. It reads, from the screen and not from the card
 * parser: which line each option is on, the number or letter the screen prints for it, the numbered block the arrows
 * walk, the highlighted line (cursor glyph or reverse video) and the footer's key hints ("enter review", "esc close",
 * "y allow once", "s to use this session only"). [run] then applies a button's keys and says which option they reach.
 */
internal class Sim(raw: String) {
    private val styled = raw.lines()
    private val plain = styled.map { stripAnsi(it) }
    private val all = plain.joinToString("\n")
    /** The dialog's footer: its last lines with text. */
    private val footer = plain.filter { it.isNotBlank() }.takeLast(6).joinToString("\n")

    private fun alnum(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun bare(label: String) = label.trim().replace(Regex("""^(\[[ xX✓✔]\]|[☐☑☒◻◼□■])\s+"""), "")

    private val LEAD = Regex("""^[\s │┃|╭╰>❯›»▶➤→▸●○◉◯⦿*\-•\[\]x✓✔☐☑☒◻◼□■()0-9.:]*""")
    private val SPLIT = Regex("""\s{3,}""")

    /**
     * The line of [c]: the line whose text after the row's lead (marks, number) and [c]'s label overlap the most, one
     * being the start of the other (a wrapped label's first line, or a label with a tail such as "(type your answer)");
     * the lowest such line on a tie. A row of buttons on one line counts each button.
     */
    fun lineOf(c: Choice): Int? {
        val whole = alnum(bare(c.label))
        if (whole.length < 2) return null
        fun rest(l: String) = alnum(l.replace(LEAD, ""))
        var best: Int? = null
        var bestScore = 0
        for (i in plain.indices) {
            val pieces = listOf(rest(plain[i])) + if (SPLIT.containsMatchIn(plain[i].trim()))
                plain[i].trim().split(SPLIT).map { alnum(it.trim { ch -> ch in "│┃| " }.replace(LEAD, "")) } else emptyList()
            for (r in pieces) {
                if (r.isEmpty()) continue
                val common = r.commonPrefixWith(whole).length
                if (common < minOf(whole.length, 8) || common != whole.length && common != r.length) continue
                // A whole piece equal to the label ("No" beside its description) beats a longer row it starts ("None of the above").
                // The whole row equal to the label beats a piece of a row ("[Gemini 4 Neon]" in a settings row), and a row in
                // the screen's numbered block beats text elsewhere (a question quoted above the dialog).
                val score = (if (r == whole && pieces.first() == r) 200_000 else if (r == whole) 100_000 else common) +
                    (if (i in numbered.values) 300_000 else 0)
                if (score >= bestScore) { best = i; bestScore = score }
            }
        }
        return best
    }

    /** The column of [c]'s label on its line (buttons on one row). */
    private fun columnOf(c: Choice): Int = lineOf(c)?.let { l -> plain[l].indexOf(bare(c.label).take(6)) } ?: -1

    /** The text drawn in reverse video on [line] (Vibe's focused button). */
    private fun reverseText(line: Int): String = Regex("""\u001B\[(?:[0-9;]*;)?(?:48;5;7|7)m((?:[^\u001B]|\u001B\[(?!0?m|27m|49m)[0-9;]*m)*)""")
        .findAll(styled.getOrElse(line) { "" }).joinToString(" ") { stripAnsi(it.groupValues[1]) }

    private fun prefixOf(c: Choice, line: Int): String {
        val l = plain[line]
        val first = bare(c.label).split(' ').first()
        val at = l.indexOf(first).takeIf { it >= 0 } ?: return ""
        return l.substring(0, at)
    }

    /** The number the screen prints before [c]'s label ("1." "2)" "3 (○)"). */
    fun numberOf(c: Choice): Int? {
        val line = lineOf(c) ?: return null
        val pre = prefixOf(c, line).replace(Regex("""\([●○◉ ]\)"""), " ").replace(Regex("""\[[ xX✓✔]\]"""), " ")
        return Regex("""(\d{1,2})[.)]?\s*[❯›>]?\s*$""").find(pre)?.groupValues?.get(1)?.toInt()
    }

    private val NUM_ROW = Regex("""^[\s │┃|]*(?:[❯›>▶➤→▸]\s*)?(\d{1,2})[.)]?\s+(?:\([●○◉ ]\)\s*)?\S""")

    /** The last block of numbered rows on screen (1, 2, ... in screen order): number to line. */
    val numbered: Map<Int, Int> by lazy {
        var best = linkedMapOf<Int, Int>()
        var cur = linkedMapOf<Int, Int>()
        for (i in plain.indices) {
            val n = NUM_ROW.find(plain[i])?.groupValues?.get(1)?.toInt() ?: continue
            when {
                n == 1 -> { if (cur.size >= 2) best = cur; cur = linkedMapOf(1 to i) }
                cur.isNotEmpty() && n == cur.keys.last() + 1 -> cur[n] = i
            }
        }
        if (cur.size >= 2) best = cur
        best
    }

    private val CURSOR = Regex("""[❯›▶➤→▸]|(^|\s)>\s|\(●\)|◉""")

    /** Reverse video (SGR 7, not a colour index) or Vibe's grey background (48;5;7) on [line]. */
    private fun reverse(line: Int): Boolean = Regex("""\u001B\[([0-9;]*)m""").findAll(styled.getOrElse(line) { "" }).any { m ->
        val ps = m.groupValues[1].split(';')
        var i = 0
        var hit = false
        while (i < ps.size) {
            when (ps[i]) {
                "38", "48" -> { if (ps.getOrNull(i + 1) == "5") { if (ps[i] == "48" && ps.getOrNull(i + 2) == "7") hit = true; i += 3 } else i += 5 }
                "7" -> { hit = true; i++ }
                else -> i++
            }
        }
        hit
    }

    /** The highlighted line among [lines]: the single reverse-video line, else the single line with a cursor glyph. */
    private fun highlightLine(lines: List<Int>): Int? {
        if (lines.size < 2) return null
        lines.filter(::reverse).singleOrNull()?.let { return it }
        return lines.filter { l -> CURSOR.containsMatchIn(LEAD.find(plain[l])?.value.orEmpty()) }.singleOrNull()
    }

    /** The footer pairs a key with [c] ("enter review", "esc close", "y allow once", "Esc reject", "s to use"). */
    private fun footerNames(key: String, c: Choice): Boolean {
        val words = bare(c.label).lowercase().split(Regex("""\W+""")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val k = Regex.escape(key)
        val w = Regex.escape(words.first())
        return Regex("""(?i)(^|[\s·|(\[])$k(\]|\))?\s*(to\s+|:)?$w\b""").containsMatchIn(footer)
    }

    data class Result(val landed: String?, val action: String, val trace: String, val fail: String?, val src: String) {
        fun describe() = "$action:${landed?.take(30) ?: "-"} [$src] $trace"
    }

    /**
     * Applies [keys] to the screen and says which of [rows] they reach, as the label of [target] when they reach it.
     * [endsOnMove]: a typed row's moves (the text goes next). [typed]: a typed key (digit or letter) then Enter.
     */
    fun run(rows: List<Choice>, p: Prompt, target: Choice, keys: List<String>, endsOnMove: Boolean = false, typed: Boolean = false): Result {
        if (p.claudeModelControl && keys != listOf("esc") && numbered.size >= 2 && highlightLine(numbered.values.toList()) != null &&
            rows.none { Regex("""^(Yes|No)\b""").containsMatchIn(it.label) })
            return modelPicker(rows, target, keys)
        // The slots the arrows walk: the screen's numbered block when every located row of the card has its number
        // there; else the card's rows in screen order where all of them are on screen; else the card's own order.
        val located = rows.associateWith { lineOf(it) }
        val numberedRows = rows.filter { located[it] != null }.all { c -> numberOf(c)?.let { numbered[it] == located[c] } == true }
        val useNumbers = numbered.size >= 2 && numberedRows && rows.any { located[it] != null }
        val slots: List<Int>          // screen lines (or -1 - index for the card's order)
        val slotOf: (Choice) -> Int?
        val src: String
        if (useNumbers) {
            slots = numbered.values.toList()
            slotOf = { c -> numberOf(c)?.let { numbered[it] } ?: c.keys.toIntOrNull()?.let { numbered[it] } }
            src = "slots:numbers"
        } else if (rows.size >= 2 && rows.all { located[it] != null } && located.values.distinct().size == 1) {
            // Buttons on one row: left to right; the focused one is drawn in reverse video.
            val ordered = rows.sortedBy(::columnOf)
            slots = ordered.indices.map { -1 - it }
            slotOf = { c -> ordered.indexOf(c).takeIf { it >= 0 }?.let { -1 - it } }
            src = "slots:row"
            val rev = alnum(reverseText(located[rows.first()]!!))
            val focused = if (rev.isEmpty()) null else ordered.filter { alnum(bare(it.label)).let { l -> rev.startsWith(l) || l.startsWith(rev) } }.singleOrNull()
            return runSlots(rows, p, target, keys, endsOnMove, typed, slots, slotOf, src, focused?.let(slotOf), located)
        } else if (rows.all { located[it] != null } && located.values.distinct().size == rows.size) {
            slots = rows.map { located[it]!! }.sorted()
            slotOf = { c -> located[c] }
            src = "slots:screen"
        } else {
            slots = rows.indices.map { -1 - it }
            slotOf = { c -> rows.indexOf(c).takeIf { it >= 0 }?.let { -1 - it } }
            src = "slots:card"
        }
        val screenHl = if (slots.all { it >= 0 }) highlightLine(slots) else null
        return runSlots(rows, p, target, keys, endsOnMove, typed, slots, slotOf, src, screenHl, located)
    }

    private fun runSlots(rows: List<Choice>, p: Prompt, target: Choice, keys: List<String>, endsOnMove: Boolean, typed: Boolean,
        slots: List<Int>, slotOf: (Choice) -> Int?, src0: String, screenHl: Int?, located: Map<Choice, Int?>): Result {
        val useNumbers = src0 == "slots:numbers"
        fun labelAt(slot: Int): String? = rows.firstOrNull { slotOf(it) == slot }?.label
            ?: if (useNumbers) "#" + numbered.entries.firstOrNull { it.value == slot }?.key else null
        val src = src0 + " order=" + slots.joinToString("/") { labelAt(it)?.take(12) ?: "?" }
        val cardHl = rows.firstOrNull { it.keys == p.selected }?.let(slotOf)
            ?: if (useNumbers) p.selected?.toIntOrNull()?.let { numbered[it] } else null
        val hlSrc = when { screenHl != null -> "hl:screen"; cardHl != null -> "hl:card"; else -> "hl:none" }
        if (screenHl != null && cardHl != null && screenHl != cardHl)
            return Result(null, "", "", "the screen highlights \"${labelAt(screenHl)?.take(30)}\", the card \"${labelAt(cardHl)?.take(30)}\"", "$src,$hlSrc")
        var hl: Int? = (screenHl ?: cardHl)?.let { slots.indexOf(it) }?.takeIf { it >= 0 }
        val info = "$src,$hlSrc"
        val trace = StringBuilder()
        fun done(at: Choice?, action: String, fail: String? = null) =
            Result(if (fail == null && at == target) target.label else at?.label, action, trace.toString(), fail, info)
        fun atSlot(i: Int): Choice? = rows.firstOrNull { slotOf(it) == slots[i] }
        for ((i, k) in keys.withIndex()) {
            val last = i == keys.lastIndex
            when {
                k in setOf("up", "down", "left", "right") -> {
                    val h = hl ?: return done(null, "", "an arrow from an unknown highlight")
                    val n = if (k == "up" || k == "left") h - 1 else h + 1
                    if (n !in slots.indices) return done(null, "", "the arrow leaves the rows")
                    hl = n; trace.append(k.first())
                }
                k == "enter" || k == "space" -> {
                    if (!last) return done(null, k, "keys after $k")
                    // An action the footer names ("enter review"), not a row the arrows walk.
                    if (k == "enter" && trace.isEmpty() && footerNames("enter", target)) return done(target, "footer")
                    val h = hl ?: return done(null, k, "$k with no highlight")
                    val at = atSlot(h) ?: return done(null, k, "$k on row ${labelAt(slots[h])} that the card does not show")
                    return done(at, k)
                }
                k.length <= 2 && k.all(Char::isDigit) -> {
                    val n = k.toInt()
                    val at = rows.firstOrNull { numberOf(it) == n } ?: rows.singleOrNull { it.keys == k && lineOf(it) == null }
                        ?: return done(null, "digit", "no row numbered $k on screen")
                    if (!last && !(typed && keys.getOrNull(i + 1) == "enter" && i + 1 == keys.lastIndex)) return done(null, "digit", "keys after the digit")
                    return done(at, "digit")
                }
                k.length == 1 && k[0] in 'a'..'z' -> {
                    val at = rows.filter { letterOf(it) == k }.singleOrNull() ?: rows.filter { footerNames(k, it) }.singleOrNull()
                        ?: return done(null, "letter", "no row has the letter $k on screen")
                    if (!last && !typed) return done(null, "letter", "keys after the letter")
                    return done(at, "letter")
                }
                k == "esc" -> {
                    val takes = rows.filter { escTakes(it, p) }
                    if (takes.size != 1) return done(null, "esc", "Esc answers ${takes.size} rows")
                    return done(takes.single(), "esc")
                }
                k == "ctrl+k" -> {
                    if (!Regex("""(?i)ctrl\+k|⌃k|\^k""").containsMatchIn(all)) return done(null, k, "the screen names no Ctrl+K")
                    return done(rows.singleOrNull { it.keys == "ctrl+k" }, k)
                }
                else -> return done(null, k, "key $k not simulated")
            }
        }
        if (endsOnMove) {
            val h = hl ?: return done(null, "move", "no highlight")
            return done(atSlot(h), "move")
        }
        return done(null, "", "no key picks a row")
    }

    /** The letter key the screen gives [c] ("y  Yes", "Yes, proceed (y)"). */
    private fun letterOf(c: Choice): String? {
        Regex("""\(([a-z])\)\s*$""").find(c.label)?.let { return it.groupValues[1] }
        val line = lineOf(c) ?: return null
        return Regex("""^\s*[❯›>]?\s*([a-z])\s{2,}$""").find(prefixOf(c, line))?.groupValues?.get(1)
    }

    /** Esc answers [c]: its label says so, the footer pairs Esc with it, or a refusal on a screen whose footer names Esc. */
    private fun escTakes(c: Choice, p: Prompt): Boolean {
        if (Regex("""(?i)\((?:esc)\b""").containsMatchIn(c.label)) return true
        if (footerNames("esc", c)) return true
        val refusal = Regex("""(?i)^\W*(no|deny|reject|cancel)\b""").containsMatchIn(c.label)
        // OpenCode's permission prompt takes Esc as Reject without naming it (OpenCodeAlert212Test, captured 2.1.2;
        // captures/hd2215/opencode/37-reject-confirm is the rejected run).
        if (p.openCodePermission && refusal) return true
        if (!Regex("""(?i)\besc\b|⎋""").containsMatchIn(footer)) return false
        return refusal && (p.escRejects || p.choices.count { Regex("""(?i)^\W*(no|deny|reject|cancel)\b""").containsMatchIn(it.label) } == 1)
    }

    /**
     * Claude's model picker (captured 2.1.332 and 2026-12-04): the arrows walk its numbered model rows, "s" uses the
     * highlighted model for this session, Enter saves it as the default, Left and Right change the effort; each only
     * where the footer names it.
     */
    private fun modelPicker(rows: List<Choice>, target: Choice, keys: List<String>): Result {
        val src = "model-picker"
        val models = numbered.toList()
        fun model(line: Int) = alnum(plain[line].replace(LEAD, "")).take(10)
        val hlLine = highlightLine(models.map { it.second }) ?: return Result(null, "", "", "no highlighted model", src)
        var hl = models.indexOfFirst { it.second == hlLine }
        val trace = StringBuilder()
        for ((i, k) in keys.withIndex()) {
            val last = i == keys.lastIndex
            when (k) {
                "up", "down" -> { hl += if (k == "up") -1 else 1; if (hl !in models.indices) return Result(null, "", "$trace", "the arrow leaves the rows", src); trace.append(k.first()) }
                "left", "right" -> {
                    if (!last || !Regex("""←/→ to adjust""").containsMatchIn(all)) return Result(null, k, "$trace", "no effort keys on screen", src)
                    val ok = alnum(target.label).startsWith(if (k == "left") "lower" else "raise")
                    return Result(if (ok) target.label else null, k, "$trace", if (ok) null else "effort key for another button", src)
                }
                "s", "enter" -> {
                    if (!last) return Result(null, k, "$trace", "keys after $k", src)
                    if (k == "s" && !Regex("""\bs to use this session""").containsMatchIn(all) ||
                        k == "enter" && !Regex("""Enter to save""").containsMatchIn(all)) return Result(null, k, "$trace", "the footer names no $k", src)
                    val name = model(models[hl].second)
                    val want = if (k == "s") "use" else "save"
                    val ok = alnum(target.label).startsWith(want) && alnum(target.label).removePrefix(want).startsWith(name.take(6).trimEnd { it.isDigit() }.take(6))
                    return Result(if (ok) target.label else "$want $name", k, "$trace", if (ok) null else "lands on $want $name", src)
                }
                else -> return Result(null, k, "$trace", "key $k not simulated", src)
            }
        }
        return Result(null, "", "$trace", "no key picks a row", src)
    }
}
