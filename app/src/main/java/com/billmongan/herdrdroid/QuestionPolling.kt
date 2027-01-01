package com.billmongan.herdrdroid

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Each observer owns its socket. A slow conversation must not hold up the other view.
 * View changes queue a refresh. A lifecycle wake cancels the old read and starts a fresh one. */
internal fun CoroutineScope.pollQuestions(
    interval: () -> Long,
    failed: (Exception) -> Unit,
    wake: () -> Long = { 0L },
    read: suspend () -> Unit,
) = launch {
    snapshotFlow { wake() }.collectLatest {
        coroutineScope {
            val changes = Channel<Long>(Channel.CONFLATED)
            val watcher = launch { snapshotFlow { interval() }.collect { changes.trySend(it) } }
            try {
                var wait = changes.receive()
                while (isActive) {
                    try {
                        read()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        failed(e)
                    }
                    wait = withTimeoutOrNull(wait) { changes.receive() } ?: wait
                }
            } finally {
                watcher.cancel()
            }
        }
    }
}

internal fun questionInterval(active: Boolean, reading: Boolean): Long = when {
    !active -> 15_000L
    reading -> 2_000L
    else -> 5_000L
}
