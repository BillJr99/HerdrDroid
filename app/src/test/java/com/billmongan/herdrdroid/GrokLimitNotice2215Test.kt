package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.menuKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15: Grok's weekly-limit dialog is a notice. With its dismiss footer it has one Dismiss action (Shift+x); with any
 * other footer, or a clipped one, it is a read-only card. Upgrade, Buy and Try Again (1, 2, 3) are never offered.
 */
class GrokLimitNotice2215Test {
    private fun screen(name: String) = checkNotNull(javaClass.getResource("/screens/grok/live-2026-12-05-limit/$name")).readText()
    private val noDigits = setOf("1", "2", "3")

    private fun assertNeverOffersDigits(p: Prompt?) {
        assertNotNull(p)
        assertTrue("no choice keys 1/2/3 or Upgrade/Buy: ${p!!.choices}", p.choices.none {
            it.keys in noDigits || Regex("(?i)upgrade|buy|try again").containsMatchIn(it.label) })
        assertTrue(!p.numberKeys)
    }

    @Test fun theDismissFooterGivesOneDismissCard() {
        val p = detectPrompt(screen("dialog-dismiss.txt"), true, "grok", null)
        assertNeverOffersDigits(p)
        assertEquals("grok hit its weekly limit", p!!.question)
        assertEquals(listOf("Dismiss"), p.choices.map { it.label })
        assertEquals(listOf("X"), menuKeys(p, p.choices.first()))
    }

    @Test fun theExpandFooterIsAReadOnlyCardWithNoKeys() {
        val p = detectPrompt(screen("dialog-expand.txt"), true, "grok", null)
        assertNeverOffersDigits(p)
        assertTrue(p!!.terminalReview && p.choices.isEmpty())
        assertTrue(p.question.startsWith("grok hit its weekly limit"))
    }

    @Test fun aClippedOrWrappedFooterNeverFallsThroughToTheMenu() {
        val clipped = detectPrompt(screen("dialog-dismiss-clipped.txt"), true, "grok", null)
        assertNeverOffersDigits(clipped)
        assertTrue(clipped!!.choices.isEmpty())
        val wrapped = screen("dialog-dismiss.txt").replace("Shift+x:dismiss", "Shift+x:\n  dismiss")
        assertNeverOffersDigits(detectPrompt(wrapped, true, "grok", null))
        // Upgrade rows with the highlight on row 1, no footer at all.
        val bare = screen("dialog-dismiss.txt").lines().filterNot { "Esc:scrollback" in it }.joinToString("\n")
        assertNeverOffersDigits(detectPrompt(bare, true, "grok", null))
    }

    @Test fun noKeyPathEverReachesRows1Or2() {
        for (name in listOf("dialog-dismiss.txt", "dialog-expand.txt", "dialog-dismiss-clipped.txt")) {
            val p = detectPrompt(screen(name), true, "grok", null)!!.forCard()
            assertTrue("$name: answerRows ${p.answerRows().map { it.keys }}", p.answerRows().none { it.keys in noDigits })
            for (d in noDigits) assertNull("$name digit $d", p.choices.firstOrNull { it.keys == d })
        }
    }

    @Test fun anotherAgentIsNotTheNotice() {
        assertNull(detectPrompt(screen("dialog-dismiss.txt"), true, "codex", null)?.takeIf { it.question.startsWith("grok hit") })
    }

    @Test fun afterDismissNoCardRemains() {
        assertNull(detectPrompt("  (the agent's earlier output)\n  Weekly limit left: 0%\n", false, "grok", null))
    }
}
