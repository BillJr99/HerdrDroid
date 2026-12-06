package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.15: Grok's weekly-limit dialog is a notice with one Dismiss action (Shift+x), never Upgrade, Buy or Try Again. */
class GrokLimitNotice2215Test {
    private fun screen(name: String) = checkNotNull(javaClass.getResource("/screens/grok/synthetic-2.2.15-limit/$name")).readText()

    @Test fun theWeeklyLimitDialogIsOneDismissCard() {
        val p = checkNotNull(detectPrompt(screen("weekly-limit.txt"), true, "grok", null))
        assertEquals("grok hit its weekly limit", p.question)
        assertEquals(listOf("Dismiss"), p.choices.map { it.label })
        assertEquals(listOf("X"), p.choices.map { it.keys })
        assertTrue(p.choices.none { it.keys in setOf("1", "2", "3") || "Upgrade" in it.label || "Buy" in it.label })
        assertTrue(com.billmongan.herdrdroid.herdr.menuKeys(p, p.choices.first()) == listOf("X"))
    }

    @Test fun anotherAgentOrNoFooterIsNotTheNotice() {
        assertNull(detectPrompt(screen("weekly-limit.txt"), true, "codex", null)?.takeIf { it.question == "grok hit its weekly limit" })
        val noFooter = screen("weekly-limit.txt").lines().filterNot { "dismiss" in it }.joinToString("\n")
        assertNull(detectPrompt(noFooter, true, "grok", null)?.takeIf { it.question.startsWith("grok hit") })
    }

    @Test fun afterDismissNoCardRemains() {
        assertNull(detectPrompt("  (the agent's earlier output)\n  Weekly limit left: 0%\n", false, "grok", null))
    }
}
