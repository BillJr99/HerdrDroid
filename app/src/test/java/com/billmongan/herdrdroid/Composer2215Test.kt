package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel.ComposerRoute
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.unreadQuestionCard
import com.billmongan.herdrdroid.herdr.isClaudeWriteInChoice
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (card for grok's 2.2.14 re-review, items left as accepted): When idle and Send share one rule for
 * what holds the message box, the opening preview no longer holds Send, and Oh My Pi 19.3's Other row takes
 * its text directly and gets Enter only after the read-back (captured).
 */
@RunWith(AndroidJUnit4::class)
class Composer2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val afterCancel = capture("claude-2214-composer/ordinary-after-cancel.txt")
    private val liveAsk = capture("claude-2214-composer/question.txt")

    // 1. When idle: behind a question only for a confirmed live question card.

    @Test fun whenIdleBehindTheCouldntReadCardIsNotHeldBehindAQuestion() = fixture("claude", afterCancel) {
        readSelectedPane()
        assertTrue(vm.queueComposerWhenIdle(checkNotNull(vm.pane("p1")), "later", unreadQuestionCard("Claude"), preview = false))
        assertEquals(1, vm.queued.size)
        assertNull("not bound behind a question", vm.queued.single().occupant)
    }

    @Test fun whenIdleBehindTheReadingCardIsNotHeldBehindAQuestion() = fixture("claude", afterCancel) {
        readSelectedPane()
        val reading = Prompt("Claude is asking a question. Reading it...", emptyList(), terminalReview = true, readingQuestion = true)
        assertTrue(vm.queueComposerWhenIdle(checkNotNull(vm.pane("p1")), "later", reading, preview = false))
        assertNull(vm.queued.single().occupant)
    }

    @Test fun whenIdleBehindAPreviewCardIsNotHeldBehindAQuestion() = fixture("claude", liveAsk) {
        readSelectedPane()
        assertTrue(vm.queueComposerWhenIdle(checkNotNull(vm.pane("p1")), "later", displayed(), preview = true))
        assertNull(vm.queued.single().occupant)
    }

    @Test fun whenIdleBehindAConfirmedLiveQuestionWaitsBehindIt() = fixture("claude", liveAsk) {
        readSelectedPane()
        assertTrue(vm.queueComposerWhenIdle(checkNotNull(vm.pane("p1")), "later", displayed(), preview = false))
        assertNotNull("bound to the pane behind its question", vm.queued.single().occupant)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isEmpty())
    }

    // 2. The opening preview: Send goes without waiting unless a fresh read shows a live question.

    @Test fun sendDuringTheOpeningPreviewGoesAtOnceWhenTheFreshReadHasNoQuestion() = fixture("claude", afterCancel) {
        readSelectedPane()
        // The preview (prefetched text) still shows the old question card; the pane's screen has moved on.
        val previewCard = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(liveAsk, true, "claude")).forCard()
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", previewCard, vm.cardTarget("p1"),
            terminalView = false, preview = true)
        assertEquals(ComposerRoute.SENT, route)
        assertEquals(0, vm.queued.size)
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertEquals(listOf("text:hello", "enter"), sent)
    }

    @Test fun sendDuringTheOpeningPreviewHoldsWhenTheFreshReadShowsALiveQuestion() = fixture("claude", liveAsk) {
        readSelectedPane()
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", null, vm.cardTarget("p1"),
            terminalView = false, preview = true)
        assertEquals(ComposerRoute.SENT, route)
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue("nothing typed into the dialog: $sent", sent.isEmpty())
        assertTrue(vm.pendingSends.any { it.waiting })
    }

    // 3. Oh My Pi 19.3.0 (captured, 2215 additions): text goes straight onto the Other row after the moves,
    // is read back, and only then Enter. Enter on an empty Other submits "(no answer)", so it never goes there.

    private fun omp(name: String) = capture("hd2215/omp/$name.txt")
    private val ompOnOther = omp("30-narrow-question").replace("│ ❯ ◉ Red ", "│   ◉ Red ").replace("│   ○ Other: type your own", "│ ❯ ○ Other: type your own")

    @Test fun ompOtherTakesTheTextDirectlyThenReadBackThenEnter() = fixture("omp", omp("30-narrow-question")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { it.label == "Other: type your own" }
        afterSend = ompOnOther
        afterText = omp("31-direct-text-no-space")
        var delivered = false
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger", "enter"), sent)
        assertTrue(delivered)
    }

    @Test fun ompOtherStillEmptyAfterTheTextGetsNoEnter() = fixture("omp", omp("30-narrow-question")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { it.label == "Other: type your own" }
        afterSend = ompOnOther
        afterText = ompOnOther
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "tiger") { error("delivered") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:tiger"), sent)
    }

    @Test fun ompOtherWhoseTextWasAppendedToGetsNoEnter() = fixture("omp", omp("30-narrow-question")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { it.label == "Other: type your own" }
        afterSend = ompOnOther
        afterText = omp("32-after-bracketed-paste")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "pasted tiger") { error("delivered") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("down down down", "text:pasted tiger"), sent)
    }

    @Test fun ompOtherOpenedBySpaceAndEmptyStillTakesTheText() = fixture("omp", capture("omp-19.3-other/08-space-on-other.txt")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { com.billmongan.herdrdroid.herdr.OmpAsk.isOpenEmptyOther(it.label) }
        afterText = capture("omp-19.3-other/09-typed.txt")
        var delivered = false
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "tiger") { delivered = true }
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf("text:tiger", "enter"), sent)
        assertTrue(delivered)
    }

    // PR #31 review 3: Oh My Pi's Other on Herdr Core (no screen check): no move, no text, no Enter.
    @Test fun p3OmpOtherOnHerdrCoreSendsNothing() = fixture("omp", omp("30-narrow-question")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { it.label == "Other: type your own" }
        setBackend(com.billmongan.herdrdroid.herdr.Backend.CORE)
        afterSend = ompOnOther
        afterText = omp("31-direct-text-no-space")
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "tiger") { error("delivered") }
        drainWithTime { !vm.answerInFlight("p1") }
        // The fixture's Core reads fail quietly (as the c2 tests), so the refusal may come at the read or at the
        // missing guard; either way no move, text or Enter reaches the pane.
        assertEquals(emptyList<String>(), sent)
    }

    // PR #31 review 3: the screen changed after the card's read: the guarded check refuses the first write.
    @Test fun p3OmpOtherWithAChangedViewportSendsNothing() = fixture("omp", omp("30-narrow-question")) {
        readSelectedPane()
        val card = displayed()
        val other = card.choices.single { it.label == "Other: type your own" }
        afterSend = ompOnOther
        afterText = omp("31-direct-text-no-space")
        var changed = false
        beforeCheck = { if (!changed) { changed = true; frame = omp("32-after-bracketed-paste") } }
        vm.answerTyped(checkNotNull(vm.paneTextTarget), card, other, "tiger") { error("delivered") }
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue(changed)
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aClaudeQuestionWithTheTopOffScreenStillHoldsTheMessage() = fixture("claude", liveAsk) {
        readSelectedPane()
        val card = displayed().copy(topOffScreen = true)
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", card, vm.cardTarget("p1"), terminalView = false)
        assertEquals(ComposerRoute.QUEUED, route)
        assertEquals("hello", vm.queued.single().text)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isEmpty())
    }

    // PR #31 review 5: the Send path during the opening preview, with a cached Claude Other card and the live pane
    // cleared: no answer draft, no write-in answer; the ordinary message goes as a message.
    @Test fun p5PreviewCardWithAClaudeWriteInIsNotAnswered() = fixture("claude", afterCancel) {
        readSelectedPane()
        val cached = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(liveAsk, true, "claude")).forCard()
        assertTrue(cached.choices.any { cached.isClaudeWriteInChoice(it) })
        assertEquals(cached, vm.confirmedComposerQuestion(cached, preview = false))
        assertNull(vm.confirmedComposerQuestion(cached, preview = true))
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", cached, vm.cardTarget("p1"),
            terminalView = false, preview = true)
        assertEquals(ComposerRoute.SENT, route)
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertEquals(listOf("text:hello", "enter"), sent)
        assertNull("no answer draft was made", vm.chatAnswerDraft(vm.current?.id, "p1"))
    }

    // (c) Claude re-asks in place (claude 20 to 22): a second AskUserQuestion replaces the first at once, and
    // "Chat about this" moves from 5 to 4. The card follows the new question; the old card sends nothing.

    private fun claude(name: String) = capture("hd2215/claude/$name.ansi")

    @Test fun claudeReAskInPlaceRefreshesTheCardAndNeverSendsTheOldChoice() = fixture("claude", claude("20-reask-1")) {
        readSelectedPane()
        val first = displayed()
        assertTrue(first.question, first.question.contains("color"))
        afterKeys = { _ -> claude("21-reask-2") }
        afterSend = claude("21-reask-2")
        vm.answerChoice("p1", first, first.choices.first { it.label == "Red" }, target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        val afterFirst = sent.toList()
        assertEquals("one answer for Red: $afterFirst", 1, afterFirst.size)
        readSelectedPane()
        val second = displayed()
        assertTrue(second.question, second.question.contains("animal"))
        assertEquals(listOf("Cat", "Dog"), second.choices.take(2).map { it.label })
        assertEquals("4", second.choices.single { it.label == "Chat about this" }.keys)
        // The old card's Green, tapped late: the dialog on screen is a different question. Nothing goes.
        vm.answerChoice("p1", first, first.choices.first { it.label == "Green" }, target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("nothing sent for the old card: $sent", afterFirst, sent)
        // The new card's Dog goes once.
        afterKeys = { _ -> claude("22-reask-done") }
        afterSend = claude("22-reask-done")
        vm.answerChoice("p1", second, second.choices.first { it.label == "Dog" }, target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("one more answer for Dog: $sent", afterFirst.size + 1, sent.size)
    }

    private fun capture(path: String) = checkNotNull(javaClass.getResource("/captures/$path")) { path }.readText().trimEnd()

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
