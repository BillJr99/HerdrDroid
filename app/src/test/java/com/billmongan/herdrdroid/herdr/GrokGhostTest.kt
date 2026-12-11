package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Test for grok ghost autocomplete text issue (hd2217). */
class GrokGhostTest {
    private val e = "\u001B"

    private fun grok(vararg rows: String) =
        (listOf("  ╭" + "─".repeat(58) + "╮") + rows.map { "  │ $it" + " ".repeat(60 - it.length) + "│" } +
            listOf("  ╰" + "─".repeat(40) + " Grok 4.7 (high) · auto-review ─╯")).joinToString("\n")

    @Test fun `grok empty box is no draft`() {
        assertNull(composerDraftOf(grok("❯ "), "grok"))
        assertNull(paneDraftOf(grok("❯ "), "grok"))
        assertEquals("", inputLineOf(grok("❯ "), "grok"))
    }

    @Test fun `grok ghost text in faint is no draft`() {
        // Grok shows a dim ghost autocomplete suggestion in faint style (SGR 2)
        val ghost = grok("❯ ${e}[2msuggestion text${e}[0m")
        assertNull("grok faint ghost should not be draft", composerDraftOf(ghost, "grok"))
        assertNull("grok faint ghost should not be draft", paneDraftOf(ghost, "grok"))
        assertEquals("grok faint ghost should read as empty", "", inputLineOf(ghost, "grok"))
    }

    @Test fun `grok ghost text in grey is no draft`() {
        // Grok ghost text in its dim grey colour (38;2;128;128;128). A 150/170 grey is typed text (MutedSuggestion2213Test), never the ghost.
        val ghost = grok("❯ ${e}[38;2;128;128;128msuggestion text${e}[0m")
        assertNull("grok grey ghost should not be draft", composerDraftOf(ghost, "grok"))
        assertNull("grok grey ghost should not be draft", paneDraftOf(ghost, "grok"))
        assertEquals("grok grey ghost should read as empty", "", inputLineOf(ghost, "grok"))
    }

    @Test fun `grok typed text in 150 grey is a draft`() {
        val typed = grok("❯ ${e}[38;2;150;150;150mfix the build${e}[0m")
        assertEquals("fix the build", composerDraftOf(typed, "grok")?.text)
        assertEquals("fix the build", paneDraftOf(typed, "grok")?.text)
        assertEquals("fix the build", inputLineOf(typed, "grok"))
    }

    @Test fun `grok real typed text is a draft`() {
        val typed = grok("❯ fix the build")
        assertEquals("fix the build", composerDraftOf(typed, "grok")?.text)
        assertEquals("fix the build", paneDraftOf(typed, "grok")?.text)
        assertEquals("fix the build", inputLineOf(typed, "grok"))
    }

    @Test fun `grok typed text with ghost after it strips ghost`() {
        // Real text followed by ghost suggestion - only real text is draft
        val mixed = grok("❯ hello ${e}[2m world${e}[0m")
        assertEquals("hello", composerDraftOf(mixed, "grok")?.text)
        assertEquals("hello", paneDraftOf(mixed, "grok")?.text)
    }

    @Test fun `grok typed text with grey ghost after it strips ghost`() {
        // Real text followed by a 128 grey ghost suggestion - only real text is draft
        val mixed = grok("❯ hello ${e}[38;2;128;128;128m world${e}[0m")
        assertEquals("hello", composerDraftOf(mixed, "grok")?.text)
        assertEquals("hello", paneDraftOf(mixed, "grok")?.text)
    }
}
