package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.OmpAskWhole
import com.billmongan.herdrdroid.herdr.OmpTallSim
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.PromptMemo
import com.billmongan.herdrdroid.herdr.Status
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.33: the open pane's card of an Oh My Pi Ask taller than its box, read and answered from the chat. The pane is simulated. */
@RunWith(AndroidJUnit4::class)
class OmpAskTallVm2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Before fun fresh() { OmpAskWhole.clear(); PromptMemo.clear() }
    @After fun after() = fresh()

    private val options = (1..9).map { "Option number $it with its own words" }
    private fun sim() = OmpTallSim(listOf("The plan names a slot that is taken."), "Which slot is next?", options, listOf("The first one is free."), height = 7)

    private fun on(sim: OmpTallSim, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("omp", sim.frame())
        try {
            f.foreground(true)
            f.status(Status.NEEDS_YOU)
            f.afterKeys = { sim.key(it) }
            f.afterTextFn = { sim.type(it) }
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.card(): Prompt? = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Agent")
    private fun SuccessiveCardAnswerTest.Fixture.whole(): Prompt {
        repeat(3) { readSelectedPane() }
        drainWithTime { !vm.isScanningTallAsk("fixture", "p1") && card().let { it?.ompPart == false && it.choices.isNotEmpty() || it?.ompPart != true && run { readSelectedPane(); false } } }
        return card()!!
    }

    @Test fun theOpenPanesQuestionIsReadByItself() { val s = sim(); on(s) {
        repeat(3) { readSelectedPane() }
        assertTrue("at once a card, with what shows", card()!!.ompPart)
        val p = whole()
        assertEquals(options + "Other: type your own" + OmpAsk.CANCEL_LABEL, p.choices.map { it.label }.filter { it != OmpAsk.SUBMIT_LABEL })
        assertEquals(0, s.cursor)
        assertFalse(s.onSubmit)
        assertNull(s.submitted)
    } }

    @Test fun aChoiceOutOfSightIsMovedToCheckedAndSent() {
        for (start in listOf(0, 5, 9)) {
            fresh()
            val s = sim().apply { cursor = start; top = start }
            on(s) {
                val p = whole()
                sent.clear()
                vm.answerChoice("p1", p, p.choices[7], target = checkNotNull(vm.cardTarget("p1")))
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(options[7], s.submitted)
                assertEquals("enter", sent.last())
                assertEquals("Enter goes alone, after the row was seen", 1, sent.count { "enter" in it })
                assertFalse(s.onSubmit)
            }
        }
    }

    @Test fun aRowThatIsNotReachedIsNeverSent() { val s = sim(); on(s) {
        val p = whole()
        // The keys arrive, but somebody at the computer moves the highlight back.
        afterKeys = { s.key(it); s.cursor = 1; s.frame() }
        vm.answerChoice("p1", p, p.choices[7], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertNull(s.submitted)
    } }

    @Test fun aTypedAnswerBeforeTheRestIsReadIsSent() { val s = sim(); on(s) {
        repeat(3) { readSelectedPane() }
        val p = card()!!
        assertTrue(p.ompPart)
        val other = com.billmongan.herdrdroid.herdr.Choice("Other: type your own", OmpAsk.OTHER_UNREAD, false)
        var said: String? = null
        vm.answerTyped(checkNotNull(vm.cardTarget("p1")), p, other, "slot forty", { said = it }) {}
        drainWithTime { s.submitted != null || said != null }
        assertNull(said)
        assertEquals("Other: slot forty", s.submitted)
    } }

    @Test fun anotherAppScreenOpenMeansNoKeys() { val s = sim(); on(s) {
        vm.screen = Screen.Tabs
        repeat(3) { readSelectedPane() }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        assertEquals(emptyList<String>(), s.keys)
    } }

    private fun onTwo(sim: com.billmongan.herdrdroid.herdr.OmpTwoSim, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        OmpAskWhole.learn(checkNotNull(OmpAskWhole.ofLog(com.billmongan.herdrdroid.herdr.OmpAskTwo2233Test.log)), fromLog = true)
        val f = SuccessiveCardAnswerTest.Fixture("omp", sim.frame())
        try {
            f.foreground(true)
            f.status(Status.NEEDS_YOU)
            f.afterKeys = { sim.key(it) }
            repeat(3) { f.readSelectedPane() }
            f.sent.clear()
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
    private fun two(vararg picks: Int?, height: Int = 18) = com.billmongan.herdrdroid.herdr.OmpAskTwo2233Test.sim(*picks, height = height)

    @Test fun theAnsweredQuestionsAreSubmitted() { for (height in listOf(18, 14)) { fresh(); val s = two(0, 0, height = height); onTwo(s) {
        val p = card()!!
        vm.answerChoice("p1", p, p.choices.single { it.label == OmpAsk.SUBMIT_LABEL }, target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("$height: $sent", listOf<Int?>(0, 0), s.submitted)
        assertEquals(1, s.keys.count { it == "enter" })
    } } }

    @Test fun anAnswerIsChangedAndThenSubmitted() { val s = two(0, 0); onTwo(s) {
        val p = card()!!
        vm.answerChoice("p1", p, p.choices[1], target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf<Int?>(0, 1), s.picks)
        assertNull(s.submitted)
        repeat(3) { readSelectedPane() }
        val q = card()!!
        assertEquals("Submit all answers?", q.question)
        vm.answerChoice("p1", q, q.choices.single { it.label == OmpAsk.SUBMIT_LABEL }, target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals(listOf<Int?>(0, 1), s.submitted)
    } }

    @Test fun answersThatChangeOnTheWayAreNotSubmitted() { val s = two(0, 0); onTwo(s) {
        val p = card()!!
        afterKeys = { s.key(it); s.picks[0] = 1; s.frame() }
        vm.answerChoice("p1", p, p.choices.single { it.label == OmpAsk.SUBMIT_LABEL }, target = checkNotNull(vm.cardTarget("p1")))
        drainWithTime { !vm.answerInFlight("p1") }
        assertNull(s.submitted)
    } }
}
