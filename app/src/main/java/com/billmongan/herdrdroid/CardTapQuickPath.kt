package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.CardChanged
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.OmpAsk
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
 * guarded shortcuts keep their own checks and never come here.
 *
 * Returns true when the answer was sent, so the caller returns with it.
 */
internal suspend fun AppViewModel.answerQuickPath(
    h: Herdr, paneId: String, prompt: Prompt, choice: Choice,
    target: AppViewModel.CardTarget?, nativeChat: Boolean, expandOnly: Boolean,
    fitsRule: (Prompt, Prompt) -> Boolean,
): Boolean {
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
    if (keys == null || guard == null) return false

    try {
        if (prompt.movesThenConfirms && keys.size > 1) {
            val moved = moveHighlightChecked(h, target, prompt, choice, guard) ?: return true
            sendCheckedCardInput(h, target.server, paneId, moved.first,
                CardInput.Keys(listOf("enter")), moved.second, target.connection,
                remembered = false)
        } else {
            DiagLog.log("answer", "$paneId: sending on the card's own guard", target.server)
            sendCheckedCardInput(h, target.server, paneId, prompt,
                CardInput.Keys(keys), guard, target.connection, remembered = false)
        }
        return true
    } catch (e: CardChanged) {
        DiagLog.log("answer", "$paneId: the standing card moved; reading it again", target.server)
    } catch (e: CardCheckFailed) {
        DiagLog.log("answer", "$paneId: the standing guard could not be checked", target.server)
    }
    return false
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
    val text = sanitizeLivePaneText(captured.first)
    val live = detectPrompt(text, true, target.pane.agent, versionFor(target.server, target.pane.agent))
        ?.forCard() ?: return null
    if (!chosenRowFocused(shown, live, choice)) return null
    val occupant = h.cardPaneGuarded(target.pane.id, target.connection)?.second ?: return null
    return live to CardGuard(occupant, cardGuardScreen(captured.first, live, target.pane.agent))
}
