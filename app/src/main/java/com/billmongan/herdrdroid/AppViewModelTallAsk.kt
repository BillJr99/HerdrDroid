package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.AppViewModel.RecoveredTallAsk
import com.billmongan.herdrdroid.AppViewModel.TallAskScanCache
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.cardScreenDigest
import com.billmongan.herdrdroid.herdr.hasStableOccupant
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
import com.billmongan.herdrdroid.questions.QuestionEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The tall Claude Ask recovery and rescan (2.2.12), moved out of AppViewModel.kt unchanged.

/**
 * 2.2.13: the Questions list runs the guarded arrow scan by itself (the Read the whole question button is
 * gone) for a clipped Claude Ask, only when it is safe: the list is on screen, the entry is bound to the
 * open server's pane with the same occupant, and the pane waits on you. [recoverTallClaudeAsk] adds the
 * rest (idle, no draft or answer in flight, the exclusive Ask screen, no earlier failed scan for this
 * occupant, no other scan or write on the pane), so a failed scan is never repeated.
 */
internal fun AppViewModel.questionsArrowScanAllowed(target: CardTarget?, currentServer: Boolean, blocked: Boolean): Boolean =
    target != null && currentServer && blocked && foreground && !locked && screen == Screen.Questions

internal suspend fun AppViewModel.scanTallClaudeAskNow(serverId: String, paneId: String, target: CardTarget? = null): Boolean {
    val key = "$serverId|$paneId"
    questionRescanNotes = questionRescanNotes - key
    val onOpenPane = current?.id == serverId && (screen as? Screen.Agent)?.paneId == paneId
    val onQuestions = screen == Screen.Questions
    fun fail(): Boolean {
        recordRescanNote(key, QUESTION_RESCAN_FAILED, toQuestions = onQuestions, toFlash = onOpenPane)
        return false
    }
    fun ok(): Boolean {
        recordRescanNote(key, QUESTION_RESCAN_OK, toQuestions = onQuestions, toFlash = onOpenPane)
        return true
    }
    fun promptReadableWhole(prompt: Prompt?): Boolean =
        prompt != null && !prompt.unreadQuestion && !prompt.topOffScreen && !prompt.clipped &&
            (!prompt.terminalReview || prompt.rebuiltTallDialog)

    if (!foreground || locked || probePane(serverId, paneId) || answerInFlight(serverId, paneId)) return fail()
    val t = target ?: cardTarget(paneId) ?: questionsCardTarget(paneId, serverId)
    val h: Herdr
    val connection: Any
    val pane: Pane
    val stillCurrent: () -> Boolean
    val focusOk = { if (onOpenPane) (screen as? Screen.Agent)?.paneId == paneId else (screen == Screen.Questions || (screen as? Screen.Agent)?.paneId == paneId) }
    if (t != null) {
        if (t.server != serverId || !t.isCurrent(t.client)) return fail()
        h = t.client
        connection = t.connection
        pane = t.pane
        stillCurrent = { !locked && foreground && t.isCurrent(h) && h.connectionIdentity === connection && focusOk() }
    } else {
        val session = sessions().firstOrNull { it.server.id == serverId && it.pane.id == paneId } ?: return fail()
        val client = clientFor(serverId) ?: return fail()
        val conn = client.connectionIdentity ?: return fail()
        h = client
        connection = conn
        pane = session.pane
        stillCurrent = { !locked && foreground && clientFor(serverId) === h && h.connectionIdentity === connection && focusOk() }
    }
    scanningTallAskKey = key
    return try {
        if (pane.agent.equals("claude", true) && h.backend == Backend.TUI) {
            val paneNow = h.cardPane(pane.id, connection)
            if (paneNow != null && paneNow.sameCardOccupant(pane) && paneNow.scrollOffset == 0 && !paneNow.isProbe &&
                hasStableOccupant(paneNow)
            ) {
                val liveViewport = h.readStyledViewport(paneNow.id, connection, timeoutSeconds = 3)
                if (!stillCurrent()) return fail()
                val afterRead = h.cardPane(paneNow.id, connection) ?: return fail()
                if (!afterRead.sameCardOccupant(paneNow) || afterRead.scrollOffset != 0) return fail()
                if (com.billmongan.herdrdroid.herdr.claudeClippedAskReview(liveViewport) != null) {
                    if (t == null || afterRead.status == Status.WORKING || afterRead.backgroundBusy ||
                        !tallAskScanClear(serverId, paneNow.id, liveViewport, requireClipped = true)
                    ) {
                        return fail()
                    }
                    tallAskScans.remove(key)
                    val plain = sanitizeLivePaneText(
                        stripUntrustedAnsi(liveViewport),
                    )
                    val recovered = recoverTallClaudeAsk(
                        h = h,
                        connection = connection,
                        serverId = serverId,
                        pane = afterRead,
                        liveViewport = liveViewport,
                        shownText = plain,
                        blocked = afterRead.status == Status.NEEDS_YOU,
                        version = versionFor(serverId, paneNow.agent),
                        allowArrowScan = true,
                        forceRetry = true,
                        stillCurrent = stillCurrent,
                    )
                    if (!com.billmongan.herdrdroid.herdr.isVerifiedTallAsk(recovered.plain)) return fail()
                    if (onOpenPane) {
                        questionConfirm.forget(key)
                        readPane(paneId, forceLive = true)
                        readPane(paneId, forceLive = true)
                    }
                    if (onQuestions) {
                        questionsFeed.reread(key)
                        questionsFeed.refreshNow()
                    }
                    return ok()
                }
            }
        }

        tallAskScans.remove(key)
        if (onOpenPane) {
            clippedCardRead = null
            styledCardRead = null
            questionConfirm.forget(key)
            readPane(paneId, forceLive = true)
            readPane(paneId, forceLive = true)
            val agentName = (pane(paneId) ?: pane).agentName
            val rebuilt = questionCardFor(paneId, cardParse(paneId, paneText), agentName, paneText)
            if (promptReadableWhole(rebuilt)) ok() else fail()
        } else {
            questionsFeed.reread(key)
            questionsFeed.refreshNow()
            val rebuilt = questionsFeed.entries.firstOrNull { it.key == key }?.prompt
            if (promptReadableWhole(rebuilt)) ok() else fail()
        }
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        // 2.2.12 crash fix: a read that timed out or a dropped link is a failed rescan, said as such,
        // never an exception out of the tap's coroutine.
        DiagLog.log("tall-scan", "$paneId: rescan read failed: ${e.javaClass.simpleName}" +
            ((e as? HerdrError)?.exit?.let { " exit $it" } ?: ""))
        fail()
    } finally {
        if (scanningTallAskKey == key) scanningTallAskKey = null
        questionsFeed.reread(key)
    }
}

