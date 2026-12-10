package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CodexQueuedQuestion
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isCardTypedRow
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.voice.voiceCardKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (Bill, 2026-12-05: "Herdrdroid thinks there is a question on codex but there is not ... please fix herdrdroid
 * so it renders those hidden questions"): Codex asks while a task runs and shows only "? 1 question / shift+← to
 * answer" under "• Queued follow-up inputs". Fixtures: screens/codex/derived-2.2.15-queued-question (queued.txt is
 * the live pane, picker*.txt the picker shift+Left opens, probe-* a throwaway Codex 0.174.0 run).
 */
@RunWith(AndroidJUnit4::class)
class CodexQueuedQuestion2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/screens/codex/derived-2.2.15-queued-question/$name")) { name }
        .readText().trimEnd()

    private val question = "The build host has 8.5 GiB free and the remaining Ferrite checks reuse a task-owned Docker build-cache volume. " +
        "The approval hook blocked scripted removal. After the active run exits, may I remove only codex-ferrite-build on the build host " +
        "and rebuild that cache for the remaining checks?"
    private val options = listOf("Rotate the Ferrite cache (Recommended)", "Keep the cache and pause the remaining checks at the disk limit")

    // ---- detection ----

    @Test fun queuedQuestionRendersWholeWithEveryOptionOtherAndSkip() {
        for (blocked in listOf(true, false)) {
            val card = checkNotNull(detectPrompt(res("queued.txt"), blocked, "codex"))
            assertTrue(card.codexQueued)
            assertFalse(card.terminalReview)
            assertEquals(question, card.question)
            assertEquals(options + listOf("Other", "Skip"), card.choices.map { it.label })
            assertEquals(listOf("1", "2", CodexQueuedQuestion.OTHER_KEYS, CodexQueuedQuestion.SKIP_KEYS), card.choices.map { it.keys })
        }
    }

    @Test fun probeCaptureWithAgeSuffixRenders() {
        val card = checkNotNull(detectPrompt(res("probe-queued.txt"), true, "codex"))
        assertTrue(card.codexQueued)
        assertEquals("Pick a size?", card.question)
        assertEquals(listOf("Small (Recommended)", "Large", "Other", "Skip"), card.choices.map { it.label })
    }

    @Test fun openPickerIsReadOnlyNeverGenericKeys() {
        for (f in listOf("picker.txt", "picker-row2.txt", "probe-picker.txt")) {
            val card = checkNotNull(detectPrompt(res(f), true, "codex"))
            assertTrue(f, card.terminalReview)
            assertFalse(f, card.codexQueued)
            assertTrue(f, card.choices.isEmpty())
        }
    }

    @Test fun answeredAndNoQuestionScreensShowNoCard() {
        assertNull(detectPrompt(res("after.txt"), false, "codex"))
        assertNull(detectPrompt(res("probe-after.txt"), false, "codex"))
    }

    @Test fun severalQueuedQuestionsOrAnUnreadBlockAreTerminalOnly() {
        val two = res("queued.txt").replace("? 1 question", "? 2 questions")
        val a = checkNotNull(detectPrompt(two, true, "codex"))
        assertTrue(a.terminalReview); assertTrue(a.choices.isEmpty()); assertEquals("Codex has 2 questions queued", a.question)
        val noBlock = res("queued.txt").lines().filterNot { it.startsWith("? ") }.joinToString("\n")
        val b = checkNotNull(detectPrompt(noBlock, true, "codex"))
        assertTrue(b.terminalReview); assertTrue(b.choices.isEmpty())
    }

    @Test fun otherAgentsAreNotAffected() {
        assertNull(detectPrompt(res("queued.txt"), false, "claude")?.takeIf { it.codexQueued })
    }

    @Test fun queuedFollowUpInputsStillAreNeverAQuestion() {
        for (blocked in listOf(false, true)) assertNull(detectPrompt(codexQueuedInputViewport, blocked, "codex"))
    }

    @Test fun pickerMatchesOnlyTheSameQuestionAndOptions() {
        val card = checkNotNull(detectPrompt(res("queued.txt"), true, "codex"))
        val picker = checkNotNull(CodexQueuedQuestion.picker(res("picker.txt")))
        assertEquals(1, picker.cursor)
        assertEquals(options + "Other", picker.options)
        assertTrue(CodexQueuedQuestion.matches(card, picker))
        assertFalse(CodexQueuedQuestion.matches(card, picker.copy(question = "Another question?")))
        assertFalse(CodexQueuedQuestion.matches(card, picker.copy(options = listOf("Yes", "No", "Other"))))
        assertEquals(2, checkNotNull(CodexQueuedQuestion.picker(res("picker-row2.txt"))).cursor)
    }

    // ---- the answer sequence ----

    private fun withFixture(body: SuccessiveCardAnswerTest.Fixture.() -> Unit) = autoFixture(res("queued.txt"), body)

    private fun SuccessiveCardAnswerTest.Fixture.chat(): Prompt =
        checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Codex")) { "no chat card" }

    @Test fun chatShowsTheQueuedQuestionAsAMenu() = withFixture {
        val card = chat()
        assertTrue(card.codexQueued)
        assertEquals(question, card.question)
        assertEquals(options + listOf("Other", "Skip"), card.choices.map { it.label })
    }

    @Test fun answeringTheSecondOptionOpensVerifiesMovesVerifiesThenEnter() = withFixture {
        val card = chat()
        afterKeys = { keys -> when (keys) {
            "shift+left" -> res("picker.txt")
            "down" -> res("picker-row2.txt")
            "enter" -> res("after.txt")
            else -> null
        } }
        vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left", "down", "enter"), sent)
    }

    @Test fun modelOptionsWithWriteInLabelsStaySelectable() = withFixture {
        for (label in listOf("None of the above", "Chat about this", "Other")) {
            val queued = res("probe-queued.txt").replace("  • Large", "  • $label")
            val card = checkNotNull(detectPrompt(queued, true, "codex"))
            val picker = checkNotNull(CodexQueuedQuestion.picker(res("probe-picker.txt").replace("2. Large", "2. $label")))
            assertTrue(CodexQueuedQuestion.matches(card, picker))
            assertEquals(card.choices, shownChoices(card.choices, card.copilotAsk || card.codexQueued))
            assertFalse(isCardTypedRow(card, card.choices[1]))
            assertTrue(isCardTypedRow(card, card.choices[2]))
            assertNull(voiceCardKeys(card, card.choices[0]))
        }
    }

    @Test fun aQueuedAnswerCannotUseAnotherPaneTarget() = withFixture {
        val card = chat()
        var said: String? = null
        vm.answerChoice("p2", card, card.choices[0], target = checkNotNull(vm.paneTextTarget), feedback = { said = it })
        assertEquals("Not sent. The question belongs to another pane.", said)
        assertTrue(sent.isEmpty())
    }

    @Test fun backgroundingDuringThePickerStopsBeforeTheAnswer() = withFixture {
        val card = chat()
        afterKeys = { keys ->
            if (keys == "shift+left") {
                vm.onBackground()
                res("picker.txt")
            } else null
        }
        vm.answerChoice("p1", card, card.choices[0], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left"), sent)
    }

    @Test fun firstOptionNeedsNoMove() = withFixture {
        val card = chat()
        afterKeys = { keys -> when (keys) { "shift+left" -> res("picker.txt"); "enter" -> res("after.txt"); else -> null } }
        vm.answerChoice("p1", card, card.choices[0], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left", "enter"), sent)
    }

    @Test fun otherTypesOnItsRowThenVerifiesThenEnter() = withFixture {
        val card = chat()
        afterKeys = { keys -> when (keys) {
            "shift+left" -> res("picker.txt")
            "down down" -> res("picker.txt").replace("› 1.", "  1.").replace("    3. Other", "  › 3. Other")
            "enter" -> res("after.txt")
            else -> null
        } }
        afterText = res("picker-other-typed.txt")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, card.choices[2], "Rotate it but keep a copy", null) {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left", "down down", "text:Rotate it but keep a copy", "enter"), sent)
    }

    @Test fun skipIsAnExplicitChoice() = withFixture {
        val card = chat()
        afterKeys = { keys -> when (keys) { "shift+left" -> res("picker.txt"); "ctrl+]" -> res("after.txt"); else -> null } }
        vm.answerChoice("p1", card, card.choices.last(), target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left", "ctrl+]"), sent)
    }

    @Test fun failsClosedWhenThePickerShowsAnotherQuestion() = withFixture {
        val card = chat()
        afterKeys = { keys -> if (keys == "shift+left") res("probe-picker.txt") else null }
        var said: String? = null
        vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.paneTextTarget), feedback = { said = it })
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("nothing but shift+Left goes", listOf("shift+left"), sent)
        assertTrue(said.orEmpty(), said.orEmpty().contains("same question"))
    }

    @Test fun failsClosedWhenThePickerDoesNotOpen() = withFixture {
        val card = chat()
        vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left"), sent)
    }

    @Test fun failsClosedWhenTheCursorDidNotMove() = withFixture {
        val card = chat()
        afterKeys = { keys -> if (keys == "shift+left" || keys == "down") res("picker.txt") else null }
        vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left", "down"), sent)
    }

    @Test fun otherWithoutTextIsNeverSent() = withFixture {
        val card = chat()
        vm.answerChoice("p1", card, card.choices[2], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
        assertNotNull(card)
    }

    // ---- the auto-reveal (2.2.17) ----

    /** The whole indicator with its "? " question block removed: the one screen a reveal may open. */
    private fun hidden() = res("queued.txt").lines().filterNot { it.startsWith("? ") }.joinToString("\n")

    private fun autoFixture(screen: String, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("codex", screen)
        try {
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun aWholeQuestionBlockSendsNoAutoKey() = autoFixture(res("queued.txt")) {
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
    }

    @Test fun severalQuestionsSendNoAutoKey() = autoFixture(res("queued.txt").replace("? 1 question", "? 2 questions")) {
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
    }

    @Test fun queuedInputsAndItsClippedFormSendNoAutoKey() {
        autoFixture(codexQueuedInputViewport) {
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
        }
        autoFixture(codexQueuedInputViewport.substringAfter("• Queued follow-up inputs\n")) {
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun anOpenPickerSendsNoAutoKey() = autoFixture(res("picker.txt")) {
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(sent.isEmpty())
    }

    @Test fun aHiddenQuestionRevealsOnceThenStops() = autoFixture(hidden()) {
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("shift+left"), sent)
        drainWithTime { !vm.answerInFlight("p1") }
        repeat(3) { readSelectedPane() }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left"), sent)
    }

    @Test fun anUncertainDeliveryIsNeverRetried() = autoFixture(hidden()) {
        failAfterSend = true
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("shift+left"), sent)
        drainWithTime { !vm.answerInFlight("p1") }
        repeat(3) { readSelectedPane() }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left"), sent)
    }

    @Test fun theSameIndicatorRefreshDoesNotRepeatTheKey() = autoFixture(hidden()) {
        drainWithTime { sent.isNotEmpty() }
        drainWithTime { !vm.answerInFlight("p1") }
        repeat(4) { readSelectedPane() }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left"), sent)
    }

    @Test fun aTickingWorkingClockDoesNotRefuseTheReveal() = autoFixture(hidden()) {
        beforeCheck = { frame = frame.replace("2h 48m 31s", "2h 48m 32s") }
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("shift+left"), sent)
    }

    /**
     * H3: the indicator's own age suffix ticks every second ("· 5s" -> "· 6s"). After an
     * uncertain delivery the shot must never repeat: the stable shot identity excludes the age,
     * so the ticked indicator is the same shot, not a new one. Zero further keys.
     */
    @Test fun ageTickAfterUncertainDeliveryNeverRepeatsTheKey() {
        // The hidden form of probe-queued: whole "? " block stripped, as hidden() does, so the
        // indicator is unreadable-whole and the age suffix ticks on the three rows alone.
        val aged = res("probe-queued.txt").lines().filterNot { it.startsWith("? ") }.joinToString("\n")
        autoFixture(aged) {
            failAfterSend = true
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            frame = aged.replace("· 5s", "· 6s")
            repeat(3) { readSelectedPane() }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), sent)
        }
    }

    /**
     * M1 fresh-rendered-picker: after the one reveal key the picker opens and the ordinary read
     * renders it read-only (terminalReview, no choices), with no second key ever sent.
     */
    @Test fun revealedPickerRendersReadOnlyWithNoSecondKey() = autoFixture(hidden()) {
        afterKeys = { keys -> if (keys == "shift+left") res("picker.txt") else null }
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("shift+left"), sent)
        drainWithTime { !vm.answerInFlight("p1") }
        repeat(2) { readSelectedPane() }
        drainWithTime { !vm.answerInFlight("p1") }
        val rendered = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "codex"))
        assertTrue(rendered.terminalReview)
        assertTrue(rendered.choices.isEmpty())
        assertEquals(listOf("shift+left"), sent)
    }
}
