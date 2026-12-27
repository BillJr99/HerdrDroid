package com.billmongan.herdrdroid

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.diag.FailureReport
import com.billmongan.herdrdroid.diag.ISSUE_COMMAND
import com.billmongan.herdrdroid.diag.IssueState
import com.billmongan.herdrdroid.diag.Known
import com.billmongan.herdrdroid.diag.PendingCrashReport
import com.billmongan.herdrdroid.diag.SCREEN_MARK
import com.billmongan.herdrdroid.diag.cleanForIssue
import com.billmongan.herdrdroid.diag.issueInput
import com.billmongan.herdrdroid.diag.issueOutcome
import com.billmongan.herdrdroid.diag.issueTitle
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.INSTALLED_AGENT_NAMES
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.admit
import com.billmongan.herdrdroid.herdr.writeRefusedBeforeInput
import com.billmongan.herdrdroid.ssh.ExecResult
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * One report on its way to a public issue, as the page shows it. [lines] and [screen] are already cleaned. [screen] is
 * null where it can never be added: a private pane, one not known, or none.
 */
internal class IssueDraft(
    val id: String, val known: Known, title: String, lines: List<String>, screen: List<String>?,
    /** The report on this phone that remembers the issue, with what the user left in it. */
    val reportId: String? = null, val kept: List<String> = emptyList(), val note: String = "",
    val crash: PendingCrashReport? = null,
    val sourceServer: String? = null, val sourcePane: String? = null,
) {
    private val first = issueTitle(title, known)
    private val body = cleanForIssue(lines.joinToString("\n").trim('\n'), known, frames = crash != null)
    private val shot = screen?.takeIf { it.isNotEmpty() }?.let { cleanForIssue(it.joinToString("\n"), known) }

    var title by mutableStateOf(first.text)
    var removed by mutableStateOf(setOf<Int>())
    var withScreen by mutableStateOf(false)

    val canAddScreen: Boolean get() = shot != null
    val rows: List<String> get() = body.text.split("\n") + if (withScreen) shot?.text?.split("\n").orEmpty() else emptyList()

    /** How many private things came out of what is on the page. */
    fun taken(): Int = issueTitle(title, known).taken + body.taken + if (withScreen) shot?.taken ?: 0 else 0
}

/** The page that is open, and how each report's post went. Held by the view model, so a rotation sends and loses nothing. */
internal class Issues {
    var draft by mutableStateOf<IssueDraft?>(null)
    var states by mutableStateOf(mapOf<String, IssueState>())
}

/** What this phone knows to be private. */
internal fun AppViewModel.issueKnown(): Known {
    val all = (servers + listOfNotNull(current)).distinctBy { it.id }
    val hosts = all.flatMap { s -> listOfNotNull(s.host, s.wsUrl?.let { runCatching { URI(it).host }.getOrNull() }) }
    val panes = panes + serverPanes.values.flatten() + fleetStates.values.flatMap { it.panes }
    return Known(
        labels = all.flatMap { listOf(it.label, "${it.user}@${it.host}") },
        servers = all.flatMap { listOfNotNull(it.name, it.user, it.fingerprint) } + hosts +
            hosts.filter { h -> h.any(Char::isLetter) && ':' !in h }.map { it.substringBefore('.') }.filter { it.length >= 3 },
        names = panes.flatMap { listOfNotNull(it.tabLabel, it.serverTabLabel, it.title, it.folder) },
        messages = queued.map { it.text } + pendingSends.map { it.text },
    )
}

private fun phoneLines() = listOf("Android ${Build.VERSION.RELEASE}", "Phone: ${Build.MANUFACTURER} ${Build.MODEL}")

/** Opens the page for [r] with the lines the user left in it. The screen, if the report holds one, stays off. */
internal fun AppViewModel.openIssue(r: FailureReport, left: List<String>, note: String) {
    // The mark can't be taken out of a report. One kept before 2.3.2 may have lost it: then only the lines above count.
    val at = left.indexOf(SCREEN_MARK).takeIf { it >= 0 }
        ?: if (r.open == null) left.indexOfFirst { it.startsWith("App: HerdrDroid") } + 1 else left.size
    val open = r.open == true && paneIsPrivateForReport(r.serverId, r.paneId?.let { paneOn(r.serverId, it) }) == false
    val lines = listOf(r.times().replace(" UTC", "")) + left.take(at) + phoneLines() +
        listOfNotNull(note.trim().takeIf { it.isNotEmpty() }?.let { "Note: $it" })
    issues.draft = IssueDraft(r.id, issueKnown(), r.title, lines, left.drop(at).takeIf { open }, reportId = r.id, kept = left, note = note,
        sourceServer = r.serverId, sourcePane = r.paneId)
}

