package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.diag.ParserGap
import com.billmongan.herdrdroid.diag.ParserGaps
import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.20: when a question is being read, read, or proven unreadable ([QuestionReads]). */
class QuestionReadState2220Test {
    private fun screenOf(c: QuestionCaptures.Capture) = c.screen.readText().replace("\r", "")

    /** Every captured question that reads as a card, drawn in 2, 3 and 5 pieces, each piece read three times. */
    @Test fun noCaptureFailsWhileItIsDrawn() = runBlocking {
        val failures = mutableListOf<String>()
        var cells = 0
        for (c in QuestionCaptures.all()) {
            if ("freehand" in c.id) continue
            val full = runCatching { QuestionCaptures.card(c) }.getOrNull()
            if (!ChatFallback.confident(full)) continue
            val rows = screenOf(c).split("\n").dropLastWhile { stripAnsi(it).isBlank() }
            val from = maxOf(0, rows.size - 20)
            for (pieces in listOf(2, 3, 5)) {
                val reads = QuestionReads()
                val confirm = QuestionConfirm()
                var before: List<String>? = null
                for (n in 0 until pieces) {
                    val screen = rows.take(from + (rows.size - from) * n / pieces).joinToString("\n")
                    // A part of only blank rows draws nothing; reads that show no change for 2 s are another test.
                    val drawn = QuestionReads.questionRows(screen)
                    if (drawn == before) continue
                    before = drawn
                    val card = runCatching { QuestionCaptures.pipelineCard(screen, c.agent, true, null, null) { null } }.getOrNull()
                    val read = card?.let { runCatching { questionRead(screen, it, c.agent, null, true) }.getOrNull() }
                    repeat(3) {
                        cells++
                        val shows = confirm.decide("p", read).shows
                        val s = reads.onRead("p", screen, c.agent, card, shows == CardShows.CARD, waits = true)
                        if (s == QuestionState.FAILED) failures += "${c.id} piece $n of $pieces, read ${it + 1}"
                    }
                }
                val s = reads.onRead("p", rows.joinToString("\n"), c.agent, full, confirmed = true, waits = true)
                if (s != QuestionState.READ) failures += "${c.id}: whole, but $s"
            }
        }
        println("2.2.20 pieces: $cells reads, ${failures.size} failed while drawing")
        assertTrue("$cells", cells > 1_000)
        assertTrue("${failures.size} of $cells\n" + failures.take(80).joinToString("\n"), failures.isEmpty())
    }

    private fun QuestionReads.read(screen: String, waits: Boolean = true, logged: Boolean = false) =
        onRead("p", screen, "claude", null, confirmed = false, waits = waits, logged = logged)
    private val whole = "────────────\n Choose how it folds\n\n   <inward>  <outward>\n\n Enter to select · Esc to cancel"

    @Test fun aWholeDialogFailsOnItsSecondEqualRead() {
        val r = QuestionReads()
        assertEquals(QuestionState.READING, r.read(whole))
        assertEquals(QuestionState.FAILED, r.read(whole))
        // The fallback's own keys move the highlight; it stays up.
        assertEquals(QuestionState.FAILED, r.read(whole.replace("  <outward>", "❯ <outward>")))
        // Another question is read from the start.
        assertEquals(QuestionState.READING, r.read("● Other work entirely\n● And more\n Name the file\n\n Enter to confirm · Esc to cancel"))
    }

    /** Copilot's hints are not its last row, but the caller may know that all of it is there. */
    @Test fun aCallerCanSayTheDialogIsWhole() {
        val own = QuestionReads()
        fun known() = own.onRead("p", whole, "copilot", null, confirmed = false, waits = true, whole = true)
        known()
        assertEquals(QuestionState.FAILED, known())
        val chat = QuestionReads()
        fun inChat() = chat.onRead("p", whole, "copilot", null, confirmed = false, waits = true)
        inChat()
        assertEquals(QuestionState.READING, inChat())
    }

