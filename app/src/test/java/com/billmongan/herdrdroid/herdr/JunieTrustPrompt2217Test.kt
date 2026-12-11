package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Junie 26.12.1's trust prompt (card hd2217-junie, fix note 4). Real capture:
 * outputs/hd2217/junie/fixture-trust.txt, copied to captures/hd2217-junie.
 *
 * Regression: the trust screen matched no parser, so the app showed the generic fallback card and
 * a tap or typed answer went out as text. It is now a real card with three choices answered by
 * arrows and Enter, never by typed digits or letters.
 */
class JunieTrustPrompt2217Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd2217-junie/$name")).readText()
    private val trust = res("fixture-trust.txt")
    private val permission = res("fixture-permission.txt")

    private fun paneJson(agent: String?, tabLabel: String, status: String = "unknown"): TuiPaneList {
        val agentField = if (agent == null) "\"agent\":null" else "\"agent\":\"$agent\""
        val panes = """{"result":{"panes":[{"pane_id":"w2:p1","tab_id":"w2:t1","workspace_id":"w2","terminal_id":"t1",""" +
            """$agentField,"agent_status":"$status","terminal_title_stripped":"user@host: ~/work/junie",""" +
            """"foreground_cwd":"/home/user/work/junie"}]}}"""
        val tabs = """{"result":{"tabs":[{"tab_id":"w2:t1","label":"$tabLabel"}]}}"""
        return parseTuiPaneList("$panes\n@@herdrdroid-tabs@@ 0\n$tabs")
    }

    @Test fun trustPromptIsARealCardWithThreeChoices() {
        val p = detectPrompt(trust, blocked = true, agent = "junie")
        assertNotNull(p)
        assertEquals("Do you trust the contents of this project?", p!!.question)
        assertEquals(listOf("Trust this project", "Trust all projects in /home/user/Documents/workspace/active", "Keep untrusted"),
            p.choices.map { it.label })
        assertEquals("1", p.selected)
        // The directory is part of the label, never a key.
        assertEquals(listOf("1", "2", "3"), p.choices.map { it.keys })
        assertEquals(listOf("down", "down", "enter"), menuKeys(p, p.choices[2]))
        assertEquals(listOf("enter"), menuKeys(p, p.choices[0]))
        // From the bottom row, the top row is two ups and Enter.
        val fromBottom = p.copy(selected = "3")
        assertEquals(listOf("up", "up", "enter"), menuKeys(fromBottom, fromBottom.choices[0]))
        assertEquals(listOf("enter"), menuKeys(fromBottom, fromBottom.choices[2]))
    }

    @Test fun junieChoicesAreNeverTypedDigitsOrLetters() {
        for (screen in listOf(trust, permission)) {
            val p = detectPrompt(screen, blocked = true, agent = "junie")
            assertNotNull(p)
            assertTrue("no choices", p!!.choices.isNotEmpty())
            for (c in p.choices) {
                assertFalse("typed answer row: ${c.label}", isTypedAnswerChoice(c.label) && c.keys != "4")
                assertNotNull("menuKeys for ${c.label}", menuKeys(p, c))
                assertTrue("arrows, not a digit: ${c.label}", menuKeys(p, c)!!.last() == "enter")
            }
        }
        // The reject-with-reason row is the one typed row, and it is typed text, not a selection.
        val permissionPrompt = detectPrompt(permission, blocked = true, agent = "junie")!!
        val reject = permissionPrompt.choices.last()
        assertEquals("Or reject with a reason", reject.label)
        assertTrue(isTypedAnswerChoice(reject.label))
        assertEquals(listOf("down", "down", "down"), moveKeys(permissionPrompt, reject))
    }

    @Test fun trustDialogBeatsHerdrWorkingOrIdle() {
        for (status in listOf("working", "idle", "done")) {
            val pane = paneJson("junie", "junie", status = status).panes.single()
            assertEquals("herdr $status", Status.NEEDS_YOU, markScreenNeedsYou(listOf(pane), mapOf(pane.id to trust)).single().status)
        }
        // A pane with no dialog keeps herdr's status.
        val idle = res("fixture-idle.txt")
        val pane = paneJson("junie", "junie", status = "working").panes.single()
        assertEquals(Status.WORKING, markScreenNeedsYou(listOf(pane), mapOf(pane.id to idle)).single().status)
    }

    @Test fun aJunieFallbackCardOffersArrowsNotTypedText() {
        // A question-shaped screen no parser understands: the fallback card, whose keys are generic.
        val unknown = """
            Junie   v.26.12.1  ~/agents/junie
            ──────────────────────────────────────────────────
            Do you want to continue?
            some output
        """.trimIndent()
        val p = detectPrompt(unknown, blocked = true, agent = "junie")
        assertNotNull(p)
        assertTrue("fallback has no choices", p!!.choices.isEmpty())
        assertNotNull("fallback has a region", p.region)
        assertNull("no typed digits for a fallback", menuKeys(p, Choice("1", "1", false)))
    }
}
