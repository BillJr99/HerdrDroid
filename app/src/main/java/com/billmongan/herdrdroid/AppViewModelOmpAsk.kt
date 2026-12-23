package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.OmpAskScan
import com.billmongan.herdrdroid.herdr.OmpAskWhole
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.hasStableOccupant
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 2.2.33: the whole of an Oh My Pi Ask that is taller than its box ([OmpAskWhole]).

internal val OMP_ASK_AGENTS = setOf("omp", "pi")

/** Automatic tries for one screen. */
private const val OMP_ASK_TRIES = 3
private const val OMP_ASK_LOG_WAIT_MS = 700L

/** Learns the whole question from the "ask" call the pane's log has open, as the chat last read it. Reads nothing. */
internal fun AppViewModel.noteOmpAskLog(serverId: String?, paneId: String) {
    val call = cardItems(serverId, paneId)?.lastOrNull { it is ToolItem && it.name == "ask" } as? ToolItem ?: return
    if (call.state != ToolState.RUNNING || ompAskLogged.put("$serverId|$paneId", call.key + call.input.hashCode()) == call.key + call.input.hashCode()) return
    OmpAskWhole.ofLog(call.input)?.let { OmpAskWhole.learn(it, fromLog = true) }
}

/** Reads the choices that do not show, by itself, while [stillOpen]: the highlight goes over them and back. */
internal fun AppViewModel.autoReadOmpAsk(target: CardTarget?, card: Prompt, stillOpen: () -> Boolean) {
    if (target == null || !card.ompPart || answerInFlight(target.server, target.pane.id)) return
    val key = "${target.server}|${target.pane.id}"
    if (key in scanningTallAsk || !stillOpen()) return
    val question = "$key|${card.question.hashCode()}|${card.choices.map { it.label }.hashCode()}"
    if ((ompAskTries[question] ?: 0) >= OMP_ASK_TRIES) return
    viewModelScope.launch {
        // The log often holds the whole question a moment later, and then no key is needed.
        delay(OMP_ASK_LOG_WAIT_MS)
        // Only a read that began counts: a pane busy with something else is asked again.
        readWholeOmpAsk(target, stillOpen) { ompAskTries.merge(question, 1, Int::plus) }
    }
}

internal suspend fun AppViewModel.readWholeOmpAsk(target: CardTarget, stillOpen: () -> Boolean, began: () -> Unit = {}): Boolean {
    val h = target.client
    val connection = target.connection
    val pane = target.pane
    val key = "${target.server}|${pane.id}"
    val lane = target.server to pane.id
    if (h.backend != Backend.TUI || pane.isProbe || !hasStableOccupant(pane)) return false
    val epoch = writeGate.epoch(lane)
    var moved = false
    // Once the highlight has moved it is put back, whatever screen of the app is open.
    fun allowed() = foreground && !locked && target.isCurrent(h) && !writeGate.isClosing(lane) && writeGate.epoch(lane) == epoch && (moved || stillOpen())
    if (!allowed()) return false
    val release = paneDispatch.tryAcquire(lane) ?: return false
    if (!scanningTallAsk.add(key)) { release(); return false }
    scanningTallAskKey = key
    tallScanEpoch++
    fun plain(raw: String) = sanitizeLivePaneText(stripUntrustedAnsi(raw))
    var shown = ""
    return try {
        withContext(NonCancellable) {
            suspend fun read(): String? {
                if (!allowed()) return null
                val now = h.cardPane(pane.id, connection)?.takeIf { it.sameCardOccupant(pane) && it.scrollOffset == 0 } ?: return null
                return h.readStyledViewport(now.id, connection, timeoutSeconds = 3).also { shown = it }.let(::plain)
            }
            val first = read() ?: return@withContext false
            noteOmpAskLog(target.server, pane.id)
            if (OmpAsk.prompt(first)?.ompPart != true) return@withContext false
            began()
            val whole = OmpAskScan.read(first, key = send@{ k, _ ->
                val (now, occupant) = h.cardPaneGuarded(pane.id, connection) ?: return@send false
                if (occupant == null || !now.sameCardOccupant(pane) || now.scrollOffset != 0 || !allowed()) return@send false
                // The keys go only to the very screen this step was read from.
                val guard = CardGuard(occupant, cardGuardScreen(shown, OmpAsk.prompt(plain(shown)), pane.agent))
                val permit = writeGate.open(lane, WritePermit { allowed() }) ?: return@send false
                moved = true
                try { h.sendCardInput(pane.id, CardInput.Keys(listOf(k)), guard, connection, permit); true } finally { writeGate.finish(lane, permit) }
            }, screen = {
                val before = plain(shown)
                var next: String? = null
                for (n in 1..6) { delay(150); next = read() ?: break; if (next != before) break }
                next
            })
            DiagLog.log("prompt", "${pane.id}: the rest of the choices ${if (whole == null) "could not be read" else "read"}", target.server)
            if (whole == null) return@withContext false
            OmpAskWhole.learn(whole, fromLog = false)
            true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DiagLog.log("prompt", "${pane.id}: reading the rest of the choices stopped: ${e.javaClass.simpleName}", target.server)
        false
    } finally {
        if (scanningTallAskKey == key) scanningTallAskKey = null
        scanningTallAsk.remove(key)
        tallScanEpoch++
        if (paintedTerminal?.source?.pane?.id == pane.id) paintedTerminal = null
        release()
        ompAskReads++
        if (moved) {
            readAfter(target.server, pane.id)
            questionsFeed.reread(key)
        }
    }
}

/** A typed answer to a question whose choices do not all show yet: the rest is read first, then "Other" takes the text. */
internal fun AppViewModel.answerUnreadOmpOther(target: CardTarget?, text: String, feedback: ((String) -> Unit)?, delivered: () -> Unit) {
    viewModelScope.launch {
        val note = "Not sent. The app could not reach the Other row. Your text is kept; tap again to try once more."
        val screen = try {
            target?.let { t -> readWholeOmpAsk(t, { true }); t.client.readStyledViewport(t.pane.id, t.connection, timeoutSeconds = 3) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val card = screen?.let { OmpAsk.prompt(sanitizeLivePaneText(stripUntrustedAnsi(it))) }?.forCard()
        val other = card?.takeIf { !it.ompPart }?.choices?.firstOrNull { OmpAsk.isFreeOther(it.label) }
        if (card == null || other == null) { flashNote(note); feedback?.invoke(note); return@launch }
        answerTyped(target, card, other, text, feedback, delivered)
    }
}
