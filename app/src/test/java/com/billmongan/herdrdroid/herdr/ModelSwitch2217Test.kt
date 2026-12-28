package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.herdr.ModelSwitch.Kind
import com.billmongan.herdrdroid.herdr.ModelSwitch.ReadBack
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (the user, 2026-12-08: "model picker isn't in the three dot menu ... for all agents"): the per-agent model
 * change table, OpenCode's list read off a real capture, and the read-back that never reports a false "changed".
 */
class ModelSwitch2217Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private val picker = res("/screens/opencode/live-2026-12-04-2215/opencode-model-picker.visible.ansi")
    private val idle = res("/screens/opencode/live-2026-12-04-2215/opencode-idle.ansi")

    // One test per agent: its command and how it is answered.
    private fun check(agent: String, command: String, kind: Kind, freeText: Boolean) {
        val s = checkNotNull(ModelSwitch.support(agent)) { agent }
        assertEquals(agent, command, s.command)
        assertEquals(agent, kind, s.kind)
        assertEquals(agent, freeText, s.freeText)
        assertTrue(agent, s.confirmed.isNotBlank())
        // The slash list the composer offers has that very command.
        assertTrue(agent, com.billmongan.herdrdroid.ui.SlashCommands.forAgent(agent).any { it.name == command })
    }
    @Test fun claude() = check("claude", "/model", Kind.ARG, true)
    @Test fun codex() = check("codex", "/model", Kind.PICKER, false)
    @Test fun pi() = check("pi", "/model", Kind.PICKER, false)
    @Test fun omp() = check("omp", "/model", Kind.TERMINAL, false)
    @Test fun opencode() = check("opencode", "/models", Kind.GUIDED, true)
    @Test fun opencodeUnderAnyPaneName() { check("opencode-work", "/models", Kind.GUIDED, true) }
    @Test fun hermes() = check("hermes", "/model", Kind.ARG, true)
    @Test fun grok() = check("grok", "/model", Kind.ARG, true)
    @Test fun copilot() = check("copilot", "/model", Kind.ARG, true)
    @Test fun agyAndItsOtherNames() { check("agy", "/model", Kind.PICKER, false); check("antigravity", "/model", Kind.PICKER, false); assertEquals(ModelSwitch.support("agy"), ModelSwitch.support("gemini")) }
    @Test fun kiro() = check("kiro", "/model", Kind.PICKER, false)
    @Test fun vibe() = check("vibe", "/model", Kind.PICKER, false)
    @Test fun muse() = check("muse", "/model", Kind.PICKER, false)

    @Test fun anUnknownAgentHasNoSupportAndAReason() {
        for (a in listOf(null, "", "mystery", "opencodex")) assertNull("$a", ModelSwitch.support(a))
        assertEquals("Change model: not available for mystery", ModelSwitch.unavailableReason("mystery"))
    }

    @Test fun everyAgentTheAppHasASlashListForIsInTheTable() {
        for (a in listOf("claude", "codex", "pi", "omp", "opencode", "hermes", "grok", "copilot", "agy", "kiro", "vibe", "muse"))
            assertNotNull(a, ModelSwitch.support(a))
    }

    @Test fun aTypedNameBecomesTheCommandOnlyWhereTheAgentTakesOne() {
        assertEquals("/model opus", ModelSwitch.freeTextCommand("claude", " opus "))
        assertEquals("/model gpt-6.2-sol", ModelSwitch.freeTextCommand("hermes", "gpt-6.2-sol"))
        assertNull(ModelSwitch.freeTextCommand("codex", "gpt-6.2-sol"))
        assertNull(ModelSwitch.freeTextCommand("opencode", "big pickle"))
        for (bad in listOf("", "  ", "a; rm -rf /", "x\ny", "\$(id)", "a".repeat(101)))
            assertNull(bad, ModelSwitch.freeTextCommand("claude", bad))
        assertEquals("big pickle", ModelSwitch.guidedQuery(" big pickle "))
        assertNull(ModelSwitch.guidedQuery("x\ny"))
        assertEquals("[llmproxy] Deep - Free", ModelSwitch.guidedQuery("[llmproxy] Deep - Free"))
    }

    @Test fun openCodesListIsReadFromTheRealCapture() {
        assertTrue(ModelSwitch.openCodeListOpen(picker))
        assertFalse(ModelSwitch.openCodeListOpen(idle))
        assertNull(ModelSwitch.openCodeRows(idle))
        val rows = checkNotNull(ModelSwitch.openCodeRows(picker))
        assertEquals("Big Pickle OpenCode", rows.first())
        assertTrue(rows.toString(), "[llmproxy] Flagship llmproxy (local)" in rows)
        assertTrue("DeepSeek V4.1 Flash Free OpenCode" in rows)
        assertTrue("[llmproxy] Deep - Free" in rows)
        // Group headings and the composer behind the list are not models.
        assertFalse(rows.toString(), "Recent" in rows)
        assertFalse(rows.toString(), "llmproxy (local)" in rows)
        assertTrue(rows.toString(), rows.none { it.contains("Ask a") || it.contains("▀") || it.contains("Build") })
        assertEquals("", ModelSwitch.openCodeQuery(picker))
    }

    @Test fun theFirstRowCheckGuardsEnter() {
        val filtered = picker.lines().filterIndexed { i, _ -> i < 15 }.joinToString("\n") + "\n" +
            " ".repeat(41) + "Big Pickle OpenCode\n" + stripAnsi(picker).lines().first { it.contains("ctrl+a") }
        // A listing whose first row is the model: Enter may follow. Any other first row: never.
        assertTrue(ModelSwitch.firstRowIs(picker, "Big Pickle OpenCode"))
        assertFalse(ModelSwitch.firstRowIs(picker, "DeepSeek V4.1 Flash Free OpenCode"))
        assertFalse(ModelSwitch.firstRowIs(idle, "Big Pickle OpenCode"))
        assertNotNull(filtered)
    }

    @Test fun theFooterReadsBackTheChange() {
        assertEquals("Big Pickle OpenCode", footerModel("opencode", stripAnsi(idle)))
        assertEquals(ReadBack.CONFIRMED, ModelSwitch.readBack("big pickle", "Other Model", "Big Pickle OpenCode"))
        assertEquals(ReadBack.UNCHANGED, ModelSwitch.readBack("big pickle", "Other Model", "Other Model"))
        assertEquals(ReadBack.UNKNOWN, ModelSwitch.readBack("opus", "Opus 5.5", null))
        assertEquals(ReadBack.CONFIRMED, ModelSwitch.readBack("opus", null, "Opus 5.5"))
        assertTrue(ModelSwitch.readBackNote("OpenCode", "x", ReadBack.UNCHANGED, "Y").startsWith("Not changed"))
        assertFalse(ModelSwitch.readBackNote("OpenCode", "x", ReadBack.UNKNOWN, null).contains("is now on"))
    }

    // Review M1: the model the pane already showed is never CONFIRMED, even when its name sits inside the requested one.
    @Test fun theOldModelStillShownIsNeverConfirmed() {
        assertEquals(ReadBack.UNCHANGED, ModelSwitch.readBack("claude-opus-4-5", "claude-opus-4", "claude-opus-4"))
        assertEquals(ReadBack.CONFIRMED, ModelSwitch.readBack("claude-opus-4-5", "claude-opus-4", "claude opus 4.5"))
    }

    @Test fun openCodeHomeWithVersionFooterReadsAsEmptyInputLine() {
        assertEquals("", inputLineOf(idle, "opencode"))
        assertNotEquals("", inputLineOf(stripAnsi(idle), "opencode"))
        assertNull(inputLineOf(picker, "opencode"))
    }
}
