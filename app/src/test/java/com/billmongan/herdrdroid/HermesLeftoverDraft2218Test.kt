package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.LostEnter
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.composerDraftOf
import com.billmongan.herdrdroid.herdr.inputLineOf
import com.billmongan.herdrdroid.herdr.paneBoxEmpty
import com.billmongan.herdrdroid.herdr.hermesScreenWorking
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.18 (card hd2218-hermes-leftover-draft, the user 2026-12-15: "Hermes left a draft in pane after
 * sending a message"): after a confirmed send the composer must end empty. The fixture is the
 * observed end state: send-text then Enter while Hermes was still finishing a turn, and the full
 * sent text still sitting in the composer once Hermes looks idle.
 */
@RunWith(AndroidJUnit4::class)
class HermesLeftoverDraft2218Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val sentText = "Please check the board status and then continue the card"

    private fun leftover() = javaClass.getResource("/screens/hermes/leftover-draft-2218/screen.txt")!!
        .readText().lines().filterNot { it.startsWith("#") }.joinToString("\n")

    private fun emptyBox() = leftover().lines().joinToString("\n") {
        if (it.trimStart().startsWith("❯ ")) "❯ Type / to browse commands, or Ctrl+P for the palette" else it
    }

    private fun leftoverWith(text: String) = leftover().lines().joinToString("\n") {
        if (it.trimStart().startsWith("❯ ")) "❯ $text" else it
    }

    @Test fun leftoverScreenReadsAsTheSentTextWhenHermesLooksIdle() {
        assertEquals(
            LostEnter.Verdict.SUBMIT,
            LostEnter.verdict(sentText, leftover(), "hermes", Status.IDLE),
        )
    }

    @Test fun hermesEmptyComposerReadsEmpty() {
        val s = emptyBox()
        assertEquals("", inputLineOf(s, "hermes"))
        assertEquals(null, composerDraftOf(s, "hermes"))
        assertTrue(paneBoxEmpty(s, "hermes", display = true))
    }

    @Test fun busyHermesLeftoverWaits() {
        assertEquals(
            LostEnter.Verdict.WAIT,
            LostEnter.verdict(sentText, leftover(), "hermes", Status.WORKING),
        )
    }

    private fun hermesFixture(initial: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("hermes", initial)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun AppViewModel.logEntry(key: String, text: String) {
        transcriptPane = "p1"
        val field = AppViewModel::class.java.getDeclaredField("transcriptItems\$delegate").apply { isAccessible = true }
        (field.get(this) as MutableState<Any?>).value = transcriptItems + UserItem(key, text)
    }

    @Test fun unchangedBoxWithoutANewExactLogEntryIsKept() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.logEntry("old", sentText)
        afterKeys = { keys ->
            if (keys == "enter") vm.logEntry("different", "$sentText!")
            leftoverWith(sentText)
        }
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        frame = leftoverWith(sentText)
        drainWithTime { sent.contains("enter") && !vm.lostEnterWatching("p1") }
        assertEquals(1, sent.count { it == "enter" })
        assertTrue(sent.none { "backspace" in it || "ctrl+u" in it })
        assertTrue(vm.sendNoticeFor("p1")?.contains("Check the agent") == true)
    }

    @Test fun hermesLeftoverAfterConfirmedSendIsCleared() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.logEntry("prior", "Previous message")
        var box = sentText
        afterKeys = { keys ->
            if ("backspace" in keys) {
                box = box.dropLast(keys.split(' ').count { it == "backspace" })
                if (box.isBlank()) emptyBox() else leftoverWith(box)
            } else null
        }
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        // Hermes logged the message before recovery. Sending it again would duplicate it.
        frame = leftoverWith(sentText)
        drainWithTime { vm.lostEnterWatching("p1") }
        vm.logEntry("receipt", sentText)
        drainWithTime { sent.any { it.contains("backspace") } && !vm.lostEnterWatching("p1") }
        assertEquals("clear only", 0, sent.count { it == "enter" })
        assertTrue(vm.recoveryNoteFor("p1")?.contains("cleared") == true)
        assertEquals(null, vm.sendNoticeFor("p1"))
    }

    private val rule = "─".repeat(72)
    private val ompHint = "╰─" + " ".repeat(40) + "shift+tab to change thinking effort"

    /** The box of each non-Hermes kind on the shared send path, empty or holding [text]; same fixture shape as the Hermes one. */
    private fun boxFrame(agent: String, text: String?): String = when (agent) {
        "omp" -> "Verifier fixed. No publication or policy changes.\n π > ⬢ sample-model > 📁 demo ▶──────────────────\n" +
            (if (text == null) ompHint else "╰─ $text")
        "copilot" -> "Verifier fixed. No publication or policy changes.\n ~/demo\n$rule\n❯ ${text ?: ""}\n$rule\n⇠ open sidebar · Interactive · Manual Approval"
        // Claude draws no Hermes placeholder: its empty box is a bare prompt glyph. Used only by the leftover case below.
        "claude" -> leftover().lines().joinToString("\n") { if (it.trimStart().startsWith("❯ ")) "❯ ${text ?: ""}" else it }
        else -> error("no leftover fixture for $agent")
    }

    /** A confirmed send that leaves the whole text in an idle agent's box ends with one clear, one Enter, and no second send. */
    private fun leftoverAfterSendIsCleared(agent: String, expectedWrite: String) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, boxFrame(agent, null))
        try {
            with(f) {
                acceptAgentPrompt = true
                status(Status.IDLE)
                readSelectedPane()
                // Hard-coded per agent kind (not read from the code under test): the key write each kind must send.
                val clearKey = if (expectedWrite == "backspace") "backspace" else "ctrl+u"
                vm.logEntry("prior", "Previous message")
                var box = sentText
                afterKeys = { keys ->
                    if (keys == "enter") {
                        vm.logEntry("receipt", sentText)
                        boxFrame(agent, box)
                    } else if (clearKey in keys) {
                        box = if (clearKey == "backspace") box.dropLast(keys.split(' ').count { it == "backspace" }) else ""
                        boxFrame(agent, box.ifBlank { null })
                    } else null
                }
                vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
                drainWithTime { sent.isNotEmpty() }
                frame = boxFrame(agent, sentText)
                drainWithTime { sent.any { clearKey in it } && !vm.lostEnterWatching("p1") }
                assertEquals("$agent: one recovery Enter, then a clear", 1, sent.count { it == "enter" })
                assertTrue("$agent: cleared note", vm.recoveryNoteFor("p1")?.contains("cleared") == true)
                assertEquals(null, vm.sendNoticeFor("p1"))
                // Each kind presses its own clear key and never the other kind's.
                if (clearKey == "ctrl+u") {
                    // One port call: a single write holding both keys, never two separate writes.
                    assertEquals("$agent: $expectedWrite in one write", 1, sent.count { it == expectedWrite })
                    assertTrue("$agent: no split key writes", sent.none { it == "ctrl+e" || it == "ctrl+u" })
                    assertTrue("$agent: no backspace", sent.none { "backspace" in it })
                } else {
                    assertTrue("$agent: backspace clear", sent.any { "backspace" in it })
                    assertTrue("$agent: no ctrl+u", sent.none { "ctrl+u" in it })
                }
            }
        } finally {
            f.vm.clearForTest()
        }
    }

    // DRAFT_CLEARABLE (Backspace) kind other than Hermes.
    @Test fun claudeLeftoverAfterConfirmedSendIsCleared() = leftoverAfterSendIsCleared("claude", "backspace")

    // Ctrl+E Ctrl+U kinds.
    @Test fun ompLeftoverAfterConfirmedSendIsCleared() = leftoverAfterSendIsCleared("omp", "ctrl+e ctrl+u")
    @Test fun copilotLeftoverAfterConfirmedSendIsCleared() = leftoverAfterSendIsCleared("copilot", "ctrl+e ctrl+u")

    @Test fun hermesBusySendIsRecorded() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        assertTrue(sent.any { it.startsWith("prompt:") })
    }

    @Test fun hermesIdleWatchPressesEnterOnce() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        // Hermes kept the whole text although the send was confirmed.
        frame = leftoverWith(sentText)
        drainWithTime { sent.any { it == "enter" } }
        assertEquals(1, sent.count { it == "enter" })
    }

    @Test fun hermesBusyWatchEnds() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        // Hermes is still finishing its turn with the whole text in the box.
        frame = leftoverWith(sentText)
        status(Status.WORKING)
        drainWithTime { !vm.lostEnterWatching("p1") }
        assertTrue(vm.sendNoticeFor("p1") != null)
    }

    @Test fun hermesBusyLeftoverIsReportedNotCleared() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        // Hermes stays busy the whole watch: nothing is pressed or cleared, the user is told why.
        frame = leftoverWith(sentText)
        status(Status.WORKING)
        drainWithTime { !vm.lostEnterWatching("p1") }
        assertTrue("no keys into a working agent", sent.none { it == "enter" || it.contains("backspace") })
        assertTrue(vm.sendNoticeFor("p1")?.contains("still not settled") == true)
    }

    // The brief's partial variants: Backspace deletes from the end, so what is left is the sent text's leading part.
    @Test fun leftoverRuleTakesTheWholeTextOrItsLeadingRemainderOnly() {
        assertTrue(LostEnter.leftoverOf(sentText, sentText))
        assertTrue(LostEnter.leftoverOf(sentText, sentText.dropLast(1)))
        assertTrue(LostEnter.leftoverOf(sentText, sentText.dropLast(20)))
        assertTrue(LostEnter.leftoverOf(sentText, sentText.take(1)))
        assertFalse(LostEnter.leftoverOf(sentText, sentText.takeLast(20)))
        assertFalse(LostEnter.leftoverOf(sentText, "Something else the user typed"))
        assertFalse(LostEnter.leftoverOf(sentText, sentText + " and more"))
        assertFalse(LostEnter.leftoverOf(sentText, ""))
        assertFalse(LostEnter.leftoverOf(sentText, null))
    }

    /**
     * A leading part of the sent message in the box at the watch's first look. The look comes seconds
     * after the send, so it cannot tell a leftover from text the user typed or pasted since: the watch
     * never clears a partial, never presses Enter, and leaves the note that it left the text.
     */
    private fun prefixBeforeFirstLookIsLeftWithNote(message: String, typed: String) = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        var box = typed
        afterKeys = { keys ->
            if ("backspace" in keys) {
                box = box.dropLast(keys.split(' ').count { it == "backspace" })
                if (box.isBlank()) emptyBox() else leftoverWith(box)
            } else null
        }
        vm.sendMessage(checkNotNull(vm.pane("p1")), message)
        drainWithTime { sent.isNotEmpty() }
        frame = leftoverWith(box)
        drainWithTime { !vm.lostEnterWatching("p1") }
        assertEquals("the box is left as it is", typed, box)
        assertTrue("no clear keys into a partial", sent.none { "backspace" in it || "ctrl+u" in it })
        assertEquals("no Enter", 0, sent.count { it == "enter" })
        assertEquals(null, vm.recoveryNoteFor("p1"))
        assertTrue("the note says it was left", vm.sendNoticeFor("p1")?.contains("in case you typed it") == true)
    }

    /** Codex's first case: "Please" typed after the agent took "Please review the draft". */
    @Test fun freshDraftMatchingTheSentPrefixIsNotCleared() =
        prefixBeforeFirstLookIsLeftWithNote("Please review the draft", "Please")

    /** Codex's second case: "Please review" (over half the message) pasted before the first look. */
    @Test fun longPastedPrefixBeforeTheFirstLookIsNotCleared() =
        prefixBeforeFirstLookIsLeftWithNote("Please review the draft", "Please review")

    /** A real partial leftover looks the same, so it gets the note too, and no clear. */
    @Test fun hermesPartialLeftoverAfterConfirmedSendIsLeftWithNote() =
        prefixBeforeFirstLookIsLeftWithNote(sentText, sentText.dropLast(14))

    /**
     * Provenance: a leading part of the message that was not in the box at the watch's first look was
     * typed afterwards, however long it is. [firstFrame] is what the first look sees, with herdr's
     * [firstStatus]; then the box holds more than half the sent text and Hermes is idle.
     */
    private fun laterPrefixIsNotCleared(firstFrame: (String) -> String, firstStatus: Status, noted: Boolean) = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        val typed = sentText.dropLast(14)
        assertTrue("over half the message", typed.length * 2 > sentText.length)
        var box = typed
        afterKeys = { keys ->
            if ("backspace" in keys) {
                box = box.dropLast(keys.split(' ').count { it == "backspace" })
                if (box.isBlank()) emptyBox() else leftoverWith(box)
            } else null
        }
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        frame = firstFrame(sentText)
        status(firstStatus)
        val before = guardedVisibleReads
        drainWithTime { guardedVisibleReads > before }
        frame = leftoverWith(typed)
        status(Status.IDLE)
        drainWithTime { !vm.lostEnterWatching("p1") }
        assertEquals("the user's typing stays", typed, box)
        assertTrue("no clear keys", sent.none { "backspace" in it || "ctrl+u" in it })
        assertEquals("no Enter", 0, sent.count { it == "enter" })
        assertEquals(null, vm.recoveryNoteFor("p1"))
        // A watch that saw the prefix arrive says it left it; one that ended on an empty box says nothing.
        assertEquals(noted, vm.sendNoticeFor("p1")?.contains("in case you typed it") == true)
    }

    @Test fun prefixTypedAfterAnEmptyFirstLookIsNotCleared() = laterPrefixIsNotCleared({ emptyBox() }, Status.IDLE, noted = false)

    @Test fun prefixThatReplacesTheWholeTextIsNotCleared() = laterPrefixIsNotCleared({ leftoverWith(it) }, Status.WORKING, noted = true)

    @Test fun idleAtFinalRereadDoesNotConfirmReceipt() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        frame = leftoverWith(sentText)
        status(Status.WORKING)
        val before = guardedVisibleReads
        onPaneGet = {
            if (guardedVisibleReads >= before + LostEnter.MAX_LOOKS) agentStatusRaw = "idle"
        }
        drainWithTime { !vm.lostEnterWatching("p1") }
        onPaneGet = null
        assertTrue(sent.none { it == "enter" || "backspace" in it || "ctrl+u" in it })
        assertTrue(vm.sendNoticeFor("p1")?.contains("still not settled") == true)
    }

    /**
     * Codex's Low on cdd71c8879ac: the watch ends while Hermes is busy with the whole text in the box,
     * and by the clear's own reread the box holds only the start of the message. The box is kept and
     * the note is the prefix one, never "still in the input box ... Send draft sends it".
     */
    @Test fun prefixAtTheFinalRereadGetsThePrefixNote() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        val typed = "Please check the board"
        var box = sentText
        afterKeys = { keys ->
            if ("backspace" in keys) {
                box = box.dropLast(keys.split(' ').count { it == "backspace" })
                if (box.isBlank()) emptyBox() else leftoverWith(box)
            } else null
        }
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        frame = leftoverWith(sentText)
        status(Status.WORKING)
        val before = guardedVisibleReads
        // After the watch's last look, its clear reads the pane again: by then Hermes is idle and the box
        // holds only the start of the message.
        onPaneGet = {
            if (guardedVisibleReads >= before + LostEnter.MAX_LOOKS) {
                box = typed
                frame = leftoverWith(typed)
                agentStatusRaw = "idle"
            }
        }
        drainWithTime { !vm.lostEnterWatching("p1") }
        onPaneGet = null
        assertEquals("the box is kept", typed, box)
        assertTrue("no clear keys", sent.none { "backspace" in it || "ctrl+u" in it })
        assertEquals("no Enter", 0, sent.count { it == "enter" })
        val notice = vm.sendNoticeFor("p1")
        assertTrue("the prefix note: $notice", notice?.contains("in case you typed it") == true)
        assertFalse("not the whole-message note: $notice", notice?.contains("Send draft sends it") == true)
    }

    /** herdr says idle but the composer shows a running turn: the Hermes composer guard alone must refuse the clear. */
    @Test fun hermesIdleStatusWithBusyComposerIsNotCleared() = hermesFixture(emptyBox()) {
        acceptAgentPrompt = true
        status(Status.IDLE)
        readSelectedPane()
        vm.sendMessage(checkNotNull(vm.pane("p1")), sentText)
        drainWithTime { sent.isNotEmpty() }
        val rows = leftoverWith(sentText).lines().toMutableList()
        val input = rows.indexOfFirst { it.startsWith("❯ ") }
        rows[input - 1] = "── ⠹ Working… · 5s " + "─".repeat(40)
        rows[rows.size - 1] = rows.last() + "    enter interrupt · tab queue · ctrl+c stop"
        assertTrue(hermesScreenWorking(rows.joinToString("\n")))
        frame = rows.joinToString("\n")
        drainWithTime { !vm.lostEnterWatching("p1") }
        assertTrue("no clear into a busy composer", sent.none { it.contains("backspace") || it.contains("ctrl+u") })
    }
}
