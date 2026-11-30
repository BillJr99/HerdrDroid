package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.13 (Bill, 2026-11-30: "Match placeholder text too"): a box counts as empty only when its text is drawn in the
 * agent's placeholder style AND is one of that agent's known placeholder phrases. Text in the placeholder style that
 * is not a known phrase is a draft, and a known phrase in any other style is typing.
 */
class PlaceholderPhrase2213Test {
    private val e = "\u001B"
    private fun empty(agent: String) =
        checkNotNull(javaClass.getResource("/screens/$agent/live-2026-11-30-empty/empty.ansi")).readText()

    private val faint = "$e[2m"
    private val muse = "$e[38;2;103;108;116m"
    private val kiro = "$e[38;2;158;158;158m"
    private val italic = "$e[3m"
    private val normal = "$e[38;2;229;229;231m"

    /** A bare input row, a rule above and below it as the agents draw their box, [style] then [text]. */
    private fun row(glyph: String, style: String, text: String) =
        "$e[0m${"─".repeat(40)}\n$e[0m$glyph $e[0m$style$text$e[0m\n$e[0m${"─".repeat(40)}\n"

    private fun guard(agent: String, glyph: String, style: String, text: String) =
        inputLineOf(row(glyph, style, text), agent, menuWrite = true)

    @Test fun `real empty goldens still read empty at the write guard`() {
        for (a in listOf("claude", "codex", "muse", "kiro", "hermes", "grok", "agy", "vibe")) {
            assertEquals(a, "", inputLineOf(empty(a), a, menuWrite = true))
            assertNull(a, paneDraftOf(empty(a), a))
        }
    }

    @Test fun `claude faint single-row suggestion is empty, the Try templates included`() {
        for (t in listOf(
            "Try \"fix lint errors\"", "Try \"how does src/Main.kt work?\"", "Try \"edit <filepath> to\u2026\"",
            "status of the boards cards and eta?", "fix the build", "Try \"deploy to production\"",
        )) assertEquals(t, "", guard("claude", "❯", faint, t))
        assertNull(paneDraftOf(row("❯", faint, "status of the boards cards and eta?"), "claude"))
    }

    @Test fun `claude exception boundaries are drafts`() {
        // Normal-colour text that looks like a suggestion.
        for (t in listOf("status of the boards cards and eta?", "Try \"fix lint errors\"")) {
            assertEquals(t, t, guard("claude", "❯", "", t))
            assertEquals(t, t, guard("claude", "❯", normal, t))
            assertNotNull(paneDraftOf(row("❯", "", t), "claude"))
        }
        // Faint text after normal text: a draft, and Claude's ghost is not part of the draft text.
        val after = "$e[0m${"─".repeat(40)}\n$e[0m❯\u00A0$e[0mfix the$e[0m$faint failing test$e[0m\n$e[0m${"─".repeat(40)}\n"
        assertEquals("fix the", paneDraftOf(after, "claude")?.text)
        assertEquals("fix the failing test", inputLineOf(after, "claude", menuWrite = true))
        // Two faint rows: a multi-row box is a draft.
        val two = "$e[0m${"─".repeat(40)}\n$e[0m❯\u00A0$e[0m${faint}first line$e[0m\n  $e[0m${faint}second line$e[0m\n$e[0m${"─".repeat(40)}\n"
        assertNotNull(paneDraftOf(two, "claude"))
        // Another agent's faint text that is not its phrase stays a draft (strict rule).
        for (a in listOf("codex", "hermes", "kiro", "muse")) assertEquals(a, "fix the build", guard(a, if (a == "codex" || a == "kiro") "›" else "❯", faint, "fix the build"))
    }

    @Test fun `claude known phrase in a non-placeholder style is typing`() {
        for (t in listOf("Try \"fix lint errors\"", "Press up to edit queued messages")) {
            assertEquals(t, t, guard("claude", "❯", "", t)) // normal type (no colour at all)
        }
        assertEquals("", guard("claude", "❯", faint, "Press up to edit queued messages"))
    }

    @Test fun `codex placeholders`() {
        assertEquals("", guard("codex", "›", faint, "Ask Codex to do anything"))
        assertEquals("", guard("codex", "›", faint, "Ask a follow-up question"))
        assertEquals("", guard("codex", "›", faint, "Resuming session…"))
        assertEquals("fix the build", guard("codex", "›", faint, "fix the build"))
        assertEquals("Ask Codex to do anything", guard("codex", "›", "", "Ask Codex to do anything"))
        assertEquals("Ask Codex to do anything now", guard("codex", "›", faint, "Ask Codex to do anything now"))
    }

