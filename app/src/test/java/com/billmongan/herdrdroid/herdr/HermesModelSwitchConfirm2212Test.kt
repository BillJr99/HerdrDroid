package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (the user, 2026-11-28): after a /model switch Hermes asked "Switch anyway" or "Cancel" (its
 * large-context guard), and the app showed it in neither the chat nor the terminal view, so the words
 * typed to answer it went in as chat messages. The screen below is derived from Hermes's classic CLI
 * program text: hermes_cli/cli_model_switch_mixin.py _ask_switch_anyway, model_selection_guards.py
 * _context_cache_guard (title and message), cli_tui_mixin.py _get_slash_confirm_display_fragments (the
 * panel, its 8-row detail budget and truncation mark), the modern layout's hint row and the "⚠ ❯" input
 * row, and locales/en.yaml (choice labels, footer, cli.tui.hint_slash_confirm and
 * cli.tui.placeholder_choice, which Hermes writes into the input row). Hermes's own label separator is
 * an em dash, written here as its escape. Demo content only.
 */
class HermesModelSwitchConfirm2212Test {
    private val dash = "\u2014"
    private val inner = 72

    private fun row(text: String) = "│ " + text.padEnd(inner) + " │"

    private fun screen(input: String = "⚠ ❯ type 1/2/3, or use ↑/↓ then Enter", hint: String = "  type 1/2/3, or ↑/↓ to select, Enter to confirm  (117s)"): String {
        val detail = listOf(
            "!!! LARGE CONTEXT MODEL SWITCH !!!",
            "",
            "This session holds ~253,230 tokens of context.",
            "Switching to demo-model-2 makes the next reply re-read all of it uncached",
            "(providers key prompt caches per model) $dash a one-time full-price input",
            "cost.",
            "",
            "… (detail truncated)",
        )
        val box = buildList {
            add("╭" + "─".repeat(inner + 2) + "╮")
            add(row("!!! Large Context Switch Warning !!!"))
            add(row(""))
            detail.forEach { add(row(it)) }
            add(row(""))
            add(row("❯ [1] Switch anyway $dash Use this model for the current Hermes session."))
            add(row("  [2] Cancel $dash Keep the current model."))
            add(row(""))
            add(row("Type 1/2/3 or use ↑/↓ then Enter. ESC/Ctrl+C cancels."))
            add("╰" + "─".repeat(inner + 2) + "╯")
        }
        return (listOf(
            "────────────────────────────────────────",
            "❯ /model demo-model-2",
            "────────────────────────────────────────",
            "",
        ) + box + listOf("", "", "", hint,
            "── Demo session " + "─".repeat(100),
            input,
            "─".repeat(133),
            " ☤ demo-model-1 · ~253K/500K · [█████░░░░░] ~51% · ◷ 4.3s · ~/demo",
        )).joinToString("\n")
    }

    @Test fun theSwitchAnywayConfirmIsAQuestionCard() {
        val p = assertNotNullCard(screen())
        assertEquals(2, p.choices.size)
        assertTrue(p.choices[0].label, p.choices[0].label.startsWith("Switch anyway"))
        assertTrue(p.choices[1].label, p.choices[1].label.startsWith("Cancel"))
        assertEquals("1", p.selected)
        assertTrue(!p.terminalReview)
    }

    @Test fun itIsAnsweredBySelectingTheOptionNeverByTypingItsWords() {
        val p = assertNotNullCard(screen())
        for (c in p.choices) {
            val keys = checkNotNull(menuKeys(p, c)) { c.label }
            assertTrue("${c.label}: $keys", keys.all { it in setOf("up", "down", "enter") })
        }
        assertEquals(listOf("enter"), menuKeys(p, p.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices[1]))
    }

    @Test fun thePaneWaitsAndTheHintInItsInputRowIsNoDraft() {
        val s = screen()
        assertTrue(hermesScreenWaiting(s))
        val pane = Pane(id = "w1:p1", tabId = "w1:t1", workspaceId = "w1", agent = "hermes", status = Status.IDLE, title = "", cwd = "/home/demo", tabLabel = "hermes")
        assertEquals(Status.NEEDS_YOU, markHermesScreen(pane, s).status)
        assertNull(composerDraftOf(s, "hermes"))
    }

    @Test fun theOlderEmptyInputRowStillReads() {
        assertNotNull(detectPrompt(screen(input = "⚠ ❯"), blocked = false, agent = "hermes"))
    }

    private fun assertNotNullCard(s: String): Prompt = checkNotNull(detectPrompt(s, blocked = false, agent = "hermes")) { "no card" }
}
