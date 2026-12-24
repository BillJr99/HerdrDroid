package com.billmongan.herdrdroid.herdr

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.ssh.ConnectionChanged
import com.billmongan.herdrdroid.ssh.LinkDown
import com.billmongan.herdrdroid.ui.sendAnywayTapNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 2.2.15 refusal policy (the user, 2026-12-04: "Really make 2.2.15 robust against these silly refusals I hate
 * them"; "no refusals allowed always fix and proceed"). The registry of every refusal message, with its
 * class and reason, is docs/refusals.md, checked by tools/refusal-registry in CI.
 *
 * A. A hard stop only for a real safety guard: (1) it would type over text the user is typing at the
 *    computer right now, seen on two reads; (2) the pane now holds a different agent than the action was
 *    for, seen on two reads; (3) it would answer a different approval than the one shown; (4) an explicit
 *    setting. Even then the user sees both readings and gets Send anyway (or Show terminal), except (3),
 *    which shows the current prompt instead.
 * B. Anything else (state unknown, a screen not parsed, timing, a layout not recognised, a session id or
 *    folder that moved, busy, a faint suggestion read as a draft): read again once after [REREAD_MS], then
 *    go; when it is still uncertain, go if the action is harmless, else offer Send anyway. No dead buttons.
 * C. 2.2.32, for everything you send: a B case with nothing typed waits and is tried again until it goes or you
 *    cancel it (AppViewModelSendWait.kt). It says "Waiting to send", and the reason after about two minutes.
 */
internal object RefusalPolicy {
    /** How long to wait before the one re-read of a B case. */
    @Volatile var REREAD_MS = 400L
}

/**
 * A-guard (2) is about the harness, not its bookkeeping: the same pane with the same agent program. A new
 * session id (a /clear, a compact, a resume), a new folder (herdr follows the foreground job), a moved tab or
 * workspace and a restarted terminal are not another occupant. A pane that could not be read is not proof of
 * another agent either; [harnessChanged] reads it twice.
 */
internal fun sameHarness(was: Pane, now: Pane?): Boolean =
    now != null && was.id == now.id && ruleAgent(was.agent) == ruleAgent(now.agent)

/**
 * A-guard (2), confirmed: reads the pane with [read]; when it does not hold [was]'s agent, waits and reads it
 * again. Null when either read shows the same agent (go ahead), else both readings for the user to see.
 */
internal suspend fun harnessChanged(was: Pane, pause: suspend (Long) -> Unit = { delay(it) }, read: suspend () -> Pane?): List<Pane?>? {
    val first = harnessRead(read)
    if (sameHarness(was, first)) return null
    pause(RefusalPolicy.REREAD_MS)
    val second = harnessRead(read)
    if (sameHarness(was, second)) return null
    return listOf(first, second)
}

/** A failed read is null; cancellation, a dropped link and a changed connection still end the action. */
private suspend fun harnessRead(read: suspend () -> Pane?): Pane? = try {
    read()
} catch (c: CancellationException) {
    throw c
} catch (e: LinkDown) {
    throw e
} catch (e: ConnectionChanged) {
    throw e
} catch (_: Exception) {
    null
}

/** One reading of a pane, in words, for a Send anyway dialog. */
internal fun occupantReading(p: Pane?): String =
    if (p == null) "the pane could not be read" else "${p.agentName.ifBlank { "a shell" }} (${p.agent ?: "no agent"})"

/** A real guard held (or a B case stayed uncertain after its re-read): what was seen, and a way forward. */
internal data class SendAnywayAsk(
    val paneId: String?,
    val title: String,
    /** What was seen, one line each (the two readings for an A guard). */
    val readings: List<String>,
    val confirmLabel: String = "Send anyway",
    /** The action without the check that held it, or null when only Show terminal is offered. */
    val onConfirm: (() -> Unit)?,
    val dismissLabel: String = "Cancel",
    /**
     * Still the same server, unlocked (review of 2.2.15): read by the dialog (it hides when false) and again at
     * the tap, so a choice made for one computer never acts on another after a server switch or the app lock.
     */
    val valid: () -> Boolean = { true },
)

/**
 * The one Send anyway dialog (rendered over every screen by ui/SendAnywayDialog.kt). Lives outside
 * AppViewModel so the view model stays under its size budget.
 */
internal object SendAnyway {
    var ask by mutableStateOf<SendAnywayAsk?>(null)
        private set
    /** A pane whose chat should open its terminal (Show terminal on the dialog). */
    var terminalFor by mutableStateOf<String?>(null)

    /** Said on the dialog after a tap that went stale on the pane still on screen; the choice stays up. */
    var staleNote by mutableStateOf<String?>(null)
        private set

    fun offer(a: SendAnywayAsk) { ask = a; staleNote = null }

    /** What a tap on the dialog did: acted, went stale (another server, the lock, a new connection), or was replaced. */
    enum class Tap { DONE, STALE, REPLACED }

    /**
     * Final review of 2.2.15 (codex finding 1): a tap acts only on [rendered], the request its dialog showed. [offer]
     * can replace the shared request before the dialog recomposes; a tap on the old dialog then finds another request
     * live and does nothing to it ([Tap.REPLACED]: the dialog says so and the newer request stays up). The match is
     * by identity, so two requests that read alike are still two requests.
     *
     * Item 7 (2.3.2): a stale tap on the pane still on screen ([samePane]) leaves the dialog up with
     * the note on it instead of closing it, and the old action never fires. A stale tap anywhere else
     * clears the dialog as before.
     */
    fun confirm(rendered: SendAnywayAsk, samePane: Boolean = false): Tap {
        val a = ask
        if (a !== rendered) return Tap.REPLACED
        if (!a.valid()) {
            if (!samePane) { ask = null; staleNote = null }
            else staleNote = sendAnywayTapNote(Tap.STALE)
            return Tap.STALE
        }
        ask = null
        staleNote = null
        a.onConfirm?.invoke()
        return Tap.DONE
    }

    /**
     * Show terminal for [rendered] only (see [confirm]); a replaced request, or a stale one for a pane
     * no longer on screen, opens nothing. Item 7 (2.3.2): a stale request for the pane still on screen
     * still opens its terminal.
     */
    fun showTerminal(rendered: SendAnywayAsk, samePane: Boolean = false): Tap {
        val a = ask
        if (a !== rendered) return Tap.REPLACED
        if (a.paneId == null || (!a.valid() && !samePane)) { ask = null; staleNote = null; return Tap.STALE }
        ask = null
        staleNote = null
        terminalFor = a.paneId
        return Tap.DONE
    }

    /** Cancel closes [rendered] only; a newer request that replaced it stays up. */
    fun dismiss(rendered: SendAnywayAsk) { if (ask === rendered) { ask = null; staleNote = null } }
    fun dismiss() { ask = null; staleNote = null }
}

// ---- messages moved out of AppViewModel.kt (its size budget) -------------------------------------------

/** Stop: the pane held another agent on two reads (A-guard 2). */
internal fun stopOtherAgentTitle(agentName: String) = "Stop $agentName? Another agent may be in this pane"
/** A Send draft or Clear draft tap on a card the app no longer offers it on: never a silent no-op. */
internal const val DRAFT_NOT_OFFERED = "That draft can't be sent or cleared from here now. Check the pane's terminal."

/** A-gone: the pane is not in the computer's list at all. */
internal const val PANE_NOT_LISTED = "Not sent: that pane isn't open on the computer just now."

/** A-guard (2) for a queued message: it was queued for [this] agent and the pane now holds another one. */
internal fun Pane?.otherHarness(now: Pane): Boolean = this != null && !sameHarness(this, now)

/** The queued message's Send anyway: who it was queued for and who is in the pane now. */
internal fun offerQueuedAnyway(was: Pane?, now: Pane, valid: () -> Boolean, go: () -> Unit) = SendAnyway.offer(SendAnywayAsk(now.id,
    "Send to ${now.agentName.ifBlank { "this pane" }}? It was queued for ${was?.agentName ?: "another agent"}",
    listOf("Queued for: ${occupantReading(was)}", "In the pane now: ${occupantReading(now)}"), onConfirm = go, valid = valid))

// ---- voice messages (B): held by an uncertain check, a dictated message is queued, not dropped -------------

internal const val VOICE_QUEUED = "Queued. The chat shows it under Queued."
internal const val VOICE_REFUSED = "Not sent. Open the agent's chat and check that it is idle with no question, draft at the computer, or queued message."
internal const val VOICE_DRAFT = "Not sent. Text is already typed in the agent's input box at the computer. Its chat shows the draft with Send draft and Clear draft."
internal const val VOICE_NO_IDENTITY = "Not sent. This server doesn't report which session is in the pane, so a voice message can't be checked against the one read back."
