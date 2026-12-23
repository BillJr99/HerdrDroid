package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.0 (hd230-claude-draft): a "draft in pane" report on a Claude Code screen with an empty box: a sent
 * message drawn above with its background, a running shell command, the spinner, a tip row, and the
 * helper list under the footer. The full screen reads as empty; text typed in the same box is a draft.
 */
class ClaudeEmptyBoxDraft230Test {
    private val screen = checkNotNull(javaClass.getResource("/captures/hd230-claude-draft/empty-box-ansi.txt")).readText()

    @Test fun emptyBoxIsNotADraft() {
        for (s in listOf(screen, stripAnsi(screen))) {
            assertNull(paneDraftOf(s, "claude"))
            assertEquals("", inputLineOf(s, "claude"))
            assertFalse(isStuckComposerDraft(s, "claude"))
            assertTrue(paneBoxEmpty(s, "claude"))
        }
        assertFalse(hasUnsentDraft(screen, "claude"))
    }

    @Test fun textInTheSameBoxIsADraft() {
        val typed = screen.replace("\u276F\u00A0", "\u276F\u00A0please check")
        assertEquals("please check", paneDraftOf(typed, "claude")?.text)
        assertEquals("please check", inputLineOf(typed, "claude"))
        assertTrue(hasUnsentDraft(typed, "claude"))
        assertFalse(paneBoxEmpty(typed, "claude"))
    }
}
