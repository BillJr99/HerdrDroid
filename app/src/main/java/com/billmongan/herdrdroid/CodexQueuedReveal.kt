package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CodexQueuedQuestion
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.PaneDispatch
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.WriteGate
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput
import com.billmongan.herdrdroid.ssh.LinkDown
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 2.2.17 (Bill: "Please fix herdrdroid so it renders those hidden questions"): one guarded
 * `shift+left`, once per occupant and indicator, for a Codex queue indicator whose question block
 * cannot be read whole. It only reveals the picker; the ordinary read then renders the open picker
 * read-only. No move, no text, no Enter, and no second key after an uncertain delivery.
 */
/** A guarded reveal plus the question fingerprint that tells successive questions apart (2.2.20). */
private data class GuardedReveal(
    val guard: CardGuard,
    val occupant: String,
    val region: com.billmongan.herdrdroid.herdr.CardRegion,
    val fingerprint: Int,
)

internal class CodexQueuedReveal(
    private val vm: AppViewModel,
    private val paneDispatch: PaneDispatch,
    private val writeGate: WriteGate,
    private val mayRead: () -> Boolean,
    private val clientFor: (String) -> Herdr?,
    private val isCurrent: (CardTarget, Herdr) -> Boolean,
    private val beginAnswer: (Pair<String, String>) -> Boolean,
    private val endAnswer: (Pair<String, String>) -> Unit,
    private val sendCheckedReveal: suspend (Herdr, CardTarget, Prompt, CardGuard, WritePermit) -> Unit,
    private val noteLinkDown: (Herdr, String, LinkDown) -> Unit,
    /** Disposable probes never auto-reveal, matching the other auto-expansions. */
    private val isProbe: (String, String) -> Boolean = { _, _ -> false },
) {
    /** One shift+left per occupant and indicator digest. Retains the last 64 shots. */
    private val revealShots = LinkedHashSet<String>()
    private val revealInFlight = ConcurrentHashMap.newKeySet<String>()

    private fun shot(key: String, add: Boolean): Boolean = synchronized(revealShots) {
        if (!add) return@synchronized revealShots.remove(key)
        if (!revealShots.add(key)) return@synchronized false
        if (revealShots.size > 64) revealShots.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
        true
    }

    fun reveal(target: CardTarget?, prompt: Prompt, screen: String) {
        if (target == null || !prompt.codexQuestion || !prompt.terminalReview || prompt.choices.isNotEmpty()) return
        // The settled read already shows the whole indicator and an unreadable block: a picker, a
        // clipped queue, several questions and a whole card all fail this same check here.
        if (CodexQueuedQuestion.revealRegion(screen) == null) return
        if (isProbe(target.server, target.pane.id)) return
        if (!target.pane.agent.equals("codex", true) || !mayRead() || (target.pane.scrollOffset ?: 0) != 0) return
        val server = target.server
        val paneId = target.pane.id
        val key = server to paneId
        val c0 = clientFor(server) ?: return
        if (writeGate.isClosing(key) || c0.backend != Backend.TUI || !isCurrent(target, c0)) return
        val flight = "$server|$paneId"
        if (!revealInFlight.add(flight)) return
        var holding = beginAnswer(key)
        vm.viewModelScope.launch {
            try {
                revealOnce(target, prompt, holding)
            } finally {
                if (holding) endAnswer(key)
                revealInFlight.remove(flight)
            }
        }
    }

    private suspend fun revealOnce(target: CardTarget, shown: Prompt, holding: Boolean) {
        val server = target.server
        val paneId = target.pane.id
        val key = server to paneId
        if (!holding && !beginAnswer(key)) return
        try {
            val closeEpoch = writeGate.epoch(key)
            fun gateOk(c: Herdr): Boolean = mayRead() && (target.pane.scrollOffset ?: 0) == 0 &&
                !writeGate.isClosing(key) && writeGate.epoch(key) == closeEpoch &&
                clientFor(server) === c && vm.serverLive(server) && c.backend == Backend.TUI &&
                isCurrent(target, c)
            val cInit = clientFor(server)?.takeIf { vm.serverLive(server) } ?: return
            if (!gateOk(cInit)) return
            val release = paneDispatch.tryAcquire(key) ?: withTimeoutOrNull(vm.answerLaneWaitMs) {
                paneDispatch.acquire(key)
            } ?: return
            try {
                if (!gateOk(cInit)) return
                val listed = vm.paneOn(server, paneId)
                if (listed == null || (listed.scrollOffset ?: 0) != 0 ||
                    !target.pane.sameCardOccupant(listed)) return
                val (guard, occupant, region, fingerprint) = try {
                    val (paneNow, occ) = cInit.cardPaneGuarded(paneId, target.connection) ?: return
                    if (occ == null || (paneNow.scrollOffset ?: 0) != 0 ||
                        !target.pane.sameCardOccupant(paneNow)) return
                    val raw = cInit.readStyledViewport(paneId, target.connection)
                    val region = CodexQueuedQuestion.revealRegion(raw) ?: return
                    val screen = cardGuardScreen(raw, region, target.pane.agent) ?: return
                    // Re-read the viewport immediately before claiming the shot so a live redraw cannot pass.
                    val again = cInit.readStyledViewport(paneId, target.connection)
                    val againRegion = CodexQueuedQuestion.revealRegion(again) ?: return
                    if (cardGuardScreen(again, againRegion, target.pane.agent) != screen) return
                    GuardedReveal(CardGuard(occ, screen), occ, region, CodexQueuedQuestion.revealFingerprint(raw))
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (e is LinkDown) noteLinkDown(cInit, server, e)
                    return
                }
                // Stable shot identity: pinned pane/occupant/session plus the indicator's
                // structural rows, WITHOUT the live age suffix ("? 1 question · 5s" ticks every
                // second and must never mint a new shot after an uncertain delivery). The exact
                // live guard.screen above still guards the wire send itself.
                // 2.2.20: successive questions share the indicator rows. Mix the question
                // text above the count row into the shot: a new question re-reveals,
                // a re-read of the same indicator stays a no-op.
                val shotKey = "$server|$paneId|$occupant|${region.below}|${region.count}|$fingerprint"
                if (!shot(shotKey, add = true)) return
                val permit = writeGate.open(key, WritePermit { gateOk(cInit) })
                if (permit == null) { shot(shotKey, add = false); return }
                try {
                    sendCheckedReveal(cInit, target, shown, guard, permit)
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (e is LinkDown) noteLinkDown(cInit, server, e)
                    if (writeRefusedBeforeInput(e)) shot(shotKey, add = false)
                    // DeliveryUncertain keeps the shot: one shift+left never repeats after it.
                } finally { writeGate.finish(key, permit) }
            } finally { release() }
        } finally { if (!holding) endAnswer(key) }
    }
}
