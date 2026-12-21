package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.herdr.LostEnter.Step
import com.billmongan.herdrdroid.herdr.LostEnter.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (card hd2215-auto-recover, the user 2026-12-04: "able to recover when panes are stuck automatically").
 * The decisions behind the automatic recoveries, on real screens: when a lost Enter may be pressed (only
 * on exactly the sent text, idle, with nothing open), when it never is, how a held message waits on, and
 * the Hermes reconnect schedule.
 */
class AutoRecover2215Test {
    private fun screen(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

    // Real captures: each agent's box holding "alpha beta gamma" (live probe, 2026-11-25), and the same box cleared.
    private val drafts = mapOf(
        "pi" to "/screens/pi/live-2026-11-25-probe/pi-draft.ansi",
        "muse" to "/screens/muse/live-2026-11-25-probe/muse-draft.ansi",
        "agy" to "/screens/agy/live-2026-11-25-probe/agy-draft.ansi",
        "vibe" to "/screens/vibe/live-2026-11-25-probe/vibe-draft.ansi",
        "opencode" to "/screens/opencode/live-2026-11-25-probe/oc-draft.ansi",
    )

    // Real Claude Code 2.1.336 screens (2.2.14 probe): the empty composer, and a live Ask.
    private val claudeEmpty = screen("/captures/claude-2214-composer/ordinary-after-cancel.txt").trimEnd()
    private val claudeAsk = screen("/captures/claude-2214-composer/question.txt").trimEnd()

    /** Derived from [claudeEmpty]: the sent text left on the composer row, as after a lost Enter. */
    private fun claudeLeft(text: String) = claudeEmpty.lines().joinToString("\n") { if (it == "❯") "❯ $text" else it }

    @Test fun theDerivedClaudeFrameReallyChangesOnlyTheComposerRow() {
        val left = claudeLeft("hello")
        assertEquals(claudeEmpty.lines().size, left.lines().size)
        assertEquals(1, claudeEmpty.lines().zip(left.lines()).count { (a, b) -> a != b })
        assertEquals("hello", paneDraftOf(left, "claude")?.text)
    }

    @Test fun exactlyTheSentTextLeftInAnIdleClaudeBoxMayBeSubmitted() {
        assertEquals(Verdict.SUBMIT, LostEnter.verdict("please run the tests", claudeLeft("please run the tests"), "claude", Status.IDLE))
        assertEquals(Verdict.SUBMIT, LostEnter.verdict("please run the tests", claudeLeft("please run the tests"), "claude", Status.DONE))
    }

    /** [text] as a box [columns] wide wraps it: words whole, one too long for a row cut, from the next row or ([fill]) from this one. */
    private fun wrapped(text: String, columns: Int, fill: Boolean): String {
        val rows = mutableListOf("")
        for (word in text.split(" ")) {
            var left = word
            val space = if (rows.last().isEmpty()) "" else " "
            if (rows.last().length + space.length + left.length <= columns) { rows[rows.lastIndex] += space + left; continue }
            if (fill && left.length > columns) (columns - rows.last().length - 1).let { rows[rows.lastIndex] += space + left.take(it); left = left.drop(it) }
            left.chunked(columns).forEach { rows += it }
        }
        return rows.joinToString("\n  ")
    }

    private val ownPaths = listOf(
        "Secret file: /home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d.txt",
        "Secret file: /home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d-a-label-of-some-length-for-the-key.txt",
        "/home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d.txt",
        "Attached file: /home/u/.herdrdroid/inbox/20260101-000000-0a1b2c3d.png",
        "look at this /home/u/.herdrdroid/inbox/20260101-000000-0a1b2c3d.png",
        "Attached file: /home/u/.herdrdroid/inbox/20260101-000000-0a1b2c3d.png what is this",
    )

    /** 2.2.20: a path the app typed is sent however the box wraps it: after the colon, or inside the path. */
    @Test fun aPathTheAppTypedIsSubmittedHoweverTheBoxWrapsIt() {
        for (text in ownPaths) for (columns in listOf(38, 78, 200)) for (fill in listOf(false, true)) {
            val screen = claudeLeft(wrapped(text, columns, fill))
            assertEquals("$columns $fill $text", Verdict.SUBMIT, LostEnter.verdict(text, screen, "claude", Status.IDLE))
        }
    }

    @Test fun onlyThatVeryPathIsSubmitted() {
        val text = ownPaths[0]
        val other = text.replace("0a1b2c3d", "0a1b2c3e")
        assertEquals(Verdict.OTHER_TEXT, LostEnter.verdict(text, claudeLeft(wrapped(other, 38, false)), "claude", Status.IDLE))
        assertEquals(Verdict.OTHER_TEXT, LostEnter.verdict(text, claudeLeft(wrapped("$text and more", 38, false)), "claude", Status.IDLE))
        val endsInASlashWord = "${ownPaths[3]} or is it /mod"
        assertEquals(Verdict.BLOCKED, LostEnter.verdict(endsInASlashWord, claudeLeft(wrapped(endsInASlashWord, 78, false)), "claude", Status.IDLE))
        assertEquals(Verdict.BLOCKED, LostEnter.verdict("look in /tmp/notes.txt", claudeLeft("look in /tmp/notes.txt"), "claude", Status.IDLE))
    }

    @Test fun aBusyAgentIsWaitedOnNeverSubmitted() {
        assertEquals(Verdict.WAIT, LostEnter.verdict("please run the tests", claudeLeft("please run the tests"), "claude", Status.WORKING))
        // Real Codex capture: a follow-up typed while Codex works ("tab to queue message"): never Enter.
        val busy = screen("/screens/codex/live-2026-11-26-busy/draft.ansi")
        val box = checkNotNull(paneDraftOf(busy, "codex")).text
        assertEquals(Verdict.WAIT, LostEnter.verdict(box, busy, "codex", Status.WORKING))
    }

    @Test fun otherTextInTheBoxIsNeverTouched() {
        assertEquals(Verdict.OTHER_TEXT, LostEnter.verdict("please run the tests", claudeLeft("something Bill typed"), "claude", Status.IDLE))
        // A longer or shorter text is other text too: only an exact match counts.
        assertEquals(Verdict.OTHER_TEXT, LostEnter.verdict("please run", claudeLeft("please run the tests"), "claude", Status.IDLE))
        assertEquals(Verdict.OTHER_TEXT, LostEnter.verdict("please run the tests now", claudeLeft("please run the tests"), "claude", Status.IDLE))
    }

    @Test fun anEmptyBoxMeansTheMessageWentInOrNeverArrived() {
        assertEquals(Verdict.EMPTY, LostEnter.verdict("please run the tests", claudeEmpty, "claude", Status.IDLE))
    }

    @Test fun anOpenQuestionBlocksEverything() {
        assertEquals(Verdict.BLOCKED, LostEnter.verdict("1", claudeAsk, "claude", Status.NEEDS_YOU))
        assertEquals(Verdict.BLOCKED, LostEnter.verdict("1", claudeAsk, "claude", Status.IDLE))
    }

    @Test fun anUnreadableScreenIsALookAgainNotAVerdict() {
        assertEquals(Verdict.WAIT, LostEnter.verdict("hello", null, "claude", Status.IDLE))
        assertEquals(Verdict.WAIT, LostEnter.verdict("hello", "   ", "claude", Status.IDLE))
    }

    @Test fun realDraftCapturesFromFiveAgentsSubmitOnlyTheirOwnText() {
        for ((agent, path) in drafts) {
            val draft = screen(path)
            val box = paneDraftOf(draft, agent)?.text
            assertEquals("$agent: the captured box", "alpha beta gamma", box?.trim())
            assertEquals(agent, Verdict.SUBMIT, LostEnter.verdict("alpha beta gamma", draft, agent, Status.IDLE))
            assertEquals(agent, Verdict.OTHER_TEXT, LostEnter.verdict("alpha beta", draft, agent, Status.IDLE))
            assertEquals(agent, Verdict.WAIT, LostEnter.verdict("alpha beta gamma", draft, agent, Status.WORKING))
            val cleared = screen(path.replace("-draft.ansi", "-draft-cleared.ansi"))
            assertEquals("$agent cleared", Verdict.EMPTY, LostEnter.verdict("alpha beta gamma", cleared, agent, Status.IDLE))
        }
    }

    @Test fun wrappedTextStillMatchesButWordsMustAgree() {
        assertTrue(LostEnter.same("one two  three", " one\ntwo three "))
        assertFalse(LostEnter.same("one two three", "one two three four"))
        assertFalse(LostEnter.same("", ""))
    }

    @Test fun commandsAndHugeTextAreNeverWatched() {
        assertFalse(LostEnter.eligible("/model opus"))
        assertFalse(LostEnter.eligible("  !ls"))
        assertFalse(LostEnter.eligible("   "))
        assertFalse(LostEnter.eligible("x".repeat(LostEnter.MAX_CHARS + 1)))
        assertTrue(LostEnter.eligible("please run the tests"))
    }

    @Test fun enterGoesOnlyAfterTwoMatchingLooksInARow() {
        val w = LostEnter.Watch("hi there")
        assertEquals(Step.LookAgain, w.next(Verdict.SUBMIT, "hi there"))
        assertEquals(Step.Press("hi there"), w.next(Verdict.SUBMIT, "hi there"))
        assertTrue(w.pressed)
        // Never a second Enter, whatever the next read says.
        assertTrue(w.next(Verdict.SUBMIT, "hi there") is Step.Stop)
    }

    @Test fun aBusyLookInBetweenStartsTheCountAgain() {
        val w = LostEnter.Watch("hi there")
        assertEquals(Step.LookAgain, w.next(Verdict.SUBMIT, "hi there"))
        assertEquals(Step.LookAgain, w.next(Verdict.WAIT, "hi there"))
        assertEquals(Step.LookAgain, w.next(Verdict.SUBMIT, "hi there"))
        assertEquals(Step.Press("hi there"), w.next(Verdict.SUBMIT, "hi there"))
    }

    @Test fun anyOtherTextDialogOrEmptyBoxEndsTheWatchWithoutAKey() {
        for (v in listOf(Verdict.EMPTY, Verdict.OTHER_TEXT, Verdict.BLOCKED)) {
            val w = LostEnter.Watch("hi there")
            assertEquals(Step.LookAgain, w.next(Verdict.SUBMIT, "hi there"))
            assertTrue(v.name, w.next(v, null) is Step.Stop)
            assertFalse(v.name, w.pressed)
        }
    }

    @Test fun aWatchThatNeverSettlesStopsAfterItsLooks() {
        val w = LostEnter.Watch("hi there", maxLooks = 3)
        assertEquals(Step.LookAgain, w.next(Verdict.WAIT, "hi there"))
        assertEquals(Step.LookAgain, w.next(Verdict.WAIT, "hi there"))
        assertTrue(w.next(Verdict.WAIT, "hi there") is Step.Stop)
        assertFalse(w.pressed)
    }

    @Test fun aHeldMessageWaitsOnForAboutHalfAnHourThenIsReported() {
        assertTrue((1 until HeldRearm.MAX_ROUNDS).all { HeldRearm.again(it) })
        assertFalse(HeldRearm.again(HeldRearm.MAX_ROUNDS))
        assertEquals(2_000L, HeldRearm.everyMs(1))
        assertEquals(5_000L, HeldRearm.everyMs(2))
        assertTrue(HeldRearm.gaveUp("Claude", "a question is open in it").contains("for 30 minutes"))
        assertFalse(HeldRearm.waitingNote("Claude", "x").contains("\u2014"))
    }

    @Test fun theHermesReconnectScheduleGrowsAndEnds() {
        val d = AutoReconnect.PRODUCTION
        assertTrue(d.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(d.sum() in 120_000L..600_000L)
        assertTrue(AutoReconnect.gaveUp(d.size, "closed").contains("Tap Reconnect"))
    }
}
