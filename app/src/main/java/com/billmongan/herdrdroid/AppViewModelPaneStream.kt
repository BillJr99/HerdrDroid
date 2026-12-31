package com.billmongan.herdrdroid

import android.app.Application
import android.net.ConnectivityManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.NO_CHANNEL
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneNews
import com.billmongan.herdrdroid.herdr.PaneScreen
import com.billmongan.herdrdroid.herdr.PaneScreens
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** How long one stream runs; the next one starts with what the phone holds, so nothing is sent twice. Behind, longer. */
private const val STREAM_SECONDS = 240
private const val STREAM_SECONDS_BEHIND = 1_800
/**
 * 2.2.33: how much less often the stream looks at the panes on a kept link, with the app behind: every 30 s at one that
 * waits, every minute at one that works, every two and a half at the rest. herdr's own word that a status turned still comes at once.
 */
internal const val PACE_BEHIND = 30
/** A stream that says nothing for this long no longer vouches for the rows it sent. */
private const val STREAM_SILENT_MS = 35_000L
private const val SLOW_LINK_MS = 4_000L
private const val RETRY_MS = 10_000L
/** The longest an unwatched change can go unseen on the computer: its slowest look (IDLE_GAP in `pane_stream.py`). */
private const val LOOK_MS = 5_000L
/** A stream started again for a pane the phone had to drop runs at least this long. */
private const val RESEND_MS = 30_000L

/**
 * 2.2.20, so that switching panes and views waits for no network call: one
 * command for the whole server (`pane_stream.py`) that keeps [screens] current while the app is in front. What it
 * brings is for showing only: cards, questions and answers still come from a read of the live pane. Main thread.
 */
internal class PaneReader {
    val screens = PaneScreens()
    var job: Job? = null
    /** The connection a running stream reads over, when it was started, and when it last said anything (0: not yet). */
    var connection: Any? = null
    var startedAt = 0L
    var heardAt = 0L
    /** Up to when, on this phone's clock, the stream has looked at every pane. */
    private var lookedAt = 0L
    private var slow = 1
    /** Names this run of the app to the computer, where a new stream ends one a dropped link left behind. */
    val phone = java.util.UUID.randomUUID().toString()
    private var failures = 0
    /** Keys pressed on kept rows go in the order they were pressed ([sendKeyOnceLive]). */
    val keys = kotlinx.coroutines.sync.Mutex()
    /** A connection whose computer can't run the stream: the one-pane prefetch does what it can there. */
    var refused: Any? = null
    var retryAt = 0L
    var slowLink = false

    /** Started, and not silent for too long. It may have said nothing yet. */
    fun running(now: Long) = job?.isActive == true && connection != null && now - maxOf(heardAt, startedAt) < maxOf(STREAM_SILENT_MS, slow * 12_000L)

    /** Running, and it has said something. */
    fun live(now: Long) = heardAt > 0 && running(now)

    fun started(now: Long, over: Any, pace: Int) {
        connection = over; startedAt = now; heardAt = 0; lookedAt = 0; slow = pace; screens.lost = false
    }

    /**
     * The phone's time for [ms] on the computer's. The program starts after the phone asked for it, so this is never
     * later than the real time, only earlier by the moment that took.
     */
    fun heard(now: Long, ms: Long): Long {
        heardAt = now
        return (startedAt + ms).coerceAtMost(now).also { lookedAt = maxOf(lookedAt, it) }
    }

    /** When [s] was last known to be what the pane shows: its own read, or the running stream's word that nothing changed. */
    fun readAt(s: PaneScreen, now: Long): Long =
        if (live(now) && s.at >= startedAt) maxOf(s.at, lookedAt - LOOK_MS * slow) else s.at

    /** It never got going. Twice in a row means the computer can't run it. */
    fun failed(now: Long, over: Any) {
        if (++failures >= 2) refused = over else retryAt = now + RETRY_MS
    }
    fun worked(readyAfterMs: Long) {
        failures = 0
        slowLink = readyAfterMs > SLOW_LINK_MS
    }

