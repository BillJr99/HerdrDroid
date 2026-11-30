package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.13 (Bill, 2026-11-30: omp's pre-filled "what are the 3 gaps and which can we fix without the radio?" is
 * its own suggestion, "a template response not real"; "make sure herdrdroid parses that correctly too", "for
 * all panes"): the muted suggestion or placeholder in an agent's input box is not a draft, and text typed in
 * the normal colour is, for all 13 harnesses. Captures are read-only styled reads of the real panes
 * (live-2026-11-30-empty) and of a throwaway omp in a probe tab (live-2026-11-30-suggestion).
 *
 * Muted styles seen: omp 38;2;141;148;163 (typed text 229,229,231; italic only on its recap rows),
 * codex SGR 2+3, hermes SGR 3 + 38;5;136, muse 38;2;103;108;116, kiro 38;2;158;158;158; claude SGR 2;
 * agy, copilot, grok, opencode, the second opencode, pi and vibe draw nothing in an empty box.
 */
class MutedSuggestion2213Test {
    private val e = "\u001B"
    private fun res(path: String) = checkNotNull(javaClass.getResource("/screens/$path")).readText()
    private fun empty(agent: String) = res("$agent/live-2026-11-30-empty/empty.ansi")
    /** The second OpenCode pane's herdr agent name carries a suffix; its folder here is opencode-second. */
    private fun omp(name: String) = res("omp/live-2026-11-30-suggestion/$name.ansi")

    private val harnesses = listOf(
        "claude", "codex", "agy", "grok", "hermes", "copilot", "pi", "omp", "kiro", "vibe", "muse", "opencode",
        "opencode-second",
    )

    @Test fun `all 13 harnesses are covered`() = assertEquals(13, harnesses.size)

    @Test fun `no harness reads its empty box as a draft`() {
        for (name in harnesses) {
            val s = empty(name)
            val agent = name.removeSuffix("-second") // herdr names both OpenCode panes "opencode"
            assertNull("$agent draft", paneDraftOf(s, agent))
            val line = inputLineOf(s, agent, menuWrite = AgentComposers.clearKey(agent) != null)
            assertTrue("$agent reads as typing: $line", line == null || line == "")
        }
    }

    @Test fun `omp suggestion after the gutter is empty input`() {
        val s = omp("suggestion")
        assertTrue(s.contains("$e[38;2;141;148;163mwhat are the 3 gaps"))
        assertEquals("", AgentComposers.omp(s))
        assertNull(paneDraftOf(s, "omp"))
        assertTrue(paneBoxEmpty(s, "omp"))
    }

    @Test fun `omp empty box and both hint spellings are empty`() {
        for (n in listOf("empty", "hint-shifttab")) {
            assertEquals(n, "", AgentComposers.omp(omp(n)))
            assertNull(n, paneDraftOf(omp(n), "omp"))
        }
    }

    @Test fun `omp typed text is a draft, with or without a ghost completion`() {
        assertEquals("hello world", AgentComposers.omp(omp("typed")))
        assertEquals("hello world", paneDraftOf(omp("typed"), "omp")?.text)
        // The grey "s" after "draft test" is omp's ghost completion; the first typed row sat under a bare gutter.
        assertEquals("draft test", AgentComposers.omp(omp("typed-nextrow")))
    }

    @Test fun `omp text in the suggestion row but in the normal colour is typing`() {
        val typed = omp("suggestion").replace("38;2;141;148;163mwhat", "38;2;229;229;231mwhat")
        assertEquals("what are the 3 gaps and which can we fix without the radio?", AgentComposers.omp(typed))
        assertNotNull(paneDraftOf(typed, "omp"))
    }

    @Test fun `an unrelated colour is not taken for the suggestion`() {
        val other = omp("suggestion").replace("38;2;141;148;163mwhat", "38;2;255;148;0mwhat")
        assertNotNull(paneDraftOf(other, "omp"))
    }

    /** The capture with [typed] in the normal colour in place of the placeholder [ph]. */
    private fun typedIn(agent: String, ph: String, typed: String): String =
        empty(agent).lines().joinToString("\n") { row ->
            val at = row.indexOf(ph)
            if (at < 0) row else {
                val cut = row.lastIndexOf("$e[0m", at).let { if (it < 0) 0 else it }
                row.substring(0, cut) + "$e[0m$e[38;2;229;229;231m" + typed + "$e[0m" + row.substring(at + ph.length)
            }
        }

    @Test fun `typed text in place of each muted placeholder is a draft`() {
        val placeholders = mapOf(
            "codex" to "Ask Codex to do anything",
            "hermes" to "Research this topic and write me a brief",
            "muse" to "Ask to 'use a workflow' to fan out parallel agents on big tasks",
        )
        for ((agent, ph) in placeholders) {
            assertTrue("$agent placeholder present", empty(agent).contains(ph))
            assertNull(agent, paneDraftOf(empty(agent), agent))
            assertEquals(agent, "fix the build", paneDraftOf(typedIn(agent, ph, "fix the build"), agent)?.text)
        }
    }
}
