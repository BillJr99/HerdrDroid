package com.billmongan.herdrdroid.herdr

import java.util.concurrent.atomic.AtomicInteger

/**
 * One prompt write, checked at the transport boundary right before the command is started.
 * Revoking it before then means nothing is sent; once claimed, the write is in flight and its
 * outcome is only known from the transport's result (2.0.1 review findings 2 and 4).
 */
internal class WritePermit(private val admission: (() -> Boolean)? = null) {
    private val state = AtomicInteger(OPEN)

    /** Stops the write if it has not started. True if this call (or an earlier one) revoked it. */
    fun revoke(): Boolean = state.compareAndSet(OPEN, REVOKED) || state.get() == REVOKED

    /** Called once by the transport just before it starts the command. False: do not send. */
    fun claim(): Boolean = admission?.invoke() != false && state.compareAndSet(OPEN, SUBMITTED)

    val submitted: Boolean get() = state.get() == SUBMITTED
    val revoked: Boolean get() = state.get() == REVOKED

    private companion object {
        const val OPEN = 0
        const val REVOKED = 1
        const val SUBMITTED = 2
    }
}

/** The transport refused a write whose permit was revoked: nothing reached the computer. */
internal class WriteRevoked : Exception("Not sent: the send was cancelled before it reached the computer.")

/**
 * True for an exception that provably happened before any byte of a write reached the pane: the card
 * check refused or failed, the session was unconfirmed, the write permit was revoked at admission, or
 * the SSH layer refused before starting the command (connection replaced, host key unconfirmed or
 * changed, sign-in refused). A [DeliveryUncertain], a link failure after the start, a timeout or any
 * unknown error is not one of these: the write may have reached the pane.
 */
internal fun writeRefusedBeforeInput(e: Throwable): Boolean = e is CardChanged || e is CardCheckFailed ||
    e is WriteRevoked || e is OccupantChanged || e is HerdrError && e.exit == NO_CHANNEL ||
    e is com.billmongan.herdrdroid.ssh.ConnectionChanged || e is com.billmongan.herdrdroid.ssh.UnconfirmedHostKey ||
    e is com.billmongan.herdrdroid.ssh.HostKeyChanged || e is com.billmongan.herdrdroid.ssh.AuthRejected

/**
 * 2.2.19: what every copy of one bound send shares: whether its own check refused it last ([denied], as opposed to
 * another occupant in the pane), and that its text goes back to the message box once.
 */
class BoundState internal constructor() {
    @Volatile internal var denied = false
    /** 2.3.5: what the last look at the screen made of the text, and whether it let nothing go. */
    @Volatile internal var text: String? = null
    @Volatile internal var over = false
    /** [now] is what goes over the newest screen for the row [row], which had [first] to begin with. Null: nothing goes. */
    internal fun take(row: String, first: String, now: String?): String? {
        val was = text ?: first
        val out = if (now == was) row else now.takeIf { row == was }
        if (out == null) { over = true; denied = true } else text = now
        return out
    }
    private val back = java.util.concurrent.atomic.AtomicBoolean()
    internal fun putBackOnce(): Boolean = back.compareAndSet(false, true)
}

/** Called by a transport immediately before it starts a write. */
internal fun WritePermit?.admit() {
    if (this != null && !claim()) throw WriteRevoked()
}

/**
 * The live write permits per (server, pane), and the panes being closed. App lock and the end of
 * hands-free revoke every open permit; confirming a close revokes that tab's permits and refuses
 * new ones until the close is over.
 */
internal class WriteGate {
    private val live = mutableMapOf<Pair<String, String>, MutableSet<WritePermit>>()
    private val closing = mutableMapOf<Pair<String, String>, Int>()
    private val epochs = mutableMapOf<Pair<String, String>, Long>()

    /**
     * Changes each time a close of [key] is confirmed. Work that waited for a pane's lane compares
     * it with the value it saw before waiting, so a close confirmed meanwhile is never followed by
     * a write once the close is over (2.0.1 review of findings 1, 2 and 4).
     */
    fun epoch(key: Pair<String, String>): Long = synchronized(this) { epochs[key] ?: 0L }

    /** A permit for one write to [key], or null while that pane is being closed. */
    fun open(key: Pair<String, String>, permit: WritePermit = WritePermit()): WritePermit? = synchronized(this) {
        if (key in closing) null else permit.also { live.getOrPut(key) { mutableSetOf() }.add(it) }
    }

    fun finish(key: Pair<String, String>, permit: WritePermit) = synchronized(this) {
        live[key]?.let { it.remove(permit); if (it.isEmpty()) live.remove(key) }
        Unit
    }

    fun isClosing(key: Pair<String, String>): Boolean = synchronized(this) { key in closing }

    fun revokeAll() = synchronized(this) { live.values.flatten().forEach { it.revoke() } }

    /** Marks [keys] as closing and revokes their open permits. Pair with [endClose]. */
    fun beginClose(keys: Collection<Pair<String, String>>) = synchronized(this) {
        for (key in keys) {
            closing[key] = (closing[key] ?: 0) + 1
            epochs[key] = (epochs[key] ?: 0L) + 1
            live[key]?.forEach { it.revoke() }
        }
    }

    fun endClose(keys: Collection<Pair<String, String>>) = synchronized(this) {
        for (key in keys) {
            val n = (closing[key] ?: continue) - 1
            if (n <= 0) closing.remove(key) else closing[key] = n
        }
    }
}

/**
 * 2.2.17: revocation and admission record for one revocable multi-attempt send (such as a terminal
 * send that may rebind a pane). Each transport attempt gets a fresh single-use [WritePermit] via
 * [attempt] that preserves the transport's own [admission] predicate (connection + stillCurrent).
 */
internal class StepPermit {
    private val state = AtomicInteger(OPEN)

    /** Stops any unstarted attempt. True iff no attempt had been admitted before revocation. */
    fun revoke(): Boolean {
        while (true) {
            when (state.get()) {
                OPEN -> if (state.compareAndSet(OPEN, REVOKED)) return true
                REVOKED -> return true
                ADMITTED -> if (state.compareAndSet(ADMITTED, ADMITTED_REVOKED)) return false
                else -> return false
            }
        }
    }

    val revoked: Boolean get() = state.get().let { it == REVOKED || it == ADMITTED_REVOKED }

    /** True iff at least one transport attempt passed admission and was permitted to start. */
    val admitted: Boolean get() = state.get().let { it == ADMITTED || it == ADMITTED_REVOKED }

    private fun claimStep(): Boolean {
        while (true) {
            when (state.get()) {
                OPEN -> if (state.compareAndSet(OPEN, ADMITTED)) return true
                ADMITTED -> return true
                else -> return false
            }
        }
    }

    /** Fresh single-use [WritePermit] for one transport attempt, preserving [admission]. */
    fun forAttempt(admission: () -> Boolean): WritePermit = WritePermit { admission() && claimStep() }

    private companion object {
        const val OPEN = 0
        const val REVOKED = 1
        const val ADMITTED = 2
        const val ADMITTED_REVOKED = 3
    }
}

internal fun StepPermit?.attempt(admission: () -> Boolean): WritePermit =
    this?.forAttempt(admission) ?: WritePermit(admission)
