package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.2: a message is called queued only while the agent's live screen shows that the agent holds it. Invented screens, but for the named captures. */
class AgentQueue232Test {
    private val rule = "─".repeat(60)
    private val hint = "Press up to edit queued messages"
    private fun claude(above: String, box: String = "", footer: String = "esc to interrupt") =
        "● Earlier reply.\n\n$above\n\n$rule\n❯ $box\n$rule\n  $footer"
    private fun queued(text: String) = "❯ $text\n  ⎿  Queued · ctrl+enter to send now"
    private fun res(path: String) = checkNotNull(javaClass.getResource("/screens/claude/$path")).readText()

    @Test fun aMessageThatClaudeHoldsIsQueued() {
        assertTrue(claudeHoldsNow(claude(queued("run the tests"), hint), "run the tests"))
        assertTrue("wrapped", claudeHoldsNow(claude(queued("run the\n  tests"), hint), "run the tests"))
        assertTrue("typed text hides the hint", claudeHoldsNow(claude(queued("run the tests"), "a draft"), "run the tests"))
        assertTrue("the spinner stands under it", claudeHoldsNow(claude(queued("run the tests") + "\n\n✶ Crafting… (11s)\n  ⎿  Tip: a tip", hint), "run the tests"))
        assertTrue(claudeHoldsNow(res("captured-2.1.334-queued/queued-while-writing.ansi"), "queued: then summarize it in one line"))
    }

    @Test fun aMessageThatClaudeTookIsNot() {
        assertFalse(claudeHoldsNow(claude("❯ run the tests\n\n✶ Crafting… (1s)"), "run the tests"))
        assertFalse("another one waits", claudeHoldsNow(claude(queued("then lint"), hint), "run the tests"))
        assertFalse(claudeHoldsNow("", "run the tests"))
    }

    @Test fun theHintInOldRowsOrInTheChatIsNoProof() {
        assertFalse(claudeHoldsNow(claude("❯ $hint\n\n● The box says \"$hint\"."), "run the tests"))
    }

    @Test fun aQueuedRowQuotedInTheChatIsNoProof() {
        val quoted = claude(queued("run the tests") + "\n\n● That row means that it waits.")
        assertFalse(claudeHoldsNow(quoted, "run the tests"))
        assertFalse(claudeQueueRunning(quoted))
        assertTrue(claudeSendNowOffer(quoted, null, false) is ClaudeOffer.Refused)
    }

    @Test fun aSentPromptIsNotMutedAsAQueuedOneIs() {
        val e = "\u001B"
        assertFalse(claudeHoldsNow(claude("$e[1m❯ $e[0mrun the tests\n  ⎿  Queued · ctrl+enter to send now"), "run the tests"))
    }

    @Test fun otherAgentsSayItInTheirOwnWords() {
        val end = "\n\n› Ask for anything\n  model · 50% left"
        assertTrue(agentHoldsNow("codex", "• Working (3s)\n\n• Queued follow-up inputs\n  ↳ run the tests$end", "run the tests"))
        assertTrue(agentHoldsNow("pi", "Working...\nSteering: run the tests\n↳ alt+up to edit", "run the tests"))
        assertTrue(agentHoldsNow("omp", "Follow-up: run the tests\n> ", "run the tests"))
        assertTrue(agentHoldsNow("muse", "◆ Queued input · ↑ to edit\n  └ run the tests\n> ", "run the tests"))
        assertTrue(agentHoldsNow("kiro", "◇ 1 message queued\n> ", "run the tests"))
        assertFalse(agentHoldsNow("codex", "• Queued follow-up inputs\n  ↳ then lint$end", "run the tests"))
        assertFalse(agentHoldsNow("codex", "› run the tests\n\n• Working (3s)$end", "run the tests"))
        assertFalse("no words of its own are known", agentHoldsNow("grok", "❯ run the tests", "run the tests"))
        assertFalse(agentHoldsNow("pi", "", "run the tests"))
    }

    @Test fun theNoteSaysOnlyWhatIsProven() {
        assertEquals("Sent to Claude · not in its chat yet", sentNote("Claude", 0, 2))
        assertEquals("1 of 2 queued in Claude · it reads queued messages when its current step ends", sentNote("Claude", 1, 2))
        assertEquals("Queued in Claude · it reads these when its current step ends", sentNote("Claude", 2, 2))
    }

    @Test fun joinedMessagesAreFoundByWholeLines() {
        assertTrue(joinedIn("run the tests\n\nthen lint", "then lint"))
        assertTrue(joinedIn("one\n\ntwo\n three\n\nfour", "two\nthree"))
        assertFalse(joinedIn("do not run the tests\nyet", "run the tests"))
        assertFalse(joinedIn("run the tests", "run the tests\nthen lint"))
        assertFalse(joinedIn("anything\nat all", " "))
    }
}
