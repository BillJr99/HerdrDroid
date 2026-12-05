package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (Bill, 2026-12-05: "Make sure hermes pane questions and approvals render right both regular and telegram").
 * The herdr "Hermes Telegram" pane's prompt blocks as cards, from its real captures (screens/hermes-telegram:
 * captured-2.2.12-render at 134 and 60 columns, and the live idle pane of 2026-12-05).
 */
class HermesTelegramPrompt2215Test {
    private fun screen(name: String) =
        checkNotNull(javaClass.getResource("/screens/hermes-telegram/$name")) { name }.readText()

    /** [s] cut after its first row equal to [row] (and the [extra] rows after it), as the screen stood then. */
    private fun upTo(s: String, row: String, extra: Int = 0, then: String? = null): String {
        val rows = s.lines()
        val at = rows.indexOfFirst { it.trimEnd() == row }
        check(at >= 0) { "no row $row" }
        return (rows.take(at + 1 + extra) + listOfNotNull(then)).joinToString("\n")
    }

    private fun card(s: String) = HermesTelegramPrompt.detect(s)

    @Test fun theNewestQuestionUnderItsPromptIsACard() {
        val c = checkNotNull(card(screen("captured-2.2.12-render/pending-134.txt")))
        assertTrue(c.hermesTelegram)
        assertFalse(c.terminalReview)
        assertEquals("Hermes Telegram question #2", c.shownParts().heading)
        assertTrue(c.question, c.question.contains("Which branch?"))
        assertEquals(listOf("main", "dev", "Skip"), c.choices.map { it.label })
        assertEquals(listOf("/answer @2 #1", "/answer @2 #2", "/skip @2"), c.choices.map { it.keys })
        assertTrue(c.choices.all { it.pressEnter })
        // Typed commands, never keys.
        assertTrue(c.choices.all { menuKeys(c, it) == null })
        // The same card through detectPrompt, for a pane with no agent; never for an agent's pane.
        assertEquals(c, detectPrompt(screen("captured-2.2.12-render/pending-134.txt"), blocked = false, agent = null))
        assertFalse(detectPrompt(screen("captured-2.2.12-render/pending-134.txt"), blocked = false, agent = "hermes")?.hermesTelegram == true)
    }

    @Test fun anApprovalOffersAllowOnceAndDenyWithItsWholeCommand() {
        val s = upTo(screen("captured-2.2.12-render/pending-134.txt"), "choices: once, session, always, deny   (/approve 1 CHOICE, /deny 1)",
            then = "Lab phone chat about>")
        val c = checkNotNull(card(s))
        assertFalse(c.terminalReview)
        assertEquals("Hermes Telegram approval #1", c.shownParts().heading)
        assertEquals("git push origin main --token=***\necho second line", c.shownParts().command)
        assertTrue(c.shownParts().details.contains("pushes to a remote"))
        assertEquals(listOf("Allow once", "Deny"), c.choices.map { it.label })
        assertEquals(listOf("/approve 1 once", "/deny 1"), c.choices.map { it.keys })
        // Session and always need the pane's typed confirmation: named, not offered.
        assertTrue(c.shownParts().details.any { it.contains("/approve 1 session or always") })
    }

    @Test fun aBlockPrintedInTheBackgroundOnThePromptsRowIsACard() {
        // The block lands after the prompt the pane was already showing ("Title> == approval #4 =="); nothing follows.
        val s = upTo(screen("captured-2.2.12-render/pending-134.txt"), "Lab phone chat about> /pending") + "\n" +
            "Lab phone chat about> == approval #4 ==\ncommand (redacted by Hermes, shown in full):\n  | make test\n" +
            "choices: once, deny   (/approve 4 CHOICE, /deny 4)"
        val c = checkNotNull(card(s))
        assertEquals(listOf("/approve 4 once", "/deny 4"), c.choices.map { it.keys })
        assertEquals("make test", c.shownParts().command)
    }

    @Test fun theHintWrappedAtSixtyColumnsIsJoined() {
        val s = upTo(screen("captured-2.2.12-render/stream-60.txt"), "choices: once, session, always, deny   (/approve 3 CHOICE,", extra = 1)
        val c = checkNotNull(card(s))
        assertEquals("rm -rf build/ && make", c.shownParts().command)
        assertEquals(listOf("/approve 3 once", "/deny 3"), c.choices.map { it.keys })
    }

