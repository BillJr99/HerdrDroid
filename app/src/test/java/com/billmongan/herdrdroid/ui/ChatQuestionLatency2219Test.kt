package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QuestionConfirm
import com.billmongan.herdrdroid.herdr.QuestionRead
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user: "Question rendering has to be faster"): the time from a dialog settling on the pane to its card
 * in Chat, on a fake clock. The Chat view's own screen-read loop is replayed against the real [QuestionConfirm]:
 * before 2.2.19 with [ChatCadence.baseGapMs] alone, now with [ChatCadence]. The dialog starts drawing at 1 s and
 * settles [DRAW_MS] later; every start phase of the loop within its gap is tried, 10 ms apart.
 */
class ChatQuestionLatency2219Test {
    private val settled = Prompt("Which region should get the patch?",
        listOf(Choice("us-east", "1", false), Choice("us-west", "2", false)))

    private data class Result(val cardMs: Long, val answerableMs: Long)

    private fun run(status: Status, structured: Boolean, phase: Long, complete: Boolean, fast: Boolean): Result {
        val confirm = QuestionConfirm()
        val cadence = ChatCadence()
        val appears = 1_000L
        val settles = appears + DRAW_MS
        var t = phase
        var pending = false
        var answerable = -1L
        var drawStep = 0
        while (t < 60_000L) {
            val read = when {
                t < appears -> null
                // Half drawn: a different partial dialog each read, its top not yet proven.
                t < settles -> QuestionRead(settled.copy(question = "partial ${drawStep++}"), topped = false, complete = false)
                else -> QuestionRead(settled, topped = true, complete = complete)
            }
            val v = confirm.decide("s|p", read)
            if (read != null && answerable < 0 && (fast || v.shows == CardShows.CARD)) answerable = t
            if (v.shows == CardShows.CARD) return Result(t - settles, answerable - appears)
            pending = v.shows == CardShows.READING
            t += if (fast) cadence.gapMs(status, liveNow = false, readProblem = false, structured = structured, pending = pending)
                else ChatCadence.baseGapMs(status, liveNow = false, readProblem = false, structured = structured)
        }
        error("never confirmed")
    }

    private fun worst(status: Status, structured: Boolean, complete: Boolean, fast: Boolean): Pair<Result, Long> {
        val gap = ChatCadence.baseGapMs(status, false, false, structured)
        val all = (0 until gap step 10).map { run(status, structured, it, complete, fast) }
        return Result(all.maxOf { it.cardMs }, all.maxOf { it.answerableMs }) to all.sumOf { it.cardMs } / all.size
    }

    @Test fun cardIsUpWithinAboutASecondOfTheScreenSettling() {
        val rows = mutableListOf<String>()
        for ((name, status, structured) in listOf(
            Triple("needs you", Status.NEEDS_YOU, false),
            Triple("working (herdr not yet blocked)", Status.WORKING, false),
            Triple("idle, chat-log view", Status.IDLE, true),
        )) for (complete in listOf(true, false)) {
            val (before, beforeMean) = worst(status, structured, complete, fast = false)
            val (after, afterMean) = worst(status, structured, complete, fast = true)
            rows += "%-32s %-9s card worst %5d -> %5d ms (mean %5d -> %5d); answerable worst %5d -> %5d ms after it appears".format(
                name, if (complete) "footer" else "no footer", before.cardMs, after.cardMs, beforeMean, afterMean,
                before.answerableMs, after.answerableMs)
            assertTrue("$name: never slower", after.cardMs <= before.cardMs)
            // Answerable (the raw-key panel) at the first read that shows the dialog: within one base gap.
            assertTrue("$name: answerable at once", after.answerableMs <= ChatCadence.baseGapMs(status, false, false, structured))
            if (status != Status.IDLE) {
                // Once a read has seen the dialog, a complete one confirms within 250 ms more; footerless within 750 ms.
                val limit = (if (complete) 1_000L else 1_500L)
                assertTrue("$name ${after.cardMs} ms", after.cardMs <= limit)
            }
        }
        println("2.2.19 question latency (fake clock, dialog draws for $DRAW_MS ms):\n" + rows.joinToString("\n"))
    }

    @Test fun fastReadsAreBounded() {
        val c = ChatCadence()
        val gaps = (1..40).map { c.gapMs(Status.NEEDS_YOU, false, false, false, pending = true) }
        assertTrue(gaps.take(ChatCadence.FAST_READS).all { it == ChatCadence.FAST_GAP_MS })
        assertTrue(gaps.drop(ChatCadence.FAST_READS).all { it == 750L })
        // A new question starts a new budget.
        c.gapMs(Status.NEEDS_YOU, false, false, false, pending = false)
        assertTrue(c.gapMs(Status.NEEDS_YOU, false, false, false, pending = true) == ChatCadence.FAST_GAP_MS)
    }

    private companion object { const val DRAW_MS = 300L }
}
