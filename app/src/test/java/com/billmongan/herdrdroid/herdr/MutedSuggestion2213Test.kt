package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.13 (the user, 2026-11-30: omp's pre-filled "what are the 3 gaps and which can we fix without the radio?" is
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
            // The send guards ([PromptRelay], the queue) hold unless this is exactly "": null is not an empty box.
            val line = inputLineOf(s, agent, menuWrite = true)
            // The omp golden was taken with omp's own suggestion up: the chat shows no draft, but the write guard holds it.
            if (agent == "omp") assertEquals("omp suggestion held", suggestionText, line)
            else assertEquals("$agent at the write guard", "", line)
        }
    }

    private val suggestionText = "what are the 3 gaps and which can we fix without the radio?"

    @Test fun `omp suggestion after the gutter is hidden from the chat but held at the write guard`() {
        val s = omp("suggestion")
        assertTrue(s.contains("$e[38;2;141;148;163mwhat are the 3 gaps"))
        // Display: the chat's draft card shows nothing for the suggestion.
        assertEquals("", AgentComposers.omp(s, display = true))
        assertNull(paneDraftOf(s, "omp"))
        assertTrue(paneBoxEmpty(s, "omp", display = true))
        // Decisions: herdr 0.9.5 gives no cursor, so style alone can't prove the box empty. Never typed over, never cleared.
        assertEquals(suggestionText, AgentComposers.omp(s))
        assertEquals(suggestionText, inputLineOf(s, "omp", menuWrite = true))
        assertEquals(suggestionText, inputLineOf(s, "omp", menuWrite = false))
        assertEquals(false, paneBoxEmpty(s, "omp"))
    }

    @Test fun `a real draft typed in the exact suggestion colour is never erased`() {
        // Codex's REREVIEW2213OS blocker: a theme draws typed text in 141,148,163 (or faint).
        val real = omp("typed").replace("38;2;229;229;231mhello world", "38;2;141;148;163mhello world")
        assertTrue(real.contains("$e[38;2;141;148;163mhello world"))
        assertEquals("hello world", AgentComposers.omp(real))
        assertEquals("hello world", inputLineOf(real, "omp", menuWrite = true))
        assertEquals(false, paneBoxEmpty(real, "omp"))
        val faint = omp("typed").replace("38;2;229;229;231mhello world", "2mhello world")
        assertEquals("hello world", inputLineOf(faint, "omp", menuWrite = true))
        assertEquals(false, paneBoxEmpty(faint, "omp"))
        // A send held at the guard: the one-row line is the whole draft, not the empty string a send needs.
        assertTrue(inputLineOf(real, "omp", menuWrite = true) != "")
    }

    @Test fun `omp empty box and both hint spellings are empty`() {
        for (n in listOf("empty", "hint-shifttab")) {
            assertEquals(n, "", AgentComposers.omp(omp(n)))
            assertEquals(n, "", inputLineOf(omp(n), "omp", menuWrite = true))
            assertNull(n, paneDraftOf(omp(n), "omp"))
        }
    }

    @Test fun `omp typed text is a draft, with or without a ghost completion`() {
        assertEquals("hello world", AgentComposers.omp(omp("typed")))
        assertEquals("hello world", paneDraftOf(omp("typed"), "omp")?.text)
        // The grey "s" after "draft test" is omp's ghost completion; the first typed row sat under a bare gutter.
        // The chat's card leaves the ghost out; the write guard keeps every visible character.
        assertEquals("draft test", AgentComposers.omp(omp("typed-nextrow"), display = true))
        assertEquals("draft tests", AgentComposers.omp(omp("typed-nextrow")))
    }

    @Test fun `omp text in the suggestion row but in the normal colour is typing`() {
        val typed = omp("suggestion").replace("38;2;141;148;163mwhat", "38;2;229;229;231mwhat")
        assertEquals(suggestionText, AgentComposers.omp(typed))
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

    private val mute = "$e[38;2;141;148;163m"
    private val normal = "$e[38;2;229;229;231m"
    private val greyTyped = "$e[38;2;170;170;170m"

    @Test fun `omp draft typed in grey 170 is kept whole`() {
        val s = omp("typed").replace(normal, greyTyped)
        assertEquals("hello world", AgentComposers.omp(s))
        assertEquals("hello world", inputLineOf(s, "omp", menuWrite = true))
        assertNotNull(paneDraftOf(s, "omp"))
    }

    @Test fun `omp draft typed in the suggestion colour with another colour before it is kept up to the trailing run`() {
        // A grey segment between normal text stays; only a trailing run in the suggestion style is a ghost.
        val s = omp("typed").replace("${normal}hello world", "${normal}hello ${mute}grey${normal} world")
        assertEquals("hello grey world", AgentComposers.omp(s, display = true))
        val ghost = omp("typed").replace("${normal}hello world", "${normal}hello world${mute} tail")
        assertEquals("hello world", AgentComposers.omp(ghost, display = true))
        assertEquals("hello world tail", AgentComposers.omp(ghost))
        // Muted text at the start of typed text, then normal text: typing.
        val lead = omp("typed").replace("${normal}hello world", "${mute}hello ${normal}world")
        assertEquals("hello world", AgentComposers.omp(lead, display = true))
    }

    @Test fun `omp theme whose typed colour is another grey never loses text`() {
        for (rgb in listOf("90;90;90", "128;128;128", "150;150;150", "170;170;170", "180;180;180")) {
            val s = omp("typed").replace("229;229;231", rgb)
            assertEquals(rgb, "hello world", AgentComposers.omp(s))
        }
    }

    @Test fun `omp continuation rows keep the same rule`() {
        // typed-nextrow: bare marker, then an indented row "draft test" with a trailing muted "s".
        assertEquals("draft test", AgentComposers.omp(omp("typed-nextrow"), display = true))
        assertEquals("draft tests", AgentComposers.omp(omp("typed-nextrow")))
        val greyRow = omp("typed-nextrow").replace(normal, greyTyped)
        assertEquals("draft test", AgentComposers.omp(greyRow, display = true))
        val mid = omp("typed-nextrow").replace("${normal}draft test", "${normal}draft ${mute}x${normal} test")
        assertEquals("draft x test", AgentComposers.omp(mid, display = true))
        // Everything on the continuation row in the suggestion style under a bare marker is the suggestion: hidden from
        // the chat, held at the write guard.
        val all = omp("typed-nextrow").replace(normal, mute)
        assertEquals("", AgentComposers.omp(all, display = true))
        assertEquals("draft tests", AgentComposers.omp(all))
        assertNull(paneDraftOf(all, "omp"))
        // A muted continuation row after a normal first row is a trailing ghost.
        val first = omp("typed").lines().joinToString("\n") { if (it.contains("hello world")) it + "\n   $mute" + "more words$e[0m" else it }
        assertEquals("hello world", AgentComposers.omp(first, display = true))
        assertEquals("hello world\nmore words", AgentComposers.omp(first))
    }

    @Test fun `write guard holds for a muted-looking real draft, a mixed draft and the suggestion itself`() {
        assertEquals(suggestionText, inputLineOf(omp("suggestion"), "omp", menuWrite = true))
        assertEquals("hello world", inputLineOf(omp("typed").replace(normal, greyTyped), "omp", menuWrite = true))
        assertEquals("hello world tail", inputLineOf(omp("typed").replace("${normal}hello world", "${normal}hello world${mute} tail"), "omp", menuWrite = true))
        assertEquals("hello grey world", inputLineOf(omp("typed").replace("${normal}hello world", "${normal}hello ${mute}grey${normal} world"), "omp", menuWrite = true))
    }

    @Test fun `copilot ruled box reads empty and reads typed text`() {
        val s = empty("copilot")
        assertEquals("", AgentComposers.copilot(s))
        val typed = s.lines().joinToString("\n") { if (stripAnsi(it).trimEnd() == "❯") it.trimEnd() + "fix the build" else it }
        assertEquals("fix the build", AgentComposers.copilot(typed))
        assertEquals("fix the build", paneDraftOf(typed, "copilot")?.text)
    }

    /** [agent]'s real empty golden with [typed] drawn after its prompt glyph (or in place of its placeholder [ph]) in [rgb]. */
    private fun typedGrey(agent: String, ph: String?, glyph: String, typed: String, rgb: String): String {
        val style = "$e[0m$e[38;2;${rgb}m"
        var done = false
        return empty(agent).lines().joinToString("\n") { row ->
            if (done) return@joinToString row
            if (ph != null) {
                val at = row.indexOf(ph)
                if (at < 0) return@joinToString row
                done = true
                val cut = row.lastIndexOf("$e[0m", at).let { if (it < 0) 0 else it }
                row.substring(0, cut) + style + typed + "$e[0m" + row.substring(at + ph.length)
            } else {
                val at = Regex(Regex.escape(glyph)).find(row)?.range?.first ?: -1
                if (at < 0 || !stripAnsi(row).trimStart(' ', '│').startsWith(glyph)) return@joinToString row
                done = true
                row.substring(0, at + glyph.length) + " " + style + typed + "$e[0m" + row.substring(at + glyph.length)
            }
        }
    }

    private val greyCases = listOf(
        // agent, placeholder text in its golden (null: nothing drawn), prompt glyph
        Triple("claude", null as String?, "❯"),
        Triple("codex", "Ask Codex to do anything", "›"),
        Triple("hermes", "Research this topic and write me a brief", "❯"),
        Triple("muse", "Ask to 'use a workflow' to fan out parallel agents on big tasks", "❯"),
        Triple("kiro", "ask a question or describe a task ↵", "›"),
        Triple("grok", null, "❯"),
        Triple("agy", null, ">"),
        Triple("vibe", null, ">"),
    )

    @Test fun `a draft typed in 150 or 170 grey stays a draft at the write guard for every glyph harness`() {
        for ((agent, ph, glyph) in greyCases) {
            assertEquals("$agent empty golden", "", inputLineOf(empty(agent), agent, menuWrite = true))
            assertNull("$agent empty draft", paneDraftOf(empty(agent), agent))
            for (rgb in listOf("150;150;150", "170;170;170")) {
                val s = typedGrey(agent, ph, glyph, "fix the build", rgb)
                assertTrue("$agent $rgb typed present", stripAnsi(s).contains("fix the build"))
                assertEquals("$agent $rgb at the write guard", "fix the build", inputLineOf(s, agent, menuWrite = true)?.trim())
                assertNotNull("$agent $rgb draft", paneDraftOf(s, agent))
            }
        }
    }

    @Test fun `each harness's own observed placeholder style still reads empty`() {
        // The goldens: muse's exact 103,108,116, codex's SGR 2, hermes's italic.
        assertEquals("", inputLineOf(empty("muse"), "muse", menuWrite = true))
        assertEquals("", inputLineOf(empty("codex"), "codex", menuWrite = true))
        assertEquals("", inputLineOf(empty("hermes"), "hermes", menuWrite = true))
    }
}
