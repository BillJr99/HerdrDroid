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
    private fun labels(p: Prompt?) = p?.choices.orEmpty().filter { it.keys != "esc" && it.keys != OmpAsk.SUBMIT }.map { letters(ticks(it.label)) }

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
        for ((n, rows) in under) {
            out += Variant(n, t.raw + "\n" + rows.joinToString("\n"))
            sized.filter { it.first in listOf(40, 60) }.forEach { (w, s) ->
                out += Variant("$n at $w", s + "\n" + rows.joinToString("\n") { it.take(w) })
            }
        }
        for ((n, s) in listOf("" to t.raw) + sized.filter { it.first in listOf(40, 60) }.map { " at ${it.first}" to it.second }) {
            val rows = ScreenVariants.cells(s)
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
                val split = got.size == want.size && shownChoices.withIndex().all { (i, c) ->
                    got[i] == want[i] || got[i].isNotEmpty() && want[i].startsWith(got[i]) && (got[i] + letters(c.description.orEmpty())).startsWith(want[i])
                }
                when {
                    got != want && !part && !split -> Outcome(Shown.WRONG, "options ${card.choices.map { it.label }}")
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
        // The redrawn ones never get worse. Lower these when a parser reads more of them.
        val worse = MOST.entries.filter { (a, most) -> bad.count { it.split('\t')[1] == a } > most }
        assertTrue("more redrawn questions with a wrong card or nothing than before: " +
            worse.joinToString { (a, most) -> "$a ${bad.count { it.split('\t')[1] == a }} > $most" } + "\n" + bad.take(100).joinToString("\n"), worse.isEmpty())
    }

    private companion object {
        val AGENTS = setOf("claude", "codex", "grok", "pi", "omp", "opencode", "hermes", "agy", "muse", "kiro", "copilot", "freehand", "junie", "vibe")
        const val READS = 48
        /** Screens that are no open question: messages queued under a turn, background agents, old menus and the model list. */
        val NOT_ASKED = Regex("""neg-|queued|send-?now|background-agent|stale-under-output|model-picker""")
        val MOST = mapOf("agy" to 57, "claude" to 455, "codex" to 142, "copilot" to 94, "freehand" to 64, "grok" to 139, "hermes" to 1081,
            "junie" to 55, "kiro" to 21, "muse" to 115, "omp" to 59, "opencode" to 128, "pi" to 90, "vibe" to 129)
    }
}
