package com.billmongan.herdrdroid.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.TARGET_LIFE_MS
import kotlinx.coroutines.delay

/** Load earlier is asked at most this often for one search result. */
private const val EARLIER_READS = 8
private const val TICK_MS = 250L

internal const val FOUND_FURTHER_UP = "That message is further up than what is loaded. Find is on: load earlier messages to reach it."
internal const val FOUND_NOT_HERE = "That message is not in this chat now."

/**
 * 2.3.1: the chat a search result opened. It turns Find in chat on with the result's words, waits for the message,
 * loads earlier messages when it is above them, and hands its key to [found].
 */
@Composable
internal fun GoToFound(vm: AppViewModel, paneId: String, matches: List<Pair<Int, String>>, structured: Boolean, find: (String) -> Unit, found: (String) -> Unit) {
    val target = vm.chatSearch.target?.takeIf { it.session == null && it.paneId == paneId && it.serverId == vm.current?.id } ?: return
    // Leaving the chat before the message is found gives it up.
    DisposableEffect(target) { onDispose { if (vm.chatSearch.target === target) vm.chatSearch.target = null } }
    if (SystemClock.elapsedRealtime() - target.madeAt > TARGET_LIFE_MS) {
        SideEffect { vm.chatSearch.target = null }
        return
    }
    val now by rememberUpdatedState(matches)
    val ready by rememberUpdatedState(structured)
    // The chat's own state is made again when the words change, so the newest of these is the one to call.
    val say by rememberUpdatedState(find)
    val show by rememberUpdatedState(found)
    LaunchedEffect(target) {
        say(target.query)
        var waited = 0L
        var reads = 0
        // The kept copy of the chat shows first: the live read gets a few seconds before anything older is asked for.
        var still = 0L
        while (now.none { it.second == target.key }) {
            delay(TICK_MS)
            waited += TICK_MS
            still = if (ready && !vm.loadingEarlier) still + TICK_MS else 0L
            if (still >= 4_000L) {
                if (!vm.canLoadEarlier || reads >= EARLIER_READS) break
                reads++
                still = 3_000L
                vm.loadEarlier(paneId)
            }
            if (waited >= 60_000L) break
        }
        if (now.any { it.second == target.key }) show(target.key)
        else vm.flashNote(if (vm.canLoadEarlier) FOUND_FURTHER_UP else FOUND_NOT_HERE)
        vm.chatSearch.target = null
    }
}