    @Test fun aChangedRowStartsTheCountAgain() {
        val r = QuestionReads()
        r.read(whole)
        assertEquals(QuestionState.READING, r.read(whole.replace("<inward>", "<inward>  <sideways>")))
    }

    /** Output that never stops over a dialog no parser knows: after enough reads it has failed, and stays so. */
    @Test fun aRowThatChangesOnEveryReadDoesNotReadForEver() {
        val r = QuestionReads()
        val words = listOf("red", "green", "blue", "white", "black")
        val states = (1..40).map { r.read("● Built the ${words[it % 5]} ${words[it % 4]} part\n$whole") }
        val failed = states.indexOf(QuestionState.FAILED)
        assertTrue("failed at read ${failed + 1}", failed in 10..29)
        assertTrue("and never goes back to reading", states.drop(failed).all { it == QuestionState.FAILED })
    }

    /** A dialog that looks much like the failed one is a new one, read from the start. */
    @Test fun aFailedQuestionDoesNotStickToASimilarOne() {
        fun ask(what: String, a: String, b: String) = "● Step one is done\n● Step two is done\n● Step three is done\n● Step four is done\n────────────\n $what\n\n   <$a>  <$b>\n\n Enter to select · Esc to cancel"
        val r = QuestionReads()
        repeat(2) { r.read(ask("Choose how it folds", "inward", "outward")) }
        assertEquals(QuestionState.READING, r.read(ask("Delete the old branch", "now", "later")))
    }

    @Test fun aTimerIsNotAChange() {
        val r = QuestionReads()
        r.read("✻ Brewed for 12s\n$whole")
        assertEquals(QuestionState.FAILED, r.read("✻ Brewed for 13s\n$whole"))
    }

    @Test fun aStatusWithNoRowsWaitsLonger() {
        val r = QuestionReads()
        val rows = "● Let me look.\n  Some text"
        repeat(QuestionReads.STATUS_READS - 1) { assertEquals(QuestionState.READING, r.read(rows)) }
        assertEquals(QuestionState.FAILED, r.read(rows))
        assertEquals(QuestionState.NONE, r.read(rows, waits = false))
    }

    @Test fun junieTerminalCardWaitsForTheReadToFinish() {
        val card = Prompt("Junie", emptyList(), terminalReview = true, junieDialog = true)
        assertTrue(cardFor(QuestionState.READING, card, "Junie", whole)!!.readingQuestion)
        assertEquals(card, cardFor(QuestionState.FAILED, card, "Junie", whole))
    }

    @Test fun freehandTerminalCardWaitsForTheReadToFinish() {
        val card = Prompt("Freehand", emptyList(), terminalReview = true, freehandPicker = true)
        assertTrue(cardFor(QuestionState.READING, card, "Freehand", whole)!!.readingQuestion)
        assertEquals(card, cardFor(QuestionState.FAILED, card, "Freehand", whole))
    }

    @Test fun theCardsWordsFollowTheState() {
        val unread = unreadQuestionCard("Claude")
        assertTrue(cardFor(QuestionState.READING, unread, "Claude", whole)!!.readingQuestion)
        assertTrue(cardFor(QuestionState.FAILED, readingQuestionCard("Claude"), "Claude", whole)!!.unreadQuestion)
        assertFalse(ChatFallback.offered(QuestionState.READING, armed = true))
        assertFalse(ChatFallback.offered(QuestionState.READ, armed = false))
        assertTrue(ChatFallback.offered(QuestionState.FAILED, armed = false))
        assertTrue("a refused send keeps its way forward", ChatFallback.offered(QuestionState.READ, armed = true))
    }

    @Test fun aGapIsKeptOnce() {
        ParserGaps.kept.clear()
        repeat(2) { ParserGaps.add(ParserGap(it.toLong(), "claude", "1", whole.lines())) }
        assertEquals(1, ParserGaps.kept.size)
        repeat(ParserGaps.MAX + 5) { ParserGaps.add(ParserGap(0, "claude", "1", listOf("row $it"))) }
        assertEquals(ParserGaps.MAX, ParserGaps.kept.size)
        ParserGaps.kept.clear()
    }
}
