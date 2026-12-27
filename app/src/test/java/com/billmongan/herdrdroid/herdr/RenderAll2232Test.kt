package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.32 (asked for: "really cut down on ... question render failures"). Every captured question of every agent, redrawn
 * at other sizes, in a light theme, cut at the top or the bottom, and with status rows under it. Each screen goes
 * through the app's own steps: the parser, the reads that confirm a card, and the state that offers the raw keys. The
 * result is the capture's own card, the raw keys, a wrong card, or nothing. The last two fail the test.
 */
class RenderAll2232Test {
    enum class Shown { RIGHT, RAW, WRONG, NOTHING }
    private class Template(val id: String, val agent: String, val raw: String, val base: Prompt)
    private class Outcome(val shown: Shown, val what: String)

    private val widths = listOf(40, 60, 80, 94, 120, 200)
    private val heights = listOf(20, 24, 30, 40, 50)
    private val underAny = listOf("", "  ✔ Update installed · restart to apply")
    private val underClaude = listOf("  ⏵⏵ auto mode on · 3 background tasks · ↓ to manage", "",
        "  ● main", "  ◯ general-purpose  Checking the sample build    2m 4s · ↓ 10.6k tokens")

    // 2.2.33: also the option's number, which the card shows on the option's own button when the general reader took it.
    private fun ticks(s: String) = s.replace(Regex("""^(?:\d{1,2}[.)]\s+)?(?:\[[ xX✓✔]\]\s+)?"""), "")
    /** A question whose start is above the screen says so, and a narrower pane shows less of it. */
    private fun asked(s: String) = letters(s.removePrefix("Start of the text is not available.:"))
    /** The options the agent drew: the app's own "Submit all answers" and "Cancel the questions" rows are left out. */
    private fun labels(p: Prompt?) = p?.choices.orEmpty().filter { it.keys != "esc" && it.keys != OmpAsk.SUBMIT }
        // Hermes's "Other (type your answer)" is "Other" on the card its own parser makes.
        // Claude's "Type something else" is "Type something" on the card of a whole checkbox question.
        .map { letters(ticks(it.label).removeSuffix(" (type your answer)").replace("Type something else", "Type something")) }

    private suspend fun card(raw: String, agent: String, blocked: Boolean, history: String?) =
        runCatching { QuestionCaptures.pipelineCard(raw, agent, blocked, null, null) { history } }.getOrNull()

    private fun templates(): List<Template> {
        val out = mutableListOf<Template>()
        runBlocking {
            for (c in QuestionCaptures.all()) {
                val raw = c.screen.readText().replace("\r", "").trimEnd('\n')
                card(raw, c.agent, true, null)?.takeIf(ChatFallback::confident)?.let { out += Template(c.id, c.agent, raw, it) }
            }
            val root = File(checkNotNull(javaClass.getResource("/screens")).toURI())
            root.walkTopDown().filter { it.isFile && (it.extension == "txt" || it.extension == "ansi") }.sortedBy { it.path }.forEach { f ->
                val rel = f.relativeTo(root).path
                val agent = rel.substringBefore('/')
                if (agent !in AGENTS) return@forEach
                val raw = f.readText().replace("\r", "").trimEnd('\n')
                card(raw, agent, true, null)?.takeIf(ChatFallback::confident)?.let { out += Template("screens/$rel", agent, raw, it) }
            }
        }
        return out.filterNot { NOT_ASKED.containsMatchIn(it.id) }.distinctBy { it.agent to it.raw }
    }

    private class Variant(val name: String, val raw: String, val history: String? = null, val cut: Boolean = false)

    private fun variants(t: Template): List<Variant> {
        val out = mutableListOf(Variant("as captured", t.raw), Variant("light theme", ScreenVariants.light(t.raw)))
        val sized = if (ScreenVariants.sideBySide(t.raw)) emptyList() else widths.filter { ScreenVariants.canBe(t.raw, it) }.map { it to ScreenVariants.atWidth(t.raw, it, twoColumns = t.agent == "freehand") }
        sized.forEach { (w, s) -> out += Variant("width $w", s) }
        val under = if (t.agent == "claude") mapOf("notice under" to underAny, "agent list under" to underClaude) else mapOf("notice under" to underAny)
        // 2.2.33: nothing can stand under a form that already runs off the bottom of the terminal.
        val offScreen = t.base.shownParts().blocks.any { it.text == OPENCODE_BELOW_SCREEN_NOTE }
        if (!offScreen) for ((n, rows) in under) {
            out += Variant(n, t.raw + "\n" + rows.joinToString("\n"))
            sized.filter { it.first in listOf(40, 60) }.forEach { (w, s) ->
                out += Variant("$n at $w", s + "\n" + rows.joinToString("\n") { it.take(w) })
            }
        }
        for ((n, s) in listOf("" to t.raw) + sized.filter { it.first in listOf(40, 60) }.map { " at ${it.first}" to it.second }) {
            // 2.2.33: a pane of fewer rows is not cut down to the empty ones under the dialog.
            val rows = ScreenVariants.cells(s).dropLastWhile { row -> row.all { it.c.isWhitespace() } }
            for (h in heights) if (rows.size > h) {
                val cut = ScreenVariants.text(rows.takeLast(h))
                out += Variant("top cut to $h$n", cut, cut = true)
                out += Variant("top cut to $h$n, history", cut, history = s, cut = true)
            }
            for (k in 1..3) if (rows.size > k + 4) out += Variant("bottom $k cut$n", ScreenVariants.text(rows.dropLast(k)), cut = true)
        }
        return out.distinctBy { it.raw to it.history }
    }

