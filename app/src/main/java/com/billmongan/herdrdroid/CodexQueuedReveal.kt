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
/**
 * Builds the reveal coordinator from the view model itself, so AppViewModel carries no wiring
 * beyond the property and the one feed call. Admission and timing are unchanged: the same
 * guarded `sendCheckedCardInput` with `shift+left`, the same re-read and feed refresh.
 */
internal fun codexQueuedReveal(vm: AppViewModel): CodexQueuedReveal = CodexQueuedReveal(
    vm, vm.paneDispatch, vm.writeGate,
    mayRead = { vm.foreground && !vm.locked },
    clientFor = vm::clientFor,
    isCurrent = { target, client -> target.isCurrent(client) },
    beginAnswer = vm::beginAnswer,
    endAnswer = { vm.answeringCards = vm.answeringCards - it },
    sendCheckedReveal = { client, target, prompt, guard, permit ->
        vm.sendCheckedCardInput(client, target.server, target.pane.id, prompt,
            AppViewModel.CardInput.Keys(listOf("shift+left")), guard, target.connection, permit, remembered = false)
        vm.readAfter(target.server, target.pane.id)
        if (target.questionsVisit >= 0) vm.questionsFeed.reread("${target.server}|${target.pane.id}")
    },
    noteLinkDown = { client, server, error -> if (vm.herdr === client && server == vm.current?.id) vm.linkLost(error) },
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
                val (guard, occupant) = try {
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
                    CardGuard(occ, screen) to occ
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    if (e is LinkDown) noteLinkDown(cInit, server, e)
                    return
                }
                val shotKey = "$server|$paneId|$occupant|${guard.screen}"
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
