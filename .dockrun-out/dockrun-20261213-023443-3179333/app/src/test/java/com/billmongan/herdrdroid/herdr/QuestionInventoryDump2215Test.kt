package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/**
 * 2.2.15 diagnostic: every capture through detect and recovery, one line each, written to
 * build/question-inventory.tsv. Never fails; the asserting test is QuestionInventory2215Test.
 */
class QuestionInventoryDump2215Test {
    @Test fun dump() = runBlocking {
        val out = StringBuilder()
        for (c in QuestionCaptures.all()) {
            val card = QuestionCaptures.card(c)
            out.append(c.id).append('\t').append(c.agent).append('\t').append(QuestionCaptures.verdict(card)).append('\t')
                .append(card?.choices?.size ?: 0).append('\t')
                .append(card?.question.orEmpty().replace('\n', ' ').replace('\t', ' ').take(140)).append('\t')
                .append(card?.choices.orEmpty().joinToString(" | ") { it.label.replace('\n', ' ') }).append('\t')
                .append(QuestionCaptures.missing(c, card)?.let { if (it.isEmpty()) "WHOLE" else "MISSING $it" } ?: "-").append('\t')
                .append(QuestionCaptures.card(c, useLog = false, merge = false).let { b ->
                    QuestionCaptures.verdict(b) + " " + (QuestionCaptures.missing(c, b)?.let { if (it.isEmpty()) "WHOLE" else "MISSING $it" } ?: "-")
                }).append('\t').append(QuestionCaptures.unrecoverable(c)).append('\n')
        }
        File("build/question-inventory.tsv").apply { parentFile.mkdirs() }.writeText(out.toString())
        println(out)
        // Why a capture with a logged ask still has no whole card: each step of the log completion.
        for (c in QuestionCaptures.all()) {
            val ask = LoggedAsk.parse(c.ask) ?: continue
            val raw = c.screen.readText()
            val drawn = claudeAskLogHistory(raw, ask)
            val ext = drawn?.let { extendFramedDialogStyled(raw, it, true, null) }
            val base = detectPrompt(sanitizeStyledLivePaneText(raw), true, "claude", null)
            System.err.println("LOGDBG ${c.id} base=${QuestionCaptures.verdict(base)} top=${base?.topOffScreen} drawn=${drawn != null} ext=${ext != null}")
            if (drawn != null && ext == null) System.err.println(stripAnsi(drawn).lines().take(8).joinToString("\n") { "LOGDBG   | $it" })
        }
    }
}