    private suspend fun shown(t: Template, v: Variant, waits: Boolean): Outcome {
        val effective = ChatFallback.effectiveBlocked(waits, v.raw, t.agent)
        val card = card(v.raw, t.agent, effective, v.history)
        val parse = if (t.agent == "claude") sanitizeStyledLivePaneText(v.raw) else stripAnsi(v.raw)
        val read = card?.let { questionRead(parse, it, t.agent, null, effective, framed = t.agent == "pi") }
        val confirm = QuestionConfirm()
        val reads = QuestionReads()
        var state = QuestionState.READING
        var n = 0
        while (state == QuestionState.READING && n++ < READS) {
            val up = confirm.decide("m", read).shows == CardShows.CARD
            state = reads.onRead("m", v.raw, t.agent, card, up, waits, mayWait = false)
        }
        return when (state) {
            QuestionState.READ -> {
                val got = labels(card)
                val want = labels(t.base)
                val part = v.cut && got.isNotEmpty() && (want.containsAll(got) || got.zip(want).all { (a, b) -> a.isNotEmpty() && b.startsWith(a) })
                val q = asked(card!!.question)
                val b = asked(t.base.question)
                // 2.2.33: a label captured already wrapped and wrapped again breaks where no terminal breaks it, and its end is read
                // as the start of the description: every word and the key are there.
                val shownChoices = card.choices.filter { it.keys != "esc" && it.keys != OmpAsk.SUBMIT }
                // Hermes's rows with a line under them are read by the general reader, which puts the description behind the label.
                val drawn = t.base.choices.filter { it.keys != "esc" && it.keys != OmpAsk.SUBMIT }.map { letters(it.description.orEmpty()) }
                fun bare(s: String) = s.replace("recommended", "")
                val longer = got.size == want.size && got.indices.all { i ->
                    val label = bare(want[i])
                    bare(got[i]).startsWith(label) && (label + bare(drawn[i])).startsWith(bare(got[i]))
                }
                val split = longer || got.size == want.size && shownChoices.withIndex().all { (i, c) ->
                    got[i] == want[i] || got[i].isNotEmpty() && want[i].startsWith(got[i]) && (got[i] + letters(c.description.orEmpty())).startsWith(want[i])
                }
                when {
                    got != want && !part && !split -> Outcome(Shown.WRONG, "options ${card.choices.map { it.label to it.description }}")
                    !v.cut && q != b && q !in b && b !in q -> Outcome(Shown.WRONG, "question \"${card.question.take(90)}\"")
                    else -> Outcome(Shown.RIGHT, "")
                }
            }
            QuestionState.FAILED -> Outcome(Shown.RAW, card?.question.orEmpty().take(60))
            else -> Outcome(Shown.NOTHING, "$state")
        }
    }

