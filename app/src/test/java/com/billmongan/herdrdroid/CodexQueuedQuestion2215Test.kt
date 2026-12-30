package com.billmongan.herdrdroid

import android.os.Looper
import kotlinx.coroutines.runBlocking
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel.ComposerRoute
import com.billmongan.herdrdroid.herdr.CodexQueuedQuestion
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.codexNotesOpenFor
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isCardTypedRow
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.voice.voiceCardKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (the user, 2026-12-05: "Herdrdroid thinks there is a question on codex but there is not ... please fix herdrdroid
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

    private val textOnly = """
            ? Which host should I use?
              Give the name only.

            • Working (1m 17s • esc to interrupt)

            • Queued follow-up inputs


              Which host should I use?
              Give the name only.

              Type your answer

              enter submit   ^] skip   shift+→ main prompt
        """.trimIndent()
    @Test fun textOnlyQueuedQuestionHasAGuardedWriteIn() {
        val raw = textOnly
        val prompt = checkNotNull(detectPrompt(raw, true, "codex"))
        assertTrue(prompt.codexPickerOpen && prompt.codexQueued && !prompt.terminalReview)
        assertEquals("Which host should I use? Give the name only.", prompt.question)
        assertTrue(isCardTypedRow(prompt, prompt.choices.first()))
        assertNotNull(CodexQueuedQuestion.pickerRegion(raw))
        val filled = raw.replace("Type your answer", "existing draft")
        assertNull(CodexQueuedQuestion.picker(filled))
        assertNull(CodexQueuedQuestion.pickerRegion(filled, "other answer"))
        assertNotNull(CodexQueuedQuestion.pickerRegion(filled, "existing draft"))
        assertNull(CodexQueuedQuestion.picker(raw.substringBefore("enter submit")))
    }

    @Test fun typedAnswerFromTheComposerSendsOnceWithoutNavigatingRows() = autoFixture(textOnly) {
        val card = chat()
        val target = checkNotNull(vm.paneTextTarget)
        val draft = AppViewModel.ChatAnswerDraft(target, card, card.choices.first(), "build-host")
        vm.setChatAnswerDraft(target.server, "p1", draft)
        afterText = textOnly.replace("Type your answer", "build-host")
        afterKeys = { if (it == "enter") res("after.txt") else null }
        vm.sendChatAnswerDraft(target, card, draft) {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("text:build-host", "enter"), sent)
        assertNull(vm.chatAnswerDraft(target.server, "p1"))
        assertTrue(vm.queued.isEmpty())
    }

    // ---- detection ----

    @Test fun answerEchoCannotSupplyChoicesForTheNextQueuedQuestion() {
        val after = res("probe-after.txt")
        val footer = "\n• Queued follow-up inputs\n  ? 1 question · 1s\n    shift+← to answer"
        val pending = checkNotNull(CodexQueuedQuestion.detect(after + footer))
        assertTrue(pending.terminalReview)
        assertTrue(pending.choices.isEmpty())
        val fresh = checkNotNull(CodexQueuedQuestion.detect(after + "\n? Again?\n  • Yes\n  • No" + footer))
        assertEquals("Again?", fresh.question)
        assertEquals("Yes", fresh.choices.first().label)
    }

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

    // Codex 0.180.0, 94 and 50 columns. The first and third questions deliberately repeat.
    @Test fun pluralPickersShowPositionAndGuardEveryFooterRow() {
        for (name in listOf("1", "2", "3", "narrow", "live")) {
            val raw = res("multi-$name.txt")
            val picker = checkNotNull(CodexQueuedQuestion.picker(raw)) { name }
            val card = checkNotNull(detectPrompt(raw, true, "codex"))
            assertEquals(raw.lines().size, CodexQueuedQuestion.pickerRegion(raw)?.count)
            assertEquals("Question " + raw.lines().drop(1).first { it.isNotBlank() }.trim(), card.parts?.heading)
            assertEquals(picker.question, card.question)
            assertTrue(card.question.startsWith(if (name == "live") "How should" else "Choose a"))
            assertEquals(picker.options + "Skip", card.choices.map { it.label })
        }
    }

    @Test fun incompleteOrContradictoryNavigationNeverOffersButtons() {
        val narrow = res("multi-narrow.txt")
        assertNull(CodexQueuedQuestion.picker(narrow.substringBeforeLast("\n")))
        assertNull(CodexQueuedQuestion.picker(narrow.replace("1 of 3", "3 of 3")))
        assertNull(CodexQueuedQuestion.picker(narrow.replace("1 of 3", "4 of 3")))
        val wrapped = narrow.replace("shift+→ main prompt", "shift+→ ma\nin pro\nmpt")
        assertEquals(wrapped.lines().size, CodexQueuedQuestion.pickerRegion(wrapped)?.count)
    }

    @Test fun answerAndSkipLeaveTheNextPickerActionable() {
        for (skip in listOf(false, true)) autoFixture(res("multi-1.txt")) {
            val card = chat()
            val key = if (skip) "ctrl+]" else "enter"
            afterKeys = { if (it == key) res("multi-2.txt") else null }
            vm.answerChoice("p1", card, if (skip) card.choices.last() else card.choices.first(), target = checkNotNull(vm.paneTextTarget))
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf(key), sent)
            readSelectedPane()
            val next = chat()
            assertEquals("Choose a size?", next.question)
            assertEquals("Question 2 of 3", next.parts?.heading)
            assertEquals(listOf("First", "Second", "Other", "Skip"), next.choices.map { it.label })
        }
    }

    @Test fun repeatedWordingNeedsEvidenceOfProgressAfterAnswerOrSkip() {
        val first = res("multi-1.txt")
        val second = res("multi-2.txt").replace("Choose a size?", "Choose a color?")
        for (skip in listOf(false, true)) for (next in listOf(first, second)) autoFixture(first) {
            val card = chat()
            val key = if (skip) "ctrl+]" else "enter"
            afterKeys = { if (it == key) next else null }
            vm.answerChoice("p1", card, if (skip) card.choices.last() else card.choices.first(), target = checkNotNull(vm.paneTextTarget))
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf(key), sent)
            if (next == first) assertEquals(CODEX_ANSWER_UNCONFIRMED, vm.notice)
            else assertNotEquals(CODEX_ANSWER_UNCONFIRMED, vm.notice)
        }
    }

    @Test fun changedPositionRejectsOldChoiceAndSkipEvenWhenWordsRepeat() {
        for (next in listOf("2", "3")) for (skip in listOf(false, true)) autoFixture(res("multi-1.txt")) {
            val card = chat()
            frame = res("multi-$next.txt")
            val replacement = checkNotNull(CodexQueuedQuestion.detect(frame))
            assertFalse(com.billmongan.herdrdroid.questions.QuestionsAggregator.sameQuestion(card, replacement))
            assertFalse(CodexQueuedQuestion.matches(card, checkNotNull(CodexQueuedQuestion.picker(frame))))
            vm.answerChoice("p1", card, if (skip) card.choices.last() else card.choices.first(), target = checkNotNull(vm.paneTextTarget))
            drainWithTime { !vm.answerInFlight("p1") }
            assertTrue("unexpected keys: $sent", sent.isEmpty())
        }
    }

    @Test fun changedPositionAfterMovingNeverGetsEnter() = autoFixture(res("multi-1.txt")) {
        val card = chat()
        afterKeys = { if (it == "down") res("multi-3.txt").replace("› 1.", "  1.").replace("    2.", "  › 2.") else null }
        vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down"), sent)
    }

    @Test fun wrappedPickerFooterStillShowsTheNextQuestion() {
        val narrow = res("probe-picker.txt").replace(Regex(""" +shift\+→ main prompt"""), "\n  shift+→ main prompt")
        assertNotEquals(res("probe-picker.txt"), narrow)
        val card = checkNotNull(detectPrompt(narrow, true, "codex"))
        assertTrue(card.codexPickerOpen)
        assertEquals("Pick a size?", card.question)
        assertNull(CodexQueuedQuestion.picker(narrow.substringBefore("shift+→ main prompt")))
    }

    @Test fun hardWrappedFooterKeepsTheCompleteGuard() {
        val frame = res("probe-picker.txt")
        val guard = checkNotNull(CodexQueuedQuestion.pickerRegion(frame))
        for (wrap in listOf("shif\nt+→ main prompt", "shift+→\nmain prompt", "shif\nt+→ ma\nin prompt")) {
            val narrow = frame.replace("shift+→ main prompt", wrap)
            assertNotEquals(frame, narrow)
            val region = checkNotNull(CodexQueuedQuestion.pickerRegion(narrow))
            assertEquals(guard.below, region.below)
            assertEquals(guard.count + wrap.count { it == '\n' }, region.count)
            assertNull(CodexQueuedQuestion.pickerRegion(narrow.replace("prompt", "broken")))
        }
    }

    @Test fun openPickerHasGuardedChoices() {
        for (f in listOf("picker.txt", "picker-row2.txt", "probe-picker.txt")) {
            val card = checkNotNull(detectPrompt(res(f), true, "codex"))
            assertFalse(f, card.terminalReview)
            assertTrue(f, card.codexQueued && card.codexPickerOpen)
            assertEquals(listOf("1", "2", CodexQueuedQuestion.OTHER_KEYS, CodexQueuedQuestion.SKIP_KEYS), card.choices.map { it.keys })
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

    @Test fun openingOnlyTheSameSingleQuestionCanCarryAnAnswer() {
        val shown = checkNotNull(detectPrompt(res("queued.txt"), true, "codex"))
        val live = checkNotNull(detectPrompt(res("picker-row2.txt"), true, "codex"))
        assertTrue(CodexQueuedQuestion.answerFits(shown, live))
        assertFalse(CodexQueuedQuestion.answerFits(live, shown))
        assertFalse(CodexQueuedQuestion.answerFits(shown, live.copy(codexQueuePosition = "1 of 2")))
        assertFalse(CodexQueuedQuestion.answerFits(shown, live.copy(choices = live.choices.reversed())))
        assertFalse(CodexQueuedQuestion.answerFits(shown, live.copy(terminalReview = true)))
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
        val open = checkNotNull(detectPrompt(res("picker.txt"), true, "codex"))
        assertFalse(CodexQueuedQuestion.matches(open, picker.copy(options = options)))
        assertFalse(CodexQueuedQuestion.matches(card, picker.copy(question = "Another question?")))
        assertFalse(CodexQueuedQuestion.matches(card, picker.copy(options = listOf("Yes", "No", "Other"))))
        assertEquals(2, checkNotNull(CodexQueuedQuestion.picker(res("picker-row2.txt"))).cursor)
    }

    // ---- the answer sequence ----

    private fun withFixture(body: SuccessiveCardAnswerTest.Fixture.() -> Unit) = autoFixture(res("queued.txt"), body = body)

    private fun SuccessiveCardAnswerTest.Fixture.chat(): Prompt =
        checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Codex")) { "no chat card" }

    private fun checkReceipt(after: String, expected: Boolean, reappears: Boolean = false) = autoFixture(res("picker.txt")) {
        val card = chat()
        var delivered = false
        var pauses = 0
        vm.submitReceiptPause = { if (++pauses == 2 && reappears) frame = res("queued.txt") }
        afterKeys = { if (it == "enter") after else null }
        vm.answerChoice("p1", card, card.choices.first(), target = checkNotNull(vm.paneTextTarget),
            onDelivered = { delivered = true })
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
        assertEquals(expected, delivered)
    }

    @Test fun unchangedPickerIsNotDelivered() = checkReceipt(res("picker.txt"), false)
    @Test fun collapsedQuestionIsNotDelivered() = checkReceipt(res("queued.txt"), false)
    @Test fun blankReadIsNotDelivery() = checkReceipt(" ", false)
    @Test fun questionReturnsAfterRedraw() = checkReceipt(res("after.txt"), false, true)
    @Test fun clearedPickerConfirmsDelivery() = checkReceipt(res("after.txt"), true)

    @Test fun answerAnOpenPickerWithoutReopeningIt() = autoFixture(res("picker.txt")) {
        val card = chat()
        afterKeys = { keys -> when (keys) {
            "down" -> res("picker-row2.txt")
            "enter" -> res("after.txt")
            else -> null
        } }
        vm.answerChoice("p1", card, card.choices[1], target = checkNotNull(vm.paneTextTarget))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down", "enter"), sent)
    }

    @Test fun workingQueueKeepsTheWholeQuestionThroughRedrawsWithoutReusingButtons() = withFixture {
        val original = chat()
        status(Status.WORKING)
        val pane = requireNotNull(vm.pane("p1"))
        val footer = hidden()
        val collapsed = requireNotNull(detectPrompt(footer, false, "codex"))
        assertEquals(1, CodexQueuedQuestion.collapsedCount(collapsed))
        for (screen in listOf("", "  ", footer, footer)) {
            val partial = if (screen.isBlank()) null else collapsed
            vm.rememberCard("fixture", pane, partial, screen)
            val preview = requireNotNull(vm.cardCache.queuedPreview("fixture", pane)).prompt
            assertEquals(question, preview.question)
            assertTrue(preview.terminalReview && preview.choices.isEmpty())
            for (label in options) assertTrue(preview.shownParts().blocks.any { label in it.text })
        }
        assertNull(vm.cardCache.queuedPreview("fixture", pane.copy(terminalId = "replacement")))
        assertEquals(2, CodexQueuedQuestion.collapsedCount(detectPrompt(footer.replace("? 1 question", "? 2 questions"), false, "codex")))
        vm.rememberCard("fixture", pane, original, res("queued.txt"))
        assertEquals(original.choices, vm.cardCache.get("fixture", "p1", pane)?.prompt?.choices)
        vm.rememberCard("fixture", pane, null, res("after.txt"))
        assertNull(vm.cardCache.queuedPreview("fixture", pane))
        assertTrue(sent.isEmpty())
    }

    @Test fun numberedQuestionSurvivesRedrawsOnlyWhileTheQueueSizeMatches() {
        val screen = res("multi-1.txt").replace("1 of 3", "1 of 2")
        autoFixture(screen) {
            val card = chat()
            val pane = requireNotNull(vm.pane("p1"))
            vm.rememberCard("fixture", pane, card, screen)
            val pair = hidden().replace("? 1 question", "? 2 questions")
            for (read in listOf("", pair, pair, " ")) {
                vm.rememberCard("fixture", pane, detectPrompt(read, false, "codex"), read)
                val preview = requireNotNull(vm.cardCache.queuedPreview("fixture", pane, 2)).prompt
                assertEquals(card.question, preview.question)
                assertEquals("1 of 2", preview.codexQueuePosition)
                assertTrue(preview.terminalReview && preview.choices.isEmpty())
                assertNull(vm.cardCache.queuedPreview("fixture", pane, 1))
            }
            vm.rememberCard("fixture", pane, detectPrompt(hidden(), false, "codex"), hidden())
            assertNull(vm.cardCache.queuedPreview("fixture", pane))
            assertTrue(sent.isEmpty())
        }
    }

    @Test fun waitingKeepsAWorkingQueueVisibleAcrossReconnectUntilResolution() = withFixture {
        val feed = com.billmongan.herdrdroid.questions.QuestionsAggregator()
        val source = com.billmongan.herdrdroid.questions.QuestionSource("fixture", "Test", true,
            requireNotNull(vm.pane("p1")).copy(status = Status.WORKING), candidate = true, connection = Any())
        feed.update(listOf(source))
        feed.applyRead(source, com.billmongan.herdrdroid.questions.QuestionRead(chat(), Any()))
        var back = source
        repeat(2) {
            feed.update(listOf(back.copy(connection = null)))
            back = source.copy(connection = Any(), current = !back.current)
            feed.update(listOf(back))
            feed.applyRead(back, null)
            val visible = feed.entries().single()
            assertEquals(question, visible.prompt?.question)
            assertNull(visible.target)
            assertTrue(visible.prompt?.choices?.isEmpty() == true)
        }
        feed.applyRead(back, com.billmongan.herdrdroid.questions.QuestionRead(null, null))
        assertEquals(0, feed.openCount())
    }

    @Test fun finishingTheTurnDoesNotResolveAnAsyncQuestion() = withFixture {
        val feed = com.billmongan.herdrdroid.questions.QuestionsAggregator()
        val card = chat()
        vm.rememberCard("fixture", requireNotNull(vm.pane("p1")), card, res("queued.txt"))
        for (state in listOf(Status.WORKING, Status.DONE, Status.IDLE)) {
            status(state)
            val pane = requireNotNull(vm.pane("p1"))
            vm.cardCache.listed("fixture", listOf(pane), complete = true)
            assertEquals(question, vm.cardCache.queuedPreview("fixture", pane)?.prompt?.question)
            val src = vm.questionSources().single { it.pane.id == "p1" }
            assertTrue(src.candidate)
            feed.update(listOf(src))
            if (state == Status.WORKING) feed.applyRead(src, com.billmongan.herdrdroid.questions.QuestionRead(card, Any()))
            assertEquals(question, feed.entries().single().prompt?.question)
            if (state != Status.WORKING) assertNull(feed.entries().single().target)
            if (state == Status.IDLE) feed.applyRead(src, com.billmongan.herdrdroid.questions.QuestionRead(null, null))
        }
        assertEquals(0, feed.openCount())
        assertTrue(sent.isEmpty())
    }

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

    @Test fun messageWithThePickerAlreadyOpenQueuesWithoutAnswering() = withFixture {
        val card = chat()
        val line = "purple"
        vm.setComposerDraft("p1", line)
        frame = res("picker.txt")
        ansiOverride = frame
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), line, card, vm.cardTarget("p1"), terminalView = false)
        assertEquals(ComposerRoute.QUEUED, route)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("no key may be sent: $sent", sent.isEmpty())
        assertNull(vm.error)
        assertNull(vm.notice)
        assertEquals(line, vm.queued.single().text)
        assertNotNull(vm.queued.single().occupant)
        assertEquals("", vm.composerDraft("p1"))
        assertNull(vm.chatAnswerDraft(vm.current?.id, "p1"))
    }

    /**
     * The scroll twin of the picker case: the pane is scrolled back, so the guarded fresh read
     * refuses before any read. Same feedback, same kept draft, zero keys.
     */
    @Test fun staleQueuedCardScrolledBackFlashesCurrentCardAndKeepsDraft() = withFixture {
        val card = chat()
        val line = "purple"
        val target = checkNotNull(vm.paneTextTarget)
        val draft = AppViewModel.ChatAnswerDraft(target, card, card.choices[2], line)
        vm.setChatAnswerDraft(target.server, "p1", draft)
        status(Status.NEEDS_YOU, scrollOffset = 1)
        vm.sendChatAnswerDraft(vm.cardTarget("p1"), card, draft) {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue("no key may be sent: $sent", sent.isEmpty())
        assertNull(vm.error)
        assertEquals(CURRENT_CARD_NOTE, vm.notice)
        assertEquals(draft, vm.chatAnswerDraft(target.server, "p1"))
        assertTrue("cardUpdatedAt must be marked", vm.cardUpdatedAt != null)
    }

    /**
     * Control: on the collapsed card itself a real Other answer still sends shift+left, moves,
     * types, and presses Enter, clearing the draft. The fix must not turn a good tap into a refusal.
     */
    @Test fun freshQueuedCardOtherAnswerStillSendsAndClearsDraft() = submitOther(false)

    @Test fun sameQuestionOpenedBeforeSubmitNeedsOnlyOneTap() = submitOther(true)

    @Test fun refreshedPickerUsesTheSavedReply() = submitOther(true, refreshed = true)
    @Test fun refreshedPickerUsesTheHeldReply() = submitOther(true, refreshed = true, held = true)

    private fun submitOther(alreadyOpen: Boolean, refreshed: Boolean = false, held: Boolean = false) = withFixture {
        val card = chat()
        // The typed fixture's last option is this exact text (picker-other-typed.txt:45); the
        // verify-then-Enter step requires the read-back to normalize to it, so it must match.
        val line = "Rotate it but keep a copy"
        val target = checkNotNull(vm.paneTextTarget)
        val draft = AppViewModel.ChatAnswerDraft(target, card, card.choices[2], line)
        vm.setChatAnswerDraft(target.server, "p1", draft)
        if (alreadyOpen) frame = res("picker.txt")
        // The exact Other sequence otherTypesOnItsRowThenVerifiesThenEnter locks, through Send.
        afterKeys = { keys -> when (keys) {
            "shift+left" -> res("picker.txt")
            "down down" -> res("picker.txt").replace("› 1.", "  1.").replace("    3. Other", "  › 3. Other")
            "enter" -> res("after.txt")
            else -> null
        } }
        afterText = res("picker-other-typed.txt")
        val displayed = if (refreshed) checkNotNull(detectPrompt(frame, true, "codex")) else card
        if (held) {
            assertTrue(vm.giveTypedAnswer(target.server, vm.pane("p1"), displayed, draft))
            drainWithTime { vm.heldAnswer(target.server, "p1") == null }
        } else {
            vm.sendChatAnswerDraft(target, displayed, draft) {}
            drainWithTime { !vm.answerInFlight("p1") }
        }
        assertTrue(vm.queued.isEmpty())
        val open = if (alreadyOpen) emptyList() else listOf("shift+left")
        assertEquals(open + listOf("down down", "text:Rotate it but keep a copy", "enter"), sent)
        assertNull(vm.chatAnswerDraft(target.server, "p1"))
    }

    /**
     * A changed question with identical options must still keep the typed draft on both taps.
     */
    @Test fun staleQueuedCardWithStoredAnswerDraftFlashesAndKeepsIt() = withFixture {
        val card = chat()
        val other = card.choices[2]
        val line = "Rotate it but keep a copy"
        val target = checkNotNull(vm.paneTextTarget)
        vm.setChatAnswerDraft(target.server, "p1", AppViewModel.ChatAnswerDraft(target, card, other, line))
        frame = res("picker.txt").replace("8.5 GiB", "4 GiB")
        ansiOverride = frame
        vm.sendChatAnswerDraft(target, card, checkNotNull(vm.chatAnswerDraft(target.server, "p1"))) {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue("no key may be sent: $sent", sent.isEmpty())
        assertNull(vm.error)
        assertEquals(CURRENT_CARD_NOTE, vm.notice)
        assertEquals(line, vm.chatAnswerDraft(target.server, "p1")?.text)
        assertTrue("cardUpdatedAt must be marked", vm.cardUpdatedAt != null)
        vm.sendChatAnswerDraft(target, card, checkNotNull(vm.chatAnswerDraft(target.server, "p1"))) {}
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue("no key may be sent on the repeat tap: $sent", sent.isEmpty())
        assertEquals(line, vm.chatAnswerDraft(target.server, "p1")?.text)
    }

    @Test fun refreshedChangedPickerNeverQueuesTheDraftAsChat() = withFixture {
        val card = chat()
        val target = checkNotNull(vm.paneTextTarget)
        val draft = AppViewModel.ChatAnswerDraft(target, card, card.choices[2], "Keep a copy")
        vm.setChatAnswerDraft(target.server, "p1", draft)
        frame = res("picker.txt").replace("8.5 GiB", "4 GiB")
        val displayed = checkNotNull(detectPrompt(frame, true, "codex"))
        assertFalse(vm.giveTypedAnswer(target.server, vm.pane("p1"), displayed, draft))
        vm.sendChatAnswerDraft(target, displayed, draft) {}
        assertEquals(CURRENT_CARD_NOTE, vm.notice)
        assertEquals(draft, vm.chatAnswerDraft(target.server, "p1"))
        assertTrue(vm.queued.isEmpty())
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

    @Test fun escOnQueuedCardRefusesWithoutSendingKeys() = withFixture {
        val card = chat()
        var said: String? = null
        vm.answerCardKey(checkNotNull(vm.paneTextTarget), card, "esc", "Pressed Esc", feedback = { said = it })
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(CodexQueuedQuestion.USAGE, said)
        assertTrue("Esc on collapsed queued card must send nothing: $sent", sent.isEmpty())
    }

    @Test fun refreshingThePickerAfterTerminalReplacementReportsTheOldTerminalUnavailable() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", res("picker.txt"))
        try {
            f.terminal = "replacement"
            runBlocking { f.vm.readTerminalPane("p1") }

            assertNull(f.vm.terminalFrame("p1"))
            assertEquals(com.billmongan.herdrdroid.herdr.terminalUnavailable().message, f.vm.terminalReadProblem)
            assertTrue(f.sent.isEmpty())
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun escOnOpenPickerSendsNothingWhenModalReplacedOrOccupantChanged() {
        val picker = res("picker.txt")
        val f = SuccessiveCardAnswerTest.Fixture("codex", picker)
        try {
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            val card = checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Codex"))
            val occ = checkNotNull(f.vm.paneTextTarget?.pane)
            assertTrue(card.codexPickerOpen)
            // Replaced modal: sends nothing.
            f.frame = res("probe-picker.txt")
            f.vm.sendCardReviewKey("p1", card, "esc", occ)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue("replaced modal sends nothing: ${f.sent}", f.sent.isEmpty())
            // Closed modal: sends nothing.
            f.frame = res("after.txt")
            f.vm.sendCardReviewKey("p1", card, "esc", occ)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue("closed modal sends nothing: ${f.sent}", f.sent.isEmpty())
            // Changed occupant on same picker text: sends nothing.
            f.frame = picker
            f.terminal = "replacement"
            f.vm.sendCardReviewKey("p1", card, "esc", occ)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue("changed occupant sends nothing: ${f.sent}", f.sent.isEmpty())
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * Q2 positive counterpart to the negative Esc cases above: on the freshly verified
     * matching open picker (same occupant, same screen), Esc sends exactly once through the
     * guarded card-review route, and the synthetic post-Esc screen shows the picker dismissed.
     * No answer or confirm write accompanies it.
     */
    @Test fun escOnOpenPickerSendsOneGuardedEscWhenVerified() {
        val picker = res("picker.txt")
        val f = SuccessiveCardAnswerTest.Fixture("codex", picker)
        try {
            with(f) {
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val card = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Codex"))
                val occ = checkNotNull(vm.paneTextTarget?.pane)
                assertTrue(card.codexPickerOpen)
                // Verified match: same occupant, picker still on screen. Esc dismisses it.
                afterKeys = { keys -> if (keys == "esc") res("after.txt") else null }
                vm.sendCardReviewKey("p1", card, "esc", occ)
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals("exactly one guarded esc, no answer/confirm write: $sent", listOf("esc"), sent)
                assertFalse(vm.cardParse("p1", vm.paneText)?.terminalReview == true)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun otherFailsClosedWhenOccupantChangesDuringPicker() = withFixture {
        val card = chat()
        afterKeys = { keys ->
            if (keys == "shift+left") {
                terminal = "replacement"
                res("picker.txt")
            } else null
        }
        var delivered = false
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, card.choices[2], "Rotate it but keep a copy", null) { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left"), sent)
        assertFalse(delivered)
    }

    private fun codexCapture(name: String) =
        checkNotNull(javaClass.getResource("/captures/hd2214-keys/codex/$name")) { name }.readText()

    @Test fun codexRenderedOtherVerifiesNotesOpenAndSendsText() {
        val onNone = codexCapture("08-on-none.ansi")
        val notesOpen = codexCapture("09-tab-notes.ansi")
        val typedNote = codexCapture("10-typed-note.ansi")
        val otherQ = codexCapture("02-question.ansi")
        val f = SuccessiveCardAnswerTest.Fixture("codex", onNone)
        try {
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            val card = checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Codex"))
            assertTrue(codexNotesOpenFor(notesOpen, card))
            assertFalse(codexNotesOpenFor(onNone, card))
            assertFalse(codexNotesOpenFor(typedNote, card))
            assertFalse(codexNotesOpenFor(otherQ, card))

            val none = card.choices.single { it.label == "None of the above" }
            f.afterKeys = { keys -> if (keys == "tab") notesOpen else null }
            f.afterText = typedNote
            var delivered = false
            f.vm.answerTyped(checkNotNull(f.vm.paneTextTarget), card, none, "a tiger") { delivered = true }
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals(listOf("tab", "text:a tiger", "enter"), f.sent)
            assertTrue(delivered)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun codexRenderedOtherFailsClosedWhenNotesDoNotOpenOrModalReplaced() {
        val onNone = codexCapture("08-on-none.ansi")
        val otherQ = codexCapture("02-question.ansi")
        for (afterTab in listOf(onNone, otherQ, res("after.txt"))) {
            val f = SuccessiveCardAnswerTest.Fixture("codex", onNone)
            try {
                f.status(Status.NEEDS_YOU)
                repeat(3) { f.readSelectedPane() }
                val card = checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Codex"))
                val none = card.choices.single { it.label == "None of the above" }
                f.afterKeys = { keys -> if (keys == "tab") afterTab else null }
                var delivered = false
                f.vm.answerTyped(checkNotNull(f.vm.paneTextTarget), card, none, "a tiger") { delivered = true }
                f.drainWithTime { !f.vm.answerInFlight("p1") }
                assertEquals(listOf("tab"), f.sent)
                assertFalse("draft must be preserved when notes did not open", delivered)
            } finally {
                f.vm.clearForTest()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    @Test fun codexRenderedEscSendsOnceOnLiveModalAndNothingOnStaleOrChangedOccupant() {
        val q1 = codexCapture("02-question.ansi")
        val q2 = codexCapture("08-on-none.ansi")
        val f = SuccessiveCardAnswerTest.Fixture("codex", q1)
        try {
            f.status(Status.NEEDS_YOU)
            repeat(3) { f.readSelectedPane() }
            val card = checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), "Codex"))
            val target = checkNotNull(f.vm.paneTextTarget)
            // Replaced modal sends nothing.
            f.frame = q2
            f.vm.answerCardKey(target, card, "esc", "Pressed Esc")
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue("replaced modal sends nothing: ${f.sent}", f.sent.isEmpty())
            // Changed occupant sends nothing.
            f.frame = q1
            f.terminal = "replacement"
            f.vm.answerCardKey(target, card, "esc", "Pressed Esc")
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue("changed occupant sends nothing: ${f.sent}", f.sent.isEmpty())
            // Matching live modal and occupant sends Esc once.
            f.terminal = target.pane.terminalId ?: "t1"
            f.vm.answerCardKey(target, card, "esc", "Pressed Esc")
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals(listOf("esc"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // ---- the auto-reveal (2.2.17) ----

    /** The whole indicator with its "? " question block removed: the one screen a reveal may open. */
    private fun hidden() = res("queued.txt").lines().filterNot { it.startsWith("? ") }.joinToString("\n")

    @Test fun waitingListRevealsPairWithoutOpeningChatOrAnswering() {
        for (status in listOf(Status.WORKING, Status.NEEDS_YOU)) checkWaitingPair(status)
    }

    private fun checkWaitingPair(status: Status) {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden().replace("? 1 question", "? 2 questions"))
        try {
            f.status(status)
            f.vm.screen = Screen.Questions
            f.afterKeys = { if (it == "shift+left") res("multi-1.txt").replace("1 of 3", "1 of 2") else null }
            runBlocking { f.vm.questionsFeed.refreshNow() }
            f.drainWithTime { f.sent.isNotEmpty() && !f.vm.answerInFlight("p1") }
            runBlocking { f.vm.questionsFeed.refreshNow() }
            val prompt = checkNotNull(f.vm.questionsFeed.entries.single { it.source.pane.id == "p1" }.prompt)
            assertEquals("1 of 2", prompt.codexQueuePosition)
            assertTrue(prompt.choices.isNotEmpty())
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun autoFixture(screen: String, failAfterSend: Boolean = false, revealed: String? = null, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("codex", screen)
        try {
            f.status(Status.NEEDS_YOU)
            // The initial reads can send the reveal before the test body starts.
            f.failAfterSend = failAfterSend
            if (revealed != null) f.afterKeys = { keys -> if (keys == "shift+left") revealed else null }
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

    /**
     * 2.2.20 (the user: plural queues are inaccessible on the phone): a valid
     * plural indicator opens the current picker by itself, exactly once, and
     * sends no answer keys. Overrides the old "plural sends nothing" rule.
     */
    @Test fun severalQuestionsOpenThePickerOnceButSendNoAnswerKeys() =
        autoFixture(hidden().replace("? 1 question", "? 2 questions")) {
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
        }

    @Test fun pluralQueueWithOneVisibleBlockRevealsTheLivePickerOnly() =
        autoFixture(res("queued.txt").replace("? 1 question", "? 2 questions")) {
            drainWithTime { sent.isNotEmpty() }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), sent)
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

    @Test fun selectedPaneReadRevealsHiddenQuestionOnceThroughCardGuard() = autoFixture(hidden()) {
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("shift+left"), sent)
        assertEquals("The read must send through the fresh pane and screen guard", 1, pythonChecks)
        drainWithTime { !vm.answerInFlight("p1") }
        repeat(3) { readSelectedPane() }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("shift+left"), sent)
        assertEquals(1, pythonChecks)
    }

    @Test fun anUncertainDeliveryIsNeverRetried() = autoFixture(hidden(), failAfterSend = true) {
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
        autoFixture(aged, failAfterSend = true) {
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
     * renders choices without selecting one.
     */
    @Test fun revealedPickerOffersChoicesWithoutSendingASecondKey() = autoFixture(hidden(), revealed = res("picker.txt")) {
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("shift+left"), sent)
        drainWithTime { !vm.answerInFlight("p1") }
        repeat(2) { readSelectedPane() }
        drainWithTime { !vm.answerInFlight("p1") }
        val rendered = checkNotNull(detectPrompt(vm.paneText, blocked = true, agent = "codex"))
        assertTrue(rendered.codexPickerOpen)
        assertEquals(options + listOf("Other", "Skip"), rendered.choices.map { it.label })
        assertEquals(listOf("shift+left"), sent)
    }

    /**
     * The hidden indicator is read while [hold] is in force and nothing is sent; once [release] undoes it, the
     * next reads send the one key. The second half shows the first half held because of [hold] and nothing else.
     */
    private fun heldThenReleased(hold: SuccessiveCardAnswerTest.Fixture.() -> Unit, release: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden())
        try {
            f.status(Status.NEEDS_YOU)
            f.hold()
            repeat(3) { f.readSelectedPane() }
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue("no key while held", f.sent.isEmpty())
            f.release()
            repeat(3) { f.readSelectedPane() }
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun aProbePaneIsNeverRevealed() = heldThenReleased(
        hold = { status(Status.NEEDS_YOU, tabLabel = "probe-check") },
        release = { status(Status.NEEDS_YOU) })

    /**
     * The reveal is asked for directly with a card target taken [targetFirst] or after [hold], so the reveal's own
     * foreground, lock and scroll checks decide (the ordinary read has its own, earlier ones). Nothing is sent while
     * held; the same call sends the one key once [release] undoes it.
     */
    private fun revealAskedWhileHeld(targetFirst: Boolean, hold: SuccessiveCardAnswerTest.Fixture.() -> Unit,
                                     release: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden())
        try {
            f.status(Status.NEEDS_YOU)
            val prompt = checkNotNull(detectPrompt(hidden(), true, "codex"))
            val first = if (targetFirst) f.vm.cardTarget("p1") else null
            f.hold()
            val target = checkNotNull(first ?: f.vm.cardTarget("p1"))
            f.vm.autoOpenCodexQueued(target, prompt, hidden())
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue("no key while held", f.sent.isEmpty())
            f.release()
            f.vm.autoOpenCodexQueued(checkNotNull(f.vm.cardTarget("p1")), prompt, hidden())
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun aBackgroundedAppNeverRevealsTheQuestion() = revealAskedWhileHeld(true,
        hold = { foreground(false) }, release = { foreground(true) })

    @Test fun aLockedAppNeverRevealsTheQuestion() = revealAskedWhileHeld(true,
        hold = { locked(true) }, release = { locked(false) })

    @Test fun aScrolledPaneNeverRevealsTheQuestion() = revealAskedWhileHeld(false,
        hold = { status(Status.NEEDS_YOU, scrollOffset = 1) }, release = { status(Status.NEEDS_YOU, scrollOffset = 0) })

    /** A write refused before any input forgets the shot, so the next read of the same indicator can send the key. */
    /**
     * 2.2.20 (the user: plural queues are inaccessible on the phone): a valid
     * plural indicator reveals the current picker like a single one does.
     * Ambiguous screens (no count, no hint, picker already open) still reveal nothing.
     */
    @Test fun pluralQueueRevealsCurrentPickerRegion() {
        val two = hidden().replace("? 1 question", "? 2 questions")
        assertNotNull(CodexQueuedQuestion.revealRegion(two))
    }

    @Test fun pluralQueueWithoutACountNeverReveals() {
        val noCount = hidden().replace("? 1 question", "? questions")
        assertNull(CodexQueuedQuestion.revealRegion(noCount))
    }

    @Test fun pluralQueueWithoutAHintNeverReveals() {
        val noHint = hidden().lines().filterNot { it.trim() == "shift+← to answer" }.joinToString("\n")
            .replace("? 1 question", "? 2 questions")
        assertNull(CodexQueuedQuestion.revealRegion(noHint))
    }

    /**
     * 2.2.20: successive questions arrive one at a time. Q1 answered in the
     * terminal, Q2 queues at the same rows with new text: the second reveal
     * must send shift+Left again instead of dying on the first shot.
     */
    @Test fun aSecondQuestionAtTheSameRowsRevealsAgain() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden())
        try {
            f.status(Status.NEEDS_YOU)
            val first = checkNotNull(detectPrompt(hidden(), true, "codex"))
            val target = checkNotNull(f.vm.cardTarget("p1"))
            f.vm.autoOpenCodexQueued(target, first, hidden())
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
            // The first transaction must be finished before the second question arrives.
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            val screen2 = hidden().replace("Rotate the Ferrite cache (Recommended)", "Keep the cache and pause the checks")
            assertNotEquals("the second question must change the screen text", hidden(), screen2)
            f.frame = screen2
            val second = checkNotNull(detectPrompt(screen2, true, "codex"))
            f.vm.autoOpenCodexQueued(target, second, screen2)
            f.drainWithTime { f.sent.size >= 2 }
            assertEquals(listOf("shift+left", "shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** 2.2.20: the same question with only clock and tool-call noise above it is the same shot, never a new one. */
    @Test fun clockAndToolNoiseOnAnUnchangedQuestionNeverRepeatsTheKey() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden())
        try {
            f.status(Status.NEEDS_YOU)
            val prompt = checkNotNull(detectPrompt(hidden(), true, "codex"))
            val target = checkNotNull(f.vm.cardTarget("p1"))
            f.vm.autoOpenCodexQueued(target, prompt, hidden())
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            val noised = hidden().replace("2h 48m 31s", "2h 49m 10s").replace("Ran 42 commands", "Ran 43 commands")
            assertNotEquals("the noise must change the screen", hidden(), noised)
            f.frame = noised
            f.vm.autoOpenCodexQueued(target, prompt, noised)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** 2.2.20: unrelated indented transcript text above an unchanged question is not part of its shot. */
    @Test fun earlierIndentedTranscriptTextDoesNotRepeatTheKey() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden())
        try {
            f.status(Status.NEEDS_YOU)
            val prompt = checkNotNull(detectPrompt(hidden(), true, "codex"))
            val target = checkNotNull(f.vm.cardTarget("p1"))
            f.vm.autoOpenCodexQueued(target, prompt, hidden())
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            val noised = hidden().replaceFirst(
                "    ▸ Ran 2 commands\n",
                "    ▸ Ran 2 commands\n    an unrelated indented line\n      and another\n",
            )
            assertNotEquals("the unrelated text must change the screen", hidden(), noised)
            f.frame = noised
            f.vm.autoOpenCodexQueued(target, prompt, noised)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun clippedQuestionIgnoresTwoSpaceTranscriptChangesAboveChoices() {
        val choices = hidden().lines().dropWhile { !it.startsWith("  • ") }.joinToString("\n")
        val screen = "  Checked 3 files\n\n$choices"
        autoFixture(screen) {
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            val updated = screen.replace("3 files", "4 files")
            frame = updated
            val prompt = checkNotNull(detectPrompt(updated, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, updated)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), sent)
        }
    }

    private fun clippedChoices() =
        hidden().lines().dropWhile { !it.startsWith("  • ") }.joinToString("\n")

    private fun clippedQuestion() =
        "  scripted removal. After the active run exits, may I remove only codex-ferrite-build on the build host and rebuild that cache for the\n  remaining checks?"

    /** A realistic blank boundary above the visible question: stable transcript, blank, then the question rows. */
    @Test fun aTranscriptAboveAClippedQuestionWithABlankBoundaryDoesNotRepeatTheKey() {
        val choices = clippedChoices()
        val q = clippedQuestion()
        val a = "  stable transcript line\n\n$q\n\n$choices"
        val b = "  changed transcript line\n\n$q\n\n$choices"
        autoFixture(a) {
            // The shot digest is the question rows and the options, not the transcript above the blank.
            assertEquals(
                CodexQueuedQuestion.revealFingerprint(b).content,
                CodexQueuedQuestion.revealFingerprint(a).content,
            )
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            frame = b
            val prompt = checkNotNull(detectPrompt(b, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, b)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("a transcript above the blank must not repeat the key", listOf("shift+left"), sent)
        }
    }

    /** The unbounded shape: a transcript row ending in "?" flush against the choices, with no blank. */
    @Test fun aTranscriptFlushAboveTheChoicesDoesNotRepeatTheKey() {
        val choices = clippedChoices()
        val screen = "  Checked 3 files\n  Did that work?\n  then?\n$choices"
        autoFixture(screen) {
            // With no blank boundary the run reaches the viewport top, so nothing above it hashes.
            assertEquals(
                CodexQueuedQuestion.revealFingerprint(choices).content,
                CodexQueuedQuestion.revealFingerprint(screen).content,
            )
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            val updated = screen.replace("3 files", "4 files")
            frame = updated
            val prompt = checkNotNull(detectPrompt(updated, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, updated)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("an unbounded transcript must not repeat the key", listOf("shift+left"), sent)
        }
    }

    /**
     * L1 (pi-tmp16 addendum): a bounded run whose bottom row ends in '?' excludes a transcript row
     * directly above it that also ends in '?'. No "? " prefix, no intervening blank.
     */
    @Test fun aTranscriptSentenceEndingInAQuestionMarkAboveTheWrappedQuestionDoesNotRepeatTheKey() {
        fun screen(transcript: String, question: String) = "\n$transcript\n$question\n${clippedChoices()}"
        val a = screen("  the build log looked clean?", "  remaining checks?")
        val b = screen("  the host reported the same error?", "  remaining checks?")
        val c = screen("  the build log looked clean?", "  did the cache clear?")
        autoFixture(a) {
            // A changing transcript sentence above the question is not part of the key.
            assertEquals(
                CodexQueuedQuestion.revealFingerprint(b).content,
                CodexQueuedQuestion.revealFingerprint(a).content,
            )
            // Changing the actual question does change the key.
            assertNotEquals(
                CodexQueuedQuestion.revealFingerprint(c).content,
                CodexQueuedQuestion.revealFingerprint(a).content,
            )
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            frame = b
            val prompt = checkNotNull(detectPrompt(b, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, b)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("a transcript sentence above the question must not repeat the key", listOf("shift+left"), sent)
            // The changed question is a new key, so it reveals once more.
            frame = c
            val next = checkNotNull(detectPrompt(c, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), next, c)
            drainWithTime { sent.size >= 2 }
            assertEquals("a changed question is a new key", listOf("shift+left", "shift+left"), sent)
        }
    }

    /** Two clipped questions with different visible question rows are different questions: each reveals. */
    @Test fun twoClippedQuestionsWithDifferentVisibleRowsRevealTwice() {
        val first = hidden().replace("  scripted removal.", "  first question continuation")
        val second = hidden().replace("  scripted removal.", "  second question continuation")
        autoFixture(first) {
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            frame = second
            val prompt = checkNotNull(detectPrompt(second, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, second)
            drainWithTime { sent.size >= 2 }
            assertEquals(listOf("shift+left", "shift+left"), sent)
        }
    }

    /**
     * Two successive clipped questions whose visible rows are identical are indistinguishable from the
     * screen, so the key is not repeated; the ambiguity is documented rather than guessed (M1 missed reveal).
     */
    @Test fun twoIndistinguishableClippedQuestionsRevealOnce() {
        val choices = hidden().lines().dropWhile { !it.startsWith("  • ") }.joinToString("\n")
        val screen = "  remaining checks?\n\n$choices"
        autoFixture(screen) {
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            // A second question whose visible rows are the same (its opening "? " row is clipped off screen).
            frame = screen
            val prompt = checkNotNull(detectPrompt(screen, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, screen)
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("indistinguishable visible rows do not repeat the key", listOf("shift+left"), sent)
        }
    }

    @Test fun aShorterQueueRevealsTheNextQuestionWithTheSameChoices() {
        val remaining = hidden().lines().dropWhile { !it.startsWith("  • ") }.joinToString("\n")
        val both = remaining.replace("? 1 question", "? 2 questions")
        assertNotEquals(remaining, both)
        autoFixture(both) {
            drainWithTime { sent.isNotEmpty() }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), sent)
            frame = remaining
            val prompt = checkNotNull(detectPrompt(remaining, true, "codex"))
            repeat(2) {
                vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, remaining)
                drainWithTime { !vm.answerInFlight("p1") }
            }
            assertEquals(listOf("shift+left", "shift+left"), sent)
        }
    }

    @Test fun addingToTheQueueDoesNotReopenTheCurrentPicker() {
        val screen = hidden()
        autoFixture(screen) {
            drainWithTime { sent.isNotEmpty() }
            drainWithTime { !vm.answerInFlight("p1") }
            frame = screen.replace("? 1 question", "? 2 questions")
            repeat(3) { readSelectedPane() }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), sent)
        }
    }

    @Test fun aShorterQueueAfterUncertainDeliveryDoesNotRepeatTheKey() {
        val both = hidden().replace("? 1 question", "? 2 questions")
        autoFixture(both, failAfterSend = true) {
            drainWithTime { sent.isNotEmpty() }
            drainWithTime { !vm.answerInFlight("p1") }
            frame = hidden()
            repeat(3) { readSelectedPane() }
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), sent)
        }
    }

    /** A bounded block whose bottom row is not a question is tool noise: the whole run hashes. */
    @Test fun indentedToolNoiseAboveAClippedQuestionHashes() {
        val screen = hidden().replace("  remaining checks?", "  tool output row")
        autoFixture(screen) {
            drainWithTime { sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), sent)
            drainWithTime { !vm.answerInFlight("p1") }
            val updated = screen.replace("tool output row", "tool output line")
            frame = updated
            val prompt = checkNotNull(detectPrompt(updated, true, "codex"))
            vm.autoOpenCodexQueued(checkNotNull(vm.cardTarget("p1")), prompt, updated)
            drainWithTime { sent.size >= 2 }
            assertEquals("tool noise above the blank hashes", listOf("shift+left", "shift+left"), sent)
        }
    }

    /** 2.2.20: with no readable options, a ticking clock alone is still the same indicator. */
    @Test fun aTickingClockWithNoOptionsNeverRepeatsTheKey() {
        val noOptions = hidden().lines().filterNot { it.startsWith("  • ") }.joinToString("\n")
        val f = SuccessiveCardAnswerTest.Fixture("codex", noOptions)
        try {
            f.status(Status.NEEDS_YOU)
            val prompt = checkNotNull(detectPrompt(noOptions, true, "codex"))
            val target = checkNotNull(f.vm.cardTarget("p1"))
            f.vm.autoOpenCodexQueued(target, prompt, noOptions)
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            val noised = noOptions.replace("2h 48m 31s", "2h 49m 10s")
            assertNotEquals(noOptions, noised)
            f.frame = noised
            f.vm.autoOpenCodexQueued(target, prompt, noised)
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** 2.2.20: the fingerprint keeps the question continuations and a wrapped first option. */
    @Test fun fingerprintKeepsQuestionContinuationsAndWrappedFirstOption() {
        val base = hidden().replace(
            "  • Rotate the Ferrite cache (Recommended)\n  • Keep the cache and pause the remaining checks at the disk limit",
            "  • Rotate the Ferrite cache\n    (Recommended)\n  • Keep the cache and pause the remaining checks at the disk limit",
        )
        val clocked = base.replace("2h 48m 31s", "2h 49m 10s")
        assertEquals(CodexQueuedQuestion.revealFingerprint(base), CodexQueuedQuestion.revealFingerprint(clocked))
        val continuation = base.replace("scripted removal", "scripted deletion")
        assertNotEquals(CodexQueuedQuestion.revealFingerprint(base), CodexQueuedQuestion.revealFingerprint(continuation))
        val wrapped = base.replace("(Recommended)", "(Suggested)")
        assertNotEquals(CodexQueuedQuestion.revealFingerprint(base), CodexQueuedQuestion.revealFingerprint(wrapped))
    }

    /** The new-question rule must not re-fire on a plain re-read of the same indicator. */
    @Test fun rereadingTheSameIndicatorRevealsOnlyOnce() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden())
        try {
            f.status(Status.NEEDS_YOU)
            val prompt = checkNotNull(detectPrompt(hidden(), true, "codex"))
            val target = checkNotNull(f.vm.cardTarget("p1"))
            f.vm.autoOpenCodexQueued(target, prompt, hidden())
            f.drainWithTime { f.sent.isNotEmpty() }
            f.vm.autoOpenCodexQueued(target, prompt, hidden())
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun aRevealRefusedBeforeInputCanBeTriedAgain() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", hidden())
        try {
            f.status(Status.NEEDS_YOU)
            f.beforeCheck = { f.terminal = "replacement" }
            repeat(2) { f.readSelectedPane() }
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertTrue(f.sent.isEmpty())
            assertEquals("the check on the computer refused it", 1, f.cardChecksRefused)
            f.beforeCheck = null
            f.terminal = "t1"
            f.status(Status.NEEDS_YOU)
            repeat(2) { f.readSelectedPane() }
            f.drainWithTime { f.sent.isNotEmpty() }
            assertEquals(listOf("shift+left"), f.sent)
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
