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

    @Test fun bothFootersGiveOneDismissCardThatSendsShiftX() {
        for (name in listOf("dialog-dismiss.txt", "dialog-expand.txt")) {
            val p = detectPrompt(screen(name), true, "grok", null)
            assertNeverOffersDigits(p)
            assertEquals("grok hit its usage limit", p!!.question)
            assertEquals(name, listOf("Dismiss"), p.choices.map { it.label })
            assertEquals(listOf("X"), menuKeys(p, p.choices.first()))
            assertTrue(p.limitNotice)
        }
    }

    @Test fun aClippedOrWrappedFooterNeverFallsThroughToTheMenu() {
        val clipped = detectPrompt(screen("dialog-dismiss-clipped.txt"), true, "grok", null)
        assertNeverOffersDigits(clipped)
        assertEquals(listOf("Dismiss"), clipped!!.choices.map { it.label })
        val wrapped = screen("dialog-dismiss.txt").replace("Shift+x:dismiss", "Shift+x:\n  dismiss")
        assertNeverOffersDigits(detectPrompt(wrapped, true, "grok", null))
        val bare = screen("dialog-dismiss.txt").lines().filterNot { "Esc:scrollback" in it }.joinToString("\n")
        assertNeverOffersDigits(detectPrompt(bare, true, "grok", null))
    }

    @Test fun usageLimitMarkersAreFoundOnTheScreensThatShowThem() {
        val limited = listOf(
            screen("dialog-dismiss.txt"), screen("dialog-expand.txt"),
            "  stuff\n  Weekly limit left: 0% \u00b7 Grok 4.7 (high) \u00b7 auto-review\n",
            "  \u2717 Error: You have reached your monthly premium request usage limit.\n",
            "  This turn stopped because your usage limit was reached.\n",
            "  \u26a0 Usage exhausted\n",
            "  \u23bf  Claude usage limit reached. Your limit will reset at 7pm (America/New_York).\n",
        )
        for (l in limited) assertNotNull(l, com.billmongan.herdrdroid.herdr.usageLimitScreen(l))
        assertNull(com.billmongan.herdrdroid.herdr.usageLimitScreen("  Weekly limit left: 40%\n  \u276f \n"))
    }

    @Test fun noKeyPathEverReachesRows1Or2() {
        for (name in listOf("dialog-dismiss.txt", "dialog-expand.txt", "dialog-dismiss-clipped.txt")) {
            val p = detectPrompt(screen(name), true, "grok", null)!!.forCard()
            assertTrue("$name: answerRows ${p.answerRows().map { it.keys }}", p.answerRows().none { it.keys in noDigits })
            for (d in noDigits) assertNull("$name digit $d", p.choices.firstOrNull { it.keys == d })
        }
    }

    // delta1 D1 and delta2 N1: herdr's blocked flag is not reliable for this dialog.
    // (a) the dialog on screen is the Dismiss card whatever the flag says; (b) the 0% status line alone is no card;
    // (c) no screen with the Upgrade or Buy rows ever gives a choice other than Dismiss.
    @Test fun anIdleGrokWithAZeroPercentStatusLineHasNoCard() {
        val idle = "  (the agent's earlier output)\n  \u276f \n  Weekly limit left: 0% \u00b7 Grok 4.7 (high) \u00b7 auto-review\n"
        for (blocked in listOf(true, false)) assertNull("b blocked=$blocked", detectPrompt(idle, blocked, "grok", null))
    }

    @Test fun theDialogIsTheDismissCardWhateverTheBlockedFlagAndFooterSay() {
        for (name in listOf("dialog-dismiss.txt", "dialog-expand.txt", "dialog-dismiss-clipped.txt")) for (blocked in listOf(true, false)) {
            val p = detectPrompt(screen(name), blocked, "grok", null)
            assertNeverOffersDigits(p)
            assertEquals("$name blocked=$blocked", listOf("Dismiss"), p!!.choices.map { it.label })
            assertTrue(p.limitNotice)
        }
    }

    @Test fun noScreenWithTheUpgradeOrBuyRowsEverGivesAChoiceOtherThanDismiss() {
        val ask = "  Do you want to upgrade tier?\n  1 (\u25cf) Upgrade tier\n  2 (\u25cb) Not now\n"
        val rowsOnly = "  1  Upgrade tier\n  2  Buy more credits\n  3  Try Again\n  Tab:question  Enter:expand\n"
        for (t in listOf(ask, rowsOnly)) for (blocked in listOf(true, false)) {
            val p = detectPrompt(t, blocked, "grok", null)
            assertTrue("c blocked=$blocked: ${p?.choices}", p == null || p.choices.all { it.keys == "X" })
        }
    }


    @Test fun anotherAgentIsNotTheNotice() {
        assertNull(detectPrompt(screen("dialog-dismiss.txt"), true, "codex", null)?.takeIf { it.question.startsWith("grok hit") })
    }

    @Test fun afterDismissNoCardRemains() {
        assertNull(detectPrompt("  (the agent's earlier output)\n  Weekly limit left: 0%\n", false, "grok", null))
    }
}
