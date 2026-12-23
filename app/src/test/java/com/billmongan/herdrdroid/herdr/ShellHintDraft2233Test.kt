package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33: Claude Code 2.1.356 draws the hint of its empty box ("Press up to edit queued messages") behind the "!" of its
 * shell mode too, and cuts it with "…" in a narrow pane. Neither is a draft. The same words typed by a person are.
 */
class ShellHintDraft2233Test {
    private val e = "\u001B"
    private val widths = listOf(40, 60, 80, 94, 120, 200)
    private val queuedHint = "Press up to edit queued messages"
    private val hints = listOf(
        queuedHint, "$queuedHint, Enter to send them now", "$queuedHint, Enter to send them immediately",
        "Press up to select a queued message to edit, or Enter to send them now",
        "Press up to select a queued message, then Enter to edit it",
        "Try \"how do I log an error?\"", "Try \"fix lint errors\"", "Try \"write a test for src/Main.kt\"",
    )

    private fun fixture(name: String) =
        checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.356-shell-hint/$name.ansi")) { name }.readText()

    /** Claude's box, [width] columns wide, with [text] behind [glyph], under a running command and, if [queued], a queued message. */
    private fun screen(width: Int, glyph: String, text: String, faint: Boolean, styled: Boolean, queued: Boolean, more: String = ""): String {
        val rule = "─".repeat(width)
        val said = if (!styled) "$glyph\u00A0$text" else "$e[0m$e[38;2;168;168;168m$glyph\u00A0$e[0m${if (faint) "$e[2m" else ""}$text$e[0m"
        val row = if (styled) "$e[0m$e[38;2;136;136;136m$rule$e[0m" else rule
        return "! sleep 20\n  ⎿  Running… (4s)\n\n" + (if (queued) "❯ say hi\n  ⎿  Queued · ctrl+enter to send now\n\n" else "") +
            "$row\n$said\n$more$row\n" + if (glyph == "!") "  ! for shell mode" else "  ⏵⏵ auto mode on · esc to interrupt"
    }

    /** As Claude draws a hint wider than its box: cut, "…" last, never wrapped. */
    private fun cut(hint: String, width: Int) = if (hint.length <= width - 2) hint else hint.take(width - 3).trimEnd() + "…"

    private fun assertNoDraft(what: String, s: String, shell: Boolean) {
        assertNull(what, composerDraftOf(s, "claude"))
        assertNull(what, paneDraftOf(s, "claude"))
        assertEquals(what, if (shell) null else "", inputLineOf(s, "claude"))
        assertEquals(what, shell, claudeEmptyBashMode("claude", s))
        assertEquals(what, if (shell) "" else null, shellModeText(s, "claude"))
        if (!shell) assertTrue(what, paneBoxEmpty(s, "claude"))
    }

    @Test fun capturedHintsAreNoDraft() {
        for ((name, shell) in listOf(
            "example-in-shell-mode" to true, "queued" to false, "queued-in-shell-mode" to true, "queued-command" to false,
            "queued-in-shell-mode-46-columns" to true, "queued-26-columns" to false, "queued-in-shell-mode-26-columns" to true,
        )) {
            assertNoDraft("$name styled", fixture(name), shell)
            assertNoDraft("$name plain", stripAnsi(fixture(name)), shell)
        }
    }

    /** The colours tell the hint from the same words typed: only the hint is faint. */
    @Test fun theSameWordsTypedAreADraft() {
        val s = fixture("same-words-typed-in-shell-mode")
        assertEquals("! $queuedHint", composerDraftOf(s, "claude")?.text?.replace('\u00A0', ' '))
        assertEquals(queuedHint, shellModeText(s, "claude"))
        assertFalse(claudeEmptyBashMode("claude", s))
    }

    @Test fun everyHintAtEveryWidthIsNoDraft() {
        for (w in widths) for (h in hints) for (glyph in listOf("❯", "!")) for (styled in listOf(true, false)) for (queued in listOf(true, false))
            assertNoDraft("$w $glyph styled=$styled queued=$queued $h", screen(w, glyph, cut(h, w), true, styled, queued), glyph == "!")
    }

    /** Claude's own next-message suggestion is free text: only its faint colour tells it. */
    @Test fun aFaintSuggestionInShellModeIsNoDraft() {
        assertNoDraft("suggestion", screen(80, "!", "run the tests again", true, true, false), true)
    }

    @Test fun realDraftsStillCount() {
        for (w in widths) for (glyph in listOf("❯", "!")) for (styled in listOf(true, false)) for (t in listOf(
            "ls -la", "$queuedHint please", "echo $queuedHint", "Press up to edit", "Press up to edit queued", "Try \"fix",
        )) {
            if (t.length > w - 2) continue
            val s = screen(w, glyph, t, false, styled, true)
            val what = "$w $glyph styled=$styled $t"
            assertEquals(what, if (glyph == "!") "! $t" else t, composerDraftOf(s, "claude")?.text?.replace('\u00A0', ' '))
            assertNotNull(what, paneDraftOf(s, "claude"))
            assertFalse(what, claudeEmptyBashMode("claude", s))
            if (glyph == "!") assertEquals(what, t, shellModeText(s, "claude"))
        }
    }

    /** In normal type the words of any hint are typing, whole or cut as Claude cuts them. */
    @Test fun hintWordsInNormalTypeAreADraft() {
        for (w in widths) for (h in hints) for (glyph in listOf("❯", "!")) {
            val s = screen(w, glyph, cut(h, w), false, true, false)
            assertNotNull("$w $glyph $h", composerDraftOf(s, "claude"))
        }
    }

    /** A hint is alone in its box: with a row under it, it was typed. */
    @Test fun aSecondRowMakesItADraft() {
        for (w in widths) for (glyph in listOf("❯", "!"))
            assertNotNull("$w $glyph", composerDraftOf(screen(w, glyph, cut(queuedHint, w), false, false, false, more = "  and more\n"), "claude"))
    }

    /** "…" counts as Claude's cut only where the box ends. */
    @Test fun aCutThatDoesNotFillTheBoxIsADraft() {
        for (glyph in listOf("❯", "!"))
            assertNotNull(glyph, composerDraftOf(screen(80, glyph, "Press up to edit queued…", false, false, false), "claude"))
    }

    /** Another agent's shell mode shows its own hint the same way; words that are not its hint are typing. */
    @Test fun otherAgentsShellModeHint() {
        val rule = "─".repeat(60)
        fun box(style: String, t: String) = "$rule\n$e[0m! $e[0m$style$t$e[0m\n$rule\n  footer"
        assertEquals("", shellModeText(box("$e[2m", "Ask Codex to do anything"), "codex"))
        assertEquals("Ask Codex to do anything", shellModeText(box("", "Ask Codex to do anything"), "codex"))
        assertEquals("ls -la", shellModeText(box("$e[2m", "ls -la"), "codex"))
    }

    /** The app's own "! command": the hint behind the "!" it just typed does not stop it. */
    @Test fun aCommandRunsWhileTheHintShows() = runBlocking {
        val sim = BangSim(screen(80, "❯", "", false, true, false).replace("  ⎿  Running… (4s)\n", "").replace(" · esc to interrupt", ""))
        sim.bang = screen(80, "!", queuedHint, true, true, false)
        val writes = mutableListOf<String>()
        val seam = object : Herdr.Commands {
            override val connection: Any = Any()
            override suspend fun bulk(command: String) = ExecResult(0, "", "")
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
                command.contains("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":{"pane_id":"p1","workspace_id":"w1","tab_id":"t1","agent":"claude","agent_status":"idle","cwd":"/work","terminal_id":"term-1","agent_session":{"kind":"id","agent":"claude","value":"s1"},"scroll":{"offset_from_bottom":0}}}}""", "")
                command.contains("'pane' 'read' 'p1'") -> ExecResult(0, sim.screen, "")
                else -> { writes += command; sim.write(command); ExecResult(0, "", "") }
            }
        }
        val herdr = Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, seam).also { it.bangReadPauseMs = 0 }
        val pane = Pane("p1", "t1", "w1", "claude", Status.IDLE, "", "/work", scrollOffset = 0, terminalId = "term-1", sessionId = "s1")
        assertEquals(Herdr.BangSend.SENT, herdr.submitBangCommand(pane, "! ls", seam.connection, allowed = { true }))
        assertEquals(2, writes.size)
    }
}
