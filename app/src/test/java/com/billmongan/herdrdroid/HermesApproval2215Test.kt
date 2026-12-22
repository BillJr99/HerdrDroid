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
import com.billmongan.herdrdroid.herdr.stripAnsi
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
 * 2.2.15 (the user, 2026-12-04: "pushing the button on herdrdroid does nothing also fix in 2.2.15"; "For hermes sometimes
 * it just says show full command as a button"). The real capture of Hermes v0.23.6's "Dangerous Command" panel
 * (captures/hd2215-hermes-approval/hermes/live, names and paths replaced with ones of the same length): a command preview
 * wrapped over three rows, five options ("❯ 1. Allow once" ... "5. Show full command"), the policy hook's two-row
 * note inside the box, the "(86286s)" countdown under it, and a composer rule cut with "..." that ticks its spinner.
 */
@RunWith(AndroidJUnit4::class)
class HermesApproval2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val labels = listOf("Allow once", "Allow for this session", "Add to permanent allowlist", "Deny", "Show full command")

    private fun live() = checkNotNull(javaClass.getResource("/captures/hd2215-hermes-approval/hermes/live.ansi")).readText()
    private fun liveText() = checkNotNull(javaClass.getResource("/captures/hd2215-hermes-approval/hermes/live.txt")).readText()
    private fun threeRows() = checkNotNull(javaClass.getResource("/captures/hd2215/hermes/20-approval-try.txt")).readText()

    private fun card(screen: String): Prompt? =
        detectPrompt(sanitizeLivePaneText(stripUntrustedAnsi(screen)), blocked = false, agent = "hermes")?.forCard()

    /** One second later: the countdown and the composer rule's spinner have moved, nothing else. */
    private fun tick(s: String) = s.replace("(86286s)", "(86279s)").replace("⠼", "⠴")

    /** The screen once Hermes took the answer: the panel gone, the turn running on. */
    private fun answered(s: String, verdict: String): String {
        val rows = s.split("\n")
        val plain = rows.map { stripAnsi(it) }
        val top = plain.indexOfLast { it.trimStart().startsWith("╭") }
        val hint = plain.indexOfLast { it.contains("to select, Enter to confirm") }
        check(top in 0 until hint) { "no panel" }
        val after = rows.take(top) + "⚠ Approval: Terminal command preview: anna-agent-tasks.py list | rg -i → $verdict\r" + rows.drop(hint + 1)
        return after.joinToString("\n").replace("⚠ ❯", "☤ ❯")
    }

    /** [s] with the highlight on row [k]. */
    private fun cursorAt(s: String, k: Int, names: List<String> = labels) =
        s.replace("❯ 1. Allow once", "  1. Allow once").replace("  $k. ${names[k - 1]}", "❯ $k. ${names[k - 1]}")

    private val row1 = "anna-agent-tasks.py list | rg -i"
    private val row2 = "\"open.*(vault|postupdate|asuna|stdio|hermes)\""
    private val marker = "… (choose Show full command)"

    /** [s] with the preview row starting [row] replaced by Hermes's "… (choose Show full command)" row. */
    private fun hidden(s: String, row: String) = com.billmongan.herdrdroid.herdr.replacePreviewRow(s, row, marker)

    @Test fun theLiveApprovalIsACardWithEveryOption() {
        val c = checkNotNull(card(live()))
        assertFalse(c.terminalReview)
        assertEquals(labels, c.choices.map { it.label })
        assertEquals("1", c.selected)
        assertTrue(c.question, c.question.contains("Dangerous Command") && c.question.contains("rg -i"))
    }

    @Test fun approveIsEnterOnTheHighlightAndDenyIsThreeDownsThenEnter() {
        val c = checkNotNull(card(live()))
        assertEquals(listOf("enter"), menuKeys(c, c.choices[0]))
        assertEquals(listOf("down", "down", "down", "enter"), menuKeys(c, c.choices[3]))
        // Never a digit (Hermes's approval box takes arrows and Enter only).
        for (choice in c.choices) assertTrue("${menuKeys(c, choice)}", menuKeys(c, choice)!!.all { it in setOf("up", "down", "enter") })
        // The session and permanent allowlist rows ask for a confirmation; Allow once and Deny do not.
        assertEquals(listOf(false, true, true, false, false), c.choices.map { com.billmongan.herdrdroid.herdr.approvesFromNowOn(it) })
    }

    @Test fun theCountdownAndTheRuleSpinnerDoNotInvalidateTheCard() {
        val raw = live()
        assertTrue("the fixture ticks", tick(raw) != raw)
        val c = checkNotNull(card(raw))
        assertEquals(c, card(tick(raw)))
        val guard = cardGuardScreen(raw, c, "hermes")
        assertTrue(cardGuardScreenMatches(tick(raw), guard, "hermes"))
        // A different command still refuses.
        assertFalse(cardGuardScreenMatches(raw.replace("rg -i", "rm -r"), guard, "hermes"))
        // So does the highlight moved at the computer.
        assertFalse(cardGuardScreenMatches(cursorAt(raw, 4), guard, "hermes"))
    }

    @Test fun approveSendsEnterOnceWhileTheCountdownTicks() = fixture(live()) {
        status(Status.DONE)
        readSelectedPane()
        val prompt = displayed()
        assertEquals("Allow once", prompt.choices[0].label)
        beforeCheck = { ansiOverride = tick(live()) }
        // The countdown ticked before the check; after the keys the panel is gone (the ticked read no longer stands).
        afterKeys = { keys -> ansiOverride = null; if (keys == "enter") answered(live(), "allowed once") else null }
        answer(prompt, index = 0)
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
        assertEquals(0, cardChecksRefused)
        ansiOverride = null
        assertNull("the panel closed", detectPrompt(stripUntrustedAnsi(frame), blocked = false, agent = "hermes"))
    }

    @Test fun denySendsThreeDownsThenEnterOnce() = fixture(live()) {
        status(Status.DONE)
        readSelectedPane()
        val prompt = displayed()
        beforeCheck = { ansiOverride = tick(live()) }
        afterKeys = { keys -> ansiOverride = null; if (keys == "down down down enter") answered(live(), "denied") else null }
        answer(prompt, index = prompt.choices.indexOfFirst { it.label == "Deny" })
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down enter"), sent)
        assertEquals(0, cardChecksRefused)
    }

    /** Wrapped previews, shown whole or cut by Hermes, with the highlight on each row: never Show full command alone. */
    @Test fun everyPreviewAndHighlightOffersAllowOnceAndDeny() {
        val text = liveText()
        val screens = listOf(
            "whole" to text,
            "cut after two rows" to hidden(text, row2),
            "cut after one row" to com.billmongan.herdrdroid.herdr.replacePreviewRow(hidden(text, row1), row2, ""),
            "styled, cut" to hidden(live(), row2),
        )
        for ((name, screen) in screens) for (k in 1..5) {
            val c = checkNotNull(card(cursorAt(screen, k))) { "$name cursor $k" }
            assertFalse("$name $k", c.terminalReview)
            assertEquals("$name $k", "$k", c.selected)
            val toDeny = if (k <= 4) List(4 - k) { "down" } else listOf("up")
            assertEquals("$name $k", toDeny + "enter", menuKeys(c, c.choices.single { it.label == "Deny" }))
            if (name == "whole") {
                assertEquals("$name $k", labels, c.choices.map { it.label })
                assertEquals("$name $k", List(k - 1) { "up" } + "enter", menuKeys(c, c.choices[0]))
            } else {
                // Final review round 2 (codex R1-8): a cut command is never approved from the card.
                assertEquals("$name $k", listOf("Deny", "Show full command"), c.choices.map { it.label })
                assertTrue("$name $k", c.shownParts().command!!.endsWith("… (choose Show full command)"))
            }
        }
    }

    /** Hermes's three-row form (Allow once, Deny, Show full command) with its preview cut: Deny and Show full command. */
    @Test fun theThreeRowFormWithACutPreviewOffersDenyAndShowFullCommand() {
        val three = listOf("Allow once", "Deny", "Show full command")
        val cut = hidden(threeRows(), "captures/hermes/work")
        for (k in 1..3) {
            val c = checkNotNull(card(cursorAt(cut, k, three))) { "cursor $k" }
            assertFalse(c.terminalReview)
            assertEquals(listOf("Deny", "Show full command"), c.choices.map { it.label })
            assertEquals("$k", c.selected)
            assertEquals(List(maxOf(0, 2 - k)) { "down" } + List(maxOf(0, k - 2)) { "up" } + "enter", menuKeys(c, c.choices[0]))
        }
    }

    @Test fun aCutPreviewsShowFullCommandIsOneOptionAmongTheRest() {
        val c = checkNotNull(card(hidden(liveText(), row2)))
        assertEquals("Deny", c.choices.first().label)
        assertEquals(listOf("down", "down", "down", "down", "enter"), menuKeys(c, c.choices.single { it.label == "Show full command" }))
        assertFalse(c.hermesExpandCommand)
    }

    /**
     * Final review round 2 (codex R1-8): two different commands cut at the same visible start draw the same card, so a
     * stale tap could approve the newer one. No approve option is offered on a cut command, and the card says how to
     * approve it (Show full command, then the whole command's own card).
     */
    @Test fun twoCommandsDifferingOnlyInTheirHiddenPartCanNeverShareAnApproval() {
        val first = hidden(liveText(), row2)
        val second = hidden(liveText().replace(row2, row2.replace("hermes", "zzzzzz")), row2.replace("hermes", "zzzzzz"))
        val a = checkNotNull(card(first))
        val b = checkNotNull(card(second))
        assertEquals("the hidden part differs, the cards do not", a, b)
        for (c in listOf(a, b)) {
            assertTrue(c.choices.map { it.label }.toString(), c.choices.none { it.label.startsWith("Allow") || it.label.startsWith("Add to") })
            assertTrue(c.shownParts().details.any { com.billmongan.herdrdroid.herdr.HERMES_CUT_COMMAND_NOTE in it })
        }
        // The whole command (after Show full command) is approved from its own card as before.
        assertEquals(labels, checkNotNull(card(liveText())).choices.map { it.label })
    }

    // 2.2.15 (the user: "Always show full automatically"): a cut command gets Show full command pressed for it, with no tap.
    @Test fun aCutCommandIsExpandedAutomaticallyOnce() {
        val cut = hidden(live(), row2)
        fixture(cut) {
            status(Status.DONE)
            readSelectedPane()
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals(1, sent.size)
            assertTrue(sent.toString(), sent[0].endsWith("enter") && sent[0].startsWith("down"))
            readSelectedPane()
            drainUntil { !vm.answerInFlight("p1") }
            assertEquals("pressed once for the same card (screen unchanged: at most 3 tries)", true, sent.size <= 3)
        }
    }

    // agy F4: never from the background, and a repeat within the answered-card hold is still pressed (it only expands).
    @Test fun aCutCommandIsNotExpandedFromTheBackground() {
        val cut = hidden(live(), row2)
        fixture(cut) {
            status(Status.DONE)
            val f = AppViewModel::class.java.getDeclaredField("foreground\$delegate").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") (f.get(vm) as androidx.compose.runtime.MutableState<Any?>).value = false
            readSelectedPane()
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun aRepeatedExpandIsNotHeldAsAnAnsweredCard() {
        val cut = hidden(live(), row2)
        fixture(cut) {
            status(Status.DONE)
            readSelectedPane()
            drainUntil { !vm.answerInFlight("p1") }
            readSelectedPane()
            drainUntil { !vm.answerInFlight("p1") }
            assertTrue("the second try is sent, not held as already answered: " + sent, sent.size >= 2)
            assertFalse(vm.notice.orEmpty().startsWith("Already answered"))
        }
    }

    @Test fun theCutNoteSaysTheFullCommandIsComing() {
        assertFalse(com.billmongan.herdrdroid.herdr.HERMES_CUT_COMMAND_NOTE.contains("can't be approved"))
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
}