/** A crash or freeze report: class names and frames, never a screen. */
internal fun AppViewModel.openIssue(crash: PendingCrashReport) {
    val lines = crash.text.trim().lines()
    val error = lines.firstOrNull { it.startsWith("thread ") }?.substringAfterLast(": ")?.substringAfterLast('.').orEmpty()
    issues.draft = IssueDraft(crash.name, issueKnown(), "HerdrDroid ${crash.kind} report $error".trim(), lines + phoneLines(), null, crash = crash)
}

/** Puts a crash report on the server that is open, as Report this does ([saveReport]). The phone keeps its own. */
internal fun AppViewModel.saveCrash(report: PendingCrashReport, done: (String, Boolean) -> Unit) {
    // Read now: the user may delete the report while it is on its way.
    val bytes = report.text.toByteArray()
    val server = current
    val client = server?.let { s -> clientFor(s.id)?.takeIf { serverLive(s.id) } }
    if (server == null || client == null || locked || bytes.isEmpty()) {
        done("Not saved: no server is connected. Open one, then use Diagnostics, Reports.", false)
        return
    }
    viewModelScope.launch {
        try {
            val path = client.uploadVerified(report.name, bytes).path
            done("Saved on ${server.label}: $path", true)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            done("It could not be saved on ${server.label}: ${e.message ?: e.javaClass.simpleName}. It is kept on this phone.", false)
        }
    }
}

/** A screen the app read wrong ([com.billmongan.herdrdroid.diag.screenFixture]). */
internal fun AppViewModel.openIssue(serverId: String, pane: Pane, fileName: String, screen: String) {
    val agent = INSTALLED_AGENT_NAMES.firstOrNull { it == pane.agent } ?: "agent"
    val lines = listOf("A screen the app read wrong.", "Agent: $agent, version ${versionFor(serverId, pane.agent) ?: "unknown"}",
        "App: HerdrDroid ${BuildConfig.VERSION_NAME}") + phoneLines()
    issues.draft = IssueDraft(fileName, issueKnown(), "Screen read wrong ($agent)", lines,
        screen.lines().takeIf { paneIsPrivateForReport(serverId, pane) == false }, sourceServer = serverId, sourcePane = pane.id)
}

/**
 * Posts [title] and [body] with gh on the server that is open, once. Nothing is retried: a second post needs a second
 * tap, and none is taken while one is on its way or after one went.
 */
internal fun AppViewModel.postIssue(draft: IssueDraft, title: String, body: String) {
    val id = draft.id
    val before = issues.states[id]
    if (before == IssueState.Posting || before is IssueState.Posted) return
    fun set(state: IssueState) { issues.states = issues.states + (id to state) }
    val server = current
    val client = server?.let { s -> clientFor(s.id)?.takeIf { serverLive(s.id) } }
    val connection = client?.connectionIdentity
    if (server == null || client == null || connection == null || locked) {
        set(IssueState.NotPosted("No server is open and connected, so nothing was sent."))
        return
    }
    set(IssueState.Posting)
    draft.reportId?.let { report ->
        failureReports.keep(report, draft.kept, draft.note)
        // Written first, so an app that dies while posting still warns before a second post.
        failureReports.issue(report, "")
    }
    draft.crash?.let { CrashReport.setIssue(it, "") }
    viewModelScope.launch {
        val permit = WritePermit()
        val state = try {
            val r = client.createIssue(issueInput(title, body), connection, permit)
            issueOutcome(r.exit, r.out, r.err, server.label)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (permit.submitted && !writeRefusedBeforeInput(e)) IssueState.Uncertain
            else IssueState.NotPosted("The connection to ${server.label} dropped before anything was sent.")
        }
        DiagLog.log("report", "issue post: ${state.javaClass.simpleName}")
        val url = when (state) { is IssueState.Posted -> state.url; is IssueState.NotPosted -> null; else -> "" }
        draft.reportId?.let { failureReports.issue(it, url) }
        draft.crash?.let { CrashReport.setIssue(it, url) }
        set(state)
    }
}

/** Opens the issue with gh on [this] server ([ISSUE_COMMAND]); [json] goes on its input, on [connection] or not at all. */
private suspend fun Herdr.createIssue(json: ByteArray, connection: Any, permit: WritePermit): ExecResult {
    val seam = commands ?: return ssh.execInputNow(ISSUE_COMMAND, json, 60, connection, permit)
    permit.admit()
    return seam.input(ISSUE_COMMAND, json, connection)
}
