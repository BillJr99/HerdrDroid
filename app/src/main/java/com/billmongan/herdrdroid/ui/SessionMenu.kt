package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.HermesSessionGone
import com.billmongan.herdrdroid.herdr.PastSession
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Who the Sessions dialog was opened for. The whole value is the dialog's remember key and its
 * poll key, so a different agent, folder, terminal or server drops the rows on screen.
 */
internal data class SessionMenuIdentity(
    val serverId: String?,
    val paneId: String,
    val terminalId: String?,
    val cwd: String?,
    val agent: String?,
)

@Composable
internal fun rememberSessionMenu(identity: SessionMenuIdentity): SessionMenuModel =
    remember(identity) { SessionMenuModel() }

/** How long an open Hermes Sessions dialog waits between list reads. Tests shorten it. */
internal var hermesSessionPollMs = 5_000L

/**
 * Reads the session list once. When [keepPolling] is set, reads it again after each [pollMs]
 * until the caller is cancelled. Cancellation ends the wait; the loop does not sleep on its own clock.
 */
internal suspend fun pollSessionList(
    keepPolling: Boolean,
    picking: () -> Boolean,
    pollMs: Long = hermesSessionPollMs,
    refresh: suspend () -> Unit,
) {
    while (true) {
        currentCoroutineContext().ensureActive()
        if (!picking()) refresh()
        if (!keepPolling) return
        delay(pollMs)
    }
}

/** The Sessions dialog's list, and the error from the last tap, for one [SessionMenuIdentity]. */
internal class SessionMenuModel {
    var sessions by mutableStateOf<List<PastSession>?>(null)
    var problem by mutableStateOf<String?>(null)
    var pickProblem by mutableStateOf<String?>(null)
    var picking by mutableStateOf(false)
    private var listSequence = 0L

    /** A later poll. [clearPick] is false for the read that follows a failed tap, so that tap's message stays. */
    suspend fun refresh(clearPick: Boolean = true, load: suspend () -> Result<List<PastSession>>) {
        val attempt = ++listSequence
        val result = load()
        currentCoroutineContext().ensureActive()
        if (attempt != listSequence) return
        result.onSuccess {
            sessions = it
            problem = null
            if (clearPick) pickProblem = null
        }.onFailure {
            sessions = null
            problem = it.message ?: "The sessions couldn't be read."
        }
    }

    fun beginPick() {
        picking = true
        listSequence++
        pickProblem = null
    }

    fun endPick() {
        picking = false
    }

    /**
     * Shows [error] on the dialog. True when [error] already carried the list just read, so the
     * dialog does not ask for it again.
     */
    fun takeFailure(error: Throwable): Boolean {
        pickProblem = error.message ?: "That session couldn't be opened."
        val rows = (error as? HermesSessionGone)?.rows ?: return false
        sessions = rows
        problem = null
        return true
    }
}
