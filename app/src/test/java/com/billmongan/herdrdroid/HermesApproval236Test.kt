package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.cardGuardScreenMatches
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd236 (the user, 2026-12-26: Hermes "has a question it can't render and won't let me answer"):
 * after Show full command Hermes may STILL cut the command. The box then has FOUR options, no
 * Show full command row, no reason text, and a cut line the app does not know:
 *
 *   … (command truncated — use /logs or /debug for full text)
 *
 * All screens here are made up. Nothing is a real Hermes pane.
 */
@RunWith(AndroidJUnit4::class)
class HermesApproval236Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val fourOptions = listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny")
    private val fiveOptions = fourOptions + "Show full command"
    private val threeOptions = listOf("Allow once", "Deny", "Show full command")

    private val command = listOf("execute_code <<'PY'", "import json", "print(json.dumps([1,2,3]))")
    private val cutLine = "… (command truncated — use /logs or /debug for full text)"
    private val oldCutLine = "… (choose Show full command)"

    /** A made-up Dangerous Command box. Wraps [command] to [width]; the marker sits on [cursor]. */
    private fun box(
        command: List<String> = this.command,
        cut: String? = cutLine,
        options: List<String> = fourOptions,
        cursor: Int = 4,
        width: Int = 68,
        countdown: String = "84966s",
    ): String {
        val inner = width - 4
        fun wrap(s: String): List<String> {
            if (s.length <= inner) return listOf(s)
            val out = mutableListOf<String>()
            var rest = s
            while (rest.length > inner) { out += rest.take(inner); rest = rest.drop(inner) }
            out += rest
            return out
        }
        val rows = mutableListOf("⚠️  Dangerous Command")
        command.forEach { rows += wrap(it) }
        if (cut != null) rows += wrap(cut)
        options.forEachIndexed { i, label -> rows += "${if (i + 1 == cursor) "❯" else " "} ${i + 1}. $label" }
        val top = "╭" + "─".repeat(width - 2) + "╮"
        val bottom = "╰" + "─".repeat(width - 2) + "╯"
        val body = rows.joinToString("\n") { "│ " + it.padEnd(inner) + " │" }
        return (listOf(top, body, bottom, "", "  ↑/↓ to select, Enter to confirm  ($countdown)",
            "── ⠙ 💻 some tool row · 30m · ↓ 12.9k tok ─", "⚠ ❯")).joinToString("\n")
    }

    private fun card(screen: String): Prompt? =
        detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(screen)), blocked = false, agent = "hermes")?.forCard()

    @Test fun theFourOptionCutBoxIsACardWithDenyAndAllowOnce() {
        for (cursor in 1..4) {
            val c = assertNotNull("cursor $cursor", card(box(cursor = cursor)))
            assertFalse("cursor $cursor", c.terminalReview)
            assertEquals("cursor $cursor", listOf("Deny", "Allow once"), c.choices.map { it.label })
            assertEquals("cursor $cursor", "$cursor", c.selected)
            assertTrue("cursor $cursor question", c.question.contains("Dangerous Command") && c.question.contains("json.dumps"))
            val notes = c.shownParts().details.joinToString("\n")
            assertTrue("cursor $cursor note", "Hermes shows only the first part of this command" in notes)
        }
    }

    @Test fun theCutCardWithholdsStandingApprovalsWithTheReason() {
        val c = assertNotNull(card(box()))
        val notes = c.shownParts().details.joinToString("\n")
        assertTrue(notes, "withheld" in notes || "withhold" in notes)
        assertTrue(notes, c.choices.none { it.label == "Allow for this session" || it.label == "Add to permanent allowlist" })
    }

    @Test fun denyIsEnterAndAllowOnceMovesUpFromTheFourthRow() {
        val c = assertNotNull(card(box(cursor = 4)))
        assertEquals(listOf("enter"), menuKeys(c, c.choices.single { it.label == "Deny" }))
        assertEquals(listOf("up", "up", "up", "enter"), menuKeys(c, c.choices.single { it.label == "Allow once" }))
    }

    @Test fun wholeFiveThreeAndCutFormsKeepTheirOptions() {
        assertEquals(fiveOptions, assertNotNull(card(box(cut = null, options = fiveOptions))).choices.map { it.label })
        assertEquals(threeOptions, assertNotNull(card(box(cut = null, options = threeOptions))).choices.map { it.label })
        val cut3 = assertNotNull(card(box(cut = oldCutLine, options = threeOptions)))
        assertEquals(listOf("Deny", "Show full command"), cut3.choices.map { it.label })
    }

    @Test fun wrappedRowsAndNarrowPanesStillRead() {
        val long = listOf("execute_code <<'PY' --some-very-long-argument-that-wraps " + "x".repeat(60), "print(1)")
        for (width in listOf(68, 40)) {
            val c = assertNotNull("width $width", card(box(command = long, width = width)))
            assertEquals("width $width", listOf("Deny", "Allow once"), c.choices.map { it.label })
        }
    }

    @Test fun aTickedCountdownDoesNotInvalidateTheCutCard() {
        val raw = box()
        val c = assertNotNull(card(raw))
        assertEquals(c, card(raw.replace("(84966s)", "(84959s)")))
        val guard = cardGuardScreen(raw, c, "hermes")
        assertTrue(cardGuardScreenMatches(raw.replace("(84966s)", "(84959s)"), guard, "hermes"))
    }

    @Test fun anotherCommandOrAMovedMarkerRefusesTheCheck() {
        val raw = box()
        val c = assertNotNull(card(raw))
        val guard = cardGuardScreen(raw, c, "hermes")
        assertFalse(cardGuardScreenMatches(raw.replace("json.dumps", "os.system"), guard, "hermes"))
        assertFalse(cardGuardScreenMatches(box(cursor = 1), guard, "hermes"))
    }

    @Test fun aGoneBoxLeavesNoCard() {
        val gone = "some earlier output\n⚠ Approval: Terminal command preview: finished\n⚠ ❯"
        assertNull(card(gone))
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
        val after = rows.take(top) + "⚠ Approval: Terminal command preview: $verdict"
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
        val start = box(cursor = 1)
        val moved = box(cursor = 4)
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
            afterGuardedVisibleRead = { if (waiting) { polls++; if (polls >= 3) frame = moved } }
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
        fixture(box(cursor = 1)) {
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

    /** hd236 D: while Hermes has not redrawn, a second Deny tap ends the first wait and goes through. */
    @Test fun denySupersedesADenyStillWaitingForItsRedraw() {
        fixture(box(cursor = 1)) {
            vm.hermesCutWaitTries = 60
            vm.hermesCutWaitPollMs = 10
            afterKeys = { _ -> null }
            status(Status.DONE)
            readSelectedPane()
            val card = displayed()
            val firstSaid = mutableListOf<String>()
            vm.answerChoice("p1", card, card.choices.single { it.label == "Deny" },
                target = checkNotNull(vm.cardTarget("p1")), feedback = { firstSaid += it })
            drainUntil { sent.isNotEmpty() }
            val denySaid = mutableListOf<String>()
            vm.answerChoice("p1", card, card.choices.single { it.label == "Deny" },
                target = checkNotNull(vm.cardTarget("p1")), feedback = { denySaid += it })
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(listOf("down down down", "down down down"), sent)
            assertTrue("first=$firstSaid", firstSaid.joinToString().contains("Waiting for Hermes"))
            assertTrue("deny=$denySaid", denySaid.none { "lane" in it || "busy" in it })
        }
    }

    /**
     * hd236 C: the command changes after the marker is seen but before Enter: the send check
     * fails, nothing goes, and the stale card says the question is different now.
     */
    @Test fun changedCommandBetweenTapAndEnterRefuses() {
        val start = box(cursor = 1)
        val moved = box(cursor = 4)
        val changed = box(cursor = 4, command = listOf("execute_code <<'PY'", "import json", "print(os.system('x'))"))
        fixture(start) {
            vm.hermesCutWaitTries = 6
            vm.hermesCutWaitPollMs = 10
            var phase = 0
            afterKeys = { keys ->
                if (keys == "down down down") phase = 1
                null
            }
            afterGuardedVisibleRead = {
                if (phase == 1) {
                    phase = 2
                    frame = moved
                } else if (phase == 2 && frame == moved) {
                    phase = 3
                    frame = changed
                }
            }
            status(Status.DONE)
            readSelectedPane()
            val said = mutableListOf<String>()
            tap(displayed(), "Deny", said)
            assertEquals(listOf("down down down"), sent)
            assertTrue("said=$said", said.joinToString().contains("different now"))
        }
    }

    /** hd236 A: Allow once on a cut command asks once more; Confirm sends it after the redraw. */
    @Test fun allowOnceOnACutCommandAsksOnceMore() {
        val start = box(cursor = 4)
        val moved = box(cursor = 1)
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
            afterGuardedVisibleRead = { if (waiting) { polls++; if (polls >= 2) frame = moved } }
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
}
