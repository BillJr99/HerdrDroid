package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-04: "it won't let me answer questions in the question card I can click approve but
 * it just comes back up again with the same question ... I have to go to terminal View and hit enter there";
 * "Vibe shows Idle even though it has a question card open and should be Yellow Blocked"). Real Vibe 3.2.1
 * captures (captures/hd2215-submit/vibe): two reads of a live permission dialog a second apart (only the
 * spinner over it changed), and a throwaway probe's dialog before and after the app's own keys (Enter on
 * "Allow once", Esc for "Deny"), each of which answered it at the computer.
 */
class CardSubmit2215Test {
    private fun screen(n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215-submit/vibe/$n.ansi")) { n }.readText()

    /** The card as the app reads a Vibe pane before an answer (styles kept, [sanitizeLivePaneText]). */
    private fun card(raw: String, blocked: Boolean = true) = detectPrompt(sanitizeLivePaneText(raw), blocked, "vibe")

    private fun Prompt.choice(label: String) = choices.single { it.label.startsWith(label) }

    // The cause: the styled read's highlight copy dropped the dialog's rows, so the guard compared the whole
    // screen, and the spinner over the dialog changes every frame: the check refused every answer.
    @Test fun vibeCardKeepsItsDialogRowsSoTheSpinnerNeverRefusesTheAnswer() {
        val a = screen("live-dialog-1")
        val b = screen("live-dialog-2")
        assertTrue("the two reads differ (the spinner)", a != b)
        assertFalse("the whole screen did change", cardScreenDigest(a, "vibe") == cardScreenDigest(b, "vibe"))
        for (blocked in listOf(true, false)) {
            val p = checkNotNull(card(a, blocked))
            assertNotNull("dialog rows kept (blocked=$blocked)", p.dialogRows)
            assertNotNull("the guard reads the dialog's rows", cardRegion(a, p))
            assertTrue("the next frame still matches the guard", cardGuardScreenMatches(b, cardGuardScreen(a, p, "vibe"), "vibe"))
        }
        val probe = screen("probe-allow-once-before")
        val p = checkNotNull(card(probe))
        assertNotNull(cardRegion(probe, p))
        // A changed dialog row still refuses: the command is part of the guard.
        val changed = probe.replace("probe1", "probe2")
        assertTrue(stripAnsi(changed).lines().any { it.startsWith("│ echo probe2 > out1.txt") })
        assertFalse(cardGuardScreenMatches(changed, cardGuardScreen(probe, p, "vibe"), "vibe"))
    }

    // The keys the app sends are the ones that answered the probe: Enter on the highlighted "Allow once",
    // Esc for "Deny" (Vibe's footer: "Esc reject").
    @Test fun vibeAllowOnceIsEnterAndDenyIsEsc() {
        for (n in listOf("probe-allow-once-before", "probe-deny-before", "live-dialog-1")) {
            val p = checkNotNull(card(screen(n))) { n }
            assertEquals(n, "1", p.selected)
            assertEquals(n, listOf("enter"), menuKeys(p, p.choice("Allow once")))
            assertEquals(n, listOf("esc"), menuKeys(p, p.choice("Deny")))
            assertEquals(n, listOf("down", "enter"), menuKeys(p, p.choice("Allow for remainder")))
        }
        // After the keys the dialog is gone in both probes.
        assertNull(card(screen("probe-allow-once-after")))
        assertNull(card(screen("probe-deny-after")))
    }

    @Test fun receiptGoneAfterTheProbesAnswers() {
        val before = screen("probe-allow-once-before")
        val p = checkNotNull(card(before))
        val after = screen("probe-allow-once-after")
        assertEquals(SubmitReceipt.GONE, submitReceipt(before, after, p, card(after), p.choice("Allow once"), listOf("enter")))
        val dBefore = screen("probe-deny-before")
        val d = checkNotNull(card(dBefore))
        val dAfter = screen("probe-deny-after")
        assertEquals(SubmitReceipt.GONE, submitReceipt(dBefore, dAfter, d, card(dAfter), d.choice("Deny"), listOf("esc")))
    }

    // The user's case: the keys went in but the very same dialog still shows, its highlight on the chosen row,
    // nothing else changed (the spinner may tick): the Enter was lost. On an approval the app says so and presses nothing
    // by itself (2.2.32).
    @Test fun aLostEnterOnAnApprovalIsWaiting() {
        val before = screen("live-dialog-1")
        val p = checkNotNull(card(before))
        val allow = p.choice("Allow once")
        val after = screen("live-dialog-2")
        assertEquals(SubmitReceipt.WAITING, submitReceipt(before, after, p, card(after), allow, listOf("enter")))
        assertEquals(SubmitReceipt.WAITING, submitReceipt(before, before, p, card(before), allow, listOf("enter")))
    }

    @Test fun anythingElseStillShowingIsWaitingAndNothingMoreIsPressed() {
        val before = screen("live-dialog-1")
        val p = checkNotNull(card(before))
        // Deny went as Esc: Esc is not Enter, nothing more is pressed whatever shows.
        assertEquals(SubmitReceipt.WAITING, submitReceipt(before, before, p, card(before), p.choice("Deny"), listOf("esc")))
        // The answer moved the highlight to row 2, but row 1 still shows highlighted: not the chosen option.
        val second = p.choice("Allow for remainder")
        assertEquals(SubmitReceipt.WAITING, submitReceipt(before, before, p, card(before), second, listOf("down", "enter")))
        // Something above the dialog changed (new output) while the same question shows (2.2.32): it may be the
        // same prompt or the next one like it, so nothing is pressed and nothing is claimed.
        val newer = before.replace("Ran 11 commands, read 1 file, thought", "Ran 12 commands, read 1 file, thought")
        assertTrue(newer != before)
        assertEquals(SubmitReceipt.UNSURE, submitReceipt(before, newer, p, card(newer), p.choice("Allow once"), listOf("enter")))
        // Another question in its place is not this one: gone, nothing pressed.
        val other = before.replace("Zsh equals expansion, redirection", "redirection")
        assertEquals(SubmitReceipt.GONE, submitReceipt(before, other, p, card(other), p.choice("Allow once"), listOf("enter")))
    }

    @Test fun onlyAPlainMenuAnsweredWithEnterIsEverRetried() {
        val p = checkNotNull(card(screen("live-dialog-1")))
        val allow = p.choice("Allow once")
        assertFalse("an approval", submitRetryEligible(p, allow, listOf("enter")))
        assertFalse("a row that refuses", submitRetryEligible(p.copy(copilotAsk = true), allow, listOf("enter")))
        val q = p.copy(copilotAsk = true, choices = p.choices.filterNot { isRefusalLabel(it.label) })
        assertTrue(submitRetryEligible(q, allow, listOf("enter")))
        assertTrue(submitRetryEligible(q.copy(copilotAsk = false, claudeAsk = true), allow, listOf("enter")))
        assertFalse(submitRetryEligible(q, allow, listOf("esc")))
        assertFalse(submitRetryEligible(q, allow, null))
        assertFalse(submitRetryEligible(q.copy(multi = true), allow, listOf("enter")))
        assertFalse(submitRetryEligible(q, Choice("Something else", "9", false), listOf("enter")))
    }

    // Status: herdr called the live Vibe pane "done" with this dialog open; the app shows it as needing you.
    @Test fun vibeWithAnOpenDialogShowsAsNeedingYou() {
        assertEquals("an approval dialog is open", vibeNeedsYouReason(screen("live-dialog-1")))
        assertEquals("an approval dialog is open", vibeNeedsYouReason(screen("probe-deny-before")))
        assertNull(vibeNeedsYouReason(screen("probe-allow-once-after")))
        assertNull(vibeNeedsYouReason(screen("probe-deny-after")))
        val q = checkNotNull(javaClass.getResource("/captures/hd2214-keys/vibe/02-question.ansi")).readText()
        assertEquals("a question dialog is open", vibeNeedsYouReason(q))
        val pane = Pane("w1:p1", "w1:t1", "w1", "vibe", Status.DONE, "Vibe", "/w")
        for (st in listOf(Status.DONE, Status.IDLE, Status.WORKING)) {
            val open = markScreenNeedsYou(listOf(pane.copy(status = st)), mapOf(pane.id to screen("live-dialog-1"))).single()
            assertEquals(Status.NEEDS_YOU, open.status)
            val gone = markScreenNeedsYou(listOf(pane.copy(status = st)), mapOf(pane.id to screen("probe-allow-once-after"))).single()
            assertEquals("back to herdr's status once the dialog is gone", st, gone.status)
        }
        assertNotNull(screenWakeRegex("vibe"))
        assertTrue(Regex(screenWakeRegex("vibe")!!.removePrefix("(?m)"), RegexOption.MULTILINE).containsMatchIn(stripAnsi(screen("live-dialog-1"))))
    }

    // An answered dialog left above newer output is not open.
    @Test fun vibeDialogAboveNewerOutputIsNotOpen() {
        val open = stripAnsi(screen("live-dialog-1")).trimEnd()
        assertTrue(vibeLiveDialogAtBottom(open))
        assertFalse(vibeLiveDialogAtBottom("$open\n⏵ Ran 1 command\n> \nfooter"))
    }

    // Oh My Pi's tool approval box: herdr can call omp working while its tool waits on the box.
    @Test fun ompApprovalBoxShowsAsNeedingYou() {
        val box = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-28-approval/lab-bash-approval.ansi")).readText()
        assertEquals("a tool approval is open", extraScreenNeedsYouReason(box, "omp"))
        assertTrue(Regex(screenWakeRegex("omp")!!.removePrefix("(?m)"), RegexOption.MULTILINE).containsMatchIn(stripAnsi(box)))
        val pane = Pane("w1:p2", "w1:t2", "w1", "omp", Status.WORKING, "omp", "/w")
        val marked = markScreenNeedsYou(listOf(pane), mapOf(pane.id to box)).single()
        assertEquals(Status.NEEDS_YOU, marked.status)
        assertEquals("sends keep herdr's status", Status.WORKING, marked.screenNeedsYouFrom)
        assertNull(extraScreenNeedsYouReason("just some output\n> ", "omp"))
    }
}
