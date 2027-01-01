package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.13 (the user, 2026-11-30: "Match placeholder text too"): a box counts as empty only when its text is drawn in the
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
            "ask a question or describe a task ↵ · ← for sessions",
            "ask a question or describe a task · /tangent to go back · /tangent ls to view", "/ for commands, ← for sessions, ? for keys",
            "ask a question or describe a task ↵  ·  exit plan mode: shift+tab",
        )) assertEquals(t, "", guard("kiro", "›", kiro, t.replace("  ", " ")))
        assertEquals("fix the build", guard("kiro", "›", kiro, "fix the build"))
        assertEquals("ask a question or describe a task now", guard("kiro", "›", kiro, "ask a question or describe a task now"))
        // The unmodified guard result (FIXOS6): an exact Kiro phrase in normal explicit colour is typing, never empty.
        assertEquals("ask a question or describe a task ↵", guard("kiro", "›", normal, "ask a question or describe a task ↵"))
        assertEquals("fix the build", guard("kiro", "›", "$e[38;2;170;170;170m", "fix the build"))
    }

    @Test fun `hermes italic needs a known phrase`() {
        assertEquals("", guard("hermes", "❯", italic, "Research this topic and write me a brief"))
        assertEquals("", guard("hermes", "❯", italic, "Type / to browse commands, or Ctrl+P for the palette"))
        assertEquals("fix the build", guard("hermes", "❯", italic, "fix the build"))
        assertEquals("Research this topic and write me a brief", guard("hermes", "❯", "", "Research this topic and write me a brief"))
    }

    @Test fun `harnesses with no placeholder style are unchanged and no phrase set means a draft`() {
        for (a in listOf("agy", "vibe")) {
            assertEquals(a, "fix the build", guard(a, ">", faint, "fix the build"))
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

    // ---- FIXOS6 (codex REREVIEW2213OS 9e9aa028) ----

    @Test fun `kiro placeholder patterns accept only the exact known forms, not any suffix`() {
        for (t in listOf(
            "ask a question or describe a task \u21B5 \u00B7 fix the failing build now",
            "ask a question or describe a task \u21B5 \u00B7 write the release notes",
            "ask a question, or describe a task \u21B5 \u00B7 deploy to production",
            "ask a question or describe a task \u21B5 \u00B7 \u2190 chat",
            "ask a question or describe a task \u00B7 /tangent to go back and then fix it",
            "ask a question or describe a task \u21B5 \u00B7 exit plan mode: shift+tab now",
            "ask a question or describe a task",
            "ask a question or describe a task now",
        )) {
            assertEquals(t, false, isPlaceholderPhrase("kiro", t))
            val shown = t.replace("  ", " ")
            assertEquals(t, shown, guard("kiro", "\u203A", kiro, shown))
            assertNotNull(t, paneDraftOf(row("\u203A", kiro, shown), "kiro"))
        }
        // The exact forms still match, in each of Kiro's three glyph sets.
        for (t in listOf(
            "ask a question or describe a task enter", "ask a question or describe a task enter . <- for sessions",
            "ask a question or describe a task Enter | left for sessions", "ask a question, or describe a task Enter",
            "ask a question or describe a task enter . exit plan mode: shift+tab",
        )) assertEquals(t, true, isPlaceholderPhrase("kiro", t))
    }

    // ---- hd-kiro-draft-copy-0101: Kiro's working line is its own text, not a draft ----

    private fun kiroWorking(dot: String, time: String, tail: String = " $dot Type to steer $dot Ctrl+S to queue") =
        "Kiro is working $dot $time$tail"

    @Test fun `kiro working line is a placeholder in each glyph set and time form`() {
        for ((enter, dot, left) in listOf(Triple("\u21B5", "\u00B7", "\u2190"), Triple("enter", ".", "<-"), Triple("Enter", "|", "left"))) {
            for (time in listOf("42s", "3m 42s", "1h 2m 3s")) {
                val line = kiroWorking(dot, time)
                assertEquals(line, true, isPlaceholderPhrase("kiro", line))
                assertEquals(line, "", guard("kiro", "›", kiro, line))
                assertNull(line, paneDraftOf(row("›", kiro, line), "kiro"))
            }
        }
    }

    @Test fun `the two live kiro working rows read as no draft`() {
        for (line in listOf(
            "Kiro is working \u00B7 3m 42s \u00B7 Type to steer \u00B7 Ctrl+S to queue",
            "Kiro is working \u00B7 19m 9s \u00B7 Type to steer \u00B7 Ctrl+S to queue",
        )) {
            assertEquals(line, "", guard("kiro", "›", kiro, line))
            assertNull(line, paneDraftOf(row("›", kiro, line), "kiro"))
            assertEquals(line, "", inputLineOf(row("›", kiro, line), "kiro", menuWrite = true))
        }
    }

    @Test fun `a kiro working line cut by a narrow pane is still no draft`() {
        for (line in listOf(
            "Kiro is working \u00B7 3m 42s\u2026",
            "Kiro is working \u00B7 3m 42s \u00B7 Type to steer\u2026",
            "Kiro is working \u00B7 3m 42s \u00B7 Type to steer \u00B7 Ctrl+S to que\u2026",
            "Kiro is working . 19m 9s . Type to steer . Ctrl+S to queue...",
        )) {
            assertEquals(line, "", guard("kiro", "›", kiro, line))
            assertNull(line, paneDraftOf(row("›", kiro, line), "kiro"))
        }
    }

    @Test fun `typed text after the kiro working hint stays a draft`() {
        for (line in listOf(
            "Kiro is working on it",
            "Kiro is working \u00B7 3m 42s \u00B7 Type to steer \u00B7 Ctrl+S to queue now",
            "Kiro is working \u00B7 3m 42s fix the build",
        )) {
            assertEquals(line, false, isPlaceholderPhrase("kiro", line))
            assertEquals(line, line, guard("kiro", "›", kiro, line))
            assertNotNull(line, paneDraftOf(row("›", kiro, line), "kiro"))
        }
    }

    @Test fun `a plain read of the kiro working line does not hold a send`() {
        val line = "Kiro is working \u00B7 3m 42s \u00B7 Type to steer \u00B7 Ctrl+S to queue"
        // No escape sequences at all: a read without styles reaches the known-hint test.
        val plain = "${"─".repeat(40)}\n›  $line\n${"─".repeat(40)}\n"
        assertEquals("", inputLineOf(plain, "kiro", menuWrite = true))
        assertNull(paneDraftOf(plain, "kiro"))
        assertTrue(isComposerHint("kiro", line))
    }

    @Test fun `opencode and claude example patterns are bounded to their native fields`() {
        assertEquals(true, isPlaceholderPhrase("claude", "Try \"refactor src/main/App.kt\""))
        assertEquals(true, isPlaceholderPhrase("claude", "Try \"edit <filepath> to\u2026\""))
        assertEquals(false, isPlaceholderPhrase("claude", "Try \"refactor the whole module and ship it\""))
        assertEquals(false, isPlaceholderPhrase("claude", "Try \"write a test for a b\""))
    }

    @Test fun `a multi-row claude box is never empty even when its continuation equals a placeholder phrase`() {
        val rule = "$e[0m${"─".repeat(40)}\n"
        // Codex's example: a wholly faint first row and a wholly faint continuation that is a Claude placeholder phrase.
        for ((first, second) in listOf(
            "first line" to "Try \"fix lint errors\"", "Try \"fix lint errors\"" to "Try \"fix typecheck errors\"",
            "status of the boards cards and eta?" to "Press up to edit queued messages",
        )) {
            val two = "$rule$e[0m❯\u00A0$e[0m${faint}$first$e[0m\n  $e[0m${faint}$second$e[0m\n$rule"
            assertNotNull(first, paneDraftOf(two, "claude"))
            assertEquals(first, "$first\n$second", paneDraftOf(two, "claude")?.text)
            assertEquals(first, true, inputLineOf(two, "claude", menuWrite = true)?.isNotEmpty())
            assertEquals(first, false, paneBoxEmpty(two, "claude"))
        }
        // The one-row exception is unchanged.
        assertEquals("", inputLineOf("$rule$e[0m❯\u00A0$e[0m${faint}fix the build$e[0m\n$rule", "claude", menuWrite = true))
    }

    @Test fun `a continuation that is a path or an at mention is a real second row not a menu row`() {
        val rule = "$e[0m${"─".repeat(40)}\n"
        // codex REREVIEW2213OS 7207a953 BLOCK 1: the only continuation is a wholly faint path or @ mention.
        for (second in listOf("@README.md", "/tmp/project")) {
            val two = "$rule$e[0m❯\u00A0$e[0m${faint}first line$e[0m\n  $e[0m${faint}$second$e[0m\n$rule"
            assertNotNull(second, paneDraftOf(two, "claude"))
            assertEquals(second, "first line\n$second", paneDraftOf(two, "claude")?.text)
            assertEquals(second, false, paneBoxEmpty(two, "claude"))
            assertEquals(second, true, inputLineOf(two, "claude", menuWrite = true)?.isNotEmpty())
        }
        // A genuine popup (description column, or two menu rows) is still not draft text.
        val popup = "$rule❯ fix\n  /clear  Clear the conversation\n$rule"
        assertEquals("fix", paneDraftOf(popup, "claude")?.text)
    }

    @Test fun `a faint first row with menu-shaped continuations is a multiline draft never an empty box`() {
        val rule = "$e[0m${"─".repeat(40)}\n"
        // codex REREVIEW2213OS e0a49a62 BLOCK 1: two consecutive paths or mentions, and a mention followed by two spaces and prose.
        for (rows in listOf(
            listOf("@README.md", "/tmp/project"),
            listOf("/tmp/project", "/tmp/other"),
            listOf("@README.md  notes from today"),
            listOf("/tmp/project  notes from today"),
        )) {
            val box = "$rule$e[0m❯\u00A0$e[0m${faint}first line$e[0m\n" +
                rows.joinToString("") { "  $e[0m${faint}$it$e[0m\n" } + rule
            assertNotNull(rows.toString(), paneDraftOf(box, "claude"))
            assertEquals(rows.toString(), false, paneBoxEmpty(box, "claude"))
            assertEquals(rows.toString(), true, inputLineOf(box, "claude", menuWrite = true)?.isNotEmpty())
        }
        // One row and nothing else is still the empty suggestion.
        assertEquals("", inputLineOf("$rule$e[0m❯\u00A0$e[0m${faint}fix the build$e[0m\n$rule", "claude", menuWrite = true))
    }

    @Test fun `ordinary foreground colour is no placeholder evidence for a known phrase`() {
        for (agent in listOf("kiro", "hermes", "codex")) {
            val phrase = when (agent) { "kiro" -> "ask a question or describe a task \u21B5"; "hermes" -> "Research this topic and write me a brief"; else -> "Ask Codex to do anything" }
            val glyph = if (agent == "hermes") "❯" else "\u203A"
            for (style in listOf(normal, "$e[38;5;250m", "$e[31m")) {
                assertEquals("$agent $style", phrase, guard(agent, glyph, style, phrase))
                assertNotNull("$agent $style", paneDraftOf(row(glyph, style, phrase), agent))
            }
        }
        // The harness's own styles still work.
        assertEquals("", guard("kiro", "\u203A", kiro, "ask a question or describe a task \u21B5"))
        assertEquals("", guard("hermes", "❯", italic, "Research this topic and write me a brief"))
        // Hermes's own gold (palette 136), also without italic, is its placeholder style; another agent's box in it is typing.
        assertEquals("", guard("hermes", "❯", "$e[38;5;136m", "Research this topic and write me a brief"))
        assertEquals("Ask Codex to do anything", guard("codex", "\u203A", "$e[38;5;136m", "Ask Codex to do anything"))
    }
}
