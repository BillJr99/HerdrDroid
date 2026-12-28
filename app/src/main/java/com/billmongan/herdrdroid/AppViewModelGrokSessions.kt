package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.GrokDashboard
import com.billmongan.herdrdroid.herdr.GrokKey
import com.billmongan.herdrdroid.herdr.GrokStep
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.stripAnsi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// 2.3.0: "Show it" and "Back to the other session" on Grok's card for a question in another session (herdr/GrokDashboard.kt).

/** How long "Show it" only looks at the screen after its Enter, for a Grok that is slow to open the session. */
private const val GROK_OPEN_READS = 15

/** The most keys "Show it" presses: Ctrl+\, Tab, the rows and headers up or down to the first waiting one, Enter. */
private const val GROK_KEYS = 30

private fun AppViewModel.grokAllowed(t: CardTarget, h: Herdr) =
    !locked && foreground && h.backend == Backend.TUI && t.pane.agent.equals("grok", true) && t.client === h && cardTarget(t.pane.id)?.let {
        it.client === h && it.connection === t.connection && it.server == t.server && it.visit == t.visit && it.pane.sameCardOccupant(t.pane)
    } == true

/** The pane's live screen, plain. */
private suspend fun grokScreen(t: CardTarget): String = stripAnsi(t.client.readStyledViewport(t.pane.id, t.connection, timeoutSeconds = 3)).replace("\r", "")

/** One checked key, on the pane's send lane. False when nothing was typed. */
private suspend fun AppViewModel.grokPress(t: CardTarget, press: GrokKey): Boolean {
    val h = t.client
    val key = t.server to t.pane.id
    val release = paneDispatch.acquire(key)
    try {
        val (live, occupant) = h.boundOccupant(t.pane.id, t.connection) ?: return false
        if (!t.pane.sameCardOccupant(live) || !grokAllowed(t, h)) return false
        val permit = writeGate.open(key, WritePermit { grokAllowed(t, h) }) ?: return false
        try {
            return h.sendGrokKey(t.pane.id, press, occupant, t.connection, permit)
        } finally {
            writeGate.finish(key, permit)
        }
    } finally {
        release()
    }
}

private fun AppViewModel.grokRun(t: CardTarget, entered: () -> Boolean = { false }, run: suspend () -> String?) {
    val lane = t.server to t.pane.id
    if (lane in grokWalking) return
    grokWalking = grokWalking + lane
    viewModelScope.launch {
        try {
            val why = try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "the computer didn't answer"
            }
            if (why != null) error = "Stopped: $why. " + if (entered()) "Look in Terminal to see where Grok is." else "Nothing was approved. Open Terminal to go on."
            if (grokAllowed(t, t.client)) readPane(t.pane.id, forceLive = true)
        } finally {
            grokWalking = grokWalking - lane
        }
    }
}

/** Opens Grok's dashboard and its first waiting session. [settle] is the pause for Grok to redraw. */
internal fun AppViewModel.showGrokQuestion(t: CardTarget, settle: Long = 400L) {
    var opened = false
    grokRun(t, { opened }) { walkToGrokQuestion(t, settle) { opened = true } }
}

private suspend fun AppViewModel.walkToGrokQuestion(t: CardTarget, settle: Long, enter: () -> Unit): String? {
    var sessions = 0
    var last: String? = null
    var repeats = 0
    var up = false
    repeat(GROK_KEYS + 1) {
        if (!grokAllowed(t, t.client)) return "the app left this pane or lost the connection"
        val screen = grokScreen(t)
        if (GrokDashboard.isDashboard(screen)) sessions = GrokDashboard.sessions(screen)
        up = GrokDashboard.rising(screen, up)
        val step = GrokDashboard.next(screen, up)
        when (step) {
            GrokStep.Asking -> return null
            is GrokStep.Stop -> return step.why
            is GrokStep.Press -> {
                // A key that changed nothing is tried once more, then the walk ends.
                repeats = if (screen == last) repeats + 1 else 0
                if (repeats > 1) return "Grok didn't react to the key"
                last = screen
                val enters = step.press.key == "enter"
                // Noted before the key goes: a lost connection must not leave it unsaid.
                if (enters) enter()
                if (!grokPress(t, step.press)) return "the screen changed before the key"
                // One Enter for a walk, never a second: a slow Grok would take that one as the answer to its question.
                if (enters) return awaitGrokSession(t, settle, sessions)
            }
        }
        delay(settle)
    }
    return "the waiting session wasn't reached"
}

/** After Enter: only reads, until Grok shows the session. */
private suspend fun AppViewModel.awaitGrokSession(t: CardTarget, settle: Long, sessions: Int): String? {
    repeat(GROK_OPEN_READS) {
        delay(settle)
        if (!grokAllowed(t, t.client)) return "the app left this pane or lost the connection"
        val screen = grokScreen(t)
        if (GrokDashboard.asks(screen) || !GrokDashboard.isDashboard(screen)) {
            grokBack = grokBack + ((t.server to t.pane.id) to (sessions == 2))
            return null
        }
    }
    return "Grok didn't open the session"
}

/** Ctrl+], Grok's next session: back to the one that was on screen before "Show it". */
internal fun AppViewModel.grokOtherSession(t: CardTarget) = grokRun(t) {
    grokBack = grokBack - (t.server to t.pane.id)
    if (grokPress(t, GrokDashboard.back)) null else "the screen changed before the key"
}
