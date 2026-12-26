package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.CardGuard
import com.billmongan.herdrdroid.herdr.CardInput
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.menuKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * hd236 H1/H2: one cut-approval wait for each pane. [shownRow]/[expectedRow] are the arrows
 * still outstanding (the row they left, the row they move to); null when none are. They clear
 * only when a fresh read shows the expected row, the box is gone, or the command is different:
 * never by time, so a tap on a stale screen never Enters blind. [wanted] is the option the wait
 * works toward; a Deny tap retargets it, Allow once never replaces it. [active] while a wait
 * loop runs; a tap then joins it instead of starting another answer. [timedOut] when a wait ran
 * its full time: the next tap on the same box resends the arrows instead of waiting on the old row.
 */
internal class HermesCutState(
    var shown: Prompt,
    var wanted: Choice,
    var shownRow: String? = null,
    var expectedRow: String? = null,
    @Volatile var active: Boolean = false,
    @Volatile var timedOut: Boolean = false,
)

/**
 * hd236 H1/H2: the cut approval's wait. Arrows go once, from a fresh read, and Enter only
 * after a fresh read shows [state]'s wanted row highlighted; a tap meanwhile only retargets
 * [state]. Returns the Enter's guard, or null when the outcome was already reported. A kept
 * state belongs to its own box: a new box (another command, another approvalIdentity) starts
 * fresh, or the wait would spend 90 s on the old box's outstanding row.
 */
/**
 * hd236 H1/H2: the tap side of the cut wait. A tap on any other card means the cut box is
 * gone, so the pane keeps no wait. A tap on the cut box while its wait runs only retargets
 * it: Deny takes over, Allow once never replaces it. Returns true when the tap is handled.
 */
internal fun AppViewModel.noteCutTap(
    target: AppViewModel.CardTarget?, prompt: Prompt, choice: Choice, paneId: String, report: (String) -> Unit,
): Boolean {
    if (target == null) return false
    if (!prompt.hermesCutApproval) {
        hermesCutStates.remove(target.server to paneId)
        return false
    }
    hermesCutStates[target.server to paneId]?.takeIf { it.active }?.let { st ->
        if (choice.label == "Deny") {
            st.wanted = choice
            st.shown = prompt
        }
        report("Waiting for Hermes")
        return true
    }
    return false
}

internal suspend fun AppViewModel.cutApprovalWait(
    h: Herdr, target: AppViewModel.CardTarget, shown: Prompt, choice: Choice, keys: List<String>?, guard: CardGuard,
    onViewport: (String) -> Unit, report: (String) -> Unit,
): CardGuard? {
    val key = target.server to target.pane.id
    val kept = hermesCutStates[key]
    if (kept != null && !kept.active &&
        (kept.shown.approvalIdentity != shown.approvalIdentity || kept.timedOut)) hermesCutStates.remove(key)
    val state = hermesCutStates.getOrPut(key) { HermesCutState(shown, choice) }
    state.shown = shown
    if (!state.active) state.wanted = choice
    state.active = true
    try {
        // H1: arrows outstanding from an earlier wait are still in flight: no blind keys
        // from this screen. Only a fresh read showing their row settles them.
        if (state.expectedRow == null) {
            val moves = keys?.dropLast(1)
            if (moves == null) {
                hermesCutStates.remove(key)
                readAfter(target.server, target.pane.id)
                report(ROW_UNSEEN_NOTE)
                return null
            }
            if (moves.isEmpty()) {
                hermesCutStates.remove(key)
                return guard
            }
            sendCheckedCardInput(h, target.server, target.pane.id, shown, CardInput.Keys(moves), guard, target.connection, remembered = false)
            state.shownRow = shown.selected
            state.expectedRow = choice.keys
        }
        var goneInARow = 0
        repeat(hermesCutWaitTries) { n ->
            withContext(Dispatchers.Default) { delay(hermesCutWaitPollMs) }
            if (locked || !target.isCurrent(h)) {
                readAfter(target.server, target.pane.id)
                report(HERMES_CUT_NO_FOCUS_NOTE)
                return null
            }
            if (n == 1) report("Waiting for Hermes")
            val read = target.freshAnswerGuarded(h, shown, onViewport = onViewport, fits = { _, _ -> true })
            val live = read?.first
            if (live == null) {
                if (++goneInARow >= 3) {
                    hermesCutStates.remove(key)
                    readAfter(target.server, target.pane.id)
                    report(HERMES_CUT_NO_FOCUS_NOTE)
                    return null
                }
                return@repeat
            }
            goneInARow = 0
            val before = state.shown.shownParts().command
            val now = live.shownParts().command
            if (before != null && now != null && before != now) {
                hermesCutStates.remove(key)
                readAfter(target.server, target.pane.id)
                report(withChange(CURRENT_CARD_NOTE, "The command is different now."))
                return null
            }
            if (state.expectedRow != null && live.selected == state.expectedRow) {
                state.shownRow = null
                state.expectedRow = null
            }
            if (state.expectedRow == null) {
                if (live.selected == state.wanted.keys) return read.second ?: return@repeat
                val next = menuKeys(live, state.wanted)?.dropLast(1)
                if (next.isNullOrEmpty()) {
                    hermesCutStates.remove(key)
                    readAfter(target.server, target.pane.id)
                    report(ROW_UNSEEN_NOTE)
                    return null
                }
                val liveGuard = read.second ?: return@repeat
                sendCheckedCardInput(h, target.server, target.pane.id, live, CardInput.Keys(next), liveGuard, target.connection, remembered = false)
                state.shownRow = live.selected
                state.expectedRow = state.wanted.keys
            }
        }
        // The wait ran its full time. Its moves stay outstanding (never cleared by time), but the
        // next tap on the same box resends them: mark the state timed out. Say so for this tap.
        state.timedOut = true
        readAfter(target.server, target.pane.id)
        report(HERMES_CUT_NO_FOCUS_NOTE)
        return null
    } finally {
        state.active = false
    }
}