    @Test fun everyRedrawnQuestionCanBeAnswered() {
        val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
        val counts = java.util.concurrent.ConcurrentHashMap<Triple<String, String, Shown>, java.util.concurrent.atomic.AtomicInteger>()
        val all = templates()
        all.parallelStream().forEach { t ->
            for (v in variants(t)) for (waits in listOf(true, false)) {
                val o = runBlocking { shown(t, v, waits) }
                val kind = v.name.replace(Regex(""" at \d+"""), " narrow").replace(Regex("""\d+"""), "N").let { if (it == "width N") v.name else it }
                counts.getOrPut(Triple(t.agent, kind + if (waits) "" else " (working)", o.shown)) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                if (o.shown != Shown.RIGHT) lines += "${o.shown}\t${t.agent}\t${v.name}\t${if (waits) "waits" else "working"}\t${t.id}\t${o.what.replace('\n', ' ')}"
            }
        }
        val agents = all.groupingBy { it.agent }.eachCount()
        println("RENDERALL templates $agents")
        for (a in agents.keys.sorted()) println("RENDERALL $a " + Shown.entries.joinToString(" ") { s -> "$s=" + counts.filterKeys { it.first == a && it.third == s }.values.sumOf { it.get() } })
        counts.keys.map { it.first to it.second }.distinct().sortedBy { it.toString() }.forEach { (a, k) ->
            println("KIND\t$a\t$k\t" + Shown.entries.joinToString("\t") { s -> (counts[Triple(a, k, s)]?.get() ?: 0).toString() })
        }
        lines.sorted().forEach { println("CELL\t$it") }
        val bad = lines.filter { it.startsWith("WRONG") || it.startsWith("NOTHING") }.sorted()
        // As the agent drew it, at every size it was captured in, a question always has a card or the keys.
        val drawn = bad.filter { "\tas captured\t" in it }
        assertTrue("${drawn.size} captured questions with a wrong card or nothing:\n" + drawn.joinToString("\n"), drawn.isEmpty())
        // 2.2.33: nor does a whole one in another size. What is left is a dialog cut off while it is drawn.
        val whole = bad.filter { " cut" !in it.split('\t')[2] }
        assertTrue("${whole.size} whole questions with a wrong card or nothing:\n" + whole.joinToString("\n"), whole.isEmpty())
        val wrong = bad.filter { it.startsWith("WRONG") }
        assertTrue("${wrong.size} wrong cards:\n" + wrong.joinToString("\n"), wrong.isEmpty())
        // The redrawn ones never get worse. Lower these when a parser reads more of them.
        val worse = MOST.entries.filter { (a, most) -> bad.count { it.split('\t')[1] == a } > most }
        assertTrue("more redrawn questions with a wrong card or nothing than before: " +
            worse.joinToString { (a, most) -> "$a ${bad.count { it.split('\t')[1] == a }} > $most" } + "\n" + bad.take(100).joinToString("\n"), worse.isEmpty())
    }

    /** One read of the open pane: what it shows, or null for a blank read. */
    private class Read(val raw: String, val waits: Boolean, val fresh: Boolean = false)

    /** [raw] with a message queued over its dialog: above the last full rule that is over the options. */
    private fun queuedOver(raw: String): String? {
        val rows = raw.split("\n")
        val plain = rows.map { stripAnsi(it).trim() }
        val option = plain.indexOfLast { Regex("""^\W*1[.)]\s.*""").matches(it) }.takeIf { it > 0 } ?: return null
        val rule = (option downTo 0).firstOrNull { r -> plain[r].length >= 20 && plain[r].all { it in "─━═" } } ?: return null
        return (rows.take(rule) + listOf("❯ and check the second folder too", "") + rows.drop(rule)).joinToString("\n")
    }

    /**
     * 2.2.33: the same questions over time, in simulated scenes: a redraw in the middle, two questions back to back, a new
     * size, rows scrolled off, a message queued over the dialog, another pane or a reconnect, and the end of the question.
     * Counted for each scene: a card of another question, a card or keys late (over [LATE] reads of a quarter second) or
     * never, and a card that stays or comes once the question is over.
     */
    internal fun aQuestionStaysRightWhileTheScreenMoves() {
        val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
        val counts = java.util.concurrent.ConcurrentHashMap<Triple<String, String, String>, java.util.concurrent.atomic.AtomicInteger>()
        val all = templates()
        all.withIndex().toList().parallelStream().forEach { (i, t) ->
            if (ScreenVariants.sideBySide(t.raw)) return@forEach
            val next = (all.drop(i + 1) + all.take(i)).firstOrNull { it.agent == t.agent && labels(it.base) != labels(t.base) && !ScreenVariants.sideBySide(it.raw) }
            for (w in widths) {
                if (!ScreenVariants.canBe(t.raw, w)) continue
                val a = ScreenVariants.atWidth(t.raw, w, twoColumns = t.agent == "freehand")
                val rows = a.split("\n")
                val a2 = widths.firstOrNull { it != w && it >= 60 && ScreenVariants.canBe(t.raw, it) }?.let { ScreenVariants.atWidth(t.raw, it, twoColumns = t.agent == "freehand") }
                val b = next?.takeIf { ScreenVariants.canBe(it.raw, w) }?.let { ScreenVariants.atWidth(it.raw, w, twoColumns = it.agent == "freehand") }
                val over = "The folder has two files.\n\nBoth are fine."
                for (waits in listOf(true, false)) {
                    fun r(s: String, fresh: Boolean = false) = Read(s, waits, fresh)
                    // Each scene: what comes first, then the reads that must settle on the last one's question (null: on none).
                    val scenes = buildMap<String, Triple<List<Read>, Read, String?>> {
                        put("redraw", Triple(List(4) { r(a) } + r(rows.take(rows.size * 2 / 3).joinToString("\n")) + r(""), r(a), a))
                        put("reconnect or pane switch", Triple(List(4) { r(a) } + r(a, fresh = true), r(a), a))
                        if (a2 != null) put("resize", Triple(List(4) { r(a) }, r(a2), a2))
                        if (b != null) put("back to back", Triple(List(4) { r(a) }, r(b), b))
                        queuedOver(a)?.let { q -> put("message queued", Triple(List(4) { r(a) }, r(q), q)) }
                        put("answered", Triple(List(4) { r(a) } + Read(over, waits), Read(over, false), null))
                    }
                    for ((scene, s) in scenes) {
                        val o = runBlocking { played(t.agent, s.first, s.second, s.third) }
                        counts.getOrPut(Triple(t.agent, scene, o.substringBefore(' '))) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                        if (!o.startsWith("ok")) lines += "$o\t${t.agent}\t$scene\twidth $w\t${if (waits) "waits" else "working"}\t${t.id}"
                    }
                }
            }
        }
        counts.keys.map { it.first to it.second }.distinct().sortedBy { it.toString() }.forEach { (a, k) ->
            println("LIFE\t$a\t$k\t" + counts.filterKeys { it.first == a && it.second == k }.entries.sortedBy { it.key.third }.joinToString(" ") { "${it.key.third}=${it.value.get()}" })
        }
        lines.sorted().forEach { println("SCENE\t$it") }
        assertTrue("${lines.size} scenes went wrong:\n" + lines.sorted().take(100).joinToString("\n"), lines.isEmpty())
    }

