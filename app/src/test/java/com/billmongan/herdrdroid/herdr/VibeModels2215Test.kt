package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ModelPresets
import com.billmongan.herdrdroid.ui.nextPickerMenu
import com.billmongan.herdrdroid.ui.pickerHasNextStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-04): Vibe drafts that did not go out, the model picker that "couldn't verify" for
 * Vibe and every other agent, and the drawer's model label (Oh My Pi showed none). Every screen here was
 * captured live in a throwaway pane on 2026-12-04 (paths and names replaced, same length).
 */
class VibeModels2215Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText().replace("\r", "")
    private fun live(agent: String, name: String) = res("/screens/$agent/live-2026-12-04-2215/$name.ansi")

    // ---- Bug 1: Vibe drafts --------------------------------------------------------------------

    @Test fun pickerStopsWaitingAsSoonAsTheMenuAppears() = kotlinx.coroutines.runBlocking {
        val menu = checkNotNull(picker("hermes"))
        var pauses = 0
        val found = com.billmongan.herdrdroid.ui.readPickerMenu({ pauses++ }) { menu }
        org.junit.Assert.assertEquals(menu, found)
        org.junit.Assert.assertEquals(1, pauses)
    }

    @Test fun `a long relayed draft in Vibe's box is sendable, though one of its rows is only a path`() {
        val screen = live("vibe", "vibe-draft-long-numbered")
        val d = paneDraftOf(screen, "vibe")!!
        // Before 2.2.15 the row "/srv/example/outputs/notes.md." made the draft a "menu", so Send draft was refused.
        assertFalse(d.text, d.menu)
        assertTrue(d.bounded)
        assertTrue(d.text.contains("/srv/example/outputs/notes.md."))
        assertTrue(d.text.contains("1. presses Enter once"))
        assertNull(draftSendBlock(d, Status.IDLE, "Vibe"))
        // The numbered lines inside the draft are not a question.
        assertNull(detectPrompt(screen, true, "vibe"))
        assertNull(detectPrompt(forPhone(screen), false, "vibe"))
    }

    @Test fun `Vibe's empty, typed and just-sent boxes read as they are`() {
        assertTrue(paneBoxEmpty(live("vibe", "vibe-idle-empty"), "vibe"))
        assertEquals("", inputLineOf(live("vibe", "vibe-idle-empty"), "vibe", menuWrite = true))
        assertEquals("alpha beta gamma", paneDraftOf(live("vibe", "vibe-draft-short"), "vibe")?.text)
        assertFalse(paneBoxEmpty(live("vibe", "vibe-draft-short"), "vibe"))
        val multi = paneDraftOf(live("vibe", "vibe-draft-multiline"), "vibe")!!
        assertTrue(multi.bounded); assertFalse(multi.menu)
        assertEquals(4, multi.text.lines().size)
        // Half a second after Enter: the spinner runs over an empty box, so Send draft confirms.
        assertTrue(paneBoxEmpty(live("vibe", "vibe-after-pane-run-05s"), "vibe", display = true))
    }

    @Test fun `a real suggestion list inside a box is still a menu`() {
        // Rows with a description column or a selector glyph, as Claude and Hermes draw them.
        val box = "─".repeat(40)
        val screen = listOf(box, "❯ /mo", "  /model   Choose the model", "  /mcp     Manage servers", box, "  footer").joinToString("\n")
        assertTrue(composerDraftOf(screen, "claude")!!.menu)
        val path = listOf(box, "❯ notes for the review", "/srv/example/notes.md", box, "  footer").joinToString("\n")
        assertFalse(composerDraftOf(path, "claude")!!.menu)
    }

    @Test fun `Vibe is the agent whose prompt is typed when herdr does not run it`() {
        assertTrue(typedPromptFallback("vibe"))
        assertTrue(typedPromptFallback("Vibe"))
        // Kiro and Muse Code took herdr's agent prompt in the same live check.
        for (a in listOf("claude", "codex", "kiro", "muse", "hermes", "opencode", "omp", "pi", "grok", "agy", "copilot", null)) assertFalse("$a", typedPromptFallback(a))
    }

    // ---- Bug 2: model pickers ------------------------------------------------------------------

    private fun picker(agent: String, name: String = "$agent-model-picker", after: String? = null) =
        nextPickerMenu(stripAnsi(live(agent, name)), after, agent)

    @Test fun `Vibe's model list opens with its title, its rows and the highlight from the styled read`() {
        val m = picker("vibe")!!
        assertEquals("Select Model", m.question)
        assertEquals(listOf("Mistral Large 4", "GLM 5.3 (Mistral Hosted)", "GLM 5.3 Flash (Mistral Hosted)", "DeepSeek V4.1 Flash (Mistral Hosted)"),
            m.choices.drop(1).map { it.label })
        assertEquals("4", m.selected)
        // The highlight is reverse video; "›" marks the current model. After one Up they differ.
        val styled = detectPrompt(live("vibe", "vibe-model-picker"), true, "vibe")!!
        assertEquals("4", styled.selected)
        val moved = detectPrompt(live("vibe", "vibe-model-picker-up"), true, "vibe")!!
        assertEquals("3", moved.selected)
        assertEquals(listOf("down", "down", "enter"), menuKeys(moved, moved.choices[4]))
        assertEquals(listOf("GLM 5.3 (Mistral Hosted)"), vibeReverseLabels(live("vibe", "vibe-model-picker-up")))
    }

    @Test fun `every harness the app drives lists its model picker`() {
        // agent to (rows listed, the highlighted row)
        val expected = mapOf(
            "claude" to (5 to "2"), "codex" to (8 to "1"), "pi" to (10 to "1"), "vibe" to (5 to "4"),
            "agy" to (6 to "4"), "kiro" to (8 to "1"), "hermes" to (15 to "1"), "muse" to (5 to "2"),
        )
        for ((agent, want) in expected) {
            val m = picker(agent)
            assertNotNull(agent, m)
            assertNull(agent, ModelPresets.pickerNote(agent))
            assertFalse(agent, m!!.terminalReview)
            val (rows, selected) = want
            assertEquals(agent, selected, m.selected)
            assertTrue("$agent: ${m.choices.size}", m.choices.size >= rows)
            assertNotNull("$agent: keys", menuKeys(m, m.choices[1]))
        }
        assertEquals("Choose model", picker("muse")!!.question)
        assertEquals("Select model", picker("kiro")!!.question)
        assertTrue(picker("claude")!!.choices.any { it.label == "Use Sonnet 5.5 this session" })
        assertTrue(picker("agy")!!.choices.none { it.label.startsWith("Search") })
    }

    @Test fun `Hermes's two-step picker lists the provider, then that provider's models`() {
        val first = picker("hermes")!!
        assertTrue(pickerHasNextStep(first))
        assertTrue(first.choices.first().label.startsWith("ChatGPT or Codex Subscription"))
        // While the provider list is still on screen, the step just answered is not listed again.
        assertNull(nextPickerMenu(stripAnsi(live("hermes", "hermes-model-picker")), first.question, "hermes"))
        val second = picker("hermes", "hermes-model-picker2", after = first.question)!!
        assertEquals("gpt-6.2-sol", second.choices.first().label)
        assertFalse(pickerHasNextStep(second))
    }

    @Test fun `the pickers the app cannot step through say why, and OpenCode's goes to Terminal`() {
        for (a in listOf("grok", "omp", "copilot")) {
            val note = ModelPresets.pickerNote(a)
            assertNotNull(a, note)
            assertTrue(a, note!!.contains("Terminal"))
            assertFalse(a, note.contains(Char(0x2014)))
        }
        assertTrue(ModelPresets.pickerHint("opencode").contains("Terminal"))
        assertNull(ModelPresets.pickerNote("opencode"))
        assertEquals("/models", ModelPresets.pickerCommand("opencode"))
    }

    @Test fun `a closed picker leaves no menu to list`() {
        for (a in listOf("codex", "grok", "omp", "pi", "vibe", "agy", "kiro", "hermes", "copilot", "muse")) {
            val n = if (a == "vibe") "vibe-idle-empty" else "$a-after-esc"
            assertNull(a, nextPickerMenu(stripAnsi(live(a, n)), null, a))
        }
    }

    // ---- The drawer's model label --------------------------------------------------------------

    @Test fun `each harness's footer names its model, from a live capture`() {
        val want = mapOf(
            "codex" to ("codex-start" to "GPT-6.2-Sol · default"),
            "grok" to ("grok-idle" to "Grok 4.7 (high)"),
            "opencode" to ("opencode-idle" to "Big Pickle OpenCode"),
            "omp" to ("omp-idle" to "llmproxy/flagship__free"),
            "pi" to ("pi-idle" to "llmproxy/flagship__free · medium"),
            "vibe" to ("vibe-idle-empty" to "GLM 5.3 Flash (Mistral Hosted) · high"),
            "agy" to ("agy-idle" to "Orchestrator · Gemini 4 Neon · high"),
            "kiro" to ("kiro-idle" to "Auto"),
            "hermes" to ("hermes-idle" to "gpt-6.2-sol"),
            "copilot" to ("copilot-idle" to "GPT-5.6 Luna"),
            "muse" to ("muse-idle" to "muse-wonder-full-1.0 · high"),
        )
        for ((agent, v) in want) assertEquals(agent, v.second, footerModel(agent, stripAnsi(live(agent, v.first))))
        // Claude draws no model in its footer: its start-up banner (Claude Code 2.1.337) names it.
        assertEquals("Opus 5.5", headerModel("claude", null, stripAnsi(live("claude", "claude-idle"))))
    }

    @Test fun `Oh My Pi's model is read whatever glyph is before it, also while it works`() {
        assertEquals("llmproxy/flagship__free",
            footerModel("omp", " ⠸ 2m > ◑ llmproxy/flagship__free > 📁 ~/panes/omp ▶────49%─────╎───┃────128K─\n╰─"))
        assertEquals("claude-opus-5-5",
            footerModel("omp", " π > ◕ llmproxy/anthropic__claude-opus-5-5 > 📁 ~/panes/omp ▶──12%──128K─"))
        // The old "⬢" form still reads.
        assertEquals("llmproxy/flagship", footerModel("omp", " π > ⬢ llmproxy/flagship > 📁 ~/panes/omp ▶───41%───"))
    }

    @Test fun `Vibe's label comes from its own rule, also with a tall draft and with Mistral Medium`() {
        assertEquals("GLM 5.3 Flash (Mistral Hosted) · high", footerModel("vibe", stripAnsi(live("vibe", "vibe-draft-long-numbered"))))
        assertEquals("Mistral Medium 3.5 · high",
            footerModel("vibe", stripAnsi(res("/screens/vibe/live-2026-11-20-composer/empty.ansi"))))
        // With its model picker open the rule is covered: nothing is read, rather than a wrong name.
        assertNull(footerModel("vibe", stripAnsi(live("vibe", "vibe-model-picker"))))
    }
}
