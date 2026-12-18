package com.billmongan.herdrdroid

import android.app.Application
import android.net.ConnectivityManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.PaneNews
import com.billmongan.herdrdroid.herdr.PaneScreens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How long one stream runs; the next one starts with what the phone holds, so nothing is sent twice. */
private const val STREAM_SECONDS = 240
/** A stream that says nothing for this long no longer vouches for the rows it sent. */
private const val STREAM_SILENT_MS = 35_000L
private const val SLOW_LINK_MS = 4_000L
private const val RETRY_MS = 10_000L

/**
 * 2.2.20, so that switching panes and views waits for no network call: one
 * command for the whole server (`pane_stream.py`) that keeps [screens] current while the app is in front. What it
 * brings is for showing only: cards, questions and answers still come from a read of the live pane. Main thread.
 */
internal class PaneReader {
    val screens = PaneScreens()
    var job: Job? = null
    /** The connection a running stream reads over, and when it last said anything. */
    var connection: Any? = null
    var heardAt = 0L
    /** A connection whose computer can't run the stream: the one-pane prefetch does what it can there. */
    var refused: Any? = null
    var retryAt = 0L
    var slowLink = false

    fun live(now: Long) = job?.isActive == true && connection != null && now - heardAt < STREAM_SILENT_MS

    fun stop() {
        job?.cancel()
        job = null
        connection = null
    }
}

/** Battery saver or data saver is on: look less often. */
private fun savingPower(app: Application): Boolean =
    app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true ||
        app.getSystemService(ConnectivityManager::class.java)?.let {
            it.isActiveNetworkMetered && it.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        } == true

/** Keeps the stream running over [pollConnection]. True when it serves this connection, so nothing else needs to read ahead. */
internal fun AppViewModel.ensurePaneReader(pollConnection: Any?): Boolean {
    val r = paneReader
    val h = herdr
    val sid = current?.id
    if (!foreground || locked || !canPoll || h == null || sid == null || pollConnection == null ||
        h.backend != Backend.TUI || h.connectionIdentity !== pollConnection) return false
    if (r.refused === pollConnection) return false
    val start = SystemClock.elapsedRealtime()
    // One that has gone silent (it says something at least every 12 s) is dropped and started again.
    if (r.connection === pollConnection && r.live(start)) return true
    if (start < r.retryAt) return false
    r.stop()
    r.connection = pollConnection
    r.heardAt = start
    fun mine() = r.connection === pollConnection && herdr === h && current?.id == sid && foreground && !locked
    r.job = viewModelScope.launch {
        var ready = false
        val exit = try {
            h.streamPanes(STREAM_SECONDS, if (savingPower(getApplication()) || r.slowLink) 3 else 1, r.screens.known(sid), paneStreamScript) { line ->
                val news = PaneNews.parse(line) ?: return@streamPanes
                withContext(Dispatchers.Main.immediate) {
                    if (!mine()) throw CancellationException("the pane stream is no longer wanted")
                    val now = SystemClock.elapsedRealtime()
                    r.heardAt = now
                    when (news) {
                        is PaneNews.Screen -> r.screens.take(sid, news, now)
                        is PaneNews.Gone -> news.panes.forEach { r.screens.drop(sid, it) }
                        is PaneNews.Ready -> { ready = true; r.slowLink = now - start > SLOW_LINK_MS }
                        PaneNews.Alive -> Unit
                    }
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            -1
        }
        if (r.connection !== pollConnection || !currentCoroutineContext().isActive) return@launch
        r.connection = null
        // Never got going: no python or no herdr socket there. One that stopped later is started again.
        if (!ready) r.refused = pollConnection
        else if (exit != 0) r.retryAt = SystemClock.elapsedRealtime() + RETRY_MS
    }
    return r.refused !== pollConnection
}

/**
 * The pane's last rows, to draw at once while the first read of the live pane is on its way. Never a source of a card,
 * a key target or question history. Null when they came from another program than the pane now lists.
 */
internal fun AppViewModel.cachedPaneRows(paneId: String, max: Int = 200): String? {
    if (locked) return null
    val sid = current?.id ?: return null
    val p = pane(paneId) ?: return null
    return paneReader.screens.get(sid, p)?.rows?.takeLast(max)?.joinToString("\n")?.takeIf { it.isNotBlank() }
}

/** Rows the app saw scroll off above the screen [shown], for a program whose terminal keeps none (2.2.20). */
internal fun AppViewModel.rowsSeenAbove(paneId: String, shown: String): List<String> {
    if (locked || shown.isBlank()) return emptyList()
    val sid = current?.id ?: return emptyList()
    val rows = paneReader.screens.get(sid, pane(paneId) ?: return emptyList())?.rows ?: return emptyList()
    return com.billmongan.herdrdroid.herdr.rowsAbove(rows, shown)
}
