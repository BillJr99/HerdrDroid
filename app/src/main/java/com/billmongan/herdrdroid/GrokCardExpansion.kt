package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.OccupantChanged
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneDispatch
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.WriteGate
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.WriteRevoked
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput
import com.billmongan.herdrdroid.ssh.LinkDown
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Shares one guarded expansion attempt across the Chat and Questions surfaces. */
internal class GrokCardExpansion(
    private val vm: AppViewModel,
    private val paneDispatch: PaneDispatch,
    private val writeGate: WriteGate,
    private val mayRead: () -> Boolean,
    private val clientFor: (String) -> Herdr?,
    private val isCurrent: (CardTarget, Herdr) -> Boolean,
    private val beginAnswer: (Pair<String, String>) -> Boolean,
    private val endAnswer: (Pair<String, String>) -> Unit,
    private val freshGuardedAnswer: suspend (CardTarget, Herdr, Prompt) -> Pair<Prompt, CardGuard?>?,
    private val sendCheckedExpand: suspend (Herdr, CardTarget, Prompt, CardGuard, WritePermit) -> Unit,
    private val noteLinkDown: (Herdr, String, LinkDown) -> Unit,
) {
    /** One Ctrl+F per occupant and live viewport, shared by Chat and Questions. Retains the last 64 shots. */
    private val grokExpandShots = LinkedHashSet<String>()
    private val grokExpandInFlight = ConcurrentHashMap.newKeySet<String>()
    private enum class GrokExpand { Sent, Refused, Retry }

    private fun grokShot(shot: String, add: Boolean): Boolean = synchronized(grokExpandShots) {
        if (!add) return@synchronized grokExpandShots.remove(shot)
        if (!grokExpandShots.add(shot)) return@synchronized false
        if (grokExpandShots.size > 64) grokExpandShots.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
        true
    }

    /**
     * Expand a clipped Grok command: once per occupant and pinned live viewport, TUI at scroll 0,
     * foreground and unlocked, with guard and WritePermit. No answer, draft, or history writes.
     */
    fun expand(target: CardTarget?, prompt: Prompt) {
        if (target == null || !prompt.clipped || prompt.terminalReview || prompt.historyReviewOnly ||
            !target.pane.agent.equals("grok", true) || !mayRead() || (target.pane.scrollOffset ?: 0) != 0) return
        val server = target.server
        val paneId = target.pane.id
        val key = server to paneId
        val c0 = clientFor(server)
        if (writeGate.isClosing(key) || (c0 != null && (c0.backend != Backend.TUI || !isCurrent(target, c0)))) return
        val flight = "$server|$paneId|${prompt.question}"
        if (!grokExpandInFlight.add(flight)) return
        var holding = beginAnswer(key)
        vm.viewModelScope.launch {
            try {
                var pause = 250L
                for (attempt in 0 until 3) {
                    val outcome = try { expandClippedGrokOnce(target, prompt, holding) } finally {
                        if (holding) { endAnswer(key); holding = false }
                    }
                    when (outcome) {
                        GrokExpand.Sent, GrokExpand.Refused -> return@launch
                        GrokExpand.Retry -> if (attempt == 2) return@launch else { delay(pause); pause *= 2 }
                    }
                }
            } finally {
                if (holding) endAnswer(key)
                grokExpandInFlight.remove(flight)
            }
        }
    }

    private suspend fun expandClippedGrokOnce(target: CardTarget, shown: Prompt, holding: Boolean): GrokExpand {
        val server = target.server
        val paneId = target.pane.id
        val key = server to paneId
        if (!holding && !beginAnswer(key)) return GrokExpand.Retry
        try {
            val closeEpoch = writeGate.epoch(key)
            fun gateOk(c: Herdr): GrokExpand? = when {
                !mayRead() || (target.pane.scrollOffset ?: 0) != 0 ||
                    writeGate.isClosing(key) || writeGate.epoch(key) != closeEpoch -> GrokExpand.Refused
                clientFor(server) !== c || !vm.serverLive(server) -> GrokExpand.Retry
                c.backend != Backend.TUI || !isCurrent(target, c) -> GrokExpand.Refused
                else -> null
            }
            val cInit = clientFor(server)?.takeIf { vm.serverLive(server) } ?: return GrokExpand.Retry
            gateOk(cInit)?.let { return it }
            val release = paneDispatch.tryAcquire(key) ?: withTimeoutOrNull(vm.answerLaneWaitMs) {
                paneDispatch.acquire(key)
            } ?: return GrokExpand.Retry
            try {
                gateOk(cInit)?.let { return it }
                val listed = vm.paneOn(server, paneId)
                if (listed == null || (listed.scrollOffset ?: 0) != 0 || !target.pane.sameCardOccupant(listed)) return GrokExpand.Refused
                val (fresh, guard, occupant) = try {
                    val checked = freshGuardedAnswer(target, cInit, shown) ?: return GrokExpand.Refused
                    val fresh = checked.first
                    val guard = checked.second ?: return GrokExpand.Refused
                    if (!fresh.clipped) return GrokExpand.Refused
                    val (paneNow, occ) = cInit.cardPaneGuarded(paneId, target.connection) ?: return GrokExpand.Refused
                    if (occ == null || occ != guard.occupant || (paneNow.scrollOffset ?: 0) != 0 ||
                        !target.pane.sameCardOccupant(paneNow)) return GrokExpand.Refused
                    // Re-read the viewport immediately before claiming the shot so a live redraw cannot pass.
                    val again = cInit.readStyledViewport(paneId, target.connection)
                    if (cardGuardScreen(again, fresh, target.pane.agent) != guard.screen) return GrokExpand.Retry
                    Triple(fresh, guard, occ)
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (e is LinkDown) noteLinkDown(cInit, server, e)
                    return GrokExpand.Refused
                }
                val shot = "$server|$paneId|$occupant|${guard.screen}"
                if (!grokShot(shot, add = true)) return GrokExpand.Sent
                val permit = writeGate.open(key, WritePermit { gateOk(cInit) == null })
                if (permit == null) { grokShot(shot, add = false); return GrokExpand.Refused }
                try {
                    sendCheckedExpand(cInit, target, fresh, guard, permit)
                    return GrokExpand.Sent
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (e is LinkDown) noteLinkDown(cInit, server, e)
                    if (writeRefusedBeforeInput(e)) {
                        grokShot(shot, add = false)
                        return if (e is OccupantChanged || e is WriteRevoked) GrokExpand.Refused else GrokExpand.Retry
                    }
                    // Keep DeliveryUncertain recorded in grokExpandShots so Ctrl+F never repeats.
                    return GrokExpand.Sent
                } finally { writeGate.finish(key, permit) }
            } finally { release() }
        } finally { if (!holding) endAnswer(key) }
    }
}

internal fun Pane.sameCardOccupant(other: Pane) = id == other.id && agent == other.agent &&
    sessionId == other.sessionId && terminalId == other.terminalId && tabId == other.tabId &&
    workspaceId == other.workspaceId && cwd == other.cwd
