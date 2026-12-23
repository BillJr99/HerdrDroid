package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatCadence
import com.billmongan.herdrdroid.ui.ChatFallback
import com.billmongan.herdrdroid.ui.TextQuestion
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.19 (the user, 2026-12-17: "Another rendering failure really press through simulation to cover all the
 * rendering edge cases. Seamless, responsive, accurate, non-refusing"; "Update installed printed in the
 * terminal seems to throw it off of rendering questions"). Every captured question in the test resources
 * (captures/, claudecorpus/, qcorpus/ and the lane's own live captures) whose screen reads as a card is the
 * template for a set of synthetic screens: the screen as captured, with CRLF rows, read while herdr does not
 * say the pane waits, and for Claude with each of its transient rows (the update notice, a failed update, a tip,
 * a context warning, an MCP or IDE status row, "Waiting for N background agents", the background-agent list
 * under the footer, a row between the options and the footer). Each cell must give, within about a second of
 * the screen settling on the fast reads, the template's own card (the same options) or, when no card can be
 * read, the raw-key panel: never nothing, never another question's options.
 *
 * the user, 2026-12-17: "Question only rendered as text in chat view not as a card". Two more kinds of cell: a dialog
 * open in the agent's log whose screen shows no sign of one (its footer not drawn), which must still be answerable,
 * and a question asked in a message, on every agent's screen at phone to desktop widths. A dialog on the pane always
 * keeps the message's own reply card away.
 */
class RenderMatrix2219Test {
    private data class Cell(val capture: String, val agent: String, val variant: String, val blocked: Boolean)

    private val banner = "                                                      ✔ Update installed · /restart to apply"
    private val claudeTransients = mapOf(
        "update-installed" to banner,
        "update-failed" to "  ✗ Auto-update failed · Try claude doctor or npm i -g @anthropic-ai/claude-code",
        "tip" to "  ⎿  Tip: Use /memory to view and manage Claude memory",
        "context-low" to "                                                   Context left until auto-compact: 8%",
        "mcp-status" to "  1 MCP server failed · /mcp",
        "ide" to "                                                                  ◯ IDE connected ⧉ In Foo.kt",
        "waiting-agents" to "✻ Waiting for 12 background agents to finish",
    )
    private val agentList = listOf(
        "  ⏵⏵ auto mode on · 34 background tasks · ⧉ Demo planning notes · ↓ to manage", "",
        "  ● main",
        "  ◯ general-purpose  waiting on 2 shells · Robust 2.2.19 multi-question fix · since 9:21 AM",
        "  ◯ general-purpose  Counting checker log decisions    1h 19m 54s · ↓ 210.6k tokens",
        "  ↓ 13 more",
    )

    private val chatRows = setOf("tip", "waiting-agents")
    private val noticeVariants = setOf("update-installed-above", "update-failed-above", "context-low-above", "mcp-status-above",
        "ide-above", "waiting-agents-above", "waiting+update-above", "agent-list-under", "update-under", "update-over-footer")

    private val footerHint = Regex("""esc to cancel|enter to select|enter to confirm|space to toggle|to navigate""", RegexOption.IGNORE_CASE)
    private val optionRow = Regex("""^\s*[❯›>]?\s*1[.)]\s""")
    private val ruleRow = Regex("""^\s*─{20,}\s*$""")

    /** [raw] with [row] put above the dialog (over its top rule, else over its first option). */
    private fun aboveDialog(raw: String, row: String, needsRule: Boolean = false): String? {
        val lines = raw.split("\n")
        val plain = lines.map { stripAnsi(it) }
        val first = plain.indexOfFirst { optionRow.containsMatchIn(it) }.takeIf { it >= 0 } ?: return null
        val rule = (first downTo 0).firstOrNull { ruleRow.matches(plain[it]) } ?: if (needsRule) return null else first
        return (lines.take(rule) + row + lines.drop(rule)).joinToString("\n")
    }

    /** [raw] with [rows] under its last row. */
    private fun under(raw: String, rows: List<String>) = raw.trimEnd('\n') + "\n" + rows.joinToString("\n")

    /** [raw] with [row] just over its footer row. */
    private fun overFooter(raw: String, row: String): String? {
        val lines = raw.split("\n")
        val f = lines.indexOfLast { footerHint.containsMatchIn(stripAnsi(it)) }.takeIf { it > 0 } ?: return null
        return (lines.take(f) + row + lines.drop(f)).joinToString("\n")
    }

    private fun variants(agent: String, raw: String): Map<String, String> {
        val out = linkedMapOf("as-captured" to raw, "crlf" to raw.replace("\n", "\r\n"))
        if (agent == "claude") {
            claudeTransients.forEach { (name, row) ->
                // A chat row is never inside a dialog; a right-aligned notice can be drawn over one.
                aboveDialog(raw, row, needsRule = name in chatRows)?.let { out["$name-above"] = it }
            }
            aboveDialog(raw, claudeTransients.getValue("waiting-agents"), needsRule = true)?.let { w -> aboveDialog(w, banner)?.let { out["waiting+update-above"] = it } }
            out["agent-list-under"] = under(raw, agentList)
            out["update-under"] = under(raw, listOf(banner))
            overFooter(raw, banner)?.let { out["update-over-footer"] = it }
        }
        return out
    }

    private fun labels(p: Prompt?) = p?.choices.orEmpty().map { it.label.replace(Regex("""^\[[ xX✓✔]\]\s+"""), "") }

    /** The fast reads' time from the settled screen to a card: two equal complete reads, or four for no footer. */
    private fun cardMs(read: QuestionRead): Long? {
        if (!read.topped || read.refused) return null
        val confirm = QuestionConfirm()
        val cadence = ChatCadence()
        var t = 0L
        while (t < 10_000L) {
            val v = confirm.decide("m", read)
            if (v.shows == CardShows.CARD) return t
            t += cadence.gapMs(Status.NEEDS_YOU, false, false, false, pending = v.shows == CardShows.READING)
        }
        return null
    }

    @Test fun everyCellShowsTheCardOrTheRawKeys() = runBlocking {
        val extra = File(checkNotNull(javaClass.getResource("/chat-robust-2219")).toURI()).listFiles().orEmpty()
            .filter { it.name.startsWith("claude-") }.sortedBy { it.name }
            .map { QuestionCaptures.Capture("chat-robust-2219/${it.nameWithoutExtension}", "claude", it, null) }
        var cells = 0
        var cards = 0
        var panels = 0
        var quiet = 0
        val cardAsCaptured = mutableSetOf<Cell>()
        val failures = mutableListOf<String>()
        val degraded = mutableListOf<String>()
        for (c in QuestionCaptures.all() + extra) {
            val base = runCatching { QuestionCaptures.card(c) }.getOrNull()
            // Freehand's captures have no agent of their own in [QuestionCaptures]: never Claude's rows around them.
            if (!ChatFallback.confident(base) || "freehand" in c.id) continue
            val raw = c.screen.readText().replace("\r", "")
            // A template that is a card only while herdr says the pane waits, with no dialog hint on screen (an echoed
            // message read as a menu in the negative corpus, a typed field): quiet is right while herdr says otherwise.
            val statusOnly = !ChatFallback.promptLike(raw, c.agent) &&
                runCatching { QuestionCaptures.pipelineCard(raw, c.agent, false, null, null) { null } }.getOrNull() == null
            for ((name, screen) in variants(c.agent, raw)) for (blocked in listOf(true, false)) {
                val cell = Cell(c.id, c.agent, name, blocked)
                cells++
                // As the app reads it: herdr's status, or a dialog hint on screen ([ChatFallback.effectiveBlocked]).
                val effective = ChatFallback.effectiveBlocked(blocked, screen, c.agent)
                val card = runCatching {
                    QuestionCaptures.pipelineCard(screen, c.agent, effective, null, null) { null }
                }.getOrNull()
                val parse = sanitizeStyledLivePaneText(screen).takeIf { c.agent == "claude" } ?: stripAnsi(screen)
                val read = card?.let { runCatching { questionRead(parse, it, c.agent, null, effective) }.getOrNull() }
                val ms = read?.let(::cardMs)
                val accurate = ChatFallback.confident(card) && labels(card) == labels(base) && ms != null && ms <= 1_000L
                val promptLike = ChatFallback.promptLike(screen, c.agent)
                val panel = !accurate && ChatFallback.shows(blocked, card?.takeIf { ms != null && ms <= 1_000L }, promptLike, armed = false)
                if (name == "as-captured" && accurate) cardAsCaptured += cell.copy(variant = "")
                if ((accurate || panel) && TextQuestion.allowed(card.takeIf { accurate }, promptLike, panel))
                    failures += "$cell: a message's reply card next to the dialog"
                when {
                    // Claude's own status rows (the update notice the user saw, the agent list...) never cost a card the
                    // screen without them gives.
                    !accurate && name in noticeVariants && cell.copy(variant = "") in cardAsCaptured ->
                        failures += "$cell: lost the card under a status row: card=${labels(card)} ms=$ms"
                    accurate -> cards++
                    panel -> { panels++; degraded += "$cell: card=${labels(card)} ms=$ms" }
                    !blocked && statusOnly && card == null -> quiet++
                    else -> failures += "$cell: card=${labels(card)} base=${labels(base)} ms=$ms promptLike=$promptLike"
                }
            }
        }
        val report = "2.2.19 render matrix: $cells cells, $cards the template's card within 1 s, $panels the raw-key panel, " +
            "$quiet quiet while herdr says no wait (status-only templates), ${failures.size} nothing or a wrong card"
        println(report)
        degraded.take(400).forEach { println("panel: $it") }
        assertTrue("no capture fed the matrix", cells > 0)
        assertTrue(report + "\n" + failures.take(200).joinToString("\n"), failures.isEmpty())
    }

    /** 2.2.33: herdr says done or idle, the input box is drawn and no menu is: no question, whatever the message says. */
    @Test fun aMessageOverTheInputBoxIsNeverADialog() {
        val said = listOf("Do you want to allow the timer to start again tomorrow morning at the usual time?", "Do you want to continue with the second bed?",
            "Would you like to proceed with the next one?", "It asks yes/no each time. Should I pick always allow, or allow once?",
            "Please review your answers first. Do you want to make a change?")
        val rows = listOf("● The garden plan is drawn.", "", "  - Paths: gravel on both sides.", "  - Shade: the pear tree covers the bench.", "")
        val under = listOf(emptyList(), listOf("  ✔ Update installed · /restart to apply"))
        // Nothing typed, a line, a draft that wraps, and one that begins with a number.
        val drafts = listOf("", "water the beds first", "water the beds first and then ".repeat(8).trim(), "3 pots are cracked")
        var cells = 0
        val failures = mutableListOf<String>()
        fun check(cell: String, screen: String, agent: String) {
            cells++
            val card = detectPrompt(screen, ChatFallback.effectiveBlocked(false, screen, agent), agent, null)?.forCard()
            val reads = QuestionReads()
            val states = List(QuestionReads.CAP) { reads.onRead("m", screen, agent, card, confirmed = false, waits = false, mayWait = true) }.toSet()
            if (card != null || ChatFallback.promptLike(screen, agent) || states != setOf(QuestionState.NONE)) failures += "$agent $cell: $states ${labels(card)}"
        }
        for (width in listOf(40, 60, 80, 94, 120, 200)) for (ask in said) for (draft in drafts) for (notice in under) for (foot in listOf("  ⏵⏵ auto mode on", "  ⏵⏵ auto mode on · 2 shells · ↓ to manage")) {
            val box = drawn(draft, width).mapIndexed { i, row -> (if (i == 0) "❯ " else "  ") + row }
            val screen = (rows + drawn(ask, width).map { "  $it" } + "" + "✻ Worked for 41s · 2 shells still running" + notice +
                "─".repeat(width) + box + "─".repeat(width) + foot).joinToString("\n") { it.take(width) }
            check("$width \"$ask\" draft \"${draft.take(20)}\"", screen, "claude")
        }
        // The same over the empty box of agents that draw another one.
        for ((agent, mark) in listOf("opencode" to "┃", "codex" to "›")) for (ask in said) {
            val live = checkNotNull(javaClass.getResource("/screens/$agent/live-2026-11-20-composer/empty.ansi")).readText().replace("\r", "").lines()
            val last = live.indexOfLast { mark in stripAnsi(it) }
            val top = (last downTo 0).takeWhile { mark in stripAnsi(live[it]) }.last()
            check("\"$ask\"", (live.take(top) + "  $ask" + "" + live.drop(top)).joinToString("\n"), agent)
        }
        assertTrue("$cells cells, ${failures.size} failures\n" + failures.take(40).joinToString("\n"), failures.isEmpty())
        // With no box under it the same words may be a dialog that is still being drawn.
        assertTrue(ChatFallback.promptLike("● Ready.\n\n  Do you want to allow this?", "claude"))
        // And a numbered row under the cursor is no input box.
        val rule = "─".repeat(60)
        assertTrue(ChatFallback.promptLike("  Do you want to allow this?\n$rule\n❯ 1. Yes\n$rule", "claude"))
    }

    /** Claude and OpenCode log their question tool: while it is open Chat is answerable whatever the screen shows. */
    @Test fun aDialogOpenInTheLogIsAnswerableWithNoSignOfItOnScreen() = runBlocking {
        var cells = 0
        val failures = mutableListOf<String>()
        for (c in QuestionCaptures.all()) {
            val tool = when (c.agent) { "claude" -> "AskUserQuestion"; "opencode" -> "question"; else -> continue }
            val log = listOf(TextItem("t", "Let me ask."),
                ToolItem("k", "i", tool, tool, "tool", c.ask ?: "{}", null, null, null, ToolState.RUNNING))
            val rows = c.screen.readText().replace("\r", "").split("\n")
            val first = rows.indexOfFirst { optionRow.containsMatchIn(stripAnsi(it)) }
            if (first < 1) continue
            // Before the dialog is drawn, and with only its question row drawn.
            for ((name, kept) in listOf("not drawn" to 0, "question only" to first)) for (status in listOf(Status.WORKING, Status.NEEDS_YOU)) {
                cells++
                val screen = rows.take(kept).joinToString("\n")
                val promptLike = ChatFallback.promptLike(screen, c.agent) || TextQuestion.dialogOpenInLog(log, status)
                val panel = ChatFallback.shows(status == Status.NEEDS_YOU, null, promptLike, armed = false)
                if (!panel || TextQuestion.allowed(null, promptLike, panel) || TextQuestion.inLog(log) != null)
                    failures += "${c.id} $name $status: panel=$panel"
            }
        }
        println("2.2.19 open in the log: $cells cells, ${failures.size} failures")
        assertTrue("no capture fed the cells", cells > 0)
        assertTrue(failures.take(50).joinToString("\n"), failures.isEmpty())
    }

    /** [text] as an agent draws it at [width]: wrapped, its options' later rows indented. */
    private fun drawn(text: String, width: Int): List<String> = text.split("\n").flatMap { line ->
        val indent = if (line.matches(Regex("""\d\. .*"""))) "   " else ""
        val out = mutableListOf<String>()
        var row = ""
        for (word in line.split(" ")) {
            if (row.isNotEmpty() && row.length + word.length + 1 > width - 4) { out += row; row = indent + word }
            else row = if (row.isEmpty()) word else "$row $word"
        }
        out + row
    }

    @Test fun aQuestionInAMessageIsReadFromEveryAgentsScreenAtEveryWidth() {
        val asks = listOf(
            "The tests pass on the new build and the branch is clean. Want me to push it to the shared branch now?" to listOf("Yes", "No"),
            "Both fixes are ready on their own branches. Which fix should I apply first?\n\n1. The clock fix, which is small and needs no restart\n2. The audio fix\n3. Neither of them yet" to
                listOf("1. The clock fix, which is small and needs no restart", "2. The audio fix", "3. Neither of them yet"),
            "It printed the expected rows with no errors. What would you like to work on next?" to emptyList(),
            "All of the checks are green on the new build." to null,
            "Why did the build fail? The cache was stale, so I cleared it." to null,
        )
        var cells = 0
        val failures = mutableListOf<String>()
        for (agent in listOf("claude", "codex", "opencode", "pi", "omp", "grok", "copilot", "junie", "muse", "freehand", "kiro", "vibe", "agy"))
            for (width in listOf(36, 48, 60, 80, 120, 200)) for ((message, sends) in asks) for (eol in listOf("\n", "\r\n")) {
                cells++
                val mark = when (agent) { "claude" -> "● "; "codex" -> "• "; else -> "  " }
                val rows = drawn(message, width).mapIndexed { i, r -> if (r.isEmpty()) "" else (if (i == 0) mark else "  ") + r }
                val rule = "─".repeat(width)
                val box = when (agent) { "claude" -> listOf("", rule, "❯ ", rule, "  ⏵⏵ auto mode on"); else -> emptyList() }
                val got = TextQuestion.onScreen((rows + box).joinToString(eol), agent)?.choices?.map { it.send }
                if (got != sends) failures += "$agent $width ${if (eol == "\n") "lf" else "crlf"}: \"${message.take(30)}\": $got"
            }
        println("2.2.19 question in a message: $cells cells, ${failures.size} failures")
        assertTrue(failures.take(60).joinToString("\n"), failures.isEmpty())
    }
}