fun AppViewModel.scanTallClaudeAskForPane(paneId: String) {
    val sid = current?.id ?: return
    viewModelScope.launch {
        scanTallClaudeAskNow(sid, paneId)
        questionsFeed.poke()
    }
}

fun AppViewModel.scanTallClaudeAskForQuestion(entry: QuestionEntry) {
    viewModelScope.launch {
        scanTallClaudeAskNow(entry.source.serverId, entry.source.pane.id, questionTargetFor(entry.source))
        questionsFeed.poke()
    }
}

private fun AppViewModel.tallAskScanClear(serverId: String, paneId: String, raw: String, requireClipped: Boolean): Boolean =
    foreground && !locked &&
        promptLaneClear(serverId, paneId) &&
        composerDrafts[draftKey(serverId, paneId)].isNullOrEmpty() &&
        draftsInFlight[draftKey(serverId, paneId)].isNullOrEmpty() &&
        crossServerCards.none { it.source.server == serverId && it.source.pane.id == paneId } &&
        com.billmongan.herdrdroid.herdr.isExclusiveClaudeAskScreen(raw, requireClipped = requireClipped)

internal fun AppViewModel.tallAskCardGuard(guardOcc: String?, expectedRaw: String): CardGuard? {
    val occDigest = guardOcc?.takeIf { it.isNotBlank() } ?: return null
    val screenDigest = com.billmongan.herdrdroid.herdr.cardScreenDigest(expectedRaw, "claude")
    if (screenDigest.isBlank() || screenDigest.all { it == '0' }) return null
    return CardGuard(occDigest, screenDigest)
}

