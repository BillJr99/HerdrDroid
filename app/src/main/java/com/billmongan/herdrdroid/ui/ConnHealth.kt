package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Link

/**
 * 2.2.18 connection health banner: ordinary reconnect attempts stay quiet; after a failed try,
 * show its error and the number of sends held for the link. The banner clears when the link is
 * back. The count is the view model's existing queued-send count, read only: this file changes no
 * send logic, and the automatic reconnect with its backoff stays in the view model's reconnect loop.
 */
data class ConnHealth(val text: String?)

/** The banner for a link state; null text shows no banner. Offline keeps its own banner. */
fun connHealth(link: Link, queuedCount: Int, reconnectError: String? = null): ConnHealth = when (link) {
    Link.CONNECTED -> ConnHealth(null)
    Link.OFFLINE -> ConnHealth(null)
    Link.RECONNECTING -> reconnectError?.takeIf { it.isNotBlank() }?.let { error ->
        val queued = when (val n = queuedCount.coerceAtLeast(0)) {
            0 -> ""
            1 -> " · 1 send queued"
            else -> " · $n sends queued"
        }
        ConnHealth("Reconnect failed: $error$queued")
    } ?: ConnHealth(null)
}

/**
 * The waits between reconnect tries, named once so the banner and the loop agree: 1 s after
 * the first failed try, doubling to 8 s, and back to 1 s when coming to the front cuts a
 * long wait short. These are the values the view model's reconnect loop has always used.
 */
object ReconnectBackoff {
    const val FIRST_MS = 1_000L
    const val MAX_MS = 8_000L

    /** The wait after the next step: doubled up to [MAX_MS], or [FIRST_MS] when cut short. */
    fun nextWaitMs(waitMs: Long, cutShort: Boolean): Long =
        if (cutShort) FIRST_MS else (waitMs * 2).coerceAtMost(MAX_MS)

    /** The wait after [attempt] failed tries (1 for the first): 1 s, 2 s, 4 s, then 8 s. */
    fun delayAfterAttempt(attempt: Int): Long {
        var wait = FIRST_MS
        var left = attempt.coerceAtLeast(1)
        while (left > 1) {
            wait = nextWaitMs(wait, cutShort = false)
            left--
        }
        return wait
    }
}

/** The reconnecting banner on a server screen; nothing while connected or offline. */
@Composable
fun ConnHealthBanner(vm: AppViewModel) {
    connHealth(vm.link, vm.queuedCount, vm.linkProblem).text?.let { text ->
        ErrorBanner(text, actionLabel = "Retry now") { vm.retryNow() }
    }
}
