package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sameRows
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.replacePreviewRow
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * hd236 (the user, 2026-12-26: Hermes "has a question it can't render and won't let me answer"):
 * after Show full command Hermes may STILL cut the command. The box then has FOUR options, no
 * Show full command row, no reason text, and the truncated line naming /logs or /debug.
 *
 * Screens are the hd2215 fixtures with the cut line swapped in: nothing is a real Hermes pane.
 * The literal truncated line is built with a unicode escape so the source carries no em dash.
 */
@RunWith(AndroidJUnit4::class)
class HermesApproval236Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val fourOptions = listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny")
    private val fiveOptions = fourOptions + "Show full command"
    private val threeOptions = listOf("Allow once", "Deny", "Show full command")

    private val row1 = "anna-agent-tasks.py list | rg -i"
    private val row2 = "\"open.*(vault|postupdate|asuna|stdio|hermes)\""
    private val showRow = "5. Show full command"

    /** Hermes's literal truncated line; the em dash is an escape so the source carries no U+2014. */
    private val cutLine = "\u2026 (command truncated \u2014 use /logs or /debug for full text)"
    private val oldCutLine = "… (choose Show full command)"

    private fun liveText() = checkNotNull(javaClass.getResource("/captures/hd2215-hermes-approval/hermes/live.txt")).readText()
    private fun threeRows() = checkNotNull(javaClass.getResource("/captures/hd2215/hermes/20-approval-try.txt")).readText()

    /** [s] with the preview row starting [start] replaced, the way Hermes cuts it. */
    private fun hidden(s: String, start: String, marker: String = oldCutLine) = replacePreviewRow(s, start, marker)

    /** The four-option box: the truncated line in place of the cut preview, no Show full command row. */
    private fun cutFour(s: String): String {
        val cut = replacePreviewRow(s, row2, cutLine)
        return cut.lines().filterNot { it.contains(showRow) }.joinToString("\n")
    }

    /** [s] with the cursor on row [k] of [names]. */
    private fun cursorAt(s: String, k: Int, names: List<String> = fiveOptions) =
        s.replace("❯ 1. Allow once", "  1. Allow once").replace("  $k. ${names[k - 1]}", "❯ $k. ${names[k - 1]}")

    /** [s] with every line right-padded to [width]: the same box, wide or narrow. */
    private fun padTo(s: String, width: Int) = s.lines().joinToString("\n") { it.padEnd(width) }

    /** [s] with the first command row replaced by [long], wrapped into two box rows. */
    private fun wrapped(s: String, long: String): String {
        val lines = s.lines().toMutableList()
        val i = lines.indexOfFirst { it.contains(row1) }
        check(i >= 0) { "no command row" }
        val width = lines[i].length
        val inner = { part: String -> "│ " + part.padEnd(width - 4) + " │" }
        val chunks = long.chunked(width - 4)
        lines[i] = inner(chunks[0])
        chunks.drop(1).forEachIndexed { n, part -> lines.add(i + 1 + n, inner(part)) }
        return lines.joinToString("\n")
    }

    private fun card(screen: String): Prompt? =
        detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(screen)), blocked = false, agent = "hermes")?.forCard()

    @Test fun theFourOptionCutBoxIsACardWithDenyAndAllowOnce() {
        for (k in 1..4) {
            val c = checkNotNull(card(cursorAt(cutFour(liveText()), k, fourOptions))) { "cursor $k" }
            assertFalse("cursor $k", c.terminalReview)
            assertEquals("cursor $k", listOf("Deny", "Allow once"), c.choices.map { it.label })
            assertEquals("cursor $k", "$k", c.selected)
            assertTrue("cursor $k question", c.question.contains("Dangerous Command") && c.question.contains("rg -i"))
            val notes = c.shownParts().details.joinToString("\n")
            assertTrue("cursor $k note", "Hermes shows only the first part of this command" in notes)
        }
    }

    @Test fun theCutCardWithholdsStandingApprovalsWithTheReason() {
        val c = checkNotNull(card(cutFour(liveText())))
        val notes = c.shownParts().details.joinToString("\n")
        assertTrue(notes, "withheld" in notes || "withhold" in notes)
        assertTrue(notes, c.choices.none { it.label == "Allow for this session" || it.label == "Add to permanent allowlist" })
    }

    @Test fun denyIsEnterAndAllowOnceMovesUpFromTheFourthRow() {
        val c = checkNotNull(card(cursorAt(cutFour(liveText()), 4, fourOptions)))
        assertEquals(listOf("enter"), menuKeys(c, c.choices.single { it.label == "Deny" }))
        assertEquals(listOf("up", "up", "up", "enter"), menuKeys(c, c.choices.single { it.label == "Allow once" }))
    }

    @Test fun wholeFiveThreeAndCutFormsKeepTheirOptions() {
        assertEquals(fiveOptions, checkNotNull(card(liveText())).choices.map { it.label })
        assertEquals(threeOptions, checkNotNull(card(threeRows())).choices.map { it.label })
        val cut3 = checkNotNull(card(hidden(threeRows(), "captures/hermes/work")))
        assertEquals(listOf("Deny", "Show full command"), cut3.choices.map { it.label })
    }

    @Test fun wrappedRowsAndWideAndNarrowPanesStillRead() {
        val long = "execute_code --some-very-long-argument-that-wraps-past-the-box " + "x".repeat(60)
        for (screen in listOf(wrapped(liveText(), long), padTo(liveText(), 160))) {
            val c = checkNotNull(card(screen))
            assertEquals(fiveOptions, c.choices.map { it.label })
        }
        val c = checkNotNull(card(wrapped(cutFour(liveText()), long)))
        assertEquals(listOf("Deny", "Allow once"), c.choices.map { it.label })
    }

    private fun shortRule() = liveText().lines().joinToString("\n") {
        if (it.startsWith("── ⠼")) "── ⠇ thinking... · 6m · ↓ 8.2k tok ── Example session #3 ─" else it
    }

    @Test fun aLongSessionTitleLeavesOnlyFiveRuleMarks() {
        assertEquals(card(liveText()), checkNotNull(card(shortRule())))
        val preview = hidden(shortRule(), row2)
        assertEquals(listOf("Deny", "Show full command"), checkNotNull(card(preview)).choices.map { it.label })
        assertTrue(sameRows(preview, preview.replace("⠇", "⠏"), preview.trimEnd().lines().size, "hermes"))
        assertEquals(card(cutFour(liveText())), checkNotNull(card(cutFour(shortRule()))))
    }

    @Test fun aHeldKeySurvivesOnlyClockAndSpinnerChangesOnTheSameApproval() {
        val shown = cutFour(shortRule())
        val tick = shown.replace("⠇", "⠏").replace("(86286s)", "(86279s)").replace("27m", "28m")
        val height = shown.trimEnd().lines().size
        assertFalse(sameRows(shown, tick, height, "other"))
        assertTrue(sameRows(shown, tick, height, "hermes"))
        assertFalse(sameRows(shown, tick, height + 1, "hermes"))
        assertFalse(sameRows(shown, tick.replace("rg -i", "other"), height, "hermes"))
        assertFalse(sameRows(shown, cursorAt(tick, 4, fourOptions), height, "hermes"))
        assertFalse(sameRows(shown, tick.replace("⚠ ❯", "⚠ ❯ draft"), height, "hermes"))
        assertFalse(sameRows(shown, tick.replace("#3", "#4"), height, "hermes"))
    }

    @Test fun onlyClockFieldsTickNeverTitleOrDirectory() {
        val shown = cutFour(shortRule()).replace("Example session #3", "Example · 2m · ↓ task")
            .replace("~/Documents/workspace", "~/work/◷ 2s · ⏱ 3m")
        fun matches(next: String) = sameRows(shown, next, shown.trimEnd().lines().size, "hermes")
        assertFalse(matches(shown.replace("Example · 2m", "Example · 3m")))
        assertFalse(matches(shown.replace("work/◷ 2s", "work/◷ 3s")))
        assertFalse(matches(shown.replace("⏱ 3m", "⏱ 4m")))
        assertTrue(matches(shown.replace("5m 47s", "5m 48s")))
        assertTrue(matches(shown.replace("6.8s", "7.1s").replace("6m · ↓", "7m · ↓")))
    }

    @Test fun aTickedCountdownDoesNotInvalidateTheCutCard() {
        val raw = cutFour(liveText())
        val c = checkNotNull(card(raw))
        assertEquals(c, card(raw.replace("(86286s)", "(86279s)")))
        val guard = cardGuardScreen(raw, c, "hermes")
        assertTrue(cardGuardScreenMatches(raw.replace("(86286s)", "(86279s)"), guard, "hermes"))
    }

    @Test fun anotherCommandOrAMovedMarkerRefusesTheCheck() {
        val raw = cutFour(liveText())
        val c = checkNotNull(card(raw))
        val guard = cardGuardScreen(raw, c, "hermes")
        assertFalse(cardGuardScreenMatches(raw.replace("rg -i", "yaml.dump"), guard, "hermes"))
        // Row 1 is where the marker already is: move it to Deny for a real refusal.
        assertFalse(cardGuardScreenMatches(cursorAt(cutFour(liveText()), 4, fourOptions), guard, "hermes"))
    }

    @Test fun aGoneBoxLeavesNoCard() {
        val gone = "some earlier output\n⚠ Approval: Terminal command preview: finished\n⚠ ❯"
        assertNull(card(gone))
    }

    /** hd236 point 2: an old four-option box higher up, with output under it, is not a live card. */
    @Test fun aCutBoxWithOutputBelowIsNoCard() {
        val buried = cursorAt(cutFour(liveText()), 4, fourOptions) + "\nsome output\nmore output\n⚠ ❯"
        assertNull(card(buried))
    }

    /** hd236 note 4.1: an old box with no marker on any row and output below it is no card either. */
    @Test fun aMarkerlessCutBoxWithOutputBelowIsNoCard() {
        val unmarked = cursorAt(cutFour(liveText()), 1, fourOptions).replace("❯", " ")
        val buried = unmarked + "\nsome output\nmore output\n⚠ ❯"
        assertNull(card(buried))
    }

    private fun fixture(screen: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("hermes", screen)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The screen once Hermes took the answer: the panel gone, the verdict line shown. */
    private fun answered(s: String, verdict: String): String {
        val rows = s.split("\n")
        val top = rows.indexOfLast { it.trimStart().startsWith("╭") }
        val hint = rows.indexOfLast { it.contains("to select, Enter to confirm") }
        check(top in 0 until hint) { "no panel" }
        val after = rows.take(top) + "⚠ Approval: Terminal command preview: anna-agent-tasks.py list | rg -i → $verdict"
        return after.joinToString("\n")
    }

    private fun SuccessiveCardAnswerTest.Fixture.tap(
        prompt: Prompt,
        label: String,
        said: MutableList<String>,
    ) {
        vm.answerChoice("p1", prompt, prompt.choices.single { it.label == label },
            target = checkNotNull(vm.cardTarget("p1")), feedback = { said += it })
        drainUntil { !vm.answerInFlight("p1") }
    }

    /** hd236 B: Hermes draws late in production; here the marker lands after two blank polls. */
    @Test fun slowRedrawWaitsForTheMarkerWithoutResendingKeys() {
        val start = cursorAt(cutFour(liveText()), 1, fourOptions)
        val moved = cursorAt(cutFour(liveText()), 4, fourOptions)
        fixture(start) {
            vm.hermesCutWaitTries = 6
            vm.hermesCutWaitPollMs = 10
            var waiting = false
            var polls = 0
            afterKeys = { keys ->
                when (keys) {
                    "down down down" -> {
                        waiting = true
                        null
                    }
                    "enter" -> answered(moved, "denied")
                    else -> null
                }
            }
            // The fixture spends the hook on every visible read: re-arm it for every poll.
            var rearm: (() -> Unit)? = null
            rearm = {
                if (waiting) { polls++; if (polls >= 3) frame = moved }
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            status(Status.DONE)
            readSelectedPane()
            val said = mutableListOf<String>()
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down", "enter"), sent)
            assertTrue("said=$said", said.joinToString().contains("Waiting for Hermes"))
        }
    }

    /** hd236 B: the marker never lands: no Enter, a note, and the terminal offer. Nothing is piled up. */
    @Test fun aMarkerThatNeverMovesSendsNothing() {
        fixture(cursorAt(cutFour(liveText()), 1, fourOptions)) {
            vm.hermesCutWaitTries = 3
            vm.hermesCutWaitPollMs = 10
            afterKeys = { _ -> null }
            status(Status.DONE)
            readSelectedPane()
            val said = mutableListOf<String>()
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down"), sent)
            assertTrue("said=$said", said.joinToString().contains("Open the terminal"))
        }
    }

    /**
     * hd236 H1 test a: cursor on Deny, Allow once confirmed, no redraw yet. A Deny tap then
     * sends no Enter from the stale screen: only after a read shows row 1 do the arrows go
     * back down, and Enter only after row 4 shows.
     */
    @Test fun denyRetargetsAWaitingAllowOnce() {
        val start = cursorAt(cutFour(liveText()), 4, fourOptions)
        val row1 = cursorAt(cutFour(liveText()), 1, fourOptions)
        val row4 = cursorAt(cutFour(liveText()), 4, fourOptions)
        fixture(start) {
            vm.hermesCutWaitTries = 8
            vm.hermesCutWaitPollMs = 10
            var waiting = false
            var polls = 0
            afterKeys = { keys ->
                when (keys) {
                    "up up up" -> {
                        waiting = true
                        null
                    }
                    "down down down" -> null
                    "enter" -> answered(row4, "denied")
                    else -> null
                }
            }
            // The fixture spends the hook on every visible read: re-arm it for every poll.
            var rearm: (() -> Unit)? = null
            rearm = {
                if (waiting) {
                    polls++
                    if (polls == 3) frame = row1 else if (polls == 6) frame = row4
                }
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            status(Status.DONE)
            readSelectedPane()
            val card = displayed()
            tap(card, "Allow once", mutableListOf())
            checkNotNull(vm.approveAllPending)
            vm.confirmApproveAll()
            drainUntil { sent.isNotEmpty() }
            vm.answerChoice("p1", card, card.choices.single { it.label == "Deny" },
                target = checkNotNull(vm.cardTarget("p1")), feedback = {})
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("up up up", "down down down", "enter"), sent)
        }
    }

    /**
     * hd236 H1 test b, as changed by note 4.2: the wait runs out with no redraw. A Deny tap on
     * the old screen resends the arrows once from the freshly read row, but still sends no
     * Enter: the wanted row is never freshly seen.
     */
    @Test fun tapAfterTimeoutSendsNoEnter() {
        fixture(cursorAt(cutFour(liveText()), 1, fourOptions)) {
            vm.hermesCutWaitTries = 3
            vm.hermesCutWaitPollMs = 10
            afterKeys = { _ -> null }
            status(Status.DONE)
            readSelectedPane()
            val card = displayed()
            tap(card, "Deny", mutableListOf())
            assertEquals(listOf("down down down"), sent)
            vm.answerChoice("p1", displayed(), displayed().choices.single { it.label == "Deny" },
                target = checkNotNull(vm.cardTarget("p1")), feedback = {})
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down down", "down down down"), sent)
        }
    }

    /**
     * hd236 H1 test c: the fake moves its own cursor with the arrows and draws late. Every
     * Enter must find the real cursor on the row the user tapped last.
     */
    @Test fun entersOnlyLandOnTheRowTappedLast() {
        val start = cursorAt(cutFour(liveText()), 4, fourOptions)
        val row1 = cursorAt(cutFour(liveText()), 1, fourOptions)
        val row4 = cursorAt(cutFour(liveText()), 4, fourOptions)
        fixture(start) {
            vm.hermesCutWaitTries = 10
            vm.hermesCutWaitPollMs = 10
            var real = 4
            var lastTap = 0
            var polls = 0
            val enters = mutableListOf<Int>()
            afterKeys = { keys ->
                when (keys) {
                    "up up up" -> {
                        real -= 3
                        null
                    }
                    "down down down" -> {
                        real += 3
                        null
                    }
                    "enter" -> {
                        enters += real
                        answered(if (lastTap == 1) row1 else row4, "ok")
                    }
                    else -> null
                }
            }
            // Drawn lags the real cursor: the frame follows it after four polls.
            var rearm: (() -> Unit)? = null
            rearm = {
                polls++
                if (polls % 4 == 0) frame = cursorAt(cutFour(liveText()), real, fourOptions)
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            status(Status.DONE)
            readSelectedPane()
            val card = displayed()
            tap(card, "Allow once", mutableListOf())
            checkNotNull(vm.approveAllPending)
            lastTap = 1
            vm.confirmApproveAll()
            drainUntil { sent.isNotEmpty() }
            lastTap = 4
            vm.answerChoice("p1", card, card.choices.single { it.label == "Deny" },
                target = checkNotNull(vm.cardTarget("p1")), feedback = {})
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf(4), enters)
        }
    }

    /**
     * hd236 H2 test d: one wait for each pane. A Deny tap during a waiting Deny joins it:
     * the arrows go once, Enter exactly once.
     */
    @Test fun denyDuringWaitingDenySendsOneEnter() {
        val start = cursorAt(cutFour(liveText()), 1, fourOptions)
        val moved = cursorAt(cutFour(liveText()), 4, fourOptions)
        fixture(start) {
            vm.hermesCutWaitTries = 6
            vm.hermesCutWaitPollMs = 10
            var waiting = false
            var polls = 0
            afterKeys = { keys ->
                when (keys) {
                    "down down down" -> {
                        waiting = true
                        null
                    }
                    "enter" -> answered(moved, "denied")
                    else -> null
                }
            }
            // The fixture spends the hook on every visible read: re-arm it for every poll.
            var rearm: (() -> Unit)? = null
            rearm = {
                if (waiting) { polls++; if (polls >= 3) frame = moved }
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            status(Status.DONE)
            readSelectedPane()
            val card = displayed()
            vm.answerChoice("p1", card, card.choices.single { it.label == "Deny" },
                target = checkNotNull(vm.cardTarget("p1")), feedback = {})
            drainUntil { sent.isNotEmpty() }
            vm.answerChoice("p1", card, card.choices.single { it.label == "Deny" },
                target = checkNotNull(vm.cardTarget("p1")), feedback = {})
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down down", "enter"), sent)
        }
    }

    /**
     * hd236 C: the command changes after the marker is seen but before Enter: the send check
     * fails, nothing goes, and the stale card says the question is different now.
     */
    @Test fun changedCommandBetweenTapAndEnterRefuses() {
        val start = cursorAt(cutFour(liveText()), 1, fourOptions)
        val moved = cursorAt(cutFour(liveText()), 4, fourOptions)
        val changed = moved.replace("rg -i", "yaml.dump")
        fixture(start) {
            vm.hermesCutWaitTries = 6
            vm.hermesCutWaitPollMs = 10
            var phase = 0
            afterKeys = { keys ->
                if (keys == "down down down") phase = 1
                null
            }
            // The fixture spends the hook on every visible read: re-arm it for every poll.
            var rearm: (() -> Unit)? = null
            rearm = {
                if (phase == 1) {
                    phase = 2
                    frame = moved
                }
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            // The command changes after the marker is seen, under the Enter's own check.
            beforeCheck = { if (phase == 2) { phase = 3; frame = changed } }
            status(Status.DONE)
            readSelectedPane()
            val said = mutableListOf<String>()
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down"), sent)
            assertTrue("carried=${vm.carriedChange}", (vm.carriedChange ?: "").contains("different now"))
        }
    }

    /** hd236 A: Allow once on a cut command asks once more; Confirm sends it after the redraw. */
    @Test fun allowOnceOnACutCommandAsksOnceMore() {
        val start = cursorAt(cutFour(liveText()), 4, fourOptions)
        val moved = cursorAt(cutFour(liveText()), 1, fourOptions)
        fixture(start) {
            vm.hermesCutWaitTries = 6
            vm.hermesCutWaitPollMs = 10
            var waiting = false
            var polls = 0
            afterKeys = { keys ->
                when (keys) {
                    "up up up" -> {
                        waiting = true
                        null
                    }
                    "enter" -> answered(moved, "allowed once")
                    else -> null
                }
            }
            // The fixture spends the hook on every visible read: re-arm it for every poll.
            var rearm: (() -> Unit)? = null
            rearm = {
                if (waiting) { polls++; if (polls >= 2) frame = moved }
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            status(Status.DONE)
            readSelectedPane()
            val card = displayed()
            tap(card, "Allow once", mutableListOf())
            assertTrue("sent=$sent", sent.isEmpty())
            val pending = checkNotNull(vm.approveAllPending)
            assertEquals("Allow once", pending.ask.label)
            vm.confirmApproveAll()
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("up up up", "enter"), sent)
        }
    }

    /**
     * hd236 point 1: a wait that times out keeps its outstanding row, but a new box with another
     * command starts a fresh wait: Deny moves and Enters instead of waiting on the old row.
     */
    @Test fun aNewBoxAfterATimeoutStartsAFreshWait() {
        val old = cursorAt(cutFour(liveText()), 1, fourOptions)
        val newBox = cutFour(liveText()).replace("rg -i", "yaml.dump")
        val fresh = cursorAt(newBox, 1, fourOptions)
        val freshMoved = cursorAt(newBox, 4, fourOptions)
        fixture(old) {
            vm.hermesCutWaitTries = 4
            vm.hermesCutWaitPollMs = 10
            var downs = 0
            afterKeys = { keys ->
                if (keys == "down down down") downs++
                if (keys == "enter") answered(if (downs >= 2) freshMoved else old, "denied")
                else null
            }
            // The fixture spends the hook on every visible read: re-arm it for every poll.
            var rearm: (() -> Unit)? = null
            rearm = {
                if (downs >= 2) frame = freshMoved
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            status(Status.DONE)
            readSelectedPane()
            val said = mutableListOf<String>()
            // First Deny: the marker never lands, the wait times out with row 4 outstanding.
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down"), sent)
            // A new box with another command: Deny moves again and Enters.
            frame = fresh
            readSelectedPane()
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down", "down down down", "enter"), sent)
        }
    }

    /**
     * hd236 note 4.2: Hermes drops the arrows and the wait runs its full time; the next tap on
     * the same box resends them from the freshly read row and Enters once.
     */
    @Test fun aTimedOutWaitResendsArrowsOnTheNextTap() {
        val start = cursorAt(cutFour(liveText()), 1, fourOptions)
        val moved = cursorAt(cutFour(liveText()), 4, fourOptions)
        fixture(start) {
            vm.hermesCutWaitTries = 3
            vm.hermesCutWaitPollMs = 10
            var downs = 0
            afterKeys = { keys ->
                if (keys == "down down down") downs++
                if (keys == "enter") answered(moved, "denied")
                else null
            }
            // The fixture spends the hook on every visible read: re-arm it for every poll.
            var rearm: (() -> Unit)? = null
            rearm = {
                if (downs >= 2) frame = moved
                afterGuardedVisibleRead = rearm
            }
            afterGuardedVisibleRead = rearm
            status(Status.DONE)
            readSelectedPane()
            val said = mutableListOf<String>()
            // Hermes drops the arrows: the marker never lands, the wait runs its full time.
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down"), sent)
            // The next tap on the same box resends the arrows from the freshly read row.
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down", "down down down", "enter"), sent)
            assertEquals(1, sent.count { it == "enter" })
        }
    }
}
