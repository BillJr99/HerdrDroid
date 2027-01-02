package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane

/**
 * 2.2.8 (Codex's re-review): a message queued behind a question carries its pane's occupant all the
 * way to the write, through both the short and the long (uploaded file) path and a held retry; it is
 * checked again right before the keys or text go out. [text] is what you typed, for the message box;
 * [queuedId] its queue row, if it still has one.
 */
data class BoundSend(
    internal val occupant: Pane,
    val text: String,
    val queuedId: Long? = null,
    /** 2.2.17: false for a Send a secret path, dropped on occupant change and never put back in a draft. */
    val restoreDraft: Boolean = true,
    /** 2.2.17: pins a secret path send to the SSH connection the secret was saved on. */
    val connection: Any? = null,
    /** 2.2.17: notified when a non-draft bound send (a secret path) is dropped or refused. */
    val onDropped: ((String?) -> Unit)? = null,
    /** 2.2.17: notified when a post-check write failure leaves delivery uncertain. */
    val onUncertain: (() -> Unit)? = null,
    /** A freshly opened target can precede inventory refresh. The pinned occupant must still be re-read. */
    internal val freshUnlistedTarget: Boolean = false,
    /**
     * 2.2.19: asked with the occupant and again by the transport right before each write; false sends nothing
     * and shows [refusedNote]. The text goes back to the message box, or with [keepRow] its row stays, not sent.
     */
    internal val admitted: (() -> Boolean)? = null,
    internal val refusedNote: String? = null,
    internal val keepRow: Boolean = false,
    /** 2.3.5: asked when [admitted] refused it. True: it was dealt with, so nothing goes back to the message box and no note is shown. */
    internal val onDenied: (() -> Boolean)? = null,
    /**
     * 2.3.5: given the pane's screen as the send has just read it, right before the write and after every wait: the text
     * that goes over it, or null to send nothing ([onDenied]).
     */
    internal val atScreen: (suspend (String, Pane) -> String?)? = null,
    /**
     * 2.3.10 (hd2310-immediate, pi delta F2): the write is judged again on the screen it has just read, since the
     * verified steering composer can gain a draft between the tap's read and the keys. Only the held Codex path sets it.
     */
    internal val requireSteering: Boolean = false,
    internal val state: com.billmongan.herdrdroid.herdr.BoundState = com.billmongan.herdrdroid.herdr.BoundState(),
) {
    internal fun admit(): Boolean = (!state.over && admitted?.invoke() != false).also { state.denied = !it }
    /** What to type for a row that has [row] over [screen]; null: nothing. A long text goes as a file, whose [row] stays as it is. */
    internal suspend fun over(row: String, screen: String, pane: Pane): String? = if (atScreen == null) row else state.take(row, text, atScreen.invoke(screen, pane))
    internal val admission: (() -> Boolean)? get() = if (admitted == null) null else ::admit
    internal fun refusal(moved: String): String = if (state.denied) refusedNote ?: moved else moved
}


data class QueuedPrompt(val id: Long, val serverId: String, val paneId: String, val text: String,
    /** The pane's agent when it was queued (2.2.20: for every agent): it never goes to another one (see [agentGone]). */
    internal val writtenFor: Pane? = null,
    /** 2.2.20: another agent was in the pane at the last check; a second check in a row takes the message back. */
    internal val agentAway: Boolean = false,
    /** 2.2.20: handed to the send that types it, so Remove and Edit come too late. */
    internal val leaving: Boolean = false,
    /** 2.2.7: Send now is sending it (Ctrl+B first, or the message); the idle loop leaves it. */
    val sending: Boolean = false,
    /** 2.2.7: a Send now write failed after it may have reached the computer: never sent again by itself. */
    val mayHaveSent: Boolean = false,
    /** 2.2.7: why Send now didn't send it, shown on its row. */
    val note: String? = null,
    /** 2.2.7: the Send now attempt that owns the row while [sending] (pre-review M2). */
    internal val sendToken: Long = 0L,
    /** 2.2.7: when [sending] began; a row stuck sending past [SENDING_STALE_MS] is free again (pre-review L1). */
    internal val sendingSince: Long = 0L,
    /** 2.2.7: a send of it failed; it waits for a tap (Send immediately) instead of the idle loop (pre-review M4). */
    val needsTap: Boolean = false,
    /**
     * 2.2.8 (Codex's review 1): the pane's occupant when the message was queued behind an open
     * question; it goes only to that occupant (see [occupantChanged]).
     */
    internal val occupant: Pane? = null,
    /** 2.2.20: a "! command" run while the link was down: it goes only through Execute's own guarded write. */
    internal val command: Boolean = false,
    /** 2.2.20: for a [command], on the clock that counts sleep: when it was asked for, its last try, and how many tries. */
    internal val askedAt: Long = android.os.SystemClock.elapsedRealtime(),
    internal val triedAt: Long = 0L,
    internal val tries: Int = 0,
    /** 2.2.20: for a [command]: a "!" alone in the agent's box is this row's own, from a try that broke off. */
    internal val ownBang: Boolean = false,
    /** 2.2.33: when its last try began to type, by the computer's clock; 0 before that. 2.3.2: for a message too. */
    internal val sentAt: Long = 0L,
    /** The user asked to submit this row when a live Codex composer accepts steering. */
    internal val steerWhenReady: Boolean = false,
    /** 2.2.32: since when a send of it that typed nothing is tried again ([waitsAgain]). */
    internal val blockedAt: Long = 0L,
    internal val recovering: Boolean = false,
    internal val report: String? = null,
    internal val splitLabel: String? = null,
    internal val bangWait: com.billmongan.herdrdroid.questions.BangWait? = null) {
    /** 2.2.20: nothing sends it without a tap, so it holds the later rows of its pane too. */
    internal val stuck: Boolean get() = (needsTap || mayHaveSent) && !inFlight()

    /** 2.2.20: what its row calls "Sending now"; a command tried again keeps its queued title. */
    internal val showsSending: Boolean get() = inFlight() && (!command || tries <= 1)

    /** 2.2.8: what a bound row's send carries to the write (see [BoundSend]); null for an unbound row. */
    internal fun bound(): BoundSend? = occupant?.let { BoundSend(it, text, id) }

    /** Being sent now; false once [SENDING_STALE_MS] pass, when the attempt was dropped without a word. */
    fun inFlight(now: Long = System.currentTimeMillis()): Boolean = sending && now - sendingSince < SENDING_STALE_MS

    companion object {
        /** 2.2.7: how long a Send now row may show "Sending now" before it counts as dropped (an upload may take two minutes). */
        const val SENDING_STALE_MS = 5 * 60_000L

        /** 2.2.20: how often a "! command" at the head of its queue tries a pane that looks ready, and how long it may wait before it needs a tap. */
        internal const val COMMAND_RETRY_MS = 15_000L
        internal const val COMMAND_WAIT_MS = 60 * 60_000L
    }
}

