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

    /** Grok's captured ask with option marks and key hints no parser knows; its waiting row above it looks like Grok at work. */
    private val grok = res("/captures/hd2217-grok-ask/grok-1.0.106-ask2-q1.txt").replace("(○)", "<○>").replace("Enter:select", "Space:mark")

    @Test fun anOpenDialogInAnUnknownShapeIsOne() {
        for ((dialog, agent) in listOf(exit to "claude", reworded to "claude", grok to "grok")) {
            assertEquals(null, detectPrompt(dialog, blocked = true, agent = agent))
            assertTrue(unreadDialog(dialog, agent))
            assertTrue("never taken for a draft in the input box", hasRealDialogSignal(dialog, agent))
        }
    }

    @Test fun anOldOrQuotedOneIsNot() {
        for (dialog in listOf(exit, reworded)) {
            assertFalse(unreadDialog(dialog + box, "claude"))
            assertFalse(unreadDialog("● The dialog looked like this:\n\n" + dialog.prependIndent("    ") + box, "claude"))
        }
        assertFalse(unreadDialog("● Two ways:\n\n  1. Wait.\n  2. Retry.$box", "claude"))
        assertFalse("options of the chat, not of the panel", unreadDialog("  1. Wait.\n  2. Retry.\n\n" + "▔".repeat(60) + "\n  Settings\n  ❯ Theme   dark\n\n  Esc to cancel\n", "claude"))
        val grokBox = "\n  ╭──────────╮\n  │ ❯        │\n  ╰──────────╯\n  Shift+Tab:mode  │  Ctrl+x:shortcuts\n"
        assertFalse("answered, or Grok at work under it", unreadDialog(grok + "\n  ⠧ Thinking… 4.0s  ⇣12k [stop]" + grokBox, "grok"))
        assertFalse("another agent's screen", unreadDialog(exit, "grok"))
    }

    /** The user opened it with /login; the folder trust dialog, which Claude opens itself, still counts. */
    @Test fun claudesLoginMenuIsNoQuestion() {
        assertFalse(unreadDialog(res("/golden/claude/login-method-menu.screen.txt"), "claude"))
        assertTrue(unreadDialog(res("/screens/claude/derived-1.4.9/0110-trust-this-folder.txt"), "claude"))
    }

    /** A dialog pasted into the input box, with no status row under the box. */
    @Test fun aDialogPastedInTheInputBoxIsADraft() {
        val rule = "─".repeat(60)
        assertFalse(unreadDialog("● Done.\n\n$rule\n❯ 1. Yes\n  2. No\n  Esc to go back\n$rule\n", "claude"))
        assertTrue("a dialog between two rules", unreadDialog("● Run.\n\n$rule\n  Continue?\n\n❯ 1. Yes\n  2. No\n\n  Esc to go back\n$rule\n", "claude"))
    }

    /** Claude's last option sits under a rule of its own, so highlighted it looks like a draft. */
    @Test fun theHighlightOnChatAboutThisIsNoDraft() {
        val ask = res("/claudecorpus/q1-basic/focus-chat-134.visible.txt").trimEnd()
        assertTrue("❯ 5. Chat about this" in ask)
        for (row in listOf("❯ 5. Chat about this", "❯ Chat about this"))
            assertTrue(row, unreadDialog(ask.replace("❯ 5. Chat about this", row) + "\n" + "─".repeat(60) + "\n", "claude"))
    }

    /** Herdr can call Grok working while it asks: its screen decides. */
    @Test fun anOpenGrokAskNeedsYouWhateverHerdrSays() {
        assertEquals("an ask dialog is open", extraScreenNeedsYouReason(grok, "grok"))
        assertEquals(null, extraScreenNeedsYouReason(grok + "\n  ⠧ Thinking… 4.0s  ⇣12k [stop]\n  Shift+Tab:mode  │  Ctrl+x:shortcuts\n", "grok"))
    }

    @Test fun onlyTwoReadsThatAgreeProveIt() {
        val halfDrawn = exit.lines().dropLast(3).joinToString("\n")
        val card = Prompt("Which?", emptyList())
        fun proven(vararg reads: Pair<String, Prompt?>) = UnreadReads().let { r -> reads.map { r.onRead(it.first, "claude", it.second) } }
        assertEquals(listOf(false, true, true), proven(exit to null, exit to null, exit to null))
        assertEquals(listOf(false, false, true), proven(halfDrawn to null, exit to null, exit to null))
        assertEquals("another dialog", listOf(false, false), proven(exit to null, reworded to null))
        assertEquals("a card starts again", listOf(false, false, false), proven(exit to null, exit to card, exit to null))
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
            val agent = listOf("claude", "copilot", "grok").firstOrNull { it in name.lowercase() } ?: return@mapNotNull null
            looked++
            val text = f.readText()
            name.takeIf { detectPrompt(text, blocked = true, agent = agent) == null && unreadDialog(text, agent) }
        }.toSortedSet()
        assertTrue("$looked", looked > 1000)
        assertEquals(OPEN_DIALOGS.sorted().joinToString("\n"), found.joinToString("\n"))
    }

    private companion object {
        val OPEN_DIALOGS = listOf(
            "captures/hd2215-tall/claude/preview-focus2.recent.ansi",
            "captures/hd2215-tall/claude/preview-focus2.recent.txt",
            "captures/hd2215-tall/claude/preview-focus2.visible.ansi",
            "captures/hd2215-tall/claude/preview-t1.recent.ansi",
            "captures/hd2215-tall/claude/preview-t1.recent.txt",
            "captures/hd2215-tall/claude/preview-t1.visible.ansi",
            "screens/claude/derived-1.4.9/0110-trust-this-folder.txt",
        )
    }
}
