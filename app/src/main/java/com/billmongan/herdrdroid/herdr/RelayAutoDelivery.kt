package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.diag.Redact

/**
 * 2.2.19 (Bill: "Please stop asking this slop third time I've had to ask"): an agent's message to
 * an agent on another server is delivered without a Yes/No question unless "Ask before delivering
 * agent messages" is on. These two checks stay in front of every delivery, asked or not.
 */
internal object RelaySecretScan {
    /** Whether [text] holds a key, token, password or private key in a shape [Redact] knows. */
    fun found(text: String): Boolean = Redact.holdsSecret(text)
}

/**
 * At most [MAX] messages from one source pane are delivered without asking in any [WINDOW_MS], so
 * a looping agent can't flood another. A message over the limit stays on its card for Approve.
 */
internal class RelayFloodLimit {
    private val sent = mutableMapOf<String, ArrayDeque<Long>>()

    /** True, and counted, when one more message from [source] may go now. */
    fun take(source: String, now: Long): Boolean {
        val times = sent.getOrPut(source) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() >= WINDOW_MS) times.removeFirst()
        if (times.size >= MAX) return false
        times.addLast(now)
        return true
    }

    fun clear() = sent.clear()

    companion object {
        const val MAX = 5
        const val WINDOW_MS = 10L * 60_000
        /** A message refused for a passing reason (the destination busy) is tried again this often. */
        const val RETRY_MS = 30_000L
    }
}
