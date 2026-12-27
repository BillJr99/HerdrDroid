package com.billmongan.herdrdroid.diag

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 2.2.33: the reports behind Report this, on the phone. */
class FailureReport2233Test {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = File(folder.root, "reports")
    private val minute = 60_000L

    private fun failure(at: Long, reason: String = "Not sent: the pane is busy.", pane: String? = "p1", screen: List<String>? = listOf("screen at $at"),
                        leftOut: String? = null, mark: String? = null) =
        Failure("srv", pane, "claude", reason, listOf(reason, "Agent: claude"), screen, leftOut, mark, at)

    @Test fun theSameFailureIsCountedInOneReport() {
        val store = FailureReports(dir)
        val first = store.record(failure(0, "Not sent: held for 3 minutes."))
        val again = store.record(failure(minute, "Not sent: held for 5 minutes."))
        assertEquals(first.id, again.id)
        assertEquals(2, again.count)
        // Nobody reviewed the first, so the report shows the newest.
        assertTrue(again.text().contains("screen at $minute"))
        assertTrue(again.text().contains("Happened 2 times"))
        assertNotEquals(first.id, store.record(failure(2 * minute, "Not sent: another reason.")).id)
    }

    @Test fun oneFailureSaidTwiceAtOnceCountsOnce() {
        val store = FailureReports(dir)
        store.record(failure(0))
        assertEquals(1, store.record(failure(500)).count)
    }

    @Test fun aKeptReportAndOneUnderReviewKeepTheirText() {
        val store = FailureReports(dir)
        val id = store.record(failure(0)).id
        store.reviewing = id
        assertTrue(store.record(failure(minute)).text().contains("screen at 0"))
        store.keep(id, listOf("only this"), " my note ")
        store.reviewing = null
        val after = store.record(failure(2 * minute))
        assertEquals(3, after.count)
        assertEquals(listOf("only this"), after.lines)
        assertTrue(after.text().endsWith("Note: my note\n"))
        assertEquals(listOf(id), store.kept().map { it.id })
    }

    @Test fun reportsSurviveProcessDeathAndAPrivateScreenIsNeverWritten() {
        val open = FailureReports(dir).record(failure(0))
        val hidden = FailureReports(dir).let { s ->
            s.record(failure(1, "Could not confirm delivery.", screen = listOf("class list"), leftOut = "private")).also {
                assertEquals(listOf("Screen at that moment:", "class list"), s.leftOutScreen(it.id))
            }
        }
        assertFalse(dir.listFiles().orEmpty().any { "class list" in it.readText() })
        assertFalse(hidden.text().contains("class list"))
        val restarted = FailureReports(dir)
        assertEquals(open, restarted.get(open.id))
        assertEquals("private", restarted.get(hidden.id)?.leftOut)
        assertNull(restarted.leftOutScreen(hidden.id))
    }

    @Test fun lockingForgetsScreensThatWereLeftOut() {
        val store = FailureReports(dir)
        val r = store.record(failure(0, leftOut = "private"))
        store.forgetScreens()
        assertNull(store.leftOutScreen(r.id))
        assertNotNull(store.get(r.id))
    }

    @Test fun theSameFailureOfAnotherPaneIsAnotherReport() {
        val store = FailureReports(dir)
        val one = store.record(failure(0, pane = "p1"))
        assertNull(store.find("srv", "p2", "claude", "Not sent: the pane is busy."))
        store.keep(one.id, one.lines, "")
        val two = store.record(failure(500, pane = "p2"))
        assertNotEquals(one.id, two.id)
        assertEquals(1, two.count)
        assertTrue(two.text().contains("screen at 500"))
        assertEquals(1, store.get(one.id)?.count)
        assertEquals(one.id, store.find("srv", "p1", "claude", "Not sent: the pane is busy.")?.id)
    }

    @Test fun aReportThatCouldNotBeWrittenIsNotCalledStored() = kotlinx.coroutines.runBlocking {
        // A file where the folder should be, as when nothing can be written.
        dir.writeText("")
        val store = FailureReports(dir)
        val id = store.record(failure(0)).id
        store.keep(id, listOf("mine"), "")
        assertFalse(store.stored(id))
        assertEquals(listOf("mine"), store.get(id)?.lines)
        dir.delete()
        store.keep(id, listOf("mine"), "")
        assertTrue(store.stored(id))
        assertEquals(listOf("mine"), FailureReports(dir).get(id)?.lines)
    }

    @Test fun storageIsOnlyTouchedOnItsOwnThreadAndInOrder() {
        val waiting = ArrayDeque<Runnable>()
        val store = FailureReports(dir) { waiting += it }
        val a = store.record(failure(0))
        val b = store.record(failure(minute, "Not sent: another reason."))
        store.keep(a.id, listOf("last"), "")
        store.delete(b.id)
        assertFalse(dir.exists())
        waiting.forEach { it.run() }
        val after = FailureReports(dir)
        assertEquals(listOf("last"), after.get(a.id)?.lines)
        assertNull(after.get(b.id))
    }

