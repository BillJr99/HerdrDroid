package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.ASK_CHANGED
import com.billmongan.herdrdroid.questions.ASK_HELD_BACK
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskPick.LATER
import com.billmongan.herdrdroid.questions.AskPick.NO
import com.billmongan.herdrdroid.questions.AskPick.YES
import com.billmongan.herdrdroid.questions.AskRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.33: the steps of the approval form, without its drawing: which page is next, what goes out, and when a code is asked for. */
@RunWith(AndroidJUnit4::class)
class ApprovalForm2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val place = "list"

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rig.close() }
    }
    private val AskRig.form get() = vm.waiting.batch
    private fun AskRig.rows() = form.asked(vm.waiting.open().sortedBy { it.item.id })
    private fun AskRig.page() = form.page(place, rows())
    private fun AskRig.choose(vararg picks: AskPick) = picks.forEach { p -> rows().let { r -> form.choose(place, r, r[page()], p) } }
    /** The last choice sends by itself (2.3.0); this is the Send of a form that still shows its review. */
    private fun AskRig.sendAll() {
        idle()
        if (form.resultsAt(place).isEmpty() && form.pendingAt(place).isEmpty()) form.send(place, rows())
        idle()
    }
    private fun AskRig.code(digits: String) { form.code(digits); idle() }
    private fun AskRig.texts() = form.resultsAt(place).map { it.text }

    @Test fun aChoiceGoesOnToTheNextRequestWithoutOneAndThenToTheReview() = rig {
        a.ask("Q-1", undo = "no"); a.ask("Q-2"); a.ask("Q-3"); read()
        assertEquals(0, page())
        form.turn(place, rows(), 1)
        choose(YES); assertEquals(2, page())
        choose(NO); assertEquals("the one that was passed over", 0, page())
        // A yes that can't be undone keeps the review.
        choose(YES); assertEquals("the review", 3, page())
        form.turn(place, rows(), 1); choose(NO)
        assertEquals("changed from the review, and back to it", 3, page())
        assertEquals(listOf(YES, NO, NO), rows().map(form::pickOf))
        assertEquals("nothing went out", 0, a.decided.size)
        assertEquals("each place has its own page", 3, form.page("another", rows()))
    }

    @Test fun notNowSendsNothingNeedsNoCodeAndIsAskedAgainOnTheNextOpen() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        choose(LATER, LATER); sendAll()
        assertEquals(Triple(0, 0, 0), Triple(a.decided.size, a.answers.size, form.pending.size))
        assertEquals(0 to 2, rows().size to form.putOff(vm.waiting.open()).size)
        assertEquals("it still waits", 2, vm.waiting.open().size)
        read()
        assertEquals("a new reading of the list does not bring it back", 0, rows().size)
        form.askAgain(listOf(row("Q-1")))
        assertEquals(listOf("Q-1"), rows().map { it.item.id })
        form.leave(place)
        assertEquals(2, rows().size); assertEquals(listOf(null, null), rows().map(form::pickOf))
    }

    @Test fun aServerThatNeedsNoCodeIsNotAskedForOne() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        choose(YES, NO); sendAll()
        assertEquals(0 to 2, form.pending.size to a.decided.size)
        assertEquals(2, texts().size)
        assertEquals("another place does not show it", 0, form.resultsAt("another").size)
    }

    @Test fun eachServerGetsItsOwnCodeAndAWrongOneKeepsEveryChoice() = rig {
        a.ask("Q-1"); a.ask("Q-2"); b.ask("Q-3"); a.decideExit = 5; b.decideExit = 5; b.code = "654321"; read()
        choose(YES, NO, YES); sendAll()
        assertEquals(listOf(a, a, b).map { it.server.id }, form.pendingAt(place).map { it.row.serverId })
        code("12345"); assertEquals("five digits are no code", 0, a.stdin.size)
        code("999999")
        assertTrue(form.codeNote, form.codeNote.orEmpty().endsWith("Nothing changed. Your answers are kept."))
        assertEquals(3, form.pending.size); assertEquals(listOf(YES, NO, YES), rows().map(form::pickOf))
        read(); read()
        assertEquals("nothing sends a code again by itself", 1, a.stdin.size)
        code("123456")
        assertEquals(listOf(b.server.id), form.pending.map { it.row.serverId }); assertNull(form.codeNote)
        assertEquals("the first server's code did not go to the second", 0, b.stdin.size)
        code("654321")
        assertEquals(0 to 3, form.pending.size to texts().size)
        assertEquals(0, vm.waiting.open().size)
        // Known for this connection: the next Send asks for the code at once.
        a.ask("Q-4"); read(); choose(YES)
        val tried = a.decided.size
        sendAll()
        assertEquals(tried to 1, a.decided.size to form.pending.size)
    }

    @Test fun leavingKeepsTheChoicesAndNotTheWaitForACode() = rig {
        a.ask("Q-1"); a.decideExit = 5; read()
        choose(NO); sendAll(); code("999999")
        form.leave("another"); assertEquals(1, form.pending.size)
        form.leave(place)
        assertEquals(0, form.pending.size); assertNull(form.codeNote)
        assertEquals(NO, form.pickOf(row("Q-1")))
        code("123456"); assertEquals("a code without an answer goes nowhere", 1, a.stdin.size)
    }

    /** A turn of the phone builds the screen anew; that is not leaving it. */
    @Test fun aScreenThatIsBuiltAnewKeepsTheWaitForACodeAndAnotherPlaceEndsIt() = rig {
        fun later(ms: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        a.ask("Q-1"); a.decideExit = 5; read()
        form.enter(place); choose(NO); sendAll()
        form.exit(place); later(500); form.enter(place); later(5_000)
        assertEquals("the same place again", 1, form.pending.size)
        form.exit(place); form.enter("another")
        assertEquals("another place", 0, form.pending.size)
        form.exit("another"); form.enter(place); sendAll(); assertEquals(1, form.pending.size)
        form.exit(place); later(2_100)
        assertEquals("nowhere", 0, form.pending.size)
        assertEquals(NO, form.pickOf(row("Q-1")))
    }

    @Test fun aRequestThatChangesWhileTheCodeIsTypedStopsAllOfThem() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        choose(YES, YES); sendAll()
        a.ask("Q-2", command = "touch other.txt")
        code("123456")
        assertEquals("the code was not used", 0, a.stdin.size)
        assertEquals(listOf(ASK_HELD_BACK, ASK_CHANGED), texts())
        assertEquals(listOf(YES, null), rows().map(form::pickOf))
        assertEquals("the page is at the changed one", 1, page())
    }

    @Test fun whileLockedTheFormHasNoResultsAndNoCodePage() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        choose(YES, NO); sendAll()
        state("locked", true)
        assertEquals(0 to 0, form.pendingAt(place).size to form.resultsAt(place).size)
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
    }
}