    /** The reads [before], then [last] over and over: "ok", or what went wrong with the question that [want] shows. */
    private suspend fun played(agent: String, before: List<Read>, last: Read, want: String?): String {
        var confirm = QuestionConfirm()
        val reads = QuestionReads()
        val mine = want?.let { labels(card(it, agent, ChatFallback.effectiveBlocked(last.waits, it, agent), null)) }
        suspend fun look(r: Read): Pair<QuestionState, List<String>> {
            if (r.fresh) { confirm = QuestionConfirm(); reads.clear() }
            val effective = ChatFallback.effectiveBlocked(r.waits, r.raw, agent)
            val card = card(r.raw, agent, effective, null)
            val parse = if (agent == "claude") sanitizeStyledLivePaneText(r.raw) else stripAnsi(r.raw)
            val up = confirm.decide("m", card?.let { questionRead(parse, it, agent, null, effective, framed = agent == "pi") }).shows == CardShows.CARD
            return reads.onRead("m", r.raw, agent, card, up, r.waits, mayWait = false) to (if (up) labels(card) else emptyList())
        }
        before.forEach { if (it.raw.isNotEmpty()) look(it) }
        var n = 0
        while (n < READS) {
            n++
            val (state, got) = look(last)
            if (want == null) { if (state == QuestionState.NONE) return if (n <= 1) "ok" else "STAYS $n reads"; continue }
            if (got.isNotEmpty() && got != mine) return "WRONG $got"
            if (state == QuestionState.READ || state == QuestionState.FAILED) {
                // The wait for more rows of a dialog with no last row is meant ([QuestionReads.SIGN_READS]).
                return if (n <= LATE || state == QuestionState.FAILED && n <= QuestionReads.STATUS_READS) "ok ${state.name}" else "LATE $n reads"
            }
        }
        return if (want == null) "STAYS" else "NOTHING"
    }

    private companion object {
        /** About a second. */
        const val LATE = 4
        val AGENTS = setOf("claude", "codex", "grok", "pi", "omp", "opencode", "hermes", "agy", "muse", "kiro", "copilot", "freehand", "junie", "vibe")
        const val READS = 48
        /** Screens that are no open question: messages queued under a turn, background agents, old menus the model list, and Codex's page about hooks. */
        val NOT_ASKED = Regex("""neg-|queued|send-?now|background-agent|stale-under-output|model-picker|derived-hooks-0.172.0/browser""")
        // 2.3.0: pi 15 counts two new long confirms cut at the bottom while herdr does not say pi waits.
        // 2.3.6: claude 395 + 8, all from the new capture lone236/multi-6-on-submit, cut off while the agent works.
        val MOST = mapOf("agy" to 0, "claude" to 403, "codex" to 10, "copilot" to 0, "freehand" to 11, "grok" to 9, "hermes" to 0,
            "junie" to 11, "kiro" to 9, "muse" to 3, "omp" to 0, "opencode" to 9, "pi" to 15, "vibe" to 40)
    }
}

/** The slower half of the sweep, in a class of its own so that CI can run the two halves in different shards. */
class RenderAllScenes2232Test {
    @Test fun aQuestionStaysRightWhileTheScreenMoves() = RenderAll2232Test().aQuestionStaysRightWhileTheScreenMoves()
}
