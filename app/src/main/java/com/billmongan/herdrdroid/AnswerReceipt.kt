package com.billmongan.herdrdroid

import android.os.SystemClock.elapsedRealtime
import com.billmongan.herdrdroid.herdr.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal const val ANSWER_RECHECK_MS = 2_000L

/** Only a visible viewport read after the write can acknowledge a tap. Kept rows are for display. */
internal fun PaneScreen.answerViewport(p: Pane, written: Long): String? {
    if (kept || at <= written || !fits(p) || p.scrollOffset != 0 || !hasStableOccupant(p) ||
        terminal.isBlank() || session != p.sessionId.orEmpty() || listedStatus == Status.UNKNOWN) return null
    return viewport?.joinToString("\n")?.takeIf { it.isNotBlank() }
}

private suspend fun AppViewModel.streamReceipt(target: AppViewModel.CardTarget, written: Long,
    accepts: (String, Pane) -> Boolean): Boolean {
    val reader = paneReader
    fun live() = foreground && !locked && current?.id == target.server && reader.connection === target.connection &&
        reader.live(elapsedRealtime()) && !reader.screens.lost && target.isCurrent(target.client)
    if (written < 0 || !live()) return false
    return withTimeoutOrNull(350L) {
        var accepted = false
        reader.screens.changes.first {
            if (!live()) return@first true
            val pane = paneOn(target.server, target.pane.id) ?: return@first true
            val frame = reader.screens.get(target.server, pane) ?: return@first false
            val raw = frame.answerViewport(pane, written) ?: return@first false
            val now = pane.copy(status = frame.listedStatus)
            accepted = accepts(raw, now)
            if (accepted) {
                val a = answerAttempt.get()?.of
                a?.streamConfirmed = true
                if (a != null && a.prompt.multi) {
                    a.streamedStep = detectPrompt(sanitizeStyledLivePaneText(raw), now.status == Status.NEEDS_YOU,
                        now.agent, versionFor(target.server, now.agent))
                }
                onPaneText(target.server, now, Occupant.of(now), raw, frame.at)
                // An older open-pane read must not put the previous step back.
                if (now.agent == "claude" && a?.prompt?.claudeAsk == true &&
                    (reader.openRead["${target.server}|${now.id}"] ?: 0) <= frame.at) {
                    val owner = cardTarget(now.id)
                    val text = sanitizeStyledLivePaneText(raw)
                    val next = detectPrompt(text, now.status == Status.NEEDS_YOU, now.agent, versionOf(now.id))
                    if (owner != null && owner.connection === target.connection && next?.claudeAsk == true &&
                        !next.clipped && !next.terminalReview && !next.topOffScreen && !next.historyReviewOnly) {
                        lastAppliedPaneRead = ++paneReadSequence
                        reader.openRead["${target.server}|${now.id}"] = frame.at
                        recordPaneRead(text, now.id)
                        paneTextTarget = owner
                    }
                }
            }
            accepted
        }
        accepted
    } == true
}

