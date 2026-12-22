package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 2.2.15 (the user, 2026-12-04: "Herdrdroid is doing a terrible job letting me hit question card buttons ... please fix
 * for all agents"): [CardMatrix2215] over every captured dialog. Writes the matrix (one row per capture and button,
 * and a summary per harness, dialog kind and button role) to build/test-results/, and fails on any gap: a dead
 * button, keys that land on another row, a highlight the card misreads, a fresh read that no longer fits the card,
 * or an approval whose blue button grants a standing permission.
 */
class CardMatrix2215Test {
    private val all: List<CardMatrix2215.Row> by lazy {
        runBlocking { CardMatrix2215.sources().flatMap { CardMatrix2215.rows(it) } }
    }

    @Test fun everyButtonOfEveryCapturedCardReachesItsOption() {
        val out = File("build/test-results/testDebugUnitTest").apply { mkdirs() }
        File(out, "cards-matrix-2215.tsv").writeText(
            "harness\tkind\trole\tcapture\tbutton\troute\tkeys\tsim\tstatus\twhy\n" + all.joinToString("\n") { it.tsv() } + "\n")
        File(out, "cards-matrix-2215-summary.tsv").writeText(CardMatrix2215.summary(all).joinToString("\n") + "\n")
        val gaps = all.filter { it.status == "GAP" }
        assertTrue("matrix rows: ${all.size}", all.size >= 1000)
        if (gaps.isNotEmpty()) fail("${gaps.size} gap(s) of ${all.size} rows:\n" + gaps.joinToString("\n") { it.tsv() })
    }

    /** Every harness with captured dialogs has answerable cards in the matrix. */
    @Test fun everyHarnessIsCovered() {
        val answerable = all.filter { it.route != "review" }.map { it.agent }.toSet()
        for (h in listOf("claude", "codex", "copilot", "grok", "agy", "opencode", "omp", "pi", "hermes", "kiro", "vibe", "muse"))
            assertTrue("$h has no answerable card in the matrix", h in answerable)
    }

    /**
     * The named regression for the user's 22:56 report ("That last question failed to render in chat view"): Hermes
     * v0.23.6's "Dangerous Command" approval box, captured live on the hermes pane at 22:47. Its card is answerable,
     * shows the whole command and all five options, and "Allow once" (the highlighted row) is one Enter.
     */
    @Test fun hermesDangerousCommand2256() = runBlocking {
        val src = CardMatrix2215.sources().single { it.id == "captures/hd2215-cards/hermes/dangerous-cmd-2256-134x47" }
        val card = checkNotNull(CardMatrix2215.card(src)) { "no card" }
        assertTrue(card.question, !card.terminalReview)
        val text = QuestionCaptures.cardText(card)
        assertTrue(text, "open.*(vault|postupdate|asuna|stdio|hermes)" in text)
        assertEquals(listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny", "Show full command"),
            card.choices.map { it.label })
        val rows = CardMatrix2215.rows(src)
        assertTrue(rows.joinToString("\n") { it.tsv() }, rows.all { it.status == "OK" })
        assertEquals("enter", rows.single { it.label == "Allow once" }.keys)
    }
}
