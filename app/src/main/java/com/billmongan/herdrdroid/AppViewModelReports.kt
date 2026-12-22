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
internal const val UNKNOWN_SCREEN = "The app cannot tell whether this pane is private, so its screen is left out."

/** How many of the last log lines about the pane a report holds. */
private const val TRIED = 20

/**
 * Whether the server or the app keeps [pane] private: Hermes, and every agent in the server's never_open list. Null when
 * the server has not said, or the pane is not known: only a clear answer lets its text into a report by itself.
 */
internal fun AppViewModel.paneIsPrivate(serverId: String, pane: Pane?): Boolean? {
    if (pane == null || pane.agent.isNullOrBlank() && pane.tabLabel.isBlank()) return null
    fun named(name: String) = listOf(pane.agent, pane.tabLabel).any {
        it.equals(name, true) || it?.startsWith("$name-", true) == true
    }
    if (named("hermes")) return true
    return when (val probe = tmpProbeFor(serverId)) {
        is TmpProbeResult.Supported -> probe.probe.privateAgents?.any(::named)
        TmpProbeResult.Unsupported, TmpProbeResult.Unknown, null -> null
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
        serverId == current?.id && paneTextPane == paneId && paneText.isNotBlank() -> rowsOf(paneText)
        // Rows read ahead for a pane that is not open are only drawn, never put in a file.
        else -> null
    }
    val size = paneId?.takeIf { serverId == current?.id }?.let { terminalHistory(it) }?.scrollback?.takeIf { it.cols > 0 }
        ?.let { "${it.cols} columns by ${it.viewport} rows" }
        ?: rows?.let { "at least ${it.maxOfOrNull(String::length) ?: 0} columns (from the ${it.size} rows read)" } ?: "unknown"
    val secret = paneIsPrivate(serverId, pane)
    val agent = INSTALLED_AGENT_NAMES.firstOrNull { it == pane?.agent } ?: "unknown agent"
    val tried = if (paneId == null) emptyList() else {
        DiagLog.about(serverId).filter { " [link] " !in it && " [report] " !in it && namesPane(paneId, it) }.takeLast(TRIED)
    }
    val triedLines = if (tried.isEmpty()) emptyList() else listOf("What the app tried:") + masked(tried)
    val lines = buildList {
        addAll(masked(listOf(why)))
        add("Agent: $agent, version ${versionFor(serverId, pane?.agent) ?: "unknown"}")
        add("Pane size: $size")
        add("App: HerdrDroid ${BuildConfig.VERSION_NAME}")
        if (secret == false) addAll(triedLines)
    }
    // What a card says is the pane's own text, so it goes with the screen.
    val shown = card?.let { c -> listOf("The card showed: ${c.question}") + c.choices.map { "  [${it.keys}] ${it.label}" } + "" }.orEmpty()
    // The limit is for the rows alone, so what the card showed always stays.
    var text = if (rows == null && shown.isEmpty()) null else masked(shown + rows.orEmpty().takeLast(FailureReports.MAX_ROWS))
    // The log can quote the pane, such as the option that was tapped, so it is left out with the screen.
    if (secret != false && triedLines.isNotEmpty()) text = (text ?: listOf("(The app was not reading this pane then.)")) + triedLines
    return Failure(serverId, paneId, pane?.agent, why, lines, text,
        when { secret == true -> PRIVATE_SCREEN; secret == null && text != null -> UNKNOWN_SCREEN; else -> null },
        mark ?: card?.let { "${it.question}\n${it.choices.map { c -> c.label }}" }, System.currentTimeMillis())
}

/** Writes reports in order, off the main thread. */
private val reportDisk = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "reports").apply { isDaemon = true } }

internal fun reportStore(app: android.app.Application) = FailureReports(java.io.File(app.filesDir, "reports"), reportDisk)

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
    val mine: (String) -> String? = { logOwner(it) }
    DiagLog.owner = mine
    try { noteRowFailures() } finally { if (DiagLog.owner === mine) DiagLog.owner = null }
}

/**
 * The open server, when every other server's panes are known and [message] names none of them. Otherwise nobody can say
 * whose line it is: work for a server goes on for a moment after the user opens another one.
 */
internal fun AppViewModel.logOwner(message: String): String? {
    val id = current?.id ?: return null
    return id.takeIf {
        servers.all { s -> s.id == id || fleetStates[s.id]?.let { f -> f.error == null && f.panes.none { namesPane(it.id, message) } } == true }
    }
}

private fun namesPane(paneId: String, message: String) = paneId in message &&
    Regex("""(?<![\w:-])${Regex.escape(paneId)}(?![\w:-]*\w)""").containsMatchIn(message)

private suspend fun AppViewModel.noteRowFailures() {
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
