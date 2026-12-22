package com.billmongan.herdrdroid

import androidx.compose.runtime.snapshotFlow
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.Failure
import com.billmongan.herdrdroid.diag.FailureReport
import com.billmongan.herdrdroid.diag.FailureReports
import com.billmongan.herdrdroid.diag.maskScreen
import com.billmongan.herdrdroid.herdr.INSTALLED_AGENT_NAMES
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.stripAnsi

/** The reasons of reports that no note names. */
internal const val NO_CARD = "The app could not make a card from this question."
internal const val WRONG_CARD = "A question card looks wrong."

internal const val PRIVATE_SCREEN = "This pane is private, so its screen is left out."
internal const val UNKNOWN_SCREEN = "The app has not checked yet whether this pane is private, so its screen is left out."

/** A watched screen older than this is not the screen of the moment. */
private const val FRESH_MS = 10_000L
private const val TRIED = 20

/**
 * Whether the server or the app keeps [pane] private: Hermes, and every agent in the server's never_open list. Null when
 * the server has not said yet.
 */
internal fun AppViewModel.paneIsPrivate(serverId: String, pane: Pane?): Boolean? {
    fun named(name: String) = listOf(pane?.agent, pane?.tabLabel).any {
        it.equals(name, true) || it?.startsWith("$name-", true) == true
    }
    if (named("hermes")) return true
    return when (val probe = tmpProbeFor(serverId)) {
        is TmpProbeResult.Supported -> probe.probe.privateAgents.any(::named)
        TmpProbeResult.Unsupported -> false
        TmpProbeResult.Unknown, null -> null
    }
}

/**
 * Notes that something for [paneId] was not sent, not confirmed or not read, with the pane as it is now, for Report this.
 * [why] must say so ([FailureReports.isFailure]) unless it is [known] to. Nothing leaves the phone here.
 */
internal fun AppViewModel.noteFailure(
    serverId: String?, paneId: String?, why: String, known: Boolean = false, screen: String? = null, mark: String? = null,
    card: Prompt? = null,
): FailureReport? {
    if (serverId == null || locked || !known && !FailureReports.isFailure(why)) return null
    if (paneId != null && probePane(serverId, paneId)) return null
    // A report must never break what it reports.
    return runCatching { failureReports.record(failure(serverId, paneId, why, screen, mark, card)) }
        .onFailure { DiagLog.log("report", "could not note a failure: ${it.javaClass.simpleName}") }.getOrNull()
}

private fun AppViewModel.failure(serverId: String, paneId: String?, why: String, screen: String?, mark: String?, card: Prompt?): Failure {
    val pane = paneId?.let { paneOn(serverId, it) }
    val server = servers.firstOrNull { it.id == serverId } ?: current?.takeIf { it.id == serverId }
    val agents = INSTALLED_AGENT_NAMES + listOfNotNull(pane?.agent, pane?.agentName)
    val names = listOfNotNull(server?.user, server?.host, server?.name, pane?.tabLabel).filter { n -> agents.none { it.equals(n, true) } }
    fun masked(lines: List<String>) = if (lines.isEmpty()) lines else maskScreen(lines.joinToString("\n"), names).lines()
    val rows = when {
        screen != null -> rowsOf(screen)
        paneId == null -> null
        serverId == current?.id && paneTextPane == paneId && paneText.isNotBlank() -> rowsOf(paneText)
        pane == null -> null
        else -> paneReader.screens.get(serverId, pane)?.takeIf { android.os.SystemClock.elapsedRealtime() - it.at < FRESH_MS }?.rows
    }
    val size = paneId?.takeIf { serverId == current?.id }?.let { terminalHistory(it) }?.scrollback?.takeIf { it.cols > 0 }
        ?.let { "${it.cols} columns by ${it.viewport} rows" }
        ?: rows?.let { "at least ${it.maxOfOrNull(String::length) ?: 0} columns (from the ${it.size} rows read)" } ?: "unknown"
    val secret = paneIsPrivate(serverId, pane)
    val agent = INSTALLED_AGENT_NAMES.firstOrNull { it == pane?.agent } ?: "unknown agent"
    val tried = if (paneId == null) emptyList() else {
        val here = Regex("""(?<![\w:-])${Regex.escape(paneId)}(?![\w:-]*\w)""")
        DiagLog.text().lines().filter { " [link] " !in it && " [report] " !in it && here.containsMatchIn(it) }.takeLast(TRIED)
    }
    val lines = buildList {
        addAll(masked(listOf(why)))
        add("Agent: $agent, version ${versionFor(serverId, pane?.agent) ?: "unknown"}")
        add("Pane size: $size")
        add("App: HerdrDroid ${BuildConfig.VERSION_NAME}")
        if (tried.isNotEmpty()) { add("What the app tried:"); addAll(masked(tried)) }
    }
    // What a card says is the pane's own text, so it goes with the screen.
    val shown = card?.let { c -> listOf("The card showed: ${c.question}") + c.choices.map { "  [${it.keys}] ${it.label}" } + "" }.orEmpty()
    return Failure(serverId, paneId, pane?.agent, why, lines,
        if (rows == null && shown.isEmpty()) null else masked(shown + rows.orEmpty().takeLast(FailureReports.MAX_ROWS)),
        when (secret) { true -> PRIVATE_SCREEN; null -> UNKNOWN_SCREEN; false -> null },
        mark ?: card?.let { "${it.question}\n${it.choices.map { c -> c.label }}" }, System.currentTimeMillis())
}

private fun rowsOf(screen: String): List<String> =
    stripAnsi(screen).replace("\r", "").lines().map { it.trimEnd() }.dropLastWhile { it.isBlank() }

/** The report of [why], noted now when the app has none yet. */
internal fun AppViewModel.reportOf(serverId: String, paneId: String?, why: String, mark: String? = null): FailureReport? =
    failureReports.find(serverId, paneId, paneId?.let { paneOn(serverId, it) }?.agent, why, mark)
        ?: noteFailure(serverId, paneId, why, known = true, mark = mark)

/** What a waiting message's row says once only a tap can send it, or null. */
internal fun rowFailure(p: AppViewModel.PendingSend): String? = if (!p.canResend) null else "Delivery not confirmed" + p.held?.let { ": $it" }.orEmpty()

internal fun rowFailure(q: AppViewModel.QueuedPrompt): String? =
    if (!q.stuck) null else (if (q.mayHaveSent) "Delivery not confirmed" else "Not sent") + q.note?.let { ": $it" }.orEmpty()

/** Notes each waiting message as it stops waiting, whatever screen is open. */
internal suspend fun AppViewModel.watchRowFailures() {
    snapshotFlow {
        pendingSends.mapNotNull { p -> rowFailure(p)?.let { Triple(p.serverId to p.paneId, "p${p.id}", it) } } +
            queued.mapNotNull { q -> rowFailure(q)?.let { Triple(q.serverId to q.paneId, "q${q.id}", it) } }
    }.collect { rows ->
        rows.forEach { (at, id, why) -> if (failureReports.rowsSeen.add("$id $why")) noteFailure(at.first, at.second, why, known = true) }
    }
}

/** Puts [r] on the server its pane is on, where the app puts every file it sends there. Returns the path. */
internal suspend fun AppViewModel.saveReport(r: FailureReport): String {
    val client = clientFor(r.serverId)?.takeIf { serverLive(r.serverId) } ?: error("it is not connected now")
    val path = client.uploadVerified(r.fileName, r.text().toByteArray()).path
    failureReports.saved(r.id, path)
    return path
}