internal fun AppViewModel.lastTallAskScan(paneId: String): com.billmongan.herdrdroid.herdr.TallAskScanRecord? =
    (current?.id?.let { tallAskScans["$it|$paneId"] }
        ?: tallAskScans.values.firstOrNull { it.paneId == paneId })?.record

internal fun AppViewModel.cachedTallClaudeAsk(serverId: String?, pane: Pane?, liveViewport: String?): Pair<String, String?>? {
    if (serverId == null || pane == null || liveViewport == null || !pane.agent.equals("claude", true) ||
        pane.scrollOffset != 0 || !hasStableOccupant(pane)) return null
    val digest = com.billmongan.herdrdroid.herdr.cardScreenDigest(liveViewport, "claude")
    val occ = Occupant.of(pane)
    return tallAskScans["$serverId|${pane.id}"]
        ?.takeIf { it.occupant == occ && digest in it.digests }
        ?.let { cached -> cached.verifiedText?.let { it to cached.styledVerifiedText } }
}

/**
 * 2.2.12 crash fix: one remote read of the tall Claude Ask recovery or rescan. A read that fails (a
 * timeout is exit -2, or the link dropped or changed) gives null, so the caller stops as it would for
 * a read that proves nothing; only cancellation goes on up. The next ordinary read sees a lost link.
 */
private suspend fun <T> AppViewModel.tallScanRead(what: String, onFail: () -> Unit = {}, read: suspend () -> T): T? = try {
    read()
} catch (c: CancellationException) {
    throw c
} catch (e: Exception) {
    onFail()
    DiagLog.log("tall-scan", "$what read failed: ${e.javaClass.simpleName}" +
        ((e as? HerdrError)?.exit?.let { " exit $it" } ?: ""))
    null
}

