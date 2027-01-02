package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.herdr.AgentUpdates
import com.billmongan.herdrdroid.herdr.drawsWholeQuestion
import com.billmongan.herdrdroid.herdr.WhatsNewTarget
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.TranscriptRead
import com.billmongan.herdrdroid.herdr.PastSession
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.openPlugin
import com.billmongan.herdrdroid.ui.openFrom

// Small actions of [AppViewModel] that use only what it shows to the rest of the app.

/**
 * The whole of the question the live [screen] shows a part of, from the pane's log as the chat last read it
 * (2.2.20). To read only. A null [screen] means the pane's latest one from [paneReader]. Only the
 * rows of the visible screen prove a question: one above them may be answered already.
 */
internal fun AppViewModel.wholeQuestionFor(serverId: String?, paneId: String, screen: String?,
    card: com.billmongan.herdrdroid.herdr.Prompt? = null): com.billmongan.herdrdroid.herdr.LoggedQuestion? {
    val items = cardItems(serverId, paneId) ?: return null
    val at = items.indexOfLast { it is ToolItem && com.billmongan.herdrdroid.herdr.loggedAskOf(it.input) != null }
    val call = items.getOrNull(at) as? ToolItem ?: return null
    // Codex logs a result for its asking call before the answer; your next message ends it.
    val open = call.state == com.billmongan.herdrdroid.transcript.ToolState.RUNNING ||
        call.name.endsWith("_async") && items.drop(at + 1).none { it is com.billmongan.herdrdroid.transcript.UserItem }
    val ask = com.billmongan.herdrdroid.herdr.loggedAskOf(call.input)?.takeIf { open } ?: return null
    if (serverId != current?.id) return null
    val provingRows = if (screen == null) heldScreen(paneId) ?: return null
        else screenHeight(serverId ?: return null, paneId)?.let { screen.trimEnd().lines().takeLast(it).joinToString("\n") } ?: screen
    val whole = com.billmongan.herdrdroid.herdr.wholeQuestion(provingRows, ask)
    // hd-question-twice-0101: the card may already draw all of it (its own text and, for a structured dialog, the log's
    // words); then the box would only repeat the question. Keep it when the card is missing or clips anything.
    if (card != null && whole != null && card.drawsWholeQuestion(whole)) return null
    return whole
}

/**
 * 2.2.7: Export pane screen, read fresh after the tap (see diag/PaneScreenExport.kt). Builds the
 * file's text only; sharing it is a second tap in the dialog. Null without a connected client.
 */
internal suspend fun AppViewModel.paneScreenExport(paneId: String): com.billmongan.herdrdroid.diag.PaneScreenExport? {
    val h = herdr ?: return null
    val p = pane(paneId)
    val (plain, ansi) = h.exportScreens(paneId)
    val prompt = com.billmongan.herdrdroid.herdr.detectPrompt(
        com.billmongan.herdrdroid.herdr.forPhone(ansi), p?.status == Status.NEEDS_YOU, p?.agent, versionOf(paneId))
    return com.billmongan.herdrdroid.diag.PaneScreenExports.build(
        com.billmongan.herdrdroid.BuildConfig.VERSION_NAME, current?.label.orEmpty(), paneId, p, versionOf(paneId),
        plain, ansi, prompt, System.currentTimeMillis())
}

/** One past session found by search, read through the pinned reader (any folder will do). */
internal suspend fun AppViewModel.readHit(hit: com.billmongan.herdrdroid.herdr.SearchHit): Result<TranscriptRead> {
    val h = herdr ?: return Result.failure(IllegalStateException("Not connected."))
    val pane = Pane(id = "search", tabId = "", workspaceId = "", agent = hit.agent, status = Status.UNKNOWN, title = "", cwd = "/")
    val s = PastSession(hit.ref, hit.db, hit.whenSec, hit.title, 0)
    return runCatching {
        val r = h.transcript(pane, s.pinCursor(), transcriptScript) ?: throw IllegalStateException("No reader for ${hit.agent}.")
        if (!r.ok) throw IllegalStateException(r.why ?: "That session couldn't be read.")
        r
    }
}

