package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatCadence
import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.19 (Bill, 2026-12-17: "Another rendering failure really press through simulation to cover all the
 * rendering edge cases. Seamless, responsive, accurate, non-refusing"; "Update installed printed in the
 * terminal seems to throw it off of rendering questions"). Every captured question in the test resources
 * (captures/, claudecorpus/, qcorpus/ and the lane's own live captures) whose screen reads as a card is the
 * template for a set of synthetic screens: the screen as captured, with CRLF rows, read while herdr does not
 * say the pane waits, and for Claude with each of its transient rows (the update notice, a failed update, a tip,
 * a context warning, an MCP or IDE status row, "Waiting for N background agents", the background-agent list
 * under the footer, a row between the options and the footer). Each cell must give, within about a second of
 * the screen settling on the fast reads, the template's own card (the same options) or, when no card can be
 * read, the raw-key panel: never nothing, never another question's options.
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
        "  ⏵⏵ auto mode on · 34 background tasks · ⧉ Course parents plan · ↓ to manage", "",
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
                when {
                    // Claude's own status rows (the update notice Bill saw, the agent list...) never cost a card the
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
}
