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
import com.billmongan.herdrdroid.plugins.pluginChecks
import org.json.JSONArray
import org.json.JSONObject

/** The reasons of reports that no note names. */
internal const val NO_CARD = "The app could not make a card from this question."
internal const val WRONG_CARD = "A question card looks wrong."

internal const val PRIVATE_SCREEN = "This pane is private, so its screen is left out."
internal const val UNKNOWN_SCREEN = "The app cannot tell whether this pane is private, so its screen is left out."

/** How many of the last log lines about the pane a report holds. */
private const val TRIED = 20

/**
 * 2.3.6: whether the server keeps [pane] private **for recommendations**. The server's own pane setup file is the
 * source: its `never_open` list (agent names) and `private_panes` (pane ids). Not set means all public, so a server
 * that has answered with an empty list (or no file) is public. A server that has NOT answered, or whose list could not
 * be read, is unknown: null, so nothing is sent and the question waits.
 */
internal fun AppViewModel.paneIsPrivate(serverId: String, pane: Pane?, probe: TmpProbeResult? = tmpProbeFor(serverId)): Boolean? {
    if (pane == null || pane.agent.isNullOrBlank() && pane.tabLabel.isBlank() && pane.serverTabLabel.isNullOrBlank()) return null
    val answer = (probe as? TmpProbeResult.Supported)?.probe
    val marks = privateMarks(serverId)
    if (answer?.privatePanes?.contains(pane.id) == true || answer?.privateAgents?.any { pane.matchesName(it) } == true) return true
    if (marks.unreadable) return true.takeIf { marks.matches(pane) }
    val current = marks.known && pluginChecks.recommendations.readOnThisConnection(serverId)
    if (current && marks.matches(pane)) return true
    return false.takeIf { answer?.privateAgents != null || probe == null && current }
}

private fun Pane.matchesName(name: String) =
    (name.equals("hermes", true) && com.billmongan.herdrdroid.herdr.HermesTelegramScreen.identified(this)) ||
        listOf(agent, tabLabel, serverTabLabel).any { it.equals(name, true) || it?.startsWith("$name-", true) == true }

internal fun PrivateMarks.matches(pane: Pane) = pane.id in panes || names.any { pane.matchesName(it) }

/**
 * Whether the pane is private **for a report or a check** (Report this, Second opinion, the away summary). This rule
 * does not get looser when the server has not answered: Hermes stays private here by itself, and a
 * server that has not said stays unknown.
 */
internal fun AppViewModel.paneIsPrivateForReport(serverId: String, pane: Pane?, probe: TmpProbeResult? = tmpProbeFor(serverId)): Boolean? {
    if (pane == null || pane.agent.isNullOrBlank() && pane.tabLabel.isBlank()) return null
    if (pane.matchesName("hermes")) return true
    if (privateMarks(serverId).matches(pane)) return true
    val private = paneIsPrivate(serverId, pane, probe)
    return private.takeIf { it == true || (probe as? TmpProbeResult.Supported)?.probe?.privateAgents != null }
}

/**
 * Keeps the app's copy of [serverId]'s private list, as the server answered. The server's file stays the source of
 * truth; this is what the app last read from it, so a later broken read is not "not set".
 */
internal fun AppViewModel.savePrivateMarks(serverId: String, got: com.billmongan.herdrdroid.plugins.ServerAdvice.PrivatePanes) {
    prefs.savePrivatePanes(serverId, JSONObject().apply {
        put("names", JSONArray(got.names))
        put("panes", JSONArray(got.panes))
        put("unreadable", got.unreadable != null)
    }.toString())
}

internal suspend fun AppViewModel.readPrivateMarks(serverId: String): Boolean {
    val got = pluginChecks.recommendations.privatePanes(serverId)
    val old = privateMarks(serverId)
    savePrivateMarks(serverId, got ?: com.billmongan.herdrdroid.plugins.ServerAdvice.PrivatePanes(
        old.names.toList(), old.panes.toList(), "Could not read private panes."))
    if (old != privateMarks(serverId)) waiting.batch.questionHints.privacyChanged(serverId)
    return got != null
}

/** The server changes one entry per call. Read back after a partial write as well. */
internal suspend fun AppViewModel.changePrivatePane(serverId: String, name: String?, pane: String?, on: Boolean): Boolean {
    for ((key, value) in listOf("name" to name, "pane" to pane)) {
        if (value == null) continue
        val got = pluginChecks.recommendations.privatePanes(serverId, JSONObject().put(key, value).put("on", on))
        if (got == null) {
            readPrivateMarks(serverId)
            return false
        }
        savePrivateMarks(serverId, got)
        waiting.batch.questionHints.privacyChanged(serverId)
    }
    return true
}

/** The private marks a server has, as the app last read them. A server that could not be read keeps its last list. */
internal data class PrivateMarks(val names: Set<String>, val panes: Set<String>, val unreadable: Boolean = false, val known: Boolean = true)

/**
 * The marks for [serverId]: the phone's own copy of the server's file. A read failure is not "not set" (the brief's
 * point 6): [PrivateMarks.unreadable] says so, and nothing is sent in that state.
 */
internal fun AppViewModel.privateMarks(serverId: String): PrivateMarks = runCatching {
    val doc = JSONObject(prefs.privatePanesFor(serverId))
    if (doc.length() == 0) return@runCatching PrivateMarks(emptySet(), emptySet(), known = false)
    fun list(key: String): Set<String> {
        val a = doc.getJSONArray(key)
        return (0 until a.length()).map { requireNotNull((a.opt(it) as? String)?.takeIf(String::isNotBlank)) }.toSet()
    }
    PrivateMarks(list("names"), list("panes"), unreadable = doc.optBoolean("unreadable"))
}.getOrElse { PrivateMarks(emptySet(), emptySet(), unreadable = true) }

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
    val secret = paneIsPrivateForReport(serverId, pane)
    val agent = INSTALLED_AGENT_NAMES.firstOrNull { it == pane?.agent } ?: "unknown agent"
    val tried = if (paneId == null) emptyList() else {
        val here = Regex("""(?<![\w:-])${Regex.escape(paneId)}(?![\w:-]*\w)""")
        DiagLog.about(serverId).filter { " [link] " !in it && " [report] " !in it && here.containsMatchIn(it) }.takeLast(TRIED)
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
