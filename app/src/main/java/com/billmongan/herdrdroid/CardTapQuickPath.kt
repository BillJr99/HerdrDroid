package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import kotlinx.coroutines.launch
import com.billmongan.herdrdroid.herdr.CardChanged
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.sendKeysAndCapture
import com.billmongan.herdrdroid.herdr.stripUntrustedAnsi
import com.billmongan.herdrdroid.herdr.chosenRowFocused
import com.billmongan.herdrdroid.herdr.cardGuardScreen
import com.billmongan.herdrdroid.herdr.grantsStandingPermission
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.movesThenConfirms
import com.billmongan.herdrdroid.herdr.sanitizeLivePaneText

/**
 * 2.3.6 wanted item 2 (the user feels this most): as few round trips as the choice needs.
 *
 * H1 SAFETY: a menu that moves then confirms must not send its arrows and Enter in one command; the card
 * proves which row is highlighted only until something redraws. The arrows go under a guard, the new screen
 * is captured, and Enter goes under a guard of that screen. A key that names its own row (a digit, a
 * letter, plain Enter on the shown row) is one trip.
 *
 * H2: a guard mismatch throws and nothing was typed, so this falls through to the full path quietly
 * instead of telling the user about a refusal he never caused.
 *
 * H4: held cards, expanded-only answers, native chat, standing approvals, change-making choices and
 * guarded shortcuts keep their own checks and never come here. A locked app is caught by the check at the
 * top of [AppViewModel.answerChoice], before this call; a Claude compact Ask, a Codex queued question and
 * Hermes's cut-command box are answered by their own branches there too.
 *
 * Returns true when the keys went out, so the caller returns at once. False means nothing was typed, and
 * the caller runs the full path in the same tap.
 */
internal suspend fun AppViewModel.answerQuickPath(
    h: Herdr, paneId: String, prompt: Prompt, choice: Choice,
    target: AppViewModel.CardTarget?, nativeChat: Boolean, expandOnly: Boolean,
    fitsRule: (Prompt, Prompt) -> Boolean,
): Boolean {
    // H4, complete: the lock check at the top of answerChoice covers a locked app, so this never adds a
    // line for it; compactAsk, codexQueued and hermesCutApproval are answered by their own paths above
    // the call, so they never reach here either.
    val quickAllowed = !nativeChat && !expandOnly &&
        choice.keys != OmpAsk.SUBMIT &&
        !grantsStandingPermission(choice.label) && !choice.changes &&
        !prompt.guardedShortcutApproval && target?.held != true
    if (!quickAllowed || target == null) return false

    val standing = cardCache.get(target.server, paneId, target.pane)?.takeIf { candidate ->
        candidate.guard != null && fitsRule(prompt, candidate.prompt) &&
            recentAnswerAge(target.server, paneId) { sameAsk(it, prompt) } == null
    } ?: return false

    val keys = menuKeys(prompt, choice)
    val guard = standing.guard
    // An empty key list is a card that computes nothing to press; never send an empty command, and never
    // treat it as the one-trip answer. It falls to the full path, which says why.
    if (keys == null || keys.isEmpty() || guard == null) return false

    return try {
        if (prompt.movesThenConfirms && keys.size > 1) {
            // H1: the arrows and Enter are two trips. The first moves under the card's own guard and
            // captures the new screen; only a screen that shows [choice] highlighted earns the Enter.
            val moved = moveHighlightChecked(h, target, prompt, choice, guard)
                // Nothing was sent and nothing is held: go on into the full path now. The pane's lane is
                // free again, so this is the same tap, not a second one, and the full path re-reads the
                // screen, so the user hears what it finds rather than nothing.
                ?: run {
                    DiagLog.log("answer", "$paneId: the arrows landed somewhere unconfirmed; reading it again", target.server)
                    return false
                }
            sendCheckedCardInput(h, target.server, paneId, moved.first,
                CardInput.Keys(listOf("enter")), moved.second, target.connection, remembered = false)
        } else {
            DiagLog.log("answer", "$paneId: sending on the card's own guard", target.server)
            sendCheckedCardInput(h, target.server, paneId, prompt,
                CardInput.Keys(keys), guard, target.connection, remembered = false)
        }
        // The keys are out; everything after them runs without the user waiting (H3).
        afterSend(target, prompt)
        true
    } catch (e: CardChanged) {
        // H2: the guard refused, so nothing was typed. Fall through quietly rather than tell the user
        // about a refusal his tap never caused; the full path re-reads and decides.
        DiagLog.log("answer", "$paneId: the standing card moved; reading it again", target.server)
        false
    } catch (e: CardCheckFailed) {
        DiagLog.log("answer", "$paneId: the standing guard could not be checked", target.server)
        false
    } catch (e: com.billmongan.herdrdroid.herdr.DeliveryUncertain) {
        // The computer's own check passed and the keys may have started, then the command failed. Never
        // resend blind and never keep the card: leave it to the read below, exactly as a send does.
        DiagLog.log("answer", "$paneId: the quick path's send was uncertain; reading the pane", target.server)
        cardCache.drop(target.server, paneId)
        false
    }
}