    /**
     * Where each pane's live screen goes for its question card, kept ready before the pane is opened: (server, the pane
     * as listed, its occupant, the visible rows, when their read began). Memory only, and never a read that confirms.
     */
    var onScreen: ((String, Pane, Occupant, String, Long) -> Unit)? = null
    /** When the last applied read of each pane, while it was the open one, began: by "server|pane". */
    val openRead = HashMap<String, Long>()
    /** The running stream was started with the app behind, on a kept link (2.2.33). */
    var behind = false
    var behindJob: Job? = null
    /** What the phone kept, shown while a server is being opened (AppViewModelKeptScreens.kt). */
    val kept = KeptScreens()
    private val offered = HashMap<String, Pair<Long, Status>>()

    /** The statuses the stream saw turn, by "server|pane": (when that read began, the terminal, the status). */
    private val turned = HashMap<String, Triple<Long, String, Status>>()

    /** When the stream last saw output from each pane, by "server|pane", on this phone's clock. */
    private val outputs = HashMap<String, Long>()
    /** The last quiet scan and the one running now, so the heartbeat cannot pile scans up. */
    val streamWatches = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, QuietTurn>()
    val streamLocks = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, kotlinx.coroutines.sync.Mutex>()
    var quietScanAt = 0L
    var quietJob: Job? = null

    fun noteTurn(server: String, s: PaneScreen) { turned["$server|${s.pane}"] = Triple(s.at, s.terminal, s.listedStatus) }

    /** The stream saw [pane] on [server] print something at [now]; a quiet turn is measured from this. */
    fun noteOutput(server: String, pane: String, now: Long) {
        streamWatches.remove(server to pane)
        outputs["$server|$pane"] = now
    }

    /** When the stream last saw output from [pane] on [server]; null when it never did. */
    fun outputAt(server: String, pane: String): Long? = outputs["$server|$pane"]

    /** The pane is gone: its output time goes with it, so a reopened pane is measured anew. */
    fun dropOutput(server: String, pane: String) {
        streamWatches.remove(server to pane)
        streamLocks.remove(server to pane)
        outputs.remove("$server|$pane")
    }

    /** [panes] from a list read that began at [begun], with the statuses the stream saw turn after that. */
    fun newest(server: String?, panes: List<Pane>, begun: Long): List<Pane> = panes.map { p ->
        val t = turned["$server|${p.id}"]?.takeIf { it.first > begun && it.second == p.terminalId.orEmpty() }
        if (t == null || t.third == p.sendStatus) p else p.copy(status = t.third, screenNeedsYouFrom = null, telegramHeading = null)
    }

    /** The app locked: nothing read stays in memory. */
    fun forget() {
        screens.clear()
        kept.clear()
        outputs.clear()
        streamWatches.clear()
        streamLocks.clear()
        quietScanAt = 0L
        quietJob?.cancel()
        quietJob = null
        com.billmongan.herdrdroid.herdr.PromptMemo.clear()
    }

