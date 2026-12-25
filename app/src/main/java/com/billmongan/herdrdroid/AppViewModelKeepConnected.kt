package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.notify.WatchService
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 2.2.32, "Keep connected in the background": the open server's SSH link stays up while the app is
 * behind, on the service Watching already uses, and is used again on return. Behind, a kept link
 * carries SSH's own keepalive and, since 2.2.33, a slow stream of the panes' screens ([warmBehind]): nothing is sent to an
 * agent or answered, and once the app's own lock engages nothing is read either.
 */
internal object KeepConnected {
    /** How long a kept link gets to answer on return before it is replaced. */
    const val CHECK_MS = 3_000L
    /** How often, behind, the app looks at its own end of the link (nothing is sent). */
    const val LOOK_MS = 60_000L
    private const val MAX_WAIT_MS = 5 * 60_000L

    const val NOTICE_TITLE = "Keeping your connection"
    fun noticeText(server: String?) = "${server ?: "Your server"} opens faster when you come back. Turn this off under Servers, Connection."

    /** The wait after a failed reconnect behind: Watching's own even gap, or, for a kept link alone, twice as long each time up to 5 minutes. */
    fun waitMs(failed: Int, screenOn: Boolean, watching: Boolean): Long {
        val base = if (screenOn) 15_000L else 60_000L
        return if (watching) base else (base shl failed.coerceIn(0, 5)).coerceAtMost(MAX_WAIT_MS)
    }

    /** What is true now, in one line, for Settings. */
    fun line(on: Boolean, server: String?, webSocket: Boolean, link: Link, running: Boolean, timedOut: Boolean): String = when {
        !on -> "Off. The app reconnects when you come back."
        server == null -> "On. No server is open."
        webSocket -> "Not kept for $server: a WebSocket server is let go when you leave the app, so it can sleep."
        link != Link.CONNECTED -> "Not connected to $server right now."
        !running -> "Connected to $server, but Android is not letting the app stay connected in the background."
        timedOut -> "Connected to $server. Android's time limit ended the background connection while you were away."
        else -> "Connected to $server, and kept when you leave the app."
    }
}

/** The switch is on and the open server is one whose link can be kept. */
internal val AppViewModel.keepsCurrent: Boolean
    get() = keepConnected && herdr != null && current?.overWebSocket == false

/** Only the kept link is why the app runs behind now: nothing is sent, and only the pane stream reads. */
internal val AppViewModel.keptQuiet: Boolean get() = !foreground && !watching && keepsCurrent

/** The app went behind: without Watching, only the open server's connection stays. */
internal fun AppViewModel.keptAway() {
    WatchService.timedOut = false
    if (keptQuiet) fleet?.pause()
    warmBehind()
}

/** Behind, a dead link is replaced only while the service runs and the saved sign-in can be read. */
internal fun AppViewModel.keptMayReconnect(): Boolean {
    if (!keepsCurrent || !WatchService.running) return false
    refreshAppLock()
    return !locked
}

/** Back in front. True when the kept link is used, so the usual reset and reconnect must not run. */
internal fun AppViewModel.resumeKeptLink(awayMs: Long): Boolean {
    if (!keepsCurrent || !WatchService.running || link != Link.CONNECTED && !keptCheckDue) return false
    if (awayMs <= 0 && queuedCount == 0 && !keptCheckDue && herdr?.transport?.looksUp == true) return true
    if (locked) {
        // Nothing is read or sent until the unlock checks the link; a message waits in the queue.
        keptCheckDue = true
        linkTo(Link.RECONNECTING, "kept-link-locked")
    } else checkKeptLink()
    return true
}

/** The service starts again once the app is in front, which also gives it its full time again. */
internal fun AppViewModel.restartKeptService() {
    if ((keepsCurrent || WatchService.timedOut) && !WatchService.running) startWatching()
}

/** The old socket belongs to the previous network. Keep the screen while the new one signs in. */
internal fun AppViewModel.keptNetworkChanged() {
    if (locked || link == Link.OFFLINE || !foreground && !keptMayReconnect()) return
    val ssh = herdr?.transport ?: return
    ssh.resetNetwork()
    if (link == Link.RECONNECTING) retryNow() else linkLostForPaneRead(null, "network-change")
}

/** Behind, about once a minute: a link that has ended is replaced. */
internal fun AppViewModel.lookAtKeptLink(h: Herdr) {
    if (keptQuiet && herdr === h && link == Link.CONNECTED && !h.transport.looksUp) linkLostForPaneRead(null, "kept-link-ended")
}

/**
 * Asks the kept link for one answer. Until it comes the link counts as reconnecting, so a message
 * waits in the queue instead of going into a dead socket. No answer: a normal reconnect at once.
 */
internal fun AppViewModel.checkKeptLink() {
    keptCheckDue = false
    if (reconnectJob?.isActive == true) return
    val h = herdr ?: return
    linkTo(Link.RECONNECTING, "kept-link-check")
    reconnectJob = viewModelScope.launch {
        val answers = keptLinkAnswers(h.transport)
        if (!isActive || herdr !== h) return@launch
        linkTo(Link.CONNECTED, if (answers) "kept-link" else "kept-link-silent")
        if (answers) {
            DiagLog.log("link", "kept link answered, no reconnect")
            questionsFeed.poke()
            if (!keptQuiet) flushQueue()
            refreshPanes()
            // 2.3.5: broken by now, and [AppViewModel.linkLost] left that to this job.
            if (isActive && herdr === h && link == Link.RECONNECTING) { reconnectJob = null; linkLostForPaneRead(null, "kept-link") }
        } else {
            reconnectJob = null
            h.transport.resetNetwork()
            linkLostForPaneRead(null, "kept-link-silent")
        }
    }
}

private suspend fun AppViewModel.keptLinkAnswers(ssh: HerdrSsh): Boolean {
    val connection = ssh.connectionIdentity ?: return false
    if (!ssh.looksUp) return false
    // On its own job: a dead socket can hold the call long past the limit, until the reset ends it.
    // A saturated channel budget proves nothing about the health of the socket.
    val answer = viewModelScope.async(com.billmongan.herdrdroid.ssh.ChannelNow.MARK) {
        runCatching { ssh.execNow("true", 3, connection).exit }.getOrNull()
    }
    val exit = withTimeoutOrNull(KeepConnected.CHECK_MS) { answer.await() } ?: return false
    return exit >= -1 || exit == NO_CHANNEL
}
