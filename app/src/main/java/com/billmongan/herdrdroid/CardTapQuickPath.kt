package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.CardChanged
import com.billmongan.herdrdroid.herdr.CardCheckFailed
import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.grantsStandingPermission
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.sameAsk

internal fun AppViewModel.answerQuickPath(
    h: Herdr, paneId: String, prompt: Prompt, choice: Choice, target: CardTarget?,
    nativeChat: Boolean, expandOnly: Boolean,
    fitsRule: (Prompt, Prompt) -> Boolean,
): Boolean {
    // 2.3.6 wanted item 2 (the user feels this most): as few round trips as the choice needs.
    //
    // H1 SAFETY: a menu that moves then confirms must not send its arrows and Enter in one command;
    // the card proves which row is highlighted only until something redraws. The arrows go under a
    // guard, the new screen is captured, and Enter goes under a guard of that screen. A key that
    // names its own row (a digit, a letter, plain Enter on the shown row) is one trip.
    //
    // H2: a guard mismatch throws and nothing was typed, so fall through to the full path quietly
    // instead of telling the user about a refusal he never caused.
    //
    // H4: these shapes keep their own checks and never take the quick path.
    val quickAllowed = !nativeChat && !expandOnly &&
        choice.keys != com.billmongan.herdrdroid.herdr.OmpAsk.SUBMIT &&
        !com.billmongan.herdrdroid.herdr.grantsStandingPermission(choice.label) && !choice.changes &&
        !prompt.guardedShortcutApproval && target?.held != true
    val standing = if (!quickAllowed) null else
        cardCache.get(target?.server ?: "", paneId, target?.pane)?.takeIf { candidate ->
            candidate.guard != null && fitsRule(prompt, candidate.prompt) &&
        recentAnswerAge(target?.server ?: "", paneId) { sameAsk(it, prompt) } == null
        }
    if (standing != null && target != null) {
        val keys = com.billmongan.herdrdroid.herdr.menuKeys(prompt, choice)
        val guard = standing.guard
        if (keys != null && guard != null) {
            try {
        if (prompt.movesThenConfirms && keys.size > 1) {
            val moved = moveHighlightChecked(h, target, prompt, choice, guard)
                ?: return@answerOnce
            sendCheckedCardInput(h, target.server, paneId, moved.prompt,
                CardInput.Keys(listOf("enter")), moved.guard, target.connection,
                remembered = false)
        } else {
            DiagLog.log("answer", "$paneId: sending on the card's own guard", target.server)
            sendCheckedCardInput(h, target.server, paneId, prompt,
                CardInput.Keys(keys), guard, target.connection, remembered = false)
        }
        return@answerOnce
            } catch (e: CardChanged) {
        DiagLog.log("answer", "$paneId: the standing card moved; reading it again", target.server)
            } catch (e: CardCheckFailed) {
        DiagLog.log("answer", "$paneId: the standing guard could not be checked", target.server)
            }
        }
    }


    return false
}

/**
 * 2.3.6 H1: move the highlight to [choice] under a guard, in one round trip, and answer with what came
 * back. Returns null when the pane refused it or the row is not highlighted, so the caller keeps the
 * full path.
 *
 * The command checks the same occupant and screen digest as a normal send, presses the arrows, then
 * dumps the screen in the same command; [answerChoice]'s second trip sends Enter under the guard of
 * that captured screen, so a redraw between the two trips cannot approve the wrong row.
 */
internal suspend fun AppViewModel.moveHighlightChecked(
    h: Herdr, target: CardTarget, shown: Prompt, choice: Choice, guard: CardGuard,
): Pair<Prompt, CardGuard>? {
    val keys = com.billmongan.herdrdroid.herdr.menuKeys(shown, choice) ?: return null
    if (keys.size <= 1) return null
    val captured = h.sendKeysAndCapture(target.pane.id, keys, guard, target.connection) ?: return null
    val text = com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(captured.first)
    val live = detectPrompt(text, true, target.pane.agent, versionFor(target.server, target.pane.agent))
        ?.forCard() ?: return null
    if (!com.billmongan.herdrdroid.herdr.chosenRowFocused(shown, live, choice)) return null
    val occupant = h.cardPaneGuarded(target.pane.id, target.connection)?.second ?: return null
    return live to CardGuard(occupant,
        com.billmongan.herdrdroid.herdr.cardGuardScreen(captured.first, live, target.pane.agent))
}