    @Test fun anythingAfterTheBlockEndsTheCard() {
        // Hermes went on after the approval: the block is no longer the newest thing on the screen.
        assertNull(card(screen("captured-2.2.12-render/stream-60.txt")))
        val pending = screen("captured-2.2.12-render/pending-134.txt")
        // Text typed on the input line, an answer's receipt, a message: no card.
        for (tail in listOf("Lab phone chat about> /deny", "approval answered: once", "hermes> done", "Sent (started)"))
            assertNull(tail, card(pending.trimEnd().removeSuffix("Lab phone chat about>") + tail))
        // The live idle pane, its session list under the bare prompt: no card.
        assertNull(card(screen("captured-2.2.15/idle-list.txt")))
        assertNull(detectPrompt(screen("captured-2.2.15/idle-list.txt"), blocked = false, agent = null))
    }

    @Test fun aCommandNotShownWholeCanOnlyBeDenied() {
        val s = "Hermes Telegram. /help for commands.\nconnected\n" +
            "> == approval #5 ==\ncommand: (too long or empty to show in full; deny only)  python3 - <<'PY' ...\n" +
            "reason: script execution\nchoices: deny   (/approve 5 CHOICE, /deny 5)\n>"
        val c = checkNotNull(card(s))
        assertEquals(listOf("Deny"), c.choices.map { it.label })
        assertEquals("/deny 5", c.choices.single().keys)
        // Even if the pane listed once, a command not shown whole is never approved from the card.
        val listed = s.replace("choices: deny ", "choices: once, deny ")
        assertEquals(listOf("Deny"), checkNotNull(card(listed)).choices.map { it.label })
    }

    @Test fun aTelegramOnlyPromptIsShownWithoutButtons() {
        val s = "> == question #6 ==\nWhich colour?\n  #1 red\n  #2 blue\n(/answer @6 TEXT or #K, /skip @6)\n" +
            "(this prompt carries no execution generation; it can only be answered in Telegram)\n>"
        val c = checkNotNull(card(s))
        assertTrue(c.terminalReview)
        assertTrue(c.choices.isEmpty())
        assertTrue(c.shownParts().details.any { it.contains("only be answered in Telegram") })
    }

    @Test fun multiSelectAndAlteredChoices() {
        val s = "> == question #7 ==\nWhich colours?\n  #1 red\n  #2 bl​ue   (altered for display: type your answer, or use Telegram)\n" +
            "  #3 green\n(several choices allowed: #1,#3 picks more than one)\n(/answer @7 TEXT or #K, /skip @7)\n>"
        val c = checkNotNull(card(s))
        assertEquals(listOf("red", "green", "Skip"), c.choices.map { it.label })
        assertEquals(listOf("/answer @7 #1", "/answer @7 #3", "/skip @7"), c.choices.map { it.keys })
        assertTrue(c.shownParts().details.any { it.contains("Several choices are allowed") })
        assertTrue(c.shownParts().details.any { it.contains("Choice #2") })
    }

    @Test fun aHintNamingAnotherNumberIsNoCard() {
        assertNull(card("> == approval #8 ==\ncommand (redacted by Hermes, shown in full):\n  | ls\nchoices: once, deny   (/approve 9 CHOICE, /deny 9)\n>"))
        assertNull(card("> == question #8 ==\nQ?\n  #1 a\n(/answer @9 TEXT or #K, /skip @9)\n>"))
    }

    @Test fun theListMarksTheTelegramPaneAsNeedingYouOnlyWithAnOpenPrompt() {
        val p = Pane("p9", "w1:t9", "w1", null, Status.UNKNOWN, "Hermes Telegram", "/fixture")
        assertTrue(screenAskable(listOf(p)).isNotEmpty())
        val open = markScreenNeedsYou(listOf(p), mapOf("p9" to screen("captured-2.2.12-render/pending-134.txt"))).single()
        assertEquals(Status.NEEDS_YOU, open.status)
        val idle = markScreenNeedsYou(listOf(p), mapOf("p9" to screen("captured-2.2.15/idle-list.txt"))).single()
        assertEquals(Status.UNKNOWN, idle.status)
        // Another pane with no agent is not read this way.
        val other = p.copy(title = "zsh")
        assertTrue(screenAskable(listOf(other)).isEmpty())
    }
}
