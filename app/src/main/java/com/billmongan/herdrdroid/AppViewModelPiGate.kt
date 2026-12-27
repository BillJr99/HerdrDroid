package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.PI_NO_UNSEEN
import com.billmongan.herdrdroid.herdr.PI_WAITS
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PiCall
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.isOmpCut
import com.billmongan.herdrdroid.herdr.isPiCut
import com.billmongan.herdrdroid.herdr.piCalls
import com.billmongan.herdrdroid.herdr.piTook
import com.billmongan.herdrdroid.herdr.withOmpLog
import com.billmongan.herdrdroid.herdr.withPiLog
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.Transcript
import com.billmongan.herdrdroid.transcript.thisSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

// 2.2.33: pi's permission prompt taller than its pane (herdr/PiGate.kt), and Oh My Pi's approval that shows only a part.

/** [card] with the command from the pane's log as the app last read it. To show only: a tap reads the log again. */
internal fun AppViewModel.withPiLogRead(card: Prompt?, serverId: String?, paneId: String): Prompt? =
    if (isPiCut(card)) withPiLog(card, piCalls(cardItems(serverId, paneId)))
    else if (isOmpCut(card)) withOmpLog(card, piCalls(cardItems(serverId, paneId))) else card

/** The end of [pane]'s log as it is now, or null when it can't be read. */
private suspend fun AppViewModel.piLogNow(h: Herdr, pane: Pane): List<Item>? = try {
    h.transcript(paneForLogRead(pane), "", transcriptScript)?.takeIf { it.ok }?.let { Transcript.merge(emptyList(), it.items, true).thisSession() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** How long Waiting on you waits for Oh My Pi's log before it shows the approval as the box has it. */
private const val OMP_LOG_WAIT_MS = 4_000L

/** The commands [pane]'s log has open now; none when it can't be read in time. */
internal suspend fun AppViewModel.ompCallsNow(h: Herdr, pane: Pane): List<PiCall> =
    withTimeoutOrNull(OMP_LOG_WAIT_MS) { piCalls(piLogNow(h, pane)) }.orEmpty()

/** [card] with the command from the pane's log as it is now. */
internal suspend fun AppViewModel.withPiLogNow(h: Herdr, card: Prompt?, pane: Pane): Prompt? =
    if (isPiCut(card)) withPiLog(card, piCalls(piLogNow(h, pane)))
    else if (isOmpCut(card)) withOmpLog(card, piCalls(piLogNow(h, pane))) else card

/** What is wrong after the prompt of call [id] closed, by pi's own log; null when nothing is known to be. */
internal suspend fun AppViewModel.piAnswerProblem(h: Herdr, pane: Pane, id: String, yes: Boolean, pause: suspend () -> Unit): String? {
    repeat(2) { n ->
        if (n > 0) pause()
        val said = piTook(piLogNow(h, pane) ?: return@repeat, id, yes)
        if (said != PI_WAITS) return said
    }
    return PI_NO_UNSEEN.takeIf { !yes }
}