internal suspend fun AppViewModel.confirmMenu(target: AppViewModel.CardTarget, before: Prompt, choice: Choice,
    priorViewport: String, verifiedWriteIn: String?, dismiss: (String, String, Pane) -> Unit): Boolean {
    val h = target.client
    val tabs = before.shownParts().tabs
    val current = tabs.indexOfFirst { it.current }
    if (current < 0) return false
    val submit = tabs[current].submit || before.loneCheckbox && choice == before.claudeCheckboxAction
    val singleAnswer = if (tabs.none { it.submit } && !before.multi) verifiedWriteIn ?: choice.label else null
    fun matchesReceipt(viewport: String) = if (singleAnswer != null)
        com.billmongan.herdrdroid.herdr.claudeWriteInReceipt(before, singleAnswer, viewport)
    else submit && com.billmongan.herdrdroid.herdr.claudeSubmitReceipt(before, viewport)
    // 2.2.14 (grok's review, finding 5): the same answer can already be on screen from before the keys.
    // Then only a receipt newer than the keys counts: one more "Answered Claude's questions" block.
    val priorReceipts = if (before.loneCheckbox || matchesReceipt(priorViewport))
        com.billmongan.herdrdroid.herdr.claudeAnswerReceiptCount(priorViewport) else -1
    fun newReceipt(viewport: String) = matchesReceipt(viewport) &&
        (priorReceipts < 0 || com.billmongan.herdrdroid.herdr.claudeAnswerReceiptCount(viewport) > priorReceipts)
    val checkbox = choice != before.claudeCheckboxAction && com.billmongan.herdrdroid.herdr.isCheckbox(choice.label)
    val id = target.pane.id
    fun accepted(raw: String, live: Pane): Boolean {
        val styled = com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText(raw)
        val after = detectPrompt(styled, live.status == Status.NEEDS_YOU, live.agent, versionOf(id))
        if (submit || singleAnswer != null) {
            if (after == null && newReceipt(styled)) {
                if (live.status == Status.NEEDS_YOU) dismiss(raw, styled, live)
                return true
            }
        } else if (after?.let { it.claudeAsk && !it.terminalReview } == true ||
            verifiedWriteIn != null && before.recoveredClaudeAsk) {
            if (before.loneCheckbox && checkbox && after != null && before.checkboxChanged(after, choice)) return true
            val bar = QuestionPills.bar(styled)
            if (bar != null && bar.marked && bar.titles == tabs.map { it.title }) {
                if (checkbox && bar.current == current) {
                    if (after != null && before.checkboxChanged(after, choice)) return true
                } else if (!checkbox && bar.current == current + 1 && bar.tabs[current].done &&
                    (choice == before.claudeCheckboxAction || !tabs[current].done || verifiedWriteIn != null ||
                        !com.billmongan.herdrdroid.herdr.isTypedAnswerChoice(choice.label))) return true
            }
        }
        return false
    }
    val written = answerAttempt.get()?.of?.writtenAt ?: -1L
    if (streamReceipt(target, written, ::accepted)) return true
    repeat(5) { attempt ->
        if (attempt > 0) {
            if (written >= 0 && elapsedRealtime() - written >= ANSWER_RECHECK_MS) return false
            submitReceiptPause(300)
        }
        if (!target.isCurrent(h) || !foreground) return false
        val (raw, live) = h.readScreenThenPane(id, target.connection, target.pane) ?: run {
            val screen = h.readStyledViewport(id, target.connection, timeoutSeconds = 3)
            screen to (h.cardPane(id, target.connection) ?: return false)
        }
        if (!live.sameCardOccupant(target.pane) || live.scrollOffset != 0 || !target.isCurrent(h) || !foreground) return false
        if (accepted(raw, live)) return true
        if (raw.isBlank() || sanitizeStyledLivePaneText(raw) != sanitizeStyledLivePaneText(priorViewport))
            answerAttempt.get()?.of?.receiptChanged = true
    }
    return false
}

/** A complete successor or an idle composer confirms a write. A redraw without a prompt alone cannot. */
internal suspend fun AppViewModel.stillAskedAfterWrite(target: AppViewModel.CardTarget, shown: Prompt,
    redraw: Long, stable: Long): Boolean {
    val written = answerAttempt.get()?.of?.writtenAt ?: -1L
    if (target.pane.agent !in setOf("vibe", "muse", "pi", "opencode") && streamReceipt(target, written) { raw, live ->
            val screen = sanitizeLivePaneText(raw)
            val blocked = live.status == Status.NEEDS_YOU
            val version = versionFor(target.server, live.agent)
            val next = detectPrompt(screen, blocked, live.agent, version)
            if (next == null) !blocked && live.status in setOf(Status.WORKING, Status.DONE) &&
                composerFooterSaysWorking(raw, live.agent)
            else !next.terminalReview && !next.historyReviewOnly && !next.clipped && !next.topOffScreen &&
                !sameAsk(shown, next) && questionRead(screen, next, live.agent, version, blocked).let {
                    it.topped && it.complete && !it.refused
                }
        }) return false
    var duration = 0L
    val a = answerAttempt.get()?.of
    for (pause in listOf(0L, redraw, stable)) {
        if (pause > 0) {
            if (written >= 0 && elapsedRealtime() - written >= ANSWER_RECHECK_MS) break
            val left = ANSWER_RECHECK_MS - (elapsedRealtime() - written) - duration
            if (written < 0) submitReceiptPause(pause)
            else if (left > 0) submitReceiptPause(minOf(pause, left))
        }
        val started = elapsedRealtime()
        var gone = false
        val read = with(target) {
            freshAnswerGuarded(client, shown, onGone = { gone = true }, onReplaced = { gone = true }, fits = { _, _ -> true })
        }
        duration = elapsedRealtime() - started
        if (read == null || read.second == null) a?.receiptChanged = true
        if (gone || read != null && !cardAnswerStillFits(shown, read.first)) return false
        if (a != null && a.canRecheck() && elapsedRealtime() - written >= ANSWER_RECHECK_MS &&
            read?.second?.screen?.let { it != "-" } == true) {
            a.retryGuard = read.second
            a.retryConnection = target.connection
            break
        }
    }
    return true
}
