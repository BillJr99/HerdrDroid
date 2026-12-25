package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskPick.LATER
import com.billmongan.herdrdroid.questions.AskPick.NO
import com.billmongan.herdrdroid.questions.AskPick.YES
import com.billmongan.herdrdroid.questions.AskRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The answers to the approval queue's requests, without their drawing: one tap sends, what goes together, and when a code is asked for. */
@RunWith(AndroidJUnit4::class)
class ApprovalForm2233Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val place = "list"

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rig.close() }
    }
    private val AskRig.form get() = vm.waiting.batch
    private fun AskRig.rows() = vm.waiting.open().sortedBy { it.item.id }
    /** A tap on each request in turn, the next one without a wait for the last. */
    private fun AskRig.choose(vararg picks: AskPick) { rows().zip(picks.toList()).forEach { (r, p) -> form.choose(place, r, p) }; idle() }
    private fun later(ms: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
    private fun AskRig.sent() = a.decided.map { it[0] to it[1] }
    private fun AskRig.code(digits: String) { form.code(digits); idle() }
    private fun AskRig.texts() = form.resultsAt(place).map { it.text }

    @Test fun eachTapSendsItsOwnAnswerAlsoAYesThatCannotBeUndone() = rig {
        a.ask("Q-1", undo = "no"); a.ask("Q-2"); a.ask("Q-3"); read()
        form.choose(place, row("Q-1"), YES); idle()
        assertEquals(listOf("Q-1" to "approve"), sent())
        form.choose(place, row("Q-2"), YES); idle()
        form.choose(place, row("Q-3"), NO); idle()
        assertEquals(listOf("Q-1" to "approve", "Q-2" to "approve", "Q-3" to "deny"), sent())
    }

    /** One that changed stops only itself: the others were tapped on their own cards. */
    @Test fun tapsWhileOneIsOnItsWayAllGoAndAChangedOneStopsOnlyItself() = rig {
        a.ask("Q-1"); a.ask("Q-2", command = "touch one.txt"); b.ask("Q-3"); read()
        val drawn = rows()
        a.ask("Q-2", command = "touch two.txt")
        drawn.forEach { form.choose(place, it, YES) }; idle()
        assertEquals(listOf("Q-1") to listOf("Q-3"), a.decided.map { it[0] } to b.decided.map { it[0] })
        assertEquals(listOf(COMMAND_CHANGED), form.resultsAt(place).filter { !it.done }.map { it.text })
        assertNull(form.pickOf(row("Q-2")))
    }

    @Test fun whatWentClearsItselfAndWhatDidNotStaysUntilItIsAnsweredOrGone() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); a.exits["Q-2"] = 1; a.exits["Q-3"] = 1; read()
        choose(YES, YES, YES)
        assertEquals(3, texts().size)
        later(20_000)
        assertEquals("the two that did not go", listOf("Q-2", "Q-3"), form.resultsAt(place).map { it.row.item.id })
        a.exits.remove("Q-2")
        form.choose(place, row("Q-2"), YES); idle(); later(20_000)
        assertEquals("answered again", listOf("Q-3"), form.resultsAt(place).map { it.row.item.id })
        a.end("Q-3", "denied", "telegram"); read(); later(20_000)
        assertEquals("its question is gone", emptyList<String>(), texts())
    }

    @Test fun notNowSendsNothingNeedsNoCodeAndIsAskedAgainOnTheNextOpen() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        choose(LATER, LATER)
        assertEquals(Triple(0, 0, 0), Triple(a.decided.size, a.answers.size, form.pending.size))
        assertEquals("it still waits", listOf(true, true), rows().map(form::putOff))
        read()
        assertEquals("a new reading of the list does not bring it back", listOf(true, true), rows().map(form::putOff))
        form.askAgain(listOf(row("Q-1")))
        assertEquals(listOf(false, true), rows().map(form::putOff))
        form.leave(place)
        assertEquals(listOf(false, false), rows().map(form::putOff)); assertEquals(listOf(null, null), rows().map(form::pickOf))
    }

    @Test fun aServerThatNeedsNoCodeIsNotAskedForOne() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        choose(YES, NO)
        assertEquals(0 to 2, form.pending.size to a.decided.size)
        assertEquals(2, texts().size)
        assertEquals("another place does not show it", 0, form.resultsAt("another").size)
    }

    @Test fun eachServerGetsItsOwnCodeAndAWrongOneKeepsEveryChoice() = rig {
        a.ask("Q-1"); a.ask("Q-2"); b.ask("Q-3"); a.decideExit = 5; b.decideExit = 5; b.code = "654321"; read()
        choose(YES, NO, YES)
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
        // Known for this connection: the next answer asks for the code at once.
        a.ask("Q-4"); read()
        val tried = a.decided.size
        choose(YES)
        assertEquals(tried to 1, a.decided.size to form.pending.size)
    }

    /** 2.3.5: the list is read once more right before the code goes, and that one look can fail. */
    @Test fun aListThatFailsOnceDoesNotLoseTheCode() = rig {
        a.ask("Q-1"); a.decideExit = 5; read()
        choose(YES); a.listFailsFor = 1
        code("123456"); later(3_000)
        assertEquals("the same code went, once", listOf("123456\n"), a.stdin)
        assertEquals("approved", a.items.getValue("Q-1").getString("status"))
    }

    @Test fun whileTheListCantBeReadTheCodeBoxStaysAndNothingIsSent() = rig {
        a.ask("Q-1"); a.decideExit = 5; read()
        choose(YES); a.listFails = true
        code("123456"); later(5_000)
        assertEquals(emptyList<String>(), a.stdin)
        assertEquals("the answer still waits for a code", listOf("Q-1" to true), form.pendingAt(place).map { it.row.item.id to it.approve })
        assertEquals(com.billmongan.herdrdroid.questions.CODE_NOT_SENT, form.codeNote)
        a.listFails = false
        code("123456"); later(3_000)
        assertEquals("approved", a.items.getValue("Q-1").getString("status"))
        assertEquals(0 to null, form.pending.size to form.codeNote)
    }

    /** The code left the phone, so the app never says that nothing was sent, and never sends that code again. */
    @Test fun aListThatFailsAfterTheCodeWentOutOffersNoSecondSend() = rig {
        for (breaks in listOf(false, true)) {
            a.ask("Q-1"); a.decideExit = 5; read()
            choose(YES); a.answerBreaks = breaks; a.downAfterCode = true
            code("123456"); later(5_000)
            assertEquals(listOf("123456\n"), a.stdin)
            assertEquals("it waits for no code", 0 to null, form.pending.size to form.codeNote)
            assertTrue(form.resultsAt(place).none { "othing was sent" in it.text })
            if (breaks) assertTrue(form.resultsAt(place).single().text.startsWith("The code was sent, but no answer to it came back."))
            assertEquals("", form.digits(a.server.id))
            a.downAfterCode = false; a.listFails = false; later(5_000)
            assertEquals("nothing goes a second time", 1, a.stdin.size)
            a.stdin.clear(); a.answerBreaks = false; a.items.clear(); read(); form.leave(place)
        }
    }

    @Test fun aHalfTypedCodeGoesWhenItIsClosedAndWhenTheAppIsLeft() = rig {
        a.ask("Q-1"); a.decideExit = 5; read()
        choose(YES); form.type(a.server.id, "123")
        assertEquals("123", form.digits(a.server.id))
        form.stopCode(); assertEquals("closed", "", form.digits(a.server.id))
        choose(YES); form.type(a.server.id, "123")
        vm.onBackground(); assertEquals("left", "", form.digits(a.server.id))
        vm.onForeground()
        choose(YES); form.type(a.server.id, "123456")
        assertEquals("sent", "", form.digits(a.server.id))
        // 2.3.5: also while another answer is on its way, which held the clearing back.
        a.ask("Q-2"); a.decideExit = 5; read(); choose(YES); form.type(a.server.id, "123")
        assertEquals("123", form.digits(a.server.id))
        a.listFailsFor = 2
        form.enter(place); form.choose(place, row("Q-2"), YES)
        assertTrue("on its way", form.busy)
        form.leave(place)
        assertEquals("left during another answer", "", form.digits(a.server.id))
        later(10_000)
        assertEquals("nor does anything wait for a code then", 0, form.pending.size)
        assertFalse("in no message", form.results.any { "123456" in it.text } || "123456" in form.codeNote.orEmpty())
    }

    @Test fun leavingKeepsTheChoicesAndNotTheWaitForACode() = rig {
        a.ask("Q-1"); a.decideExit = 5; read()
        choose(NO); code("999999")
        form.leave("another"); assertEquals(1, form.pending.size)
        form.leave(place)
        assertEquals(0, form.pending.size); assertNull(form.codeNote)
        assertEquals(NO, form.pickOf(row("Q-1")))
        code("123456"); assertEquals("a code without an answer goes nowhere", 1, a.stdin.size)
    }

    /** A turn of the phone builds the screen anew; that is not leaving it. */
    @Test fun aScreenThatIsBuiltAnewKeepsTheWaitForACodeAndAnotherPlaceEndsIt() = rig {
        a.ask("Q-1"); a.decideExit = 5; read()
        form.enter(place); choose(NO)
        form.exit(place); later(500); form.enter(place); later(5_000)
        assertEquals("the same place again", 1, form.pending.size)
        form.exit(place); form.enter("another")
        assertEquals("another place", 0, form.pending.size)
        form.exit("another"); form.enter(place); choose(NO); assertEquals(1, form.pending.size)
        form.exit(place); later(2_100)
        assertEquals("nowhere", 0, form.pending.size)
        assertEquals(NO, form.pickOf(row("Q-1")))
    }

    @Test fun aRequestThatChangesWhileTheCodeIsTypedStopsOnlyItself() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        choose(YES, YES)
        a.ask("Q-2", command = "touch other.txt")
        code("123456")
        assertEquals("the code went once, with the answer to the other one", listOf("123456\n") to 1, a.stdin to a.answers.size)
        assertEquals("approved", a.items.getValue("Q-1").getString("status"))
        assertEquals(setOf(COMMAND_CHANGED, "Approved: Q-1, worker. Made up."), texts().toSet())
        assertEquals("only the changed one is asked again", listOf("Q-2" to null), rows().map { it.item.id to form.pickOf(it) })
        assertEquals("and it needs a tap", 0, form.pending.size)
    }

    /** An answer can be changed while the code is asked for, and a request that ends elsewhere asks for no code. */
    @Test fun theAnswersThatWaitForTheCodeFollowTheTapsAndTheList() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        choose(YES, YES)
        assertEquals(1, a.decided.size)
        form.choose(place, row("Q-1"), NO); idle()
        assertEquals(mapOf("Q-1" to false, "Q-2" to true), form.pending.associate { it.row.item.id to it.approve })
        form.choose(place, row("Q-2"), LATER); idle()
        assertEquals(listOf("Q-1"), form.pending.map { it.row.item.id })
        a.end("Q-1", "denied", "telegram"); read()
        assertEquals(0, form.pending.size)
        assertEquals("nothing was sent with a code", 0, a.stdin.size)
    }

    @Test fun whileLockedTheFormHasNoResultsAndNoCodePage() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.decideExit = 5; read()
        choose(YES, NO)
        state("locked", true)
        assertEquals(0 to 0, form.pendingAt(place).size to form.resultsAt(place).size)
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
    }
}