    /** Hands on the screens of [panes] that are new since the last call, or whose pane has another status now. */
    fun offer(server: String, panes: List<Pane>, now: Long) {
        val to = onScreen ?: return
        if (!live(now)) return
        for (p in panes) {
            val s = screens.get(server, p)?.takeIf { it.at >= startedAt && !it.kept } ?: continue
            val rows = s.viewport?.takeIf { it.isNotEmpty() } ?: continue
            if (offered.put("$server|${p.id}", s.at to p.status) == s.at to p.status) continue
            to(server, p, Occupant.of(p), rows.joinToString("\n"), s.at)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        connection = null
        // The old connection's output times must not vouch for the next stream's panes.
        quietJob?.cancel()
        quietJob = null
        outputs.clear()
        streamWatches.clear()
        streamLocks.clear()
        quietScanAt = 0L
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
    val behind = !foreground
    if (locked || !(if (behind) warmsBehind else canPoll) || h == null || sid == null || pollConnection == null ||
        h.backend != Backend.TUI || h.connectionIdentity !== pollConnection) return false
    if (r.refused === pollConnection) return false
    val start = SystemClock.elapsedRealtime()
    // One that has gone silent (it says something at least every 12 s) is dropped and started again, and so is one that
    // believes the phone holds a pane it dropped.
    if (r.connection === pollConnection && r.behind == behind && r.running(start) && !(r.screens.lost && start - r.startedAt > RESEND_MS)) {
        r.offer(sid, rawWorkPanes, start)
        keepScreens()
        return true
    }
    if (start < r.retryAt) return false
    if (r.onScreen == null) r.onScreen = { server, p, who, rows, at -> onStreamedScreen(server, p, who, rows, at) }
    r.stop()
    r.behind = behind
    // An agent that waits, and waited when its kept screen was read: that question shows, as one being checked, until the stream brings it anew.
    for (p in rawWorkPanes) if (p.status == Status.NEEDS_YOU && cardCache.get(sid, p.id, p) == null)
        r.screens.get(sid, p)?.takeIf { it.listedStatus == Status.NEEDS_YOU }?.viewport?.let { rows ->
            onStreamedScreen(sid, p, Occupant.of(p), rows.joinToString("\n"), r.screens.get(sid, p)!!.at)
        }
    val slow = (if (savingPower(getApplication()) || r.slowLink) 3 else 1) * (if (behind) PACE_BEHIND else 1)
    r.started(start, pollConnection, slow)
    val named = HashSet<String>()
    fun mine() = r.connection === pollConnection && herdr === h && current?.id == sid && foreground != behind && !locked
    r.job = viewModelScope.launch {
        var ready = false
        val exit = try {
            h.streamPanes(if (behind) STREAM_SECONDS_BEHIND else STREAM_SECONDS, slow, r.screens.known(sid), r.phone, paneStreamScript, pollConnection) { line ->
                val news = PaneNews.parse(line) ?: return@streamPanes
                withContext(Dispatchers.Main.immediate) {
                    if (!mine()) throw CancellationException("the pane stream is no longer wanted")
                    val now = SystemClock.elapsedRealtime()
                    when (news) {
                        is PaneNews.Screen -> {
                            // A "same" line is the stream's word that nothing changed, so it is not output.
                            if (!news.same) r.noteOutput(sid, news.pane, now)
                            r.screens.take(sid, news, r.heard(now, news.ms))?.let { statusTurned(sid, h, it) }
                            named += news.pane
                            rawWorkPanes.firstOrNull { it.id == news.pane }?.let { r.offer(sid, listOf(it), now) }
                        }
                        is PaneNews.Gone -> news.panes.forEach {
                            r.screens.drop(sid, it)
                            r.dropOutput(sid, it)
                        }
                        is PaneNews.Ready -> {
                            ready = true
                            r.worked(now - start)
                            r.screens.keepOnly(sid, named)
                        }
                        is PaneNews.Alive -> r.heard(now, news.ms)
                    }
                    // The stream's own line is the heartbeat: no second poller, and the scan is throttled.
                    watchQuietTurns(sid)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (_: com.billmongan.herdrdroid.ssh.ConnectionChanged) {
            // The link ended first. The app's own reconnect replaces it; this says nothing about the computer.
            NO_CHANNEL
        } catch (_: Exception) {
            -1
        }
        if (r.connection !== pollConnection || !currentCoroutineContext().isActive) return@launch
        r.connection = null
        // Never got going: no python or no herdr socket there, or herdr just starting. One that stopped later is started again.
        // No free channel says nothing about the computer: it is asked again later, and panes are read one by one meanwhile.
        if (exit == NO_CHANNEL) r.retryAt = SystemClock.elapsedRealtime() + RETRY_MS
        else if (!ready) r.failed(SystemClock.elapsedRealtime(), pollConnection)
        else if (exit != 0) r.retryAt = SystemClock.elapsedRealtime() + RETRY_MS
    }
    return r.connection === pollConnection
}

/**
 * 2.2.33: the stream read [s] in another status than the list has, so the list takes it now, not at its next read. It is
 * herdr's own status from the same list call; a status that only the app reads off a screen (OpenCode) is left to the list.
 */
private fun AppViewModel.statusTurned(server: String, h: com.billmongan.herdrdroid.herdr.Herdr, s: PaneScreen) {
    val p = rawWorkPanes.firstOrNull { it.id == s.pane } ?: return
    val now = s.listedStatus
    if (!s.fits(p) || now == Status.UNKNOWN || now == (h.herdrStates[p.id] ?: p.sendStatus) || com.billmongan.herdrdroid.herdr.isOpenCode(p.agent)) return
    paneReader.noteTurn(server, s)
    h.turned(p.id, now)
    val before = rawWorkPanes
    val after = before.map { if (it.id == p.id) it.copy(status = now, screenNeedsYouFrom = null, telegramHeading = null) else it }
    paneDrafts = com.billmongan.herdrdroid.herdr.draftsAfterPaneUpdate(paneDrafts, before.associate { it.id to it.status }, after.associate { it.id to it.status })
    serverPaneDrafts = serverPaneDrafts + (server to paneDrafts)
    publishForegroundInventory(server, after, panesComplete)
    cardCache.listed(server, after, false)
}

/** The stream's screen of a pane goes to the card cache, parsed off the main thread first ([com.billmongan.herdrdroid.herdr.PromptMemo]). */
private fun AppViewModel.onStreamedScreen(server: String, p: Pane, who: Occupant, rows: String, at: Long) {
    viewModelScope.launch {
        val card = withContext(Dispatchers.Default) {
            runCatching {
                com.billmongan.herdrdroid.herdr.detectPrompt(com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(rows),
                    p.status == Status.NEEDS_YOU, p.agent, versionFor(server, p.agent))
            }.getOrNull()
        }
        // A screen from before this stream can show a card to look at, but never that a question is over.
        if (card == null && at < paneReader.startedAt) return@launch
        if (!locked && paneReader.screens.get(server, p)?.at == at) {
            onPaneText(server, p, who, rows, at)
            // The open chat says it itself, from its log ([com.billmongan.herdrdroid.ui.PaneTextQuestion]).
            if (!paneOnScreen(server, p.id)) prose.read(server, p.copy(status = shownStatus(p, server)), rows)
        }
    }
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

/** Names the rows [cachedPaneRows] gives, so a view joins them only when they changed (2.2.20). */
internal fun AppViewModel.heldRowsMark(paneId: String): Any? {
    if (locked) return null
    val s = paneReader.screens.get(current?.id ?: return null, pane(paneId) ?: return null) ?: return null
    return s.digest to s.at
}

/** Whether the rows kept for the pane were last known to be on its screen too long ago to pass for what it shows now. */
internal fun AppViewModel.heldRowsAreOld(paneId: String): Boolean {
    val s = paneReader.screens.get(current?.id ?: return true, pane(paneId) ?: return true) ?: return true
    if (s.kept) return true
    val now = SystemClock.elapsedRealtime()
    return now - paneReader.readAt(s, now) > OLD_ROWS_MS
}
private const val OLD_ROWS_MS = 20_000L

/** For a key pressed on kept rows when the pane shows something else now, or gave no read. Not worded as a refusal, which offers the raw keys ([com.billmongan.herdrdroid.ui.ChatFallback.isRefusal]). */
internal const val HELD_KEY_REFUSAL = "The key was held back until the live screen showed. Look at it and press the key again."
private const val HELD_KEY_WAIT_MS = 8_000L

/**
 * Whether a key pressed on the kept rows may go to [live]: neither screen shows a question, menu or approval, or both
 * show the same one. The dialog's own rows decide it, so output the agent printed above it, or a clock or spinner that
 * moved, does not hold the key; a different dialog, or one that was not there before, does.
 */
internal fun heldKeyMatches(shown: String, live: String, agent: String?, version: String? = null): Boolean {
    // 2.2.34: a screen the app cannot read (a NUL) never counts as "no dialog" or as the same one; fail closed.
    if ('\u0000' in shown || '\u0000' in live) return false
    val a = com.billmongan.herdrdroid.herdr.detectPrompt(shown, blocked = false, agent = agent, version = version)
    val b = com.billmongan.herdrdroid.herdr.detectPrompt(live, blocked = false, agent = agent, version = version)
    return when {
        a == null && b == null -> true
        // A screen the app cannot read digests to the no-match sentinel, so two different unreadable screens
        // would compare equal. [cardGuardScreenMatches] fails closed, as card-check.sh does.
        a != null && b != null -> com.billmongan.herdrdroid.herdr.cardGuardScreenMatches(live,
            com.billmongan.herdrdroid.herdr.cardGuardScreen(shown, a, agent), agent)
        else -> false
    }
}

/** A key held back because the live screen changed under it: the line names it and offers it to the frame on screen now. */
data class HeldKey(val serverId: String, val paneId: String, val key: String, val live: String)
var heldKeys by mutableStateOf<List<HeldKey>>(emptyList())
    internal set

internal fun AppViewModel.heldKeyFor(paneId: String): HeldKey? =
    current?.id?.let { sid -> heldKeys.firstOrNull { it.serverId == sid && it.paneId == paneId } }

internal fun AppViewModel.dismissHeldKey(paneId: String) {
    val sid = current?.id ?: return
    heldKeys = heldKeys.filterNot { it.serverId == sid && it.paneId == paneId }
}

/** Sends the held key once, to the frame the banner was drawn for. With no live frame, or one that changed again, the line stays. */
internal fun AppViewModel.sendHeldKeyOnce(paneId: String) {
    val sid = current?.id ?: return
    val held = heldKeys.firstOrNull { it.serverId == sid && it.paneId == paneId } ?: return
    val frame = terminalFrame(paneId) ?: return
    // The frame is re-checked here against the one the banner was drawn for: a dialog that appears after it asks again.
    if (!heldKeyMatches(held.live, frame.text, frame.live.agent, versionFor(sid, frame.live.agent))) return
    heldKeys = heldKeys.filterNot { it === held }
    sendTerminalKeys(paneId, frame, held.key)
}

/** Text held back because the live screen changed under it: the line offers it to the frame on screen now. */
data class HeldText(val serverId: String, val paneId: String, val text: String, val live: String)
var heldTexts by mutableStateOf<List<HeldText>>(emptyList())
    internal set

internal fun AppViewModel.heldTextFor(paneId: String): HeldText? =
    current?.id?.let { sid -> heldTexts.firstOrNull { it.serverId == sid && it.paneId == paneId } }

internal fun AppViewModel.dismissHeldText(paneId: String) {
    val sid = current?.id ?: return
    heldTexts = heldTexts.filterNot { it.serverId == sid && it.paneId == paneId }
}

/** Pastes the held text once, to the frame the banner was drawn for. With no live frame, or one that changed again, the line stays. */
internal fun AppViewModel.sendHeldTextOnce(paneId: String) {
    val sid = current?.id ?: return
    val held = heldTexts.firstOrNull { it.serverId == sid && it.paneId == paneId } ?: return
    val frame = terminalFrame(paneId) ?: return
    // The frame is re-checked here against the one the banner was drawn for: a dialog that appears after it asks again.
    if (!heldKeyMatches(held.live, frame.text, frame.live.agent, versionFor(sid, frame.live.agent))) return
    heldTexts = heldTexts.filterNot { it === held }
    pasteTerminalText(paneId, frame, held.text)
}

/**
 * Text pasted while the Terminal view still draws kept rows ([shown]). It waits for the first live frame like a key and
 * goes when that frame has no dialog or the same one; otherwise the text is held ([HeldText]) and the draft stays.
 */
internal fun AppViewModel.pasteTextOnceLive(paneId: String, shown: String, text: String, direct: Boolean,
    started: () -> Unit = {}, finished: () -> Unit = {}, delivered: () -> Unit = {}) {
    val sid = current?.id ?: return
    viewModelScope.launch {
        paneReader.keys.withLock {
            val until = SystemClock.elapsedRealtime() + HELD_KEY_WAIT_MS
            fun here() = current?.id == sid && (screen as? Screen.Agent)?.paneId == paneId && !locked
            while (here() && terminalFrame(paneId) == null && SystemClock.elapsedRealtime() < until) {
                readTerminalPane(paneId)
                if (terminalFrame(paneId) == null) delay(250)
            }
            val frame = terminalFrame(paneId)?.takeIf { here() }
            if (frame != null && heldKeyMatches(shown, frame.text, frame.live.agent, versionFor(sid, frame.live.agent))) {
                clearInputRefusal(paneId)
                started()
                pasteTerminalText(paneId, frame, text, direct = direct, finished = finished, delivered = delivered)
            } else {
                heldTexts = heldTexts.filterNot { it.serverId == sid && it.paneId == paneId } +
                    HeldText(sid, paneId, text, frame?.text.orEmpty())
            }
        }
    }
}

/**
 * A key pressed while the Terminal view still draws kept rows ([shown]). It waits for the first live frame, which the view
 * then shows, and goes when that frame has no dialog or the same one; otherwise the key is held and the pane offers it to
 * the frame now ([HeldKey]).
 */
internal fun AppViewModel.sendKeyOnceLive(paneId: String, shown: String, key: String) {
    val sid = current?.id ?: return
    viewModelScope.launch {
        paneReader.keys.withLock {
            val until = SystemClock.elapsedRealtime() + HELD_KEY_WAIT_MS
            fun here() = current?.id == sid && (screen as? Screen.Agent)?.paneId == paneId && !locked
            while (here() && terminalFrame(paneId) == null && SystemClock.elapsedRealtime() < until) {
                readTerminalPane(paneId)
                if (terminalFrame(paneId) == null) delay(250)
            }
            val frame = terminalFrame(paneId)?.takeIf { here() }
            if (frame != null && heldKeyMatches(shown, frame.text, frame.live.agent, versionFor(sid, frame.live.agent))) {
                clearInputRefusal(paneId)
                sendTerminalKeys(paneId, frame, key)
            } else {
                heldKeys = heldKeys.filterNot { it.serverId == sid && it.paneId == paneId } +
                    HeldKey(sid, paneId, key, frame?.text.orEmpty())
            }
        }
    }
}

/** How many rows the pane's screen had when the stream last read it, down to its last written one. */
internal fun AppViewModel.screenHeight(server: String, paneId: String): Int? =
    pane(paneId)?.let { paneReader.screens.get(server, it) }?.viewport?.dropLastWhile { it.isBlank() }?.size

/** The pane's screen as the stream vouches for it now, without the rows kept above it; null when they are too old for that. */
internal fun AppViewModel.heldScreen(paneId: String): String? {
    if (locked || heldRowsAreOld(paneId)) return null
    return paneReader.screens.get(current?.id ?: return null, pane(paneId) ?: return null)?.viewport?.joinToString("\n")
}

/** Rows the app saw scroll off above the screen [shown], for a program whose terminal keeps none (2.2.20). 2.3.2: secrets masked. */
internal fun AppViewModel.rowsSeenAbove(paneId: String, shown: String): List<String> {
    if (locked || shown.isBlank()) return emptyList()
    val sid = current?.id ?: return emptyList()
    val rows = paneReader.screens.get(sid, pane(paneId) ?: return emptyList())?.rows ?: return emptyList()
    val above = com.billmongan.herdrdroid.herdr.rowsAbove(rows, shown).ifEmpty { return emptyList() }
    return com.billmongan.herdrdroid.herdr.redactSecrets(above.joinToString("\n")).lines()
}