    @Test fun reportsFromBeforeAreReadOnTheStoragesOwnThread() {
        val before = FailureReports(dir)
        val old = before.record(failure(0))
        before.keep(old.id, old.lines, "")
        val gone = before.record(failure(minute, "Not sent: another reason."))
        val waiting = ArrayDeque<Runnable>()
        val store = FailureReports(dir) { waiting += it }
        assertFalse(store.ready)
        assertTrue(store.kept().isEmpty())
        val new = store.record(failure(2 * minute, "Not sent: a third reason."))
        waiting.removeFirst().run()
        assertTrue(store.ready)
        assertEquals(listOf(old.id), store.kept().map { it.id })
        assertNotNull(store.get(new.id))
        store.delete(gone.id)
        waiting.forEach { it.run() }
        assertNull(FailureReports(dir).get(gone.id))
        assertNotNull(FailureReports(dir).get(new.id))
    }

    /** The store as it is after a start, with [early] done before the stored reports are in. */
    private fun startedLate(early: (FailureReports) -> Unit): FailureReports {
        val waiting = ArrayDeque<Runnable>()
        val store = FailureReports(dir) { waiting += it }
        early(store)
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
        return store
    }

    @Test fun anEarlyFailureJoinsTheStoredReportAndKeepsItsText() {
        val before = FailureReports(dir)
        val old = before.record(failure(0))
        before.keep(old.id, listOf("mine"), "my note")
        var early = ""
        val store = startedLate { early = it.record(failure(minute)).id }
        assertNotEquals(old.id, early)
        val r = checkNotNull(store.find("srv", "p1", "claude", "Not sent: the pane is busy."))
        assertEquals(old.id, r.id)
        assertEquals(listOf("mine") to "my note", r.lines to r.note)
        assertEquals(2, r.count)
        assertTrue(r.kept)
        // A review that was opened with the early id shows the stored report.
        assertEquals(r, store.get(early))
        assertEquals(3, store.record(failure(2 * minute)).count)
        assertEquals(1, dir.listFiles().orEmpty().size)
        assertEquals(old.id, FailureReports(dir).kept().single().id)
    }

    @Test fun anEarlyFailureNobodyKeptReplacesTheOldMomentUnderItsId() {
        val old = FailureReports(dir).record(failure(0))
        val store = startedLate { it.record(failure(minute, screen = listOf("private row"), leftOut = "Private.")) }
        val r = checkNotNull(store.get(old.id))
        assertEquals(2, r.count)
        assertEquals("Private.", r.leftOut)
        assertTrue("private row" in store.leftOutScreen(old.id).orEmpty())
        assertEquals(1, dir.listFiles().orEmpty().size)
    }

    @Test fun textKeptBeforeTheReportsWereInIsNeverLost() {
        val before = FailureReports(dir)
        val old = before.record(failure(0))
        val store = startedLate { s -> s.record(failure(minute)).let { s.keep(it.id, listOf("early"), "") } }
        assertEquals(listOf("early"), store.get(old.id)?.lines)
        // The stored one is kept now, so a second kept one stays beside it.
        val both = startedLate { s -> s.record(failure(2 * minute)).let { s.keep(it.id, listOf("later"), "") } }
        assertEquals(setOf(listOf("early"), listOf("later")), both.kept().map { it.lines }.toSet())
    }

    @Test fun oldMomentsGoAndKeptReportsStay() {
        val store = FailureReports(dir)
        val r = store.record(failure(0))
        store.keep(r.id, r.lines, "")
        repeat(FailureReports.MOMENTS + 5) { store.record(failure(it * minute, "Not sent.", mark = "question $it")) }
        assertEquals(FailureReports.MOMENTS + 1, dir.listFiles().orEmpty().size)
        assertNotNull(store.get(r.id))
    }

    @Test fun questionsThatFailTheSameWayAreToldApart() {
        val store = FailureReports(dir)
        val one = store.record(failure(0, "No card.", mark = "a"))
        val two = store.record(failure(minute, "No card.", mark = "b"))
        assertNotEquals(one.id, two.id)
        assertEquals(two.id, store.find("srv", "p1", "claude", "No card.")?.id)
        assertEquals(one.id, store.find("srv", "p1", "claude", "No card.", "a")?.id)
        assertNull(store.find("other", "p1", "claude", "No card."))
    }

    @Test fun deleteTakesTheFileToo() {
        val store = FailureReports(dir)
        store.delete(store.record(failure(0)).id)
        assertEquals(0, dir.listFiles().orEmpty().size)
    }

    @Test fun aDamagedFileIsDroppedAlone() {
        val r = FailureReports(dir).record(failure(0))
        File(dir, "bad.json").writeText("{")
        assertEquals(r, FailureReports(dir).get(r.id))
        assertFalse(File(dir, "bad.json").exists())
    }

    @Test fun onlyNotesOfAFailureOfferAReport() {
        for (note in listOf("Not sent. Reconnect and check the question before trying again.", "Could not confirm delivery. Refresh the question before trying again.",
            "Answer not confirmed. Check the original conversation.", "Not confirmed: the message to Codex may have gone in (reset).",
            "Your text is in the answer box on the computer, but Enter was not pressed. Check the pane, then answer again.",
            "Couldn't send terminal input: wait for a verified read and try again.", "Nothing was sent: the sign-in screen changed or could not be checked.",
            "Delivery unconfirmed. Check Codex before sending again.", "Hermes refused the answer.")) assertTrue(note, FailureReports.isFailure(note))
        for (note in listOf("Debug bundle copied", "Message sent.", "Queued. It runs as soon as Claude can take it.", "Answer confirmed", null))
            assertFalse("$note", FailureReports.isFailure(note))
    }
}
