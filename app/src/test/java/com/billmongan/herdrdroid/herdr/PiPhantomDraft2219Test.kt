package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (hd2219-pi-phantom-draft, the user 2026-12-17: "Phantom draft reported in pi pane please fix in 2.2.19").
 * The reported screen itself, read again later, reads as no draft; these are the ways found that an empty box did
 * read as one. Captures from pi 1.10.0 in a throwaway pane
 * (captures/hd2219-pi-draft): scrolled back with the "Jump to latest message" hint, busy, compacting, and real
 * one- and two-row drafts. The two ways:
 *
 * 1. pi draws a status in its top border while it compacts, retries or summarizes ("── ⠧ Compacting
 *    context... (escape to cancel) ──"), not only "Working". The reader skipped that border and took the next
 *    full-width rule higher up (pi's DynamicBorder, or a markdown rule on a narrow pane) as the box's top, so
 *    the status row and the transcript between were read as typed text.
 * 2. The generic glyph search ([composerDraftOf]) ran on pi and Oh My Pi screens. It took a transcript row that
 *    starts with a prompt glyph ("❯ git status") for the draft, right under a rule in pi or at column 0 in Oh My
 *    Pi, so a send was held for "a draft typed in its input box". Those agents' boxes are read by shape only ([AgentComposers]).
 *
 * Rows marked SIMULATED are the real captures with one row changed or added, as pi 1.10.0 draws them
 * (status-indicator.js and custom-editor.js renderTopBorder; dynamic-border.js).
 */
class PiPhantomDraft2219Test {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2219-pi-draft/$name")) { name }.readText()

    private fun omp() = checkNotNull(javaClass.getResource("/captures/hd2217-draft/omp-ansi.txt")).readText()

    private val cursor = "\u001B[0m\u001B[7m \u001B[0m"

    /** [screen] with [row] put in [above] rows over the first row that contains [marker]. */
    private fun insertAbove(screen: String, marker: String, row: String, above: Int = 1): String {
        val lines = screen.lines().toMutableList()
        val at = lines.indexOfFirst { stripAnsi(it).contains(marker) }
        check(at >= above) { marker }
        lines.add(at - above + 1, row)
        return lines.joinToString("\n")
    }

    /** The full-width rule pi draws under its box, as one raw row of [screen]. */
    private fun rawRule(screen: String): String =
        screen.lines().last { stripAnsi(it).trim().let { r -> r.length > 40 && r.all { c -> c == '─' } } }

    private fun assertNoDraft(label: String, screen: String, agent: String = "pi") {
        assertNull("$label: paneDraftOf", paneDraftOf(screen, agent))
        assertNull("$label: stuckComposerDraft", stuckComposerDraft(screen, agent))
        assertFalse("$label: hasUnsentDraft", hasUnsentDraft(screen, agent))
        assertNull("$label: composerDraftOf", composerDraftOf(screen, agent))
    }

    // ---- 1. a status in the top border ----------------------------------------------------------------------

    @Test fun compactingBoxReadsEmpty() {
        val screen = res("pi-compacting.ansi")
        assertNoDraft("compacting", screen)
        assertEquals("compacting: the box is found and empty", "", AgentComposers.pi(screen))
        assertTrue("compacting: paneBoxEmpty", paneBoxEmpty(screen, "pi", display = true))
    }

    @Test fun compactingBorderWithARuleHigherUpIsNotADraft() {
        val real = res("pi-compacting.ansi")
        // SIMULATED: a full-width rule four rows over the box (pi's DynamicBorder).
        val screen = insertAbove(real, "Compacting context", rawRule(real), above = 4)
        assertNoDraft("compacting + rule above", screen)
        assertTrue(paneBoxEmpty(screen, "pi", display = true))
    }

    @Test fun retryingAndSummarizingBordersAreNotADraft() {
        val real = res("pi-compacting.ansi")
        for (status in listOf("Retrying (1/3) in 5s... (escape to cancel)", "Summarizing branch... (escape to cancel)",
            "Auto-compacting... (escape to cancel)")) {
            // SIMULATED: pi's other status indicators in the same border (padded, as pi does, to the box's width), with a
            // rule higher up.
            val compacting = "Compacting context... (escape to cancel) "
            val screen = insertAbove(real.replace(compacting + "─".repeat(8), "$status " + "─".repeat(8 + compacting.length - status.length - 1)),
                status, rawRule(real), above = 4)
            assertNoDraft(status, screen)
            assertTrue(status, paneBoxEmpty(screen, "pi", display = true))
        }
    }

    @Test fun aDraftUnderAStatusBorderIsStillFound() {
        val real = res("pi-compacting.ansi")
        // SIMULATED: text typed while pi compacts (the cursor follows the text).
        val screen = insertAbove(real, "Compacting context", rawRule(real), above = 4)
            .replace(cursor, "\u001B[0mkeep this$cursor")
        assertEquals("keep this", paneDraftOf(screen, "pi")?.text)
        assertTrue(hasUnsentDraft(screen, "pi"))
    }

    // ---- 2. a prompt glyph in the transcript ----------------------------------------------------------------

    @Test fun aGlyphRowInPisTranscriptIsNotADraft() {
        for (name in listOf("pi-scrolled-empty.ansi", "pi-busy-scrolled.ansi")) {
            // SIMULATED: a shell prompt in the transcript right under a full-width rule, which the generic search
            // takes for the box's first row.
            val ruled = insertAbove(res(name), "Jump to latest", rawRule(res(name)), above = 0)
            val lines = ruled.lines().toMutableList()
            lines.add(lines.indexOfFirst { stripAnsi(it).contains("Jump to latest") } + 2, " ❯ git status")
            val screen = lines.joinToString("\n")
            assertNoDraft(name, screen)
            assertNoDraft("$name (plain)", stripAnsi(screen))
            assertEquals(name, "", inputLineOf(screen, "pi"))
        }
    }

    @Test fun aGlyphRowInOhMyPisTranscriptIsNotADraft() {
        // SIMULATED: a shell prompt at column 0 over Oh My Pi's status row (2.2.17 capture, its box shows only its own hint).
        val screen = insertAbove(omp(), " π > ", "❯ git status", above = 1)
        assertNull(paneDraftOf(screen, "omp"))
        assertNull(composerDraftOf(screen, "omp"))
        assertNull(composerDraftOf(stripAnsi(screen), "omp"))
    }

    // ---- real captures: empty boxes stay empty, real drafts stay drafts ----------------------------------------

    @Test fun scrolledAndBusyEmptyBoxesAreNotADraft() {
        for (name in listOf("pi-scrolled-empty.ansi", "pi-busy-scrolled.ansi")) {
            assertNoDraft(name, res(name))
            assertTrue(name, paneBoxEmpty(res(name), "pi", display = true))
        }
        // The reported screen is a plain read: the cursor can't be seen, so the box is unknown, never a draft.
        assertNoDraft("pi-reported-scrolled", res("pi-reported-scrolled.txt"))
    }

    @Test fun realDraftsAreStillFound() {
        assertEquals("draft while scrolled", paneDraftOf(res("pi-scrolled-draft.ansi"), "pi")?.text)
        assertEquals("draft while scrolled\nand a second row", paneDraftOf(res("pi-scrolled-draft-multi.ansi"), "pi")?.text)
        assertEquals("draft while scrolled", composerDraftOf(res("pi-scrolled-draft.ansi"), "pi")?.text)
        assertTrue(hasUnsentDraft(res("pi-scrolled-draft-multi.ansi"), "pi"))
    }
}