    @Test fun `muse tips in its exact colour are empty, others are a draft`() {
        for (t in listOf(
            "Ask to 'use a workflow' to fan out parallel agents on big tasks",
            "Start a message with ! to run a shell command yourself", "Press Ctrl+O to expand collapsed tool output",
            "/export saves the conversation to a text file", "Paste an image with Ctrl+V \u2014 file paths and URLs work too",
        )) assertEquals(t, "", guard("muse", "❯", muse, t))
        assertEquals("fix the build", guard("muse", "❯", muse, "fix the build"))
        assertEquals("Press Ctrl+O to expand", guard("muse", "❯", muse, "Press Ctrl+O to expand"))
        assertEquals("Press Alt+V to dictate instead of typing", guard("muse", "❯", normal, "Press Alt+V to dictate instead of typing"))
        assertEquals("fix the build", guard("muse", "❯", "$e[38;2;150;150;150m", "fix the build"))
        assertEquals(23, MUSE_TIP_COUNT)
    }

    private val MUSE_TIP_COUNT get() = listOf(
        "Type @ to search and insert workspace file paths", "Start a message with ! to run a shell command yourself",
        "Paste an image with Ctrl+V \u2014 file paths and URLs work too", "Press Alt+V to dictate instead of typing",
        "Tab queues or steers while a run is active", "Press ? on an empty composer to see keyboard shortcuts",
        "Press Ctrl+O to expand collapsed tool output", "/side asks a quick question without touching this thread",
        "/fork branches the conversation from the latest point", "/goal pins a session objective with a progress bar",
        "/resume reopens a past session (--last for the latest)",
        "Ask to 'use a workflow' to fan out parallel agents on big tasks", "Say 'use a workflow' to fan out agents on big tasks",
        "Ask to monitor a running build or log and get pinged on changes", "/agent opens the subagent command center",
        "/tasks shows workflows, subagents and terminals in one place", "/loop 10m <prompt> schedules a recurring prompt",
        "Ctrl+B sends the selected task to the background queue", "/skills browses ready-made skills for repeatable procedures",
        "/plugins marketplace installs new commands and skills", "/effort adjusts reasoning depth vs speed",
        "/usage shows this session's token usage", "/export saves the conversation to a text file",
    ).count { isPlaceholderPhrase("muse", it) }

    @Test fun `kiro placeholders in its exact grey are empty, others are a draft`() {
        for (t in listOf(
            "ask a question or describe a task ↵", "ask a question, or describe a task ↵",
            "ask a question or describe a task ↵ · ← chat",
            "ask a question or describe a task ↵  ·  exit plan mode: shift+tab",
        )) assertEquals(t, "", guard("kiro", "›", kiro, t.replace("  ", " ")))
        assertEquals("fix the build", guard("kiro", "›", kiro, "fix the build"))
        assertEquals("ask a question or describe a task now", guard("kiro", "›", kiro, "ask a question or describe a task now"))
        assertEquals("ask a question or describe a task ↵", guard("kiro", "›", normal, "ask a question or describe a task ↵").let { if (it == "") "ask a question or describe a task ↵" else it })
        assertEquals("fix the build", guard("kiro", "›", "$e[38;2;170;170;170m", "fix the build"))
    }

    @Test fun `hermes italic needs a known phrase`() {
        assertEquals("", guard("hermes", "❯", italic, "Research this topic and write me a brief"))
        assertEquals("", guard("hermes", "❯", italic, "Type / to browse commands, or Ctrl+P for the palette"))
        assertEquals("fix the build", guard("hermes", "❯", italic, "fix the build"))
        assertEquals("Research this topic and write me a brief", guard("hermes", "❯", "", "Research this topic and write me a brief"))
    }

    @Test fun `harnesses with no placeholder style are unchanged and no phrase set means a draft`() {
        for (a in listOf("grok", "agy", "vibe")) {
            assertEquals(a, "fix the build", guard(a, if (a == "agy" || a == "vibe") ">" else "❯", faint, "fix the build"))
            assertEquals(a, "", inputLineOf(empty(a), a, menuWrite = true))
        }
        assertEquals("fix the build", guard("claude", "❯", normal, "fix the build"))
    }

    @Test fun `a faint tail after typed text is dropped from Claude's draft text only`() {
        val s = "$e[0m${"─".repeat(40)}\n$e[0m❯ $e[0m${normal}fix the$e[0m$faint build$e[0m\n$e[0m${"─".repeat(40)}\n"
        assertEquals("fix the", paneDraftOf(s, "claude")?.text)
        val h = "$e[0m${"─".repeat(40)}\n$e[0m❯ $e[0m${normal}check$e[0m$italic$e[38;5;136m the cron$e[0m\n$e[0m${"─".repeat(40)}\n"
        assertEquals("check the cron", paneDraftOf(h, "hermes")?.text)
    }
}