internal suspend fun AppViewModel.recoverTallClaudeAsk(
    h: Herdr,
    connection: Any,
    serverId: String,
    pane: Pane,
    liveViewport: String,
    shownText: String,
    blocked: Boolean,
    version: String?,
    allowArrowScan: Boolean,
    forceRetry: Boolean = false,
    stillCurrent: () -> Boolean,
    navStillCurrent: () -> Boolean = stillCurrent,
): RecoveredTallAsk {
    // 2.2.19: the log gives the whole question, so no history read and no arrow scan.
    if (com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.card(liveViewport, pendingClaudeAsk(serverId, pane.id)) != null)
        return RecoveredTallAsk(shownText, null, liveViewport)
    val cacheKey = "$serverId|${pane.id}"
    val occ = Occupant.of(pane)
    val initialDigest = com.billmongan.herdrdroid.herdr.cardScreenDigest(liveViewport, "claude")
    // 2.2.12 crash fix: every remote read in the recovery is guarded. A history read that fails (a
    // timeout, a dropped link) is not the same as no more history: the shown text stays a review card
    // and no arrow scan starts, so no key goes out on a link that just failed. A failed check read
    // means not proven; a failed scan read aborts the scan through its own restore-or-abort path.
    var historyReadFailed = false
    val completed = com.billmongan.herdrdroid.herdr.completeTallDialogStyled(liveViewport, blocked, version, ask = pendingClaudeAsk(serverId, pane.id), tool = pendingClaudeToolUse(serverId, pane.id)) { n ->
        if (!stillCurrent()) null
        else try {
            h.readCardHistory(pane.id, n, connection)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            historyReadFailed = true
            DiagLog.log("tall-scan", "${pane.id}: history read failed: ${e.javaClass.simpleName}" +
                ((e as? HerdrError)?.exit?.let { " exit $it" } ?: ""))
            null
        }
    } ?: if (historyReadFailed || !stillCurrent()) null else completeFromSubagentLog(serverId, pane.id, liveViewport, blocked, version)
    if (historyReadFailed) return RecoveredTallAsk(shownText, null, liveViewport)
    if (completed != null && com.billmongan.herdrdroid.herdr.isVerifiedTallAsk(completed.plain)) {
        val stillLive = stillCurrent() &&
            hasStableOccupant(pane) &&
            tallScanRead("verify") {
                val paneNowCheck = h.cardPane(pane.id, connection) ?: return@tallScanRead false
                paneNowCheck.scrollOffset == 0 && paneNowCheck.sameCardOccupant(pane) &&
                    h.readStyledViewport(pane.id, connection, timeoutSeconds = 3) == liveViewport &&
                    stillCurrent()
            } == true
        if (!stillLive) return RecoveredTallAsk(shownText, null, liveViewport)
        val record = com.billmongan.herdrdroid.herdr.TallAskScanRecord(
            source = com.billmongan.herdrdroid.herdr.TallAskScanSource.HISTORY,
            steps = emptyList(),
            framesScanned = 1,
            restoredVerified = true,
            outcome = "recovered",
        )
        tallAskScans[cacheKey] = TallAskScanCache(serverId, pane.id, occ, setOf(initialDigest), completed.plain, completed.styled, record)
        DiagLog.log("tall-scan", "${pane.id}: source=history outcome=recovered")
        return RecoveredTallAsk(completed.plain, completed.styled, liveViewport)
    }

    val fallbackPlain = completed?.plain ?: shownText
    if (!allowArrowScan || !foreground || locked || h.backend != Backend.TUI || pane.isProbe ||
        !hasStableOccupant(pane) || pane.scrollOffset != 0 ||
        pane.status == Status.WORKING || pane.backgroundBusy ||
        answerInFlight(serverId, pane.id) ||
        !tallAskScanClear(serverId, pane.id, liveViewport, requireClipped = true)
    ) {
        return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
    }

    tallAskScans[cacheKey]?.takeIf { it.occupant == occ && initialDigest in it.digests }?.let { cached ->
        if (!forceRetry || cached.verifiedText != null) {
            return RecoveredTallAsk(cached.verifiedText ?: fallbackPlain, cached.styledVerifiedText, liveViewport)
        }
    }
    if (!forceRetry && tallAskScanReadFailed[cacheKey] == occ) return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
    val dispatchKey = serverId to pane.id
    val closeEpoch = writeGate.epoch(dispatchKey)
    if (writeGate.isClosing(dispatchKey)) return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
    val releaseDispatch = paneDispatch.tryAcquire(dispatchKey)
        ?: return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
    if (!scanningTallAsk.add(cacheKey)) {
        releaseDispatch()
        return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
    }
    scanningTallAskKey = cacheKey
    tallScanEpoch++
    return try {
        // 2.2.13 (codex rereview2 BLOCK 1): once the first arrow is out, the Ask's focus is no longer the
        // user's. Leaving Questions or opening the terminal must not strand it, so from then on the scan
        // (and its bounded restore, max 12 steps) is judged by navStillCurrent, which ignores the screen,
        // and runs NonCancellable. Pane, occupant, lock, write-gate and connection guards still apply.
        var arrowSent = false
        fun scanStillAllowed(): Boolean =
            (if (arrowSent) navStillCurrent() else stillCurrent()) &&
                foreground && !locked &&
                h.backend == Backend.TUI &&
                h.connectionIdentity === connection &&
                !writeGate.isClosing(dispatchKey) &&
                writeGate.epoch(dispatchKey) == closeEpoch

        fun canSendArrow(expectedRaw: String): Boolean =
            scanStillAllowed() &&
                tallAskScanClear(serverId, pane.id, expectedRaw, requireClipped = false)

        if (!scanStillAllowed() ||
            !tallAskScanClear(serverId, pane.id, liveViewport, requireClipped = true)
        ) {
            return RecoveredTallAsk(fallbackPlain, completed?.styled, liveViewport)
        }
        var scanReadFailed = false
        val failed = { scanReadFailed = true }
        val result = withContext(kotlinx.coroutines.NonCancellable) { com.billmongan.herdrdroid.herdr.scanTallClaudeAsk(
            initialRaw = liveViewport,
            blocked = blocked,
            version = version,
            readFrame = read@{
                if (!scanStillAllowed()) return@read null
                val paneNowCheck = tallScanRead("frame pane", failed) { h.cardPane(pane.id, connection) } ?: return@read null
                val occupantOk = paneNowCheck.sameCardOccupant(pane) &&
                    paneNowCheck.status != Status.WORKING && !paneNowCheck.backgroundBusy
                val scrollOffset = paneNowCheck.scrollOffset ?: -1
                if (!occupantOk || scrollOffset != 0 || !scanStillAllowed()) {
                    return@read com.billmongan.herdrdroid.herdr.TallAskScanFrame("", occupantOk = false, scrollOffset = scrollOffset)
                }
                val frameRaw = tallScanRead("frame", failed) { h.readStyledViewport(pane.id, connection, timeoutSeconds = 3) }
                    ?: return@read null
                com.billmongan.herdrdroid.herdr.TallAskScanFrame(frameRaw, occupantOk = scanStillAllowed(), scrollOffset = 0)
            },
            sendArrow = send@{ arrow, expectedRaw ->
                if (!canSendArrow(expectedRaw)) return@send false
                val (paneNowCheck, guardOcc) = tallScanRead("arrow pane", failed) { h.cardPaneGuarded(pane.id, connection) } ?: return@send false
                if (!canSendArrow(expectedRaw) ||
                    !paneNowCheck.sameCardOccupant(pane) || paneNowCheck.scrollOffset != 0 ||
                    paneNowCheck.status == Status.WORKING || paneNowCheck.backgroundBusy
                ) return@send false
                val guard = tallAskCardGuard(guardOcc, expectedRaw) ?: return@send false
                val permit = writeGate.open(
                    dispatchKey,
                    WritePermit { canSendArrow(expectedRaw) },
                ) ?: return@send false
                try {
                    arrowSent = true
                    h.sendCardInput(
                        pane.id,
                        CardInput.Keys(listOf(arrow.key)),
                        guard,
                        connection,
                        permit,
                    )
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                } finally {
                    writeGate.finish(dispatchKey, permit)
                }
            },
        ) }
        DiagLog.log(
            "tall-scan",
            "${pane.id}: source=${result.record.source} steps=${result.record.steps.joinToString(",")} " +
                "frames=${result.record.framesScanned} restored=${result.record.restoredVerified} " +
                "finalFocus=${result.record.finalFocus ?: "unknown"} " +
                "outcome=${result.record.outcome}${result.record.reason?.let { " reason=$it" } ?: ""}",
        )
        if (scanReadFailed) tallAskScanReadFailed[cacheKey] = occ else tallAskScanReadFailed.remove(cacheKey)
        val restoredDigest = com.billmongan.herdrdroid.herdr.cardScreenDigest(result.restoredLiveRaw, "claude")
        tallAskScans[cacheKey] = TallAskScanCache(
            serverId = serverId,
            paneId = pane.id,
            occupant = occ,
            digests = setOf(initialDigest, restoredDigest),
            verifiedText = result.verifiedText,
            styledVerifiedText = result.styledVerifiedText,
            record = result.record,
        )
        RecoveredTallAsk(result.verifiedText ?: fallbackPlain, result.styledVerifiedText ?: completed?.styled, result.restoredLiveRaw)
    } finally {
        if (scanningTallAskKey == cacheKey) scanningTallAskKey = null
        scanningTallAsk.remove(cacheKey)
        tallScanEpoch++
        if (paintedTerminal?.source?.pane?.id == pane.id) paintedTerminal = null
        releaseDispatch()
    }
}
