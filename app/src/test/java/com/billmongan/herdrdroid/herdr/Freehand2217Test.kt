package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.SlashCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Freehand 0.1.5 as a supported agent (2.2.17). */
class Freehand2217Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd2217-freehand/$name")).readText()
    private val idle = res("fixture-idle.txt")
    private val working = res("fixture-working.txt")
    private val trust = res("fixture-trust.txt")
    private val undo = res("fixture-undo.txt")
    private val idleAnsi = res("fixture-idle-placeholder-1210.ansi")

    private fun freehandPane(status: Status = Status.UNKNOWN) =
        Pane("w2:p1", "w2:t1", "w2", "freehand", status, "freehand", "/home/user/work/freehand")

    @Test fun namesAndKinds() {
        assertEquals("freehand", canonicalAgent("freehand"))
        assertEquals("freehand", canonicalAgent("freehand-ai"))
        assertEquals("freehand", canonicalAgent("microsoft-freehand"))
        assertEquals("Freehand", Pane("p", "t", "w", "freehand", Status.IDLE, "freehand", "/").agentName)
        assertFalse("freehand" in HERDR_KINDS)
        assertTrue("freehand" in INSTALLED_AGENT_NAMES)
    }

    @Test fun tabLabelFallback() {
        assertEquals("freehand", agentFromTabLabel("freehand"))
        assertEquals("freehand", agentFromTabLabel("freehand-tmp1"))
        assertNull(agentFromTabLabel("free"))
        assertNull(agentFromTabLabel("freehanded"))
        assertEquals("vibe", agentFromTabLabel("vibe"))
    }

    @Test fun screenFallback() {
        assertEquals("freehand", screenAgent(idle))
        assertEquals("freehand", screenAgent(working))
        assertNull(screenAgent("user@host:~$"))
        assertNull(screenAgent(""))
    }

    @Test fun footerModelAndHeader() {
        assertEquals("llmproxy/flagship__free · high", footerModel("freehand", idle))
        assertEquals("llmproxy/flagship__free · high", footerModel("freehand", working))
        assertEquals("llmproxy/longcat · high", footerModel("freehand", "  llmproxy/longcat · high   ? for shortcuts"))
        assertNull(footerModel("freehand", trust))
        assertNull(footerModel("freehand", undo))
        assertEquals("llmproxy/flagship__free · high", headerModel("freehand", null, idle))
    }

    @Test fun workingAndIdleFromTheScreen() {
        assertTrue(composerFooterSaysWorking(working))
        assertFalse(composerFooterSaysWorking(idle))
        // The startup banner can scroll off the preview tail; passing the pane's agent keeps the
        // working-row check alive even when no footer line can identify Freehand.
        val noBanner = "  ⡴⢋⡇  llmproxy/flagship__free · high · API key in the environment\n  ⢧⡼  ~/work/freehand\n ● Running a command…  esc to interrupt"
        assertTrue(composerFooterSaysWorking(noBanner, "freehand"))
        assertFalse(composerFooterSaysWorking(noBanner))
        assertNull(screenAgent(noBanner))
        assertEquals(
            "freehand",
            screenAgent("  Ask anything · / commands · @ files\n  llmproxy/flagship__free · high   ? for shortcuts"),
        )
        val unknown = freehandPane()
        val marked = markScreenNeedsYou(listOf(unknown), mapOf(unknown.id to idle)).single()
        assertTrue(marked.status != Status.UNKNOWN)
        val workingPane = freehandPane()
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(workingPane), mapOf(workingPane.id to working)).single().status)
        assertNull(detectPrompt(idle, blocked = true, agent = "freehand"))
    }

    @Test fun placeholderIsNotADraft() {
        assertTrue(isPlaceholderText(idleAnsi, "Ask anything · / commands · @ files", "freehand"))
        assertFalse(isPlaceholderText(idleAnsi, "Ask anything · / commands · @ files", "claude"))
        // The same words in normal colour are typing, not a placeholder.
        val typed = idleAnsi.replace("38;5;247mAsk anything", "38;5;15mAsk anything")
        assertFalse(isPlaceholderText(typed, "Ask anything · / commands · @ files", "freehand"))
        assertNull(paneDraftOf(idle, "freehand"))
        assertNull(stuckComposerDraft(idle, "freehand"))
    }

    @Test fun keysAndCommands() {
        assertEquals(listOf("esc"), stopKeys("freehand"))
        val thinking = PaneControls.thinking("freehand")
        assertNotNull(thinking)
        assertTrue(thinking!!.levels.containsAll(listOf("none", "low", "medium", "high", "xhigh", "max")))
        assertNotNull(SessionControls.forAgent("freehand"))
        assertTrue(SlashCommands.forAgent("freehand").isNotEmpty())
    }

    @Test fun herdrStatusIsTakenAsIs() {
        assertEquals(Status.WORKING, freehandPane(Status.WORKING).status)
        assertEquals(Status.NEEDS_YOU, freehandPane(Status.NEEDS_YOU).status)
        assertEquals(Status.IDLE, freehandPane(Status.IDLE).status)
        assertNull(QuotaProfiles.forAgent("freehand"))
        assertTrue(parseQuota(idle).isEmpty())
    }

    @Test fun pickersBecomeCards() {
        val trustPrompt = detectPrompt(trust, blocked = true, agent = "freehand")
        assertNotNull(trustPrompt)
        assertEquals(listOf("Yes, I trust this folder", "No"), trustPrompt!!.choices.map { it.label })
        assertEquals("1", trustPrompt.selected)
        assertEquals(listOf("down", "enter"), menuKeys(trustPrompt, trustPrompt.choices[1]))

        // 2.2.20: this capture starts under the list of files, so its card points to the terminal.
        assertTrue(detectPrompt(undo, blocked = true, agent = "freehand")!!.let { it.terminalReview && it.choices.isEmpty() })
        val listed = undo.replace("\n Undo these changes?", "\n  Restore the files to how they were before “tidy up”:\n    restore           main.py\n\n Undo these changes?")
        val undoPrompt = detectPrompt(listed, blocked = true, agent = "freehand")
        assertNotNull(undoPrompt)
        assertEquals(listOf("No, keep them", "Yes, restore these files"), undoPrompt!!.choices.map { it.label })
        assertTrue(undoPrompt.selected == "1")

        val second = listed.replace(" ❯ No, keep them", "   No, keep them").replace("   Yes, restore these files", " ❯ Yes, restore these files")
        val moved = detectPrompt(second, blocked = true, agent = "freehand")
        assertNotNull(moved)
        assertEquals("2", moved!!.selected)
    }

    @Test fun herdrJsonWithAgentParses() {
        val pane = freehandPane()
        assertEquals("freehand", pane.agent)
        assertEquals("Freehand", pane.agentName)
        val json = """{"terminals":[{"address":"a1","agent":"freehand","status":"unknown",""" +
            """"title":"user@host: ~/work/freehand","cwd":"/home/user/work/freehand"}]}"""
        val core = corePanes(json).single()
        assertEquals("freehand", core.agent)
        assertEquals("Freehand", core.agentName)
    }

    @Test fun freehandAndJunieCoexistAfterBaseMerge() {
        assertEquals("freehand", agentFromTabLabel("freehand-tmp1"))
        assertEquals("junie", agentFromTabLabel("junie-tmp1"))
        assertTrue("freehand" in AgentVersions.programs && "junie" in AgentVersions.programs)
        assertTrue("freehand" in INSTALLED_AGENT_NAMES && "junie" in INSTALLED_AGENT_NAMES)
    }
}