/**
 * H3: the keys go out, and the work after them runs without the user waiting for it. This coroutine
 * returns at the send, so answerOnce's `finally` releases the pane's lane and clears the tap's "Sending"
 * mark at once; the card is marked answered first so a redraw the agent has not drawn yet cannot be
 * tapped twice, and the fold into the next question is this one's own read of the same pane.
 *
 * What the full path also reports (`stillAsked`, pi's log) stays there: this path typed under a guard the
 * computer re-checked inside the same command, so its delivery is not in doubt. Nothing says "Sent" here.
 */
private fun AppViewModel.afterSend(target: AppViewModel.CardTarget, fresh: Prompt) {
    // The keys are out. Mark the card answered so a redraw the agent has not drawn yet cannot be tapped
    // twice, then let this coroutine return: answerOnce's `finally` releases the pane's lane and clears
    // the tap's "Sending" mark now, while the read below folds the card in its own time.
    rememberCardAnswer(target.server, target.pane.id, fresh)
    cardCache.drop(target.server, target.pane.id)
    // Not this coroutine's work any more: the card folds whenever the screen says so.
    readPaneLater(target)
}

/** The pane read that folds the card and brings up the next question, off the tap's coroutine. */
private fun AppViewModel.readPaneLater(target: AppViewModel.CardTarget) {
    viewModelScope.launch { readAfter(target.server, target.pane.id) }
}

/**
 * 2.3.6 H1: move the highlight to [choice] under a guard, in one round trip, and answer with what came
 * back. Returns null when the pane refused it or the row is not highlighted, so the caller keeps the full
 * path rather than pressing Enter on the wrong row.
 */
internal suspend fun AppViewModel.moveHighlightChecked(
    h: Herdr, target: AppViewModel.CardTarget, shown: Prompt, choice: Choice, guard: CardGuard,
): Pair<Prompt, CardGuard>? {
    val keys = menuKeys(shown, choice) ?: return null
    if (keys.size <= 1) return null
    val captured = h.sendKeysAndCapture(target.pane.id, keys, guard, target.connection) ?: return null
    // The same plain text the card's own reads use: status notices dropped, styles kept out.
    val text = sanitizeLivePaneText(stripUntrustedAnsi(captured))
    val live = detectPrompt(text, true, target.pane.agent, versionFor(target.server, target.pane.agent))
        ?.forCard() ?: return null
    if (!chosenRowFocused(shown, live, choice)) return null
    val occupant = h.cardPaneGuarded(target.pane.id, target.connection)?.second ?: return null
    return live to CardGuard(occupant, cardGuardScreen(text, live, target.pane.agent))
}
