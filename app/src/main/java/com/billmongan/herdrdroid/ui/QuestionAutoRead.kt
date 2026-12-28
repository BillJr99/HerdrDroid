package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.UNREAD_SCREEN

/**
 * 2.2.15 (the user, 2026-12-04: "Really lean into making questions robust and answerable and non blocking ... and able
 * to recover when panes are stuck automatically ... No need to prompt me to see the entire question or to refresh a
 * question just do it"): a question card that is not yet the whole, answerable question (the "Reading it..." card,
 * the couldn't-read card, a review card) is read again by the app itself, a fresh live read with no keys sent, on a
 * bounded backoff. The card resolves to the verified question as soon as a read confirms it (the card changes and
 * the reads stop). Refresh question is only a secondary fallback, offered after the first [BEFORE_REFRESH] reads;
 * after the last read the card says plainly that the app stopped reading by itself.
 */
internal object QuestionAutoRead {
    /** The pause before each automatic read: 1, 2, 4, 8, 15, 30, 30 and 30 s (8 reads, about 2 minutes in all). */
    val PAUSES_MS: List<Long> = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L, 30_000L)

    /** Automatic reads before Refresh question is offered at all (and then only as a secondary button). */
    const val BEFORE_REFRESH = 3

    enum class Phase {
        /** Reading by itself; nothing to tap. */
        READING,
        /** Still reading by itself; Refresh question is offered as a fallback. */
        READING_WITH_FALLBACK,
        /** Every automatic read ran and none confirmed the question: a clear final state. */
        STOPPED,
    }

    fun phase(readsDone: Int): Phase = when {
        readsDone < BEFORE_REFRESH -> Phase.READING
        readsDone < PAUSES_MS.size -> Phase.READING_WITH_FALLBACK
        else -> Phase.STOPPED
    }

    fun refreshOffered(readsDone: Int): Boolean = phase(readsDone) != Phase.READING

    /** The cards the app reads again by itself: anything that is not yet a whole, answerable question. */
    fun wanted(p: Prompt): Boolean =
        p.logChecking || p.terminalReview || p.readingQuestion || p.unreadQuestion ||
            (p.choices.isEmpty() && p.region == listOf(UNREAD_SCREEN))

    /**
     * Runs the reads: before each, the pause; then, if the card still needs it ([stillWanted]), one [read] (no keys)
     * and [done] with the count so far. Stops at once when the card no longer needs it. Returns the reads made.
     */
    suspend fun run(
        stillWanted: () -> Boolean,
        read: suspend () -> Unit,
        done: (Int) -> Unit,
        pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
        pauses: List<Long> = PAUSES_MS,
    ): Int {
        var reads = 0
        for (ms in pauses) {
            pause(ms)
            if (!stillWanted()) break
            // A failed read is one more try, never the end of the reads (the next pause still comes).
            try { read() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
            reads++
            done(reads)
        }
        return reads
    }

    /** The note under a card that is still being read, by phase; null when there is nothing to add. */
    fun note(p: Prompt, readsDone: Int): String? = when (phase(readsDone)) {
        Phase.READING, Phase.READING_WITH_FALLBACK -> "The app keeps reading it by itself."
        Phase.STOPPED -> if (p.unreadQuestion || p.region == listOf(UNREAD_SCREEN))
            "The app read this pane ${PAUSES_MS.size} times by itself and still couldn't read its screen. It stopped " +
                "reading by itself: Refresh question reads it again, Show terminal shows the pane."
        else
            "The app read this question ${PAUSES_MS.size} times by itself and it has not settled. It stopped reading " +
                "by itself: Refresh question reads it again, Show terminal shows the pane."
    }
}

/**
 * The automatic reads of [p] as the Chat card runs them ([QuestionAutoRead]): restarts for each new card (a read that
 * changes the card starts over, and a verified card is not read again), and returns the reads made so far.
 * [key] names the pane; [enabled] is false for the opening preview.
 */
@Composable
internal fun rememberQuestionAutoReads(p: Prompt, key: Any?, enabled: Boolean, read: suspend () -> Unit): Int {
    val wanted = QuestionAutoRead.wanted(p)
    val currentRead by rememberUpdatedState(read)
    var reads by remember(key, p.question, p.terminalReview, p.readingQuestion, p.unreadQuestion, p.topOffScreen, p.region) { mutableStateOf(0) }
    LaunchedEffect(key, p.question, p.terminalReview, p.readingQuestion, p.unreadQuestion, p.topOffScreen, p.region, enabled) {
        if (!enabled || !wanted) return@LaunchedEffect
        QuestionAutoRead.run(stillWanted = { true }, read = { currentRead() }, done = { reads = it })
    }
    return reads
}
