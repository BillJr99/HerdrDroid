package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.ui.SecretDraft

/**
 * 2.3.2: what the chat on screen holds that a turn of the phone must not lose. Memory only: never saved instance state,
 * never disk, never a log. One chat at a time: another one, or a server change, starts empty.
 */
internal class PaneKept {
    /** "Send a secret…" while it is open. */
    var secret by mutableStateOf<SecretDraft?>(null)
    /** The agent's own model or session list: being read, then shown. */
    var reading by mutableStateOf(false)
    var menu by mutableStateOf<Prompt?>(null)
    var what by mutableStateOf("model")
    var step by mutableStateOf<String?>(null)
    /** A message open full screen. */
    var opened by mutableStateOf<String?>(null)

    fun clear() { secret = null; reading = false; menu = null; step = null; opened = null }
}

internal class KeptPane {
    private var place: String? = null
    private var paneId: String? = null
    private var kept = PaneKept()

    fun at(server: String?, pane: String): PaneKept {
        val now = "$server|$pane"
        if (now != place) { kept = PaneKept(); place = now; paneId = pane }
        return kept
    }

    /** The screen now shows [pane]'s chat, or no chat: what another one held is dropped. */
    fun shows(pane: String?) { if (pane != paneId) clear() }
    fun clear() = kept.clear()
}

/** Everything half typed goes: on app lock, on leaving a server and when one is removed. */
internal fun AppViewModel.forgetTyped() {
    secretReceipts.clear()
    transfers.cancel()
    markdownExport = null
    attachFailure = null
    answerVisit++
    loopVisit++
    keptPane.clear()
    askTwoQuestion = ""
    forgetCodes()
    waiting.chat.terminal?.line = ""
}

/** 2.3.5: half typed codes go as soon as the app is left. */
internal fun AppViewModel.forgetCodes() {
    waiting.batch.forgetDigits()
    waiting.code.typed = ""
    bangCards.shellCode.value = ""
}