/** Puts the shared text (and a shared file, uploaded first) into [pane]'s message box. */
internal fun AppViewModel.sendShareTo(
    pane: Pane,
    upload: (android.net.Uri, (String) -> Unit) -> Unit = ::attach,
) {
    val s = pendingShare ?: return
    pendingShare = null
    val text = s.text.orEmpty()
    // The server the pane was chosen on, fixed before the upload (2.1.1).
    val serverId = current?.id
    if (s.uri == null) {
        prefills[prefillKey(serverId, pane.id)] = text + "\n"
        openPane(pane.id)
        return
    }
    upload(s.uri) { path ->
        prefills[prefillKey(serverId, pane.id)] = if (text.isNotBlank()) "$text\n\n$path " else com.billmongan.herdrdroid.herdr.withAttachment("", path)
        openPane(pane.id)
    }
}

/**
 * Both: the server stays as the herdr (TUI) entry, and a second entry for the same computer
 * shows its Herdr App (herdr-core) agents. Each keeps its own agents; the drawer lists both.
 */
internal fun AppViewModel.chooseBothBackends() {
    val p = pendingBackendChoice ?: return
    pendingBackendChoice = null
    val tui = p.server.copy(backend = "tui", name = p.server.name.ifBlank { p.server.host })
    val core = tui.copy(
        id = java.util.UUID.randomUUID().toString(), backend = "core",
        name = tui.name.removeSuffix(" (herdr)") + " (Herdr App)",
    )
    store.save(tui)
    store.save(core)
    reloadServers()
    connect(tui, p.password, p.remember)
}

/** 2.3.1: a What's new button opens its feature's screen. */
internal fun AppViewModel.openWhatsNewTarget(target: WhatsNewTarget) {
    val back = screen
    when (target) {
        WhatsNewTarget.QUESTIONS -> screen = Screen.Questions
        WhatsNewTarget.USAGE -> openFrom(Screen.Usage)
        WhatsNewTarget.PLUGINS -> screen = Screen.Plugins(back)
        WhatsNewTarget.ADVICE -> openPlugin(AppPlugin.ADVICE)
        WhatsNewTarget.APPROVAL_CODE -> openPlugin(AppPlugin.APPROVAL_CODE)
        WhatsNewTarget.SETTINGS -> screen = Screen.Settings(back)
        WhatsNewTarget.COORDINATOR -> openFrom(Screen.Cogload)
    }
}

/**
 * 2.2.15: the update notice the chat shows for [paneId] from [screenText] (the open pane's live read), or null:
 * only with no update followed there, the read current, the agent idle or done, and the notice not set aside.
 */
internal fun AppViewModel.updateNoticeFor(paneId: String, screenText: String, status: Status): AgentUpdates.Notice? {
    if (updateRunFor(paneId) != null || paneReadProblem != null || (status != Status.IDLE && status != Status.DONE)) return null
    val notice = AgentUpdates.notice(pane(paneId)?.agent, screenText) ?: return null
    return notice.takeUnless { updateNoticeDismissed(paneId, it) }
}

/** 2.3.0: one entry per agent across every saved server, one per account when they differ. */
internal fun AppViewModel.usageAccounts(): List<UsageAccount> {
    if (!showQuotas) return emptyList()
    val now = System.currentTimeMillis()
    val ids = servers.map { it.id }.ifEmpty { listOfNotNull(current?.id) }
    val perServer = ids.map { sid ->
        val own = if (sid == current?.id) quotas else serverQuotas[sid].orEmpty()
        sid to effectiveReadings(sid, own, now)
    }
    return buildUsageAccounts(perServer, prefs.quotaHistory, quotaPrevious, now, agentUse.samples)
}
