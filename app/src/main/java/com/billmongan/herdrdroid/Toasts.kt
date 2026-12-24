package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.ui.sessionName
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * 2.3.0 (the user: "a self dismissing warning toast not a persistent warning requiring ok push"): a note after which
 * there is nothing left to do has no button and goes by itself. One that may have been sent, or that would lose the
 * user's words, stays where it was.
 */

/** The notes after which the question is over, whatever else happened. */
internal val OVER_NOTES = setOf(QUESTION_GONE_NOTE, OMP_ANSWERED_NOTE, OCCUPANT_REFUSAL)

private const val TOAST_MS = 5_000L
/** More would show notes long after what they are about. */
private const val TOASTS_WAITING = 2

/** [text] as a toast, on whatever screen is open. Where that is not the agent's own, it names the agent.
 *  The newest note shows at once; a note it replaces waits for its own full turn rather than being lost unread. */
internal fun AppViewModel.warn(text: String, serverId: String?, pane: Pane?) {
    val there = pane == null || serverId == current?.id && (screen as? Screen.Agent)?.paneId == pane.id
    val said = if (there) text else "${sessionName(checkNotNull(pane))}: $text"
    toastWaiting.remove(said)
    if (toast != null && toast != said) toastWaiting.addLast(toast.orEmpty())
    while (toastWaiting.size > TOASTS_WAITING) toastWaiting.removeFirst()
    toast = said
    lastToast = said
    toastJob?.cancel()
    toastJob = viewModelScope.launch {
        while (true) {
            val showing = toast ?: break
            delay(TOAST_MS)
            if (toast != showing) continue
            toast = null
            val next = toastWaiting.removeFirstOrNull() ?: break
            toast = next
        }
    }
    // Away from the app: it is also in "While you were away".
    if (serverId != null && pane != null) away.sendFailed(serverId, servers.firstOrNull { it.id == serverId }?.label.orEmpty(), pane.id, text)
}
