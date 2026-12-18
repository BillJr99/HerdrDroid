package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 2.2.20: a dialog that is open now and could not be read is told from everything else a screen can show. */
class UnreadDialog2220Test {
    private val box = "\n\n" + "─".repeat(60) + "\n❯ \n" + "─".repeat(60) + "\n  ⏵⏵ auto mode on · esc to interrupt\n"
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)).readText()
    private val exit = res("/screens/claude/captured-exit-dialog/screen.txt").replace("  shell · Watch", "  monitor · Watch")
    private val reworded = res("/screens/claude/captured-2.1.332-single-long-question/screen.txt").replace("Esc to cancel", "Esc to go back")

    @Test fun anOpenDialogInAnUnknownShapeIsOne() {
        for (dialog in listOf(exit, reworded)) {
            assertEquals(null, detectPrompt(dialog, blocked = true, agent = "claude"))
            assertTrue(unreadDialog(dialog, "claude"))
            assertTrue("never taken for a draft in the input box", hasRealDialogSignal(dialog, "claude"))
        }
    }

    @Test fun anOldOrQuotedOneIsNot() {
        for (dialog in listOf(exit, reworded)) {
            assertFalse(unreadDialog(dialog + box, "claude"))
            assertFalse(unreadDialog("● The dialog looked like this:\n\n" + dialog.prependIndent("    ") + box, "claude"))
        }
        assertFalse(unreadDialog("● Two ways:\n\n  1. Wait.\n  2. Retry.$box", "claude"))
        assertFalse("options of the chat, not of the panel", unreadDialog("  1. Wait.\n  2. Retry.\n\n" + "▔".repeat(60) + "\n  Settings\n  ❯ Theme   dark\n\n  Esc to cancel\n", "claude"))
        assertFalse("another agent's screen", unreadDialog(exit, "grok"))
    }

    @Test fun onlyTwoReadsThatAgreeProveIt() {
        assertTrue(provenUnread(exit, exit, "claude"))
        assertFalse(provenUnread(exit.lines().dropLast(3).joinToString("\n"), exit, "claude"))
        assertFalse("another dialog", provenUnread(exit, reworded, "claude"))
    }

    /**
     * Every saved screen that gives no card. Only these end in an open dialog, and each of them is one, left to the
     * terminal on purpose or in a shape no parser reads; no answered, quoted or working screen is among them.
     */
    @Test fun noSavedScreenWithoutADialogIsTakenForOne() {
        val root = File(checkNotNull(javaClass.classLoader!!.getResource("screens")).toURI()).parentFile
        var looked = 0
        val found = root.walkTopDown().filter { it.isFile && it.extension in setOf("txt", "ansi") }.mapNotNull { f ->
            val name = f.relativeTo(root).path.replace('\\', '/')
            val agent = listOf("claude", "copilot").firstOrNull { it in name.lowercase() } ?: return@mapNotNull null
            looked++
            val text = f.readText()
            name.takeIf { detectPrompt(text, blocked = true, agent = agent) == null && unreadDialog(text, agent) }
        }.toSortedSet()
        assertTrue("$looked", looked > 1000)
        assertEquals(OPEN_DIALOGS.sorted().joinToString("\n"), found.joinToString("\n"))
    }

    private companion object {
        val OPEN_DIALOGS = listOf(
            "captures/hd2215-tall/claude/preview-focus2.recent.txt",
            "golden/claude/login-method-menu.screen.txt",
            "screens/claude/derived-1.4.9/0110-trust-this-folder.txt",
        )
    }
}
