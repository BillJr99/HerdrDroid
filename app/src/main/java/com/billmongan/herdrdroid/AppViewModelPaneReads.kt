package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.HermesTelegramPrompt
import com.billmongan.herdrdroid.herdr.Occupant
import com.billmongan.herdrdroid.herdr.sameKeyOccupant
import com.billmongan.herdrdroid.herdr.claudeChatAnswerFits
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.isClippedDialogViewport
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.activePiQuestion
import com.billmongan.herdrdroid.herdr.isOpenCode
import com.billmongan.herdrdroid.herdr.openCodeBackgroundDrawer
import com.billmongan.herdrdroid.herdr.openCodeEmptyComposer
import com.billmongan.herdrdroid.herdr.DRAFT_NOT_OFFERED
import com.billmongan.herdrdroid.herdr.Prompt
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.HerdrError
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.UsageOverlay
import com.billmongan.herdrdroid.herdr.dismissUsageOverlay
import com.billmongan.herdrdroid.herdr.dismissibleUsageFrame
import com.billmongan.herdrdroid.herdr.hermesUsageEnd
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.codexHooksBrowserPassive
import com.billmongan.herdrdroid.herdr.WritePermit
import com.billmongan.herdrdroid.herdr.draftSendBlock
import com.billmongan.herdrdroid.herdr.hasRealDialogSignal
import com.billmongan.herdrdroid.herdr.hasStableOccupant
import com.billmongan.herdrdroid.herdr.paneBoxEmpty
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.sameShownDraft
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.ssh.LinkDown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.billmongan.herdrdroid.AppViewModel.CardTarget
import com.billmongan.herdrdroid.AppViewModel.ClippedCardRead
import com.billmongan.herdrdroid.AppViewModel.HermesUsageRead
import com.billmongan.herdrdroid.AppViewModel.OpenUsage
import com.billmongan.herdrdroid.AppViewModel.OpenedUsage
import com.billmongan.herdrdroid.AppViewModel.PaneDraftShown
import com.billmongan.herdrdroid.herdr.PaneDraftAction
import com.billmongan.herdrdroid.AppViewModel.RecoveredTallAsk
import com.billmongan.herdrdroid.AppViewModel.StyledCardRead

private const val USAGE_OPEN_MAX_MS = 3 * 60_000L
private const val USAGE_CLOSE_AUTO_TRIES = 3
private const val USAGE_NOTICE = "HerdrDroid couldn't confirm that"
private const val BTW_SETTLE_MS = 700L

private fun AppViewModel.currentUsage(usage: OpenUsage): Boolean = foreground && canPoll && !locked &&
    current?.id == usage.server && herdr === usage.client && herdr?.connectionIdentity === usage.connection &&
    paneVisit == usage.visit && (screen as? Screen.Agent)?.paneId == usage.pane && pane(usage.pane)?.agent == usage.agent

internal fun AppViewModel.usageOverlayForImpl(paneId: String): OpenUsage? = openUsage?.takeIf {
    it.pane == paneId && paneReadProblem == null && currentUsage(it)
}

internal fun AppViewModel.usageDismissInFlightImpl(paneId: String): Boolean = closingUsage?.let { it.pane == paneId && currentUsage(it) } == true ||
    current?.id?.let { "$it/$paneId" in closingPanels } == true

internal fun AppViewModel.dismissUsageImpl(usage: OpenUsage) {
    if (usageOverlayFor(usage.pane) != usage || closingUsage != null) return
    // One the app opened is closed and checked closed the same way as when you leave it (2.1.4).
    if (openedUsageOf(usage.server, usage.pane) != null) { closeAppUsage(usage.pane, "Dismiss", automatic = false); return }
    // A /btw panel opened in the terminal (2.1.4): its exchange is kept first, then the Close tap
    // closes it the same checked way as one the app opened.
    com.billmongan.herdrdroid.herdr.claudeBtwOverlay(usage.overlay.visible)?.let { b ->
        recordBtw(usage.server, usage.pane, com.billmongan.herdrdroid.herdr.BtwRead(b.question, b.body, b.complete, b.more))
        saveOpenedUsageImpl(openedUsage + OpenedUsage(usage.server, usage.pane, usage.agent, System.currentTimeMillis(), btw = b.question))
        closeAppUsage(usage.pane, "Close", automatic = false)
        return
    }
    // 2.2.1: any other panel is closed and checked closed ([closePanelAndVerify]), at most 2 Esc.
    if (current?.id == usage.server) { closeInfoPanel(usage.server, usage.pane, "Close panel", automatic = false); return }
    val dismissKey = "${usage.server}/${usage.pane}"
    if (!dismissingUsage.add(dismissKey)) return
    closingUsage = usage
    viewModelScope.launch {
        try {
            val sent = quietly { h ->
                dismissUsageOverlay(usage.overlay, { currentUsage(usage) && usageOverlayFor(usage.pane) == usage },
                    { h.readUsageOverlay(usage.pane, usage.agent) },
                    { h.closeUsageOverlay(usage.pane, usage.agent, usage.overlay) })
            } == true
            if (currentUsage(usage)) {
                openUsage = null
                if (sent) {
                    delay(400) // An accepted key isn't proof of closure; wait for a redraw.
                }
                if (currentUsage(usage)) {
                    readPane(usage.pane)
                    if (currentUsage(usage) && (!sent || paneTextPane != usage.pane || paneReadProblem != null || openUsage != null ||
                            dismissibleUsageFrame(usage.agent, paneText) != null)) {
                        flash("Couldn't confirm that usage closed. Check the pane before trying again.")
                    }
                }
            }
        } finally {
            closingUsage = null
            dismissingUsage.remove(dismissKey)
        }
    }
}

internal fun AppViewModel.loadOpenedUsage(): List<OpenedUsage> = runCatching {
    val a = org.json.JSONArray(prefs.usageLeftOpen)
    (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        OpenedUsage(o.getString("server"), o.getString("pane"), o.getString("agent"), o.optLong("at"), o.optInt("failures"),
            if (o.isNull("btw")) null else o.optString("btw").ifEmpty { null })
    }
}.getOrDefault(emptyList())

internal fun AppViewModel.saveOpenedUsageImpl(list: List<OpenedUsage>) {
    openedUsage = list
    prefs.usageLeftOpen = org.json.JSONArray(list.map {
        org.json.JSONObject().put("server", it.server).put("pane", it.pane).put("agent", it.agent).put("at", it.at).put("failures", it.failures).putOpt("btw", it.btw)
    }).toString()
}

private fun AppViewModel.openedUsageOf(server: String, paneId: String) = openedUsage.firstOrNull { it.server == server && it.pane == paneId }

internal fun AppViewModel.usageLeftOpenImpl(paneId: String): Boolean = current?.id?.let { openedUsageOf(it, paneId) } != null

internal fun AppViewModel.usageViewShownImpl(paneId: String, shown: Boolean) {
    val sid = current?.id ?: return
    if (shown) usageViewPane = sid to paneId
    else if (usageViewPane == sid to paneId) {
        usageViewPane = null
        if (openedUsageOf(sid, paneId) != null) closeAppUsage(paneId, "you left it")
    }
}

internal fun AppViewModel.closeAppUsageImpl(paneId: String, why: String, automatic: Boolean = true, expectedConnection: Any? = null): Job? {
    val sid = current?.id ?: return null
    val rec = openedUsageOf(sid, paneId) ?: return null
    if (automatic && rec.failures >= USAGE_CLOSE_AUTO_TRIES) return null
    val h = herdr ?: return null
    val connection = expectedConnection ?: h.connectionIdentity ?: return null
    val key = "$sid/$paneId"
    if (!closingAppUsage.add(key)) return null
    return viewModelScope.launch {
        try {
            val outcome = withContext(kotlinx.coroutines.NonCancellable) {
                paneDispatch.run(sid to paneId) {
                    com.billmongan.herdrdroid.herdr.closeUsageAndVerify(
                        stillCurrent = { current?.id == sid && herdr === h && h.connectionIdentity === connection && pane(paneId)?.agent == rec.agent },
                        readState = { h.readUsageState(paneId, rec.agent, expectedConnection = connection) },
                        sendEscape = { shown -> h.closeUsageOverlay(paneId, rec.agent, shown, expectedConnection = connection) },
                        settle = { delay(PANEL_SETTLE_MS) },
                        maxEscapes = 2,
                    )
                }
            }
            val name = pane(paneId)?.agentName ?: rec.agent
            com.billmongan.herdrdroid.diag.DiagLog.log("usage", "$paneId: close ($why): " +
                if (outcome.closed) "closed, ${outcome.escapes} Esc" else "not confirmed, ${outcome.why}")
            val now = openedUsageOf(sid, paneId)
            if (outcome.closed) {
                saveOpenedUsageImpl(openedUsage.filterNot { it.server == sid && it.pane == paneId })
                sendNotices = sendNotices.filterNot { it.serverId == sid && it.paneId == paneId && it.text.startsWith(USAGE_NOTICE) }
            } else if (now != null) {
                saveOpenedUsageImpl(openedUsage.map { if (it === now) it.copy(failures = it.failures + 1) else it })
                val what = if (rec.btw != null) "side-question panel" else "usage screen"
                noteSendProblem(sid, paneId, "$USAGE_NOTICE $name's $what closed (${outcome.why}). Nothing will be typed into it " +
                    "until it is; close it with Esc in Terminal, or Dismiss.")
            }
        } finally {
            closingAppUsage.remove(key)
        }
        if (current?.id == sid && (screen as? Screen.Agent)?.paneId == paneId) {
            try {
                readPane(paneId)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }
    }
}

internal fun AppViewModel.panelCloseProblemImpl(paneId: String): String? = current?.id?.let { panelCloseProblems["$it/$paneId"] }

/**
 * Why a send to [p] waits on the panel [screen] shows (2.2.1), and, when the panel is positively
 * identified and the agent idle on the open server, starts closing it ([closeInfoPanel]).
 */
internal fun AppViewModel.panelHold(server: String?, p: Pane, screen: String): String {
    val panel = com.billmongan.herdrdroid.herdr.infoPanelOn(p.agent, screen) ?: return USAGE_OPEN_HOLD
    if (panel.known && p.status != Status.WORKING && server != null && server == current?.id &&
        (closeInfoPanel(server, p.id, "a message was waiting") != null || "$server/${p.id}" in closingPanels)) {
        return "its ${panel.kind.label} is open; HerdrDroid is closing it first"
    }
    val why = panel.why ?: panelCloseProblems["$server/${p.id}"] ?: "it couldn't be closed from here"
    return "its ${panel.kind.label} may be open ($why); close it at the computer"
}

/** The user opened the pane (2.2.1): a panel left open in it is closed once per visit. */
private fun AppViewModel.closePanelOnOpen(u: OpenUsage) {
    if (openedUsageOf(u.server, u.pane) != null) return // the app's own: its own flow closes it
    if (com.billmongan.herdrdroid.herdr.claudeBtwOverlay(u.overlay.visible) != null) return
    if (!panelOpenCloses.add("${u.server}/${u.pane}/${u.visit}")) return
    closeInfoPanel(u.server, u.pane, "you opened the pane")
}

internal fun AppViewModel.closeInfoPanelImpl(server: String, paneId: String, why: String, automatic: Boolean = true): Job? {
    if (current?.id != server) return null
    val h = herdr ?: return null
    val connection = h.connectionIdentity
    val agent = pane(paneId)?.agent ?: return null
    if (openedUsageOf(server, paneId) != null) return closeAppUsage(paneId, why, automatic)
    val key = "$server/$paneId"
    if (automatic && (panelCloseFailures[key] ?: 0) >= 1) return null
    if (!closingPanels.add(key)) return null
    return viewModelScope.launch {
        try {
            val outcome = withContext(kotlinx.coroutines.NonCancellable) {
                paneDispatch.run(server to paneId) {
                    com.billmongan.herdrdroid.herdr.closePanelAndVerify(
                        stillCurrent = { current?.id == server && herdr === h && h.connectionIdentity === connection && pane(paneId)?.agent == agent && pane(paneId)?.status != Status.WORKING },
                        readState = { h.readPanelState(paneId, agent) },
                        sendEscape = { shown -> h.closeUsageOverlay(paneId, agent, shown) },
                        settle = { delay(PANEL_SETTLE_MS) },
                    )
                }
            }
            com.billmongan.herdrdroid.diag.DiagLog.log("panel", "$paneId: close ($why): " +
                if (outcome.closed) "closed, ${outcome.escapes} Esc" else "not confirmed, ${outcome.why}")
            if (outcome.closed) {
                panelCloseFailures.remove(key)
                panelCloseProblems = panelCloseProblems - key
            } else {
                panelCloseFailures.merge(key, 1, Int::plus)
                panelCloseProblems = panelCloseProblems + (key to (outcome.why ?: "it couldn't be closed"))
            }
        } finally {
            closingPanels.remove(key)
        }
        if (current?.id == server && (screen as? Screen.Agent)?.paneId == paneId) {
            try {
                readPane(paneId)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }
    }
}

/** True while the app is closing a usage dialog in [paneId] on [server]. */
internal fun AppViewModel.closingAppUsage(server: String?, paneId: String) = server != null && "$server/$paneId" in closingAppUsage

/** The next check (2.1.4): usage dialogs the app left open on the open server are closed first. */
internal fun AppViewModel.retryLeftOpenUsageImpl() {
    val sid = current?.id ?: return
    if (link != Link.CONNECTED) return
    openedUsage.filter { it.server == sid && usageViewPane != sid to it.pane }.forEach { closeAppUsage(it.pane, "a later check") }
}

/**
 * After the app typed a usage command, close the dialog when you leave its terminal view, the
 * pane or the app, or after [USAGE_OPEN_MAX_MS] at the most.
 */
private fun AppViewModel.watchOpenedUsage(sid: String, paneId: String) {
    viewModelScope.launch {
        val started = android.os.SystemClock.elapsedRealtime()
        delay(1_500)
        val first = openedUsageOf(sid, paneId)
        while (isActive && first != null && openedUsageOf(sid, paneId) == first) {
            val viewing = foreground && current?.id == sid && (screen as? Screen.Agent)?.paneId == paneId && usageViewPane == sid to paneId
            val tooLong = android.os.SystemClock.elapsedRealtime() - started > USAGE_OPEN_MAX_MS
            if (!viewing || tooLong) {
                if (current?.id == sid) closeAppUsage(paneId, if (tooLong) "open for ${USAGE_OPEN_MAX_MS / 60_000} minutes" else "you left it")?.join()
                break
            }
            delay(1_000)
        }
    }
}

/** After the app typed /usage or /btw: a usage dialog is closed when you leave it; a /btw panel is read, then closed. */
internal fun AppViewModel.followOpened(rec: OpenedUsage) {
    if (rec.btw != null) followBtw(rec) else watchOpenedUsage(rec.server, rec.pane)
}

/**
 * A /btw the app sent (2.1.4): waits for the answer, reads it to the end (scrolling the panel,
 * which only the app's own /btw is), keeps the exchange in the chat, then closes the panel and
 * checks that it closed. The read runs in the pane's dispatch lane, so nothing else is typed in
 * meanwhile; the keeping and the close run whatever happens to the read (finally, NonCancellable).
 */
private fun AppViewModel.followBtw(rec: OpenedUsage) {
    val h = herdr ?: return
    val connection = h.connectionIdentity ?: return
    viewModelScope.launch {
        var got: com.billmongan.herdrdroid.herdr.BtwRead? = null
        try {
            got = paneDispatch.run(rec.server to rec.pane) {
                var shown: UsageOverlay? = null
                com.billmongan.herdrdroid.herdr.readBtwToEnd(
                    read = {
                        if (current?.id != rec.server || herdr !== h || h.connectionIdentity !== connection) null
                        else (h.readUsageState(rec.pane, "claude", expectedConnection = connection) as? com.billmongan.herdrdroid.herdr.UsageState.Open)?.overlay
                            ?.let { o -> com.billmongan.herdrdroid.herdr.claudeBtwOverlay(o.visible)?.also { shown = o } }
                    },
                    settle = { delay(BTW_SETTLE_MS) },
                    scrollDown = { _ -> shown?.let { h.scrollBtwOverlay(rec.pane, it, expectedConnection = connection) } ?: false },
                )
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            com.billmongan.herdrdroid.diag.DiagLog.log("btw", "${rec.pane}: reading the side answer failed: ${e.javaClass.simpleName}")
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                val read = got
                if (read != null) recordBtw(rec.server, rec.pane, read)
                else com.billmongan.herdrdroid.diag.DiagLog.log("btw", "${rec.pane}: no side answer was read")
                if (current?.id == rec.server && herdr === h && h.connectionIdentity === connection)
                    closeAppUsage(rec.pane, "the side answer was read", automatic = false, expectedConnection = connection)?.join()
            }
        }
    }
}

internal fun AppViewModel.recordBtwImpl(server: String, paneId: String, read: com.billmongan.herdrdroid.herdr.BtwRead) {
    val log = loadedQuestions(server, paneId) ?: return
    val answer = com.billmongan.herdrdroid.herdr.btwAnswerMarkdown(read.rows)
    val next = com.billmongan.herdrdroid.transcript.QuestionLog.btw(log, read.question, answer, !read.complete || read.more,
        questionAnchor(server, paneId), System.currentTimeMillis())
    if (next != log) putQuestions(server, paneId, next)
}

/**
 * A /btw panel opened in the terminal (2.1.4): once its answer is there and two reads show it the
 * same, the part in view is kept in the chat. Nothing is pressed; it stays open with Close on its
 * banner, since you may be reading it there.
 */
internal fun AppViewModel.noteSeenBtwImpl(serverId: String?, paneId: String, live: OpenUsage?) {
    if (serverId == null) return
    val k = "$serverId|$paneId"
    val b = live?.overlay?.visible?.let { com.billmongan.herdrdroid.herdr.claudeBtwOverlay(it) }
    if (b == null) { lastBtwSeen.remove(k); return }
    val before = lastBtwSeen.put(k, b)
    if (openedUsageOf(serverId, paneId)?.btw != null) return
    if (b.complete && before == b) recordBtw(serverId, paneId, com.billmongan.herdrdroid.herdr.BtwRead(b.question, b.body, true, b.more))
}

/**
 * Why the app must not type [pane]'s usage command now (2.1.4), or null: it opens only on an
 * idle agent with an empty input box, with nothing else from the app under way in that pane.
 */
internal fun AppViewModel.usageOpenRefusal(pane: Pane, pendingId: Long, h: Herdr): String? {
    val sid = current?.id
    val now = pane(pane.id) ?: pane
    return when {
        h.backend != Backend.TUI -> "this herdr can't confirm that its usage screen closes again"
        // 2.2.15: a background task alone doesn't stop Claude Code's composer.
        queueStatus(now).let { it != Status.IDLE && it != Status.DONE } -> "${now.agentName} isn't idle"
        (now.scrollOffset ?: 0) != 0 -> "its pane is scrolled back"
        pendingSends.any { it.isFor(sid, pane.id) && it.id != pendingId && (it.waiting || it.awaitingLink) } -> "an earlier message to it is still waiting"
        answerInFlight(pane.id) || closingAppUsage(sid, pane.id) || dismissingUsage.contains("$sid/${pane.id}") -> "another HerdrDroid action on it is still running"
        sid != null && openedUsageOf(sid, pane.id) != null -> "its usage screen from before isn't confirmed closed"
        else -> null
    }
}

internal suspend fun AppViewModel.guardScreenReadImpl(paneId: String, read: suspend () -> Unit) {
    try {
        read()
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        com.billmongan.herdrdroid.diag.DiagLog.log("read", "$paneId: screen read failed (${e.javaClass.simpleName}" +
            ((e as? HerdrError)?.exit?.let { ", exit $it" } ?: "") + ")")
        // A fixed message: an exception's own text is never put on screen.
        if ((screen as? Screen.Agent)?.paneId == paneId) paneReadProblem = SCREEN_READ_FAILED
    }
}

internal suspend fun AppViewModel.readPaneImpl(paneId: String, forceLive: Boolean = false) =
    kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.OpenPane) { readOpenPane(paneId, forceLive) }

private suspend fun AppViewModel.readOpenPane(paneId: String, forceLive: Boolean) {
    // 2.2.8: only the pane open now is read (its result would be dropped anyway); from the Questions
    // view, an answer's follow-up read is the view's own next round instead.
    if ((screen as? Screen.Agent)?.paneId != paneId) {
        if (listOnScreen) questionsFeed.poke()
        return
    }
    val terminalWatch = terminalAnswerWatch(paneId) ?: resumeTerminalAnswerWatch(paneId)
    val attempt = ++paneReadSequence
    val modelSequence = ++modelReadSequence
    // Only for the pane open now (1.4.2, from review: a late answer for another pane set or
    // cleared the open pane's problem).
    val serverId = current?.id
    val client = herdr
    val visit = paneVisit
    val started = android.os.SystemClock.elapsedRealtime()
    val submissionAtStart = serverId?.let { submittedQuestions[it to paneId] }
    val originalCardOwner = cardTarget(paneId)
    val readConnection = client?.connectionIdentity
    val readTarget = pane(paneId)
    fun isOpen() = attempt > lastAppliedPaneRead && current?.id == serverId && herdr === client &&
        client?.connectionIdentity === readConnection && paneVisit == visit && (screen as? Screen.Agent)?.paneId == paneId &&
        (terminalWatch == null || attempt == paneReadSequence && terminalAnswerWatch(paneId) === terminalWatch)
    fun problem(why: String) {
        if (!isOpen()) return
        lastAppliedPaneRead = attempt
        paneReader.openRead["$serverId|$paneId"] = started
        paneReadsApplied++
        if (paneReadProblem != why) com.billmongan.herdrdroid.diag.DiagLog.log("read", "$paneId: the screen couldn't be read", serverId)
        paneReadProblem = why
        openingPanePreview = null
        paneTextTarget = null
        openCodeComposerTarget = null
        codexSteeringTarget = null
        piLiveQuestion = null
        hermesUsageRead = null
        openUsage = null
        paneDraft = null
        draftReadFor = null
    }
    val terminalRead = terminalWatch?.let { readTerminalAnswerViewport(it, ::isOpen) ?: return }
    val reading = if (terminalRead != null)
        com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(terminalRead.raw)) to (terminalRead.live.id == paneId)
    else quietly { h ->
        val waiting = pane(paneId)?.status == Status.NEEDS_YOU
        try {
            val lines = if (waiting || paneReadProblem != null) 80 else 200
            readOpenPaneScreen(h, paneId, lines, readTarget, readConnection, ::isOpen)
        } catch (e: HerdrError) {
            problem(e.message?.take(120) ?: "the screen could not be read")
            null
        }
    }
    if (reading == null && isOpen()) {
        codexSteeringTarget = null
        codexActivityTarget = null
    }
    reading?.let { (rawRecent, originalPaneId) ->
        val recent = com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(rawRecent)
        if (!isOpen()) return
        val cardOwner = originalCardOwner.takeIf { originalPaneId }
        val paneNow = pane(paneId)
        val agent = paneNow?.agent
        // Recent output can omit the current modal even when the read succeeds. Only the
        // guarded live viewport may offer dismissal, and this check itself never sends a key.
        val liveUsage = if (foreground && !locked && client != null && serverId != null &&
            agent != null && paneNow.status != Status.WORKING && (paneNow.scrollOffset ?: 0) == 0) {
            // 2.2.1: any agent whose recent read shows an informational panel gets the guarded read too.
            val anyAgent = com.billmongan.herdrdroid.herdr.usageScreenShown(agent, recent)
            quietly { h -> if (h === client) h.readUsageOverlay(paneId, agent, anyAgent) else null }
                ?.let { OpenUsage(serverId, paneId, visit, client, agent, it, client.connectionIdentity) }
        } else null
        if (!isOpen()) return
        val paneStatus = terminalRead?.status ?: pane(paneId)?.status
        val blocked = paneStatus == Status.NEEDS_YOU
        val version = versionOf(paneId)
        val preview = if (terminalRead != null) terminalRead.prompt else detectPrompt(recent, blocked, agent, version)
        fun canUpgrade() = foreground && isOpen() && cardOwner != null &&
            cardOwner.client.backend == Backend.TUI && cardOwner.isCurrent(cardOwner.client) &&
            pane(paneId)?.scrollOffset == 0
        // A nonempty recent capture can omit the entire dialog or just its choices
        // while status still says Working. Probe only the selected, live-bottom viewport.
        val missingCodexCard = agent == "codex" && paneStatus == Status.WORKING && preview?.choices.isNullOrEmpty()
        val recentClippedDialog = isClippedDialogViewport(recent, agent)
        val recentClaudeControl = preview?.claudeModelControl == true || preview?.claudeExitControl == true
        val recentAgyFiles = preview?.agyFileAccess == true
        val recentCodexCard = agent == "codex" && preview != null && client?.backend == Backend.TUI
        val recentCodexQuestion = recentCodexCard && preview?.codexQuestion == true
        val recentCodexHooks = agent == "codex" && client?.backend == Backend.TUI &&
            (preview?.codexHooksReview == true || paneTextPane == paneId &&
                detectPrompt(paneText, blocked, agent, version)?.codexHooksReview == true)
        // A blank screen on opening is not a previously shown card, even when Codex is blocked.
        val shownCodexCard = recentCodexCard && paneTextPane == paneId && paneText.isNotBlank() &&
            detectPrompt(paneText, blocked, agent, version) != null
        val requireCodexApprovalIdentity = (missingCodexCard && preview?.terminalReview != true) || recentCodexQuestion
        val unfinishedChoicePreview = agent in setOf("claude", "agy", "grok") &&
            paneStatus == Status.WORKING && preview?.choices.isNullOrEmpty()
        val verifyOpenCode = isOpenCode(agent) && client?.backend == Backend.TUI &&
            (blocked || paneStatus == Status.WORKING || preview != null || openCodeBackgroundDrawer(agent, recent))
        // 2.2.15: any Vibe card too (its model picker may be read as idle): Vibe shows the row Enter picks only in reverse video.
        val verifyVibeRelease = agent == "vibe" && (preview?.vibeRelease == true || blocked || preview?.choices?.isNotEmpty() == true)
        val verifyHermesUsage = agent == "hermes"
        val verifyPi = paneNow != null && requiresLivePiQuestion(paneNow)
        // 2.2.8 (the user: "the remote Claude session failed to render a question ... make that more robust"): a
        // question the recent read shows but whose dialog that read can't prove (its top, or rows above it,
        // in the scrollback) is read again from the live screen, which shows the dialog alone.
        val unprovenPreview = blocked && preview != null && preview.choices.isNotEmpty() && !preview.terminalReview &&
            !com.billmongan.herdrdroid.herdr.questionRead(recent, preview.forCard(), agent, version, blocked).topped
        if (unprovenPreview) com.billmongan.herdrdroid.diag.DiagLog.log("prompt",
            "$paneId: the recent read's dialog isn't proven (${preview!!.choices.size} choice(s)); reading the live screen")
        val recentClaudeAsk = agent.equals("claude", true) && preview?.claudeAsk == true
        val verifyClaudeAsk = recentClaudeAsk || agent.equals("claude", true) && blocked
        val hasCachedTallScan = agent.equals("claude", true) && serverId != null &&
            tallAskScans["$serverId|$paneId"]?.occupant == cardOwner?.pane?.let { Occupant.of(it) }
        val readLive = forceLive || verifyOpenCode || verifyVibeRelease || verifyHermesUsage || verifyPi ||
            verifyClaudeAsk || recentClaudeControl || recentCodexQuestion || recentCodexHooks || shownCodexCard ||
            missingCodexCard || unfinishedChoicePreview || unprovenPreview || hasCachedTallScan || recentAgyFiles ||
            recentClippedDialog || preview?.terminalReview == true || preview?.topOffScreen == true ||
            (blocked && preview?.choices.isNullOrEmpty())
        // Claude can draw AskUserQuestion before Herdr reports a wait or includes the dialog in recent output.
        val probeClaudeAsk = !readLive && !locked && agent.equals("claude", true)
        /** The pane record read with the live screen (2.3.0), so the occupant check needs no second round trip. */
        var livePane: Pane? = null
        val liveViewport = terminalRead?.raw ?: if (liveUsage == null && (readLive || probeClaudeAsk) && canUpgrade()) {
            val owner = checkNotNull(cardOwner)
            quietly { h ->
                if (h !== owner.client) return@quietly null
                if ((verifyVibeRelease || verifyHermesUsage || verifyPi || recentCodexHooks || recentAgyFiles) && (!com.billmongan.herdrdroid.herdr.hasStableOccupant(owner.pane) ||
                        h.cardPane(paneId, owner.connection)?.sameCardOccupant(owner.pane) != true || !canUpgrade())) return@quietly null
                // 2.3.0: the screen and its pane record in one round trip, screen first. A pane reused between the
                // two fails sameCardOccupant and the caller falls back to the two separate reads of before.
                val combined = h.readScreenThenPane(paneId, owner.connection, owner.pane)
                if (combined != null) {
                    livePane = combined.second
                    combined.first
                } else {
                    // 2.2.8: a far server (a cloud host) can take more than a second to answer.
                    val viewport = h.readStyledViewport(paneId, owner.connection, timeoutSeconds = 3)
                    if ((recentCodexHooks || recentAgyFiles) && h.cardPane(paneId, owner.connection)?.sameCardOccupant(owner.pane) != true)
                        return@quietly null
                    viewport
                }
            }
                ?.takeIf { canUpgrade() && !it.isBlank() }
        } else null
        val liveCard = liveViewport?.let { com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(com.billmongan.herdrdroid.herdr.stripUntrustedAnsi(it)) }
        val liveStyled = liveViewport?.let { com.billmongan.herdrdroid.herdr.sanitizeStyledLivePaneText(it) }
        if (!isOpen()) return
        val parsedLive = if (terminalRead != null) terminalRead.prompt else liveCard?.let {
            if (verifyPi) activePiQuestion(it, version)
            else detectPrompt(
                when {
                    agent.equals("claude", true) && liveStyled != null -> liveStyled
                    isOpenCode(agent) && liveViewport != null -> liveViewport
                    // 2.2.15: Vibe's highlight is only its reverse video ([vibeStyledSelection]); its "›" marks the current model.
                    agent == "vibe" && liveViewport != null -> com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(liveViewport)
                    else -> it
                },
                pane(paneId)?.status == Status.NEEDS_YOU,
                agent,
                version,
            )
        }
        val clippedClaudeAsk = agent.equals("claude", true) && liveCard != null &&
            com.billmongan.herdrdroid.herdr.claudeClippedAskReview(liveCard) != null
        val proveClaudeViewport = if (probeClaudeAsk) parsedLive?.claudeAsk == true || clippedClaudeAsk
            else recentClaudeAsk && preview?.choices?.isNotEmpty() == true &&
                parsedLive?.claudeAsk != true && !clippedClaudeAsk
        val checkedClaudeViewport = liveCard != null && proveClaudeViewport && cardOwner != null &&
            (livePane?.sameCardOccupant(cardOwner.pane) == true ||
                quietly { h -> h.cardPane(paneId, cardOwner.connection)?.sameCardOccupant(cardOwner.pane) } == true) &&
            canUpgrade()
        val liveCandidate = parsedLive.takeIf { !probeClaudeAsk || checkedClaudeViewport }
        fun nativeReview(text: String): Boolean = when (agent?.lowercase()) {
            "agy" -> com.billmongan.herdrdroid.herdr.agySubagentQuestion(text) != null ||
                com.billmongan.herdrdroid.herdr.agySubagentApproval(text)?.terminalReview == true ||
                com.billmongan.herdrdroid.herdr.agyClippedShellCommand(text) != null ||
                com.billmongan.herdrdroid.herdr.agyFileAccess(text)?.terminalReview == true
            "grok" -> com.billmongan.herdrdroid.herdr.grokPrivacyOverlay(text) != null
            else -> false
        }
        val recentNativeReview = nativeReview(recent)
        val liveNativeReview = liveCard?.let(::nativeReview) == true
        val livePrompt = liveCandidate?.takeIf {
            verifyOpenCode || verifyVibeRelease || it.codexQuestion || it.hermesTypedClarify || liveNativeReview ||
                (it.choices.isNotEmpty() && !it.terminalReview && (!requireCodexApprovalIdentity || it.approvalIdentity != null)) ||
                ((requireCodexApprovalIdentity || verifyHermesUsage || agent.equals("claude", true)) && it.terminalReview)
        }
        val liveReport = verifyHermesUsage && liveCard != null && hermesUsageEnd(liveCard) != null
        val recentReport = verifyHermesUsage && hermesUsageEnd(recent) != null
        val verifiedUsage = liveCard?.takeIf { verifyHermesUsage && livePrompt == null &&
            detectPrompt(it, false, "hermes", version) == null }?.let { live ->
            val ready = emptyHermesUsageComposer(live)
            val owner = checkNotNull(cardOwner)
            // Only a previously verified live report can explain a composer-only redraw.
            // Once native status catches up and the report scrolls away, drop that context.
            val continued = (blocked || recentReport) && currentHermesUsage(owner.pane) != null
            if (liveReport || continued && ready) HermesUsageRead(owner, ready) else null
        }
        val recentClarify = preview?.hermesClarify == true
        val requiresLive = terminalRead != null || verifyOpenCode || verifyVibeRelease || recentClaudeControl || recentClarify || recentCodexQuestion || recentCodexHooks || recentAgyFiles || verifyPi
        val codexQuestionCleared = liveCard != null && liveCandidate == null && (recentCodexQuestion || recentCodexHooks ||
            agent == "codex" && com.billmongan.herdrdroid.herdr.hasCodexInputActivity(liveCard))
        // 2.2.8 (Codex's review 1): once the live screen was read for an unproven recent dialog, that read is
        // the card, a closed dialog included: the stale recent dialog never goes on to be confirmed.
        val unprovenAnswered = unprovenPreview && liveCard != null
        val staleClaudeAsk = recentClaudeAsk && checkedClaudeViewport
        if (unprovenAnswered && livePrompt == null) com.billmongan.herdrdroid.diag.DiagLog.log("prompt",
            "$paneId: the live screen shows no dialog; the recent read's is not used")
        val recentClippedClaudeAsk = agent.equals("claude", true) && preview?.terminalReview == true &&
            com.billmongan.herdrdroid.herdr.claudeClippedAskReview(recent) != null
        val liveClippedDialog = liveViewport != null && (!probeClaudeAsk || liveCandidate != null) &&
            isClippedDialogViewport(liveViewport, agent) &&
            (liveCandidate == null || liveCandidate.terminalReview || liveCandidate.topOffScreen)
        val longAsk = agent == "claude" && liveCard != null && com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.needsLog(liveCard)
        val history = longAsk && com.billmongan.herdrdroid.herdr.claudeAskRevealKey(liveCard.orEmpty()) == null &&
            pendingClaudeAsk(serverId, paneId) == null
        val nativeClaudeTall = history || !longAsk && agent == "claude" && (
            (liveCandidate != null && liveCandidate.topOffScreen && (liveCandidate.choices.isNotEmpty() || liveCandidate.claudeAsk || liveCard?.let {
                com.billmongan.herdrdroid.herdr.claudeClippedAskReview(it)
            } != null)) ||
            (liveCard != null && com.billmongan.herdrdroid.herdr.claudeTallAskNeedsRecovery(liveCard, liveCandidate))
        )
        val cachedTall = if (longAsk && !history || liveCandidate?.claudeExitControl == true) null
            else cachedTallClaudeAsk(serverId, cardOwner?.pane, liveViewport)
        val useLive = liveCard != null && (longAsk || staleClaudeAsk || nativeClaudeTall || (forceLive && liveCandidate != null) || terminalRead != null || cachedTall != null || liveClippedDialog || recentClippedDialog || recentAgyFiles || verifyVibeRelease || livePrompt != null || recentNativeReview || recentClaudeControl || recentClippedClaudeAsk || preview?.topOffScreen == true || unprovenAnswered || verifyPi && preview != null || liveReport || recentReport || verifiedUsage != null || recentClarify || codexQuestionCleared || verifyOpenCode &&
            (blocked || preview != null || openCodeBackgroundDrawer(agent, recent) || openCodeBackgroundDrawer(agent, liveCard)))
        val clippedCard = if (!longAsk && liveCandidate?.claudeExitControl != true && (liveClippedDialog || (forceLive && (liveCandidate == null || liveCandidate.terminalReview || liveCandidate.topOffScreen))) && liveViewport != null && cardOwner != null && !nativeClaudeTall && cachedTall == null) {
            quietly { h ->
                if (h !== cardOwner.client || !canUpgrade()) null
                else recoverClippedCard(h, cardOwner.pane, cardOwner.connection, liveViewport, agent,
                    blocked, version, ::canUpgrade)
            }
        } else null
        val codexSteeringProven = liveViewport != null && missingCodexCard && liveCandidate == null &&
            com.billmongan.herdrdroid.herdr.codexSteeringReady(liveViewport)
        val shownText = if (useLive || codexSteeringProven) checkNotNull(liveCard) else recent
        val autoScanOpenPane = (screen as? Screen.Agent)?.paneId == paneId &&
            foreground && !locked &&
            paneStatus != Status.WORKING &&
            paneNow?.backgroundBusy != true &&
            !answerInFlight(paneId)
        val recoveredTall = when {
            cachedTall != null -> RecoveredTallAsk(cachedTall.first, cachedTall.second, liveViewport ?: "")
            // 2.2.12 crash fix: like every other remote read here, the recovery runs in quietly, so a
            // read that times out (exit -2) or a dropped link falls back to the shown text instead of
            // escaping readPane and AgentScreen's read loop. That path is the likely cause of the
            // crash at launch (found by reading the code; no device trace).
            useLive && nativeClaudeTall && liveViewport != null && cardOwner != null && serverId != null ->
                quietly { h ->
                    if (h !== cardOwner.client) null
                    else recoverTallClaudeAsk(
                        h = cardOwner.client,
                        connection = cardOwner.connection,
                        serverId = serverId,
                        pane = cardOwner.pane,
                        liveViewport = liveViewport,
                        shownText = shownText,
                        blocked = blocked,
                        version = version,
                        allowArrowScan = !longAsk && autoScanOpenPane,
                        stillCurrent = { canUpgrade() },
                    )
                } ?: RecoveredTallAsk(shownText, null, liveViewport)
            else -> RecoveredTallAsk(shownText, null, liveViewport ?: "")
        }
        val text = recoveredTall.plain
        val recoveredStyled = recoveredTall.styled
        if (text != shownText && !canUpgrade()) return
        if (!isOpen()) return
        // 2.2.0: the first reads after a switch are held until they settle (two identical reads, or
        // a read that must show at once); the last good view stays up meanwhile. See [SettleGate].
        val urgent = com.billmongan.herdrdroid.herdr.urgentRead(
            needsYou = blocked,
            working = paneStatus == Status.WORKING || paneNow?.backgroundBusy == true,
            // 2.2.2: and a card read with the pane's shown status (Hermes's gateway wait), as the screen reads it.
            question = preview != null || livePrompt != null || cardParse(paneId, text) != null,
            error = paneNow != null && com.billmongan.herdrdroid.herdr.agentErrorNotice(text, agent, paneNow.agentName) != null,
            // A draft typed at the computer has its own card (2.1.0), never held either.
            dialog = useLive || liveUsage != null || verifiedUsage != null || com.billmongan.herdrdroid.herdr.showsQuestionDialog(text) ||
                !com.billmongan.herdrdroid.herdr.inputLineOf(text, agent).isNullOrEmpty() ||
                com.billmongan.herdrdroid.herdr.composerDraftOf(text, agent) != null,
        )
        val verdict = settleGate.offer(settleKey(serverId, paneId, visit), text, urgent)
        if (verdict.why == com.billmongan.herdrdroid.herdr.SettleGate.Why.CAPPED)
            com.billmongan.herdrdroid.diag.DiagLog.log("read", "$paneId: the screen kept changing over ${verdict.reads} reads; showing the newest")
        else if (verdict.why != null && verdict.reads > 1)
            com.billmongan.herdrdroid.diag.DiagLog.log("read", "$paneId: view settled after ${verdict.reads} reads (${verdict.why.name.lowercase()})")
        paneViewSettled = verdict.show
        // Model labels can update while the conversation text is still settling.
        cardOwner?.takeIf { it.isCurrent(it.client) && it.pane.scrollOffset == 0 }?.let {
            recordModelFooterForPaneRead(it.server, it.pane, text, modelSequence)
        }
        // 2.1.5: a cross-server frame the agent rendered in this chat becomes a card; nothing is sent.
        // A card, so never held by the settle gate (2.2.0).
        noteCrossServerFrames(cardOwner, recent)
        notePaneReadFrames(cardOwner, recent)
        if (!verdict.show) {
            codexSteeringTarget = null
            return
        }
        noteSettledScreen(serverId, paneId, text)
        lastAppliedPaneRead = attempt
        paneReader.openRead["$serverId|$paneId"] = started
        paneReadsApplied++
        openingPanePreview = null
        paneReadProblem = null
        openUsage = liveUsage
        noteSeenBtwImpl(serverId, paneId, liveUsage)
        // 2.2.1: a panel already open when you open the pane is closed; one you open from here stays.
        if (panelVisitsRead.size > 256) { panelVisitsRead.clear(); panelOpenCloses.clear() }
        if (panelVisitsRead.add("$serverId/$paneId/$visit")) liveUsage?.let { closePanelOnOpen(it) }
        noteInputLineForPaneRead(paneId, text)
        clippedCardRead = clippedCard?.let { card -> cardOwner?.let { ClippedCardRead(it, text, card) } }
        styledCardRead = when {
            agent.equals("claude", true) && cardOwner != null && recoveredStyled != null ->
                StyledCardRead(cardOwner, text, recoveredStyled)
            agent.equals("claude", true) && useLive && text == liveCard && liveStyled != null && cardOwner != null ->
                StyledCardRead(cardOwner, text, liveStyled)
            useLive && isOpenCode(agent) && cardOwner != null && liveViewport != null && text == liveCard ->
                StyledCardRead(cardOwner, text, liveViewport)
            // 2.2.15: the Chat card's blue row is the row Vibe's reverse video highlights, as its answer keys are.
            useLive && agent == "vibe" && cardOwner != null && liveViewport != null && text == liveCard ->
                StyledCardRead(cardOwner, text, com.billmongan.herdrdroid.herdr.sanitizeLivePaneText(liveViewport))
            else -> null
        }
        recordPaneRead(text, paneId, liveViewport ?: text)
        paneTextTarget = cardOwner?.takeIf { it.isCurrent(it.client) && (!requiresLive || useLive) && (!verifyPi || livePrompt != null) }
        codexSteeringTarget = paneTextTarget?.takeIf { codexSteeringProven }
        codexActivityTarget = paneTextTarget?.takeIf {
            codexQuestionCleared && useLive &&
                (com.billmongan.herdrdroid.herdr.hasCodexInputActivity(text) || codexHooksBrowserPassive(text))
        }
        piLiveQuestion = livePrompt?.takeIf { verifyPi && paneTextTarget != null }
        openCodeComposerTarget = paneTextTarget?.takeIf { useLive && verifyOpenCode && openCodeEmptyComposer(text) }
        hermesUsageRead = verifiedUsage

        if (terminalRead != null) applyTerminalQuestionStatus(checkNotNull(terminalWatch), terminalRead)
        val status = terminalRead?.status ?: panes.firstOrNull { it.id == paneId }?.status
        val p = when {
            clippedCard != null -> clippedCard
            terminalRead != null -> terminalRead.prompt
            useLive -> livePrompt
            requiresLive -> null // Recent output does not establish that this card is current.
            (status == Status.NEEDS_YOU) == blocked && pane(paneId)?.agent == agent && versionOf(paneId) == version -> preview
            else -> detectPrompt(text, status == Status.NEEDS_YOU, pane(paneId)?.agent, versionOf(paneId))
        }
        autoShowFullCommand(serverId.orEmpty(), paneId, p, cardOwner)
        autoRevealVibe(serverId.orEmpty(), paneId, p, cardOwner, text)
        if (p != null) autoOpenCodexQueued(cardOwner, p, text)
        if (p?.ompPart == true) autoReadOmpAsk(cardOwner, p) { (screen as? Screen.Agent)?.paneId == paneId }
        // 2.2.2: a card shows once the reads confirm it; only then is it recorded.
        if (agent == "claude" && serverId != null && (text.isNotBlank() || status != Status.NEEDS_YOU)) trackClaudeAsk(serverId, paneId,
            longAsk || com.billmongan.herdrdroid.herdr.ClaudeCompactAsk.needsLog(text), p, text)
        val (cardParsed, cardShows) = offerQuestionRead(serverId, paneId, text, submissionAtStart = submissionAtStart)
        rememberOpenCard(serverId, paneId, cardParsed, cardShows, text)
        if (cardShows != com.billmongan.herdrdroid.herdr.CardShows.READING)
            invalidateCarry(serverId, paneId, cardParsed, fromQuestions = false)
        if (cardShows == com.billmongan.herdrdroid.herdr.CardShows.CARD || cardShows == com.billmongan.herdrdroid.herdr.CardShows.NONE)
            current?.id?.let { sid -> observeQuestion(sid, paneId, cardParsed, status, pane(paneId)?.agentName, text,
                verifiedGone = terminalRead != null && terminalRead.prompt == null) }
        else com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "$paneId: question card not confirmed yet", serverId)
        val dialog = com.billmongan.herdrdroid.herdr.showsQuestionDialog(text)
        val sig = if (p == null && !dialog) "none" else
            "dialog ${if (dialog) "open" else "not seen"}, herdr ${status?.name?.lowercase()}, " +
                (p?.let { "${it.choices.size} choice(s), question ${it.question.length} chars${if (it.question.endsWith("?")) " ending in ?" else ""}" } ?: "no card")
        val sigKey = "$serverId|$paneId"
        if (lastPromptSig[sigKey] != sig) {
            if (p != null) com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "$paneId: card read in ${android.os.SystemClock.elapsedRealtime() - started} ms", serverId)
            lastPromptSig[sigKey] = sig
            if (sig != "none" || p == null && lastPromptSig.containsKey(sigKey)) com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "$paneId: $sig", serverId)
        }
        readPaneDraft(paneId, text, p, cardOwner) {
            attempt == lastAppliedPaneRead && current?.id == serverId && herdr === client &&
                paneVisit == visit && (screen as? Screen.Agent)?.paneId == paneId
        }
        if (codexSteeringProven && queued.any { it.paneId == paneId && it.steerWhenReady }) queuePass(steerPane = paneId)
        // Once both native reads have caught up, ordinary polling no longer needs to
        // distinguish the answered prompt from the stale blocked state.
        if (terminalRead != null && terminalRead.prompt == null && terminalRead.live.status != Status.NEEDS_YOU &&
            pane(paneId)?.status != Status.NEEDS_YOU && terminalAnswerWatch(paneId) === terminalWatch &&
            lastAppliedPaneRead == attempt) terminalAnswerWatch = null
    }
}

/**
 * The draft card (2.1.0): only when the screen just read shows text in the agent's input box is
 * the live viewport read with its styles, so a placeholder is never shown as a draft. Nothing is
 * read or shown otherwise. An unchanged draft can qualify for a guarded Enter after the quiet period.
 */
private suspend fun AppViewModel.readPaneDraft(paneId: String, text: String, question: Prompt?, owner: CardTarget?, stillShown: () -> Boolean) {
    val now = pane(paneId)
    val agent = now?.agent
    val stuckDraftOnScreen = agent != null && question == null &&
        com.billmongan.herdrdroid.herdr.isStuckComposerDraft(text, agent)
    val eligible = owner != null && foreground && !locked && owner.client.backend == Backend.TUI &&
        owner.isCurrent(owner.client) && question == null && agent != null &&
        (now.status != Status.NEEDS_YOU || stuckDraftOnScreen) &&
        // 2.1.5: a usage panel drawn where the box is (Kiro's /usage) is not text typed at the computer.
        !usageDialogShown(agent, text) &&
        (now.scrollOffset ?: 0) == 0 && (stuckDraftOnScreen ||
            !com.billmongan.herdrdroid.herdr.inputLineOf(text, agent).isNullOrEmpty() ||
            com.billmongan.herdrdroid.herdr.paneDraftOf(text, agent) != null)
    if (!eligible) {
        if (stillShown()) {
            val previous = paneDraft
            // 2.3.0: an empty box under a stale blocked status is not a question, so a draft that has left it goes.
            val waitingQuestion = question != null || (now?.status == Status.NEEDS_YOU && !stuckDraftOnScreen &&
                !com.billmongan.herdrdroid.herdr.isStaleBlockedStatus(agent, now.status, text))
            // A question can cover a draft already verified in this same visit. Keep its
            // existence for the disabled chat card only until we can read the composer again.
            val heldByQuestion = waitingQuestion && owner != null && previous != null &&
                owner.isCurrent(owner.client) && owner.client === previous.target.client &&
                owner.connection === previous.target.connection && owner.visit == previous.target.visit &&
                owner.pane.sameCardOccupant(previous.target.pane)
            paneDraft = if (heldByQuestion) previous!!.copy(heldByQuestion = true) else null
            if (paneReadProblem == null && paneId in paneDrafts &&
                (!waitingQuestion || question != null || (now?.status == Status.NEEDS_YOU && !stuckDraftOnScreen))
            ) {
                paneDrafts = paneDrafts - paneId
                current?.id?.let { sid -> serverPaneDrafts = serverPaneDrafts + (sid to paneDrafts) }
            }
            draftReadFor = null
        }
        return
    }
    val o = checkNotNull(owner)
    val plain = com.billmongan.herdrdroid.herdr.paneDraftOf(text, agent)?.text
        ?: com.billmongan.herdrdroid.herdr.inputLineOf(text, agent)
    val cursor = text.lines().lastOrNull { '█' in it || '▏' in it }?.let { it.indexOfLast { c -> c == '█' || c == '▏' } }
    val key = listOf(paneId, plain, Occupant.of(o.pane), o.visit, o.connection, now.status, cursor)
    if (key != draftReadFor || composerDraft(paneId).isNotBlank() || !stuckDrafts.on)
        stuckDraftSince = android.os.SystemClock.elapsedRealtime()
    // 2.2.20: a "typed as plain text" verdict is never reused: the same words can be a real paste now (its styles are not in the key).
    if (key == draftReadFor && paneDraft?.literalLabel != true) {
        // Same plain line, occupant and status: the last verdict stands (a draft keeps its card).
        if (paneDraftShown?.target?.pane?.id != paneId && paneDraftShown != null) paneDraft = null
        paneDraft?.takeIf { it.target.pane.id == paneId }?.let { sendStuckDraft(paneId, it) }
        return
    }
    val live = quietly { h -> if (h === o.client) h.readStyledViewport(paneId, o.connection, timeoutSeconds = 2) else null }
    if (!stillShown()) return
    val draft = live?.takeIf { o.isCurrent(o.client) && detectPrompt(forPhone(it), false, agent, versionOf(paneId)) == null }
        ?.let { com.billmongan.herdrdroid.herdr.stuckComposerDraft(it, agent) ?: com.billmongan.herdrdroid.herdr.paneDraftOf(it, agent) }
    // A failed read is not a verdict: read again next time. A shown draft stays, but "typed as plain text" is not kept on it.
    draftReadFor = key.takeIf { live != null }
    if (live == null && paneDraft?.literalLabel == true && paneDraft?.target?.pane?.id == paneId) {
        paneDraft = paneDraft?.copy(literalLabel = false)
        return
    }
    if (live != null) {
        val nextSet = if (draft != null) paneDrafts + paneId else paneDrafts - paneId
        if (nextSet != paneDrafts) {
            paneDrafts = nextSet
            current?.id?.let { sid -> serverPaneDrafts = serverPaneDrafts + (sid to nextSet) }
        }
    }
    paneDraft = draft?.let {
        val staleBlocked = com.billmongan.herdrdroid.herdr.isStaleBlockedStatus(agent, now.status, live)
        val statusAllowsAction = now.status != Status.NEEDS_YOU || staleBlocked
        val effectiveDraftStatus = if (staleBlocked) Status.IDLE else now.status
        val shown = PaneDraftShown(o, it.text, statusAllowsAction && it.bounded && com.billmongan.herdrdroid.herdr.hasStableOccupant(o.pane),
            // A suggestion list may be in the box's buffer: no Clear either.
            // 2.2.8: per agent's clear key (Backspace, or Ctrl+U on a one-row draft).
            statusAllowsAction && o.client.backend == Backend.TUI && com.billmongan.herdrdroid.herdr.clearableDraft(agent, it),
            com.billmongan.herdrdroid.herdr.draftSendBlock(it, effectiveDraftStatus, now.agentName),
            literalLabel = it.literalLabel, automaticNotice = it.automaticNotice,
            partial = it.partial)
        sendStuckDraft(paneId, shown)
        paneDraft?.takeIf { d -> d == shown } ?: shown
    }
}

internal fun AppViewModel.sendPaneDraftImpl(shown: PaneDraftShown) = paneDraftAct(shown, clear = false)

/**
 * 2.3.6 C: sends a draft that has sat unchanged for [STUCK_DRAFT_QUIET_MS], so text typed at the computer is not
 * left hanging. Never fires while anything on screen could take the Enter instead: a question, approval, picker,
 * password, code or shell prompt, a usage panel, a scrolled-back screen, another agent in the pane, or a command
 * ([draftSendBlock]); never on placeholder text (there is no draft to send); and only once per exact text, so a
 * second round does not send it again. It goes through the same guarded Enter as a tap.
 */
private suspend fun AppViewModel.sendStuckDraft(paneId: String, shown: PaneDraftShown) {
    val lane = shown.target.server to paneId
    if (!shown.actionable || shown.heldByQuestion || !stuckDrafts.on || composerDraft(paneId).isNotBlank() || lane in draftActions || draftWatchJobs[lane]?.isActive == true) return
    if (android.os.SystemClock.elapsedRealtime() - stuckDraftSince < STUCK_DRAFT_QUIET_MS) return
    val target = draftTargetNow(shown.target) ?: return
    val h = herdr ?: return
    if (!watchAllowed(h)) return
    val live = quietly { if (it === h) it.readStyledViewport(paneId, target.connection, timeoutSeconds = 2) else null } ?: return
    val pane = quietly { if (it === h) it.cardPane(paneId, target.connection) else null } ?: return
    if ((pane.scrollOffset ?: 0) != 0 || !sameKeyOccupant(target.pane, pane)) return
    val prompt = detectPrompt(forPhone(live), pane.status == Status.NEEDS_YOU, pane.agent, versionOf(paneId))
    if (pane.agent == null || com.billmongan.herdrdroid.herdr.harnessSuggestionShown(live, pane.agent) ||
        com.billmongan.herdrdroid.herdr.loginForCard(pane.agent, live, false) != null) return
    if (prompt != null || hasRealDialogSignal(live, pane.agent) || dismissibleUsageFrame(pane.agent, live) != null) return
    val draft = paneDraftOf(live, pane.agent) ?: return
    if (!draft.bounded || !sameShownDraft(shown.text, draft.text)) return
    if (draftSendBlock(draft, effectiveStuckStatus(pane, live), pane.agentName) != null) return
    if (pane.status == Status.WORKING || !stuckDrafts.on || composerDraft(paneId).isNotBlank() || !target.isCurrent(h)) return
    // Sent once: the marker is taken before the send, so a round that races it never sends twice.
    if (stuckDraftSent.putIfAbsent((shown.target.server to paneId) to shown.text, true) != null) return
    DiagLog.log("draft", "$paneId: sent a stuck draft of ${shown.text.length} chars", shown.target.server)
    paneDraftAct(shown.copy(target = target), clear = false, automatic = true)
}

/** A raw blocked status left over by the server counts as idle here, as it does on Send draft. */
private fun effectiveStuckStatus(pane: Pane, live: String): Status =
    if (com.billmongan.herdrdroid.herdr.isStaleBlockedStatus(pane.agent, pane.status, live)) Status.IDLE else pane.status

/**
 * 2.3.6 (hd236-drafts A): what the pane's draft card says while the app waits to see whether a Send
 * draft went. The chat's own log decides for an agent that has one; a box read empty alone is not proof.
 */
internal const val DRAFT_CHECKING_MS = 30_000L
internal const val DRAFT_RECHECK_MS = 5_000L

/** The card's honest line when neither the log nor the box proved a Send draft went (2.3.6 A). */
internal const val UNCONFIRMED_DRAFT = "Couldn't confirm it went. The input box may still hold the draft."

/** The draft card's own line while the app looks for a Send draft in the agent's log (2.3.6 A). */
internal data class DraftWatch(val text: String, val sends: Int)

/** What one watch ended in (2.3.6 A); the card's last line comes from this, never from a half state. */
private enum class WatchEnd { LOGGED, EMPTY_BOX, UNKNOWN }

/**
 * Watches one Send draft after its Enter (2.3.6 A). For an agent with a chat log, the log decides, and only a
 * message added since the Enter counts: the count before it is the baseline, so the same words sent earlier
 * (an hour ago, by hand) are never read as this send. A box that reads empty alone is not proof, but neither is
 * it a failure: the draft left and the log can be seconds late, so the look goes on until [DRAFT_CHECKING_MS]
 * and an agent with no readable log ends honestly at "Sent: its input box is empty." While the log lacks the
 * new message, the box still holds exactly the same words and no question, approval, menu or picker is there,
 * Enter goes again every [DRAFT_RECHECK_MS]. It never presses on an empty box, and an open dialog or a moved
 * box only stops the pressing, not the looking.
 */
private suspend fun AppViewModel.draftLogCount(target: CardTarget, text: String): Int? {
    val log = quietly { h ->
        if (h === target.client) h.transcript(paneForLogRead(target.pane), "", transcriptScript) else null
    }?.takeIf { it.ok } ?: return null
    return com.billmongan.herdrdroid.herdr.logSends(
        com.billmongan.herdrdroid.transcript.Transcript.merge(emptyList(), log.items, true), text)
}

private fun AppViewModel.watchDraftSend(target: CardTarget, text: String, baseline: Int?, automatic: Boolean) {
    val lane = target.server to target.pane.id
    if (probePane(target.server, lane.second)) return
    draftWatches = draftWatches + (lane to DraftWatch("Sending. Looking for it in ${target.pane.agentName}'s chat.", 0))
    val job = viewModelScope.launch {
        val began = android.os.SystemClock.elapsedRealtime()
        var end = WatchEnd.UNKNOWN
        var added = 0
        while (android.os.SystemClock.elapsedRealtime() - began < DRAFT_CHECKING_MS) {
            delay(DRAFT_RECHECK_MS)
            val h = herdr ?: continue
            if (!watchAllowed(h)) continue
            val current = draftTargetNow(target) ?: break
            val screenRead = async { quietly { c ->
                if (c === h) c.readStyledViewport(lane.second, current.connection, timeoutSeconds = 3) else null
            } }
            val count = baseline?.let { draftLogCount(current, text) }
            val screen = screenRead.await()
            if (!current.isCurrent(h)) break
            if (baseline != null && count != null && count > baseline) {
                added = count - baseline
                end = WatchEnd.LOGGED
                break
            }
            if (screen == null) continue
            if (paneBoxEmpty(screen, current.pane.agent, display = true)) {
                if (baseline != null) continue
                end = WatchEnd.EMPTY_BOX
                break
            }
            if (automatic || count == null || android.os.SystemClock.elapsedRealtime() - began >= DRAFT_CHECKING_MS) continue
            val agent = current.pane.agent
            if (detectPrompt(forPhone(screen), false, agent) != null || hasRealDialogSignal(screen, agent) ||
                dismissibleUsageFrame(agent, screen) != null) continue
            val draft = paneDraftOf(screen, agent) ?: continue
            if (!draft.bounded || draft.menu || !sameShownDraft(text, draft.text) ||
                com.billmongan.herdrdroid.herdr.harnessSuggestionShown(screen, agent) ||
                com.billmongan.herdrdroid.herdr.loginForCard(agent, screen, false) != null) continue
            if (effectiveStuckStatus(current.pane, screen) !in listOf(Status.IDLE, Status.DONE)) continue
            fun allowed() = watchAllowed(h) && current.isCurrent(h) && lane !in draftActions &&
                android.os.SystemClock.elapsedRealtime() - began < DRAFT_CHECKING_MS
            val port = lostEnterPort(current.server, current.pane, h, current.connection, ::allowed)
            paneDraftAction.sendOnTap(current.server, current.pane, text, ::allowed, port, watchInBackground = true)
        }
        val line = when (end) {
            WatchEnd.LOGGED -> "Sent. ${target.pane.agentName} has it."
            WatchEnd.EMPTY_BOX -> "Sent: ${target.pane.agentName}'s input box is empty."
            WatchEnd.UNKNOWN -> UNCONFIRMED_DRAFT
        }
        draftWatches = draftWatches + (lane to DraftWatch(line, added))
        if (end != WatchEnd.UNKNOWN) {
            delay(5_000)
            draftWatches = draftWatches - lane
        }
    }
    draftWatchJobs[lane] = job
    job.invokeOnCompletion { draftWatchJobs.remove(lane, job) }
}

/** 2.3.6 A: the app is here, unlocked and on the connection the watch read through. */
internal fun AppViewModel.watchAllowed(h: Herdr): Boolean =
    foreground && !locked && link == Link.CONNECTED && herdr === h && !linkDown

/** [onCleared] (2.2.18, Remove from Claude's queue) runs instead of the usual note when the box reads empty. */
internal fun AppViewModel.clearPaneDraftImpl(shown: PaneDraftShown, onCleared: (() -> Unit)? = null) = paneDraftAct(shown, clear = true, onCleared)

private fun AppViewModel.paneDraftAct(shown: PaneDraftShown, clear: Boolean, onCleared: (() -> Unit)? = null, automatic: Boolean = false) {
    // The card may have been redrawn since the tap; the action itself re-reads the pane and
    // acts only on the text that was shown.
    var target = shown.target
    val lane = target.server to target.pane.id
    // A second tap changes nothing: the first one is still being tried.
    if (lane in draftActions) return
    // Send checks the pane itself at the tap; only Clear depends on what the card's last read could tell.
    if (clear && (!shown.actionable || !shown.clearable)) return flash(DRAFT_NOT_OFFERED)
    draftWatchJobs.remove(lane)?.cancel()
    draftWatches = draftWatches - lane
    val agentName = target.pane.agentName
    val began = android.os.SystemClock.elapsedRealtime()
    draftActions = draftActions + (lane to if (clear) "clear" else "send")
    /** One try on [target]. True when it stopped only for something that passes by itself, with nothing typed. */
    suspend fun attempt(): Boolean {
        val target = target
        val h = target.client
        fun allowed() = !locked && foreground && link == Link.CONNECTED && herdr === h && target.isCurrent(h) &&
            (!automatic || stuckDrafts.on && composerDraft(lane.second).isBlank() &&
                android.os.SystemClock.elapsedRealtime() - stuckDraftSince >= STUCK_DRAFT_QUIET_MS)
        var baseline: Int? = null
        // Through [quietly], so a dropped link reconnects; a failed read is null, a failed write throws.
        val port = object : com.billmongan.herdrdroid.herdr.PaneDraftAction.Port {
            override suspend fun pane(id: String) = quietly { if (it === h) it.cardPane(id, target.connection) else null }
            override suspend fun viewport(id: String) =
                quietly { if (it === h) it.readStyledViewport(id, target.connection, timeoutSeconds = 3) else null }
            override suspend fun checkedKeys(id: String, keys: List<String>, viewport: String, permit: WritePermit): Boolean {
                if (!allowed()) return false
                if (automatic && (keys != listOf("enter") ||
                        com.billmongan.herdrdroid.herdr.loginForCard(target.pane.agent, viewport, false) != null)) return false
                if (!clear && keys == listOf("enter")) baseline = draftLogCount(target, shown.text)
                val bound = quietly { client ->
                    if (client === h) client.boundOccupant(id, target.connection) else null
                }?.takeIf { sameKeyOccupant(target.pane, it.first) && it.first.scrollOffset == 0 } ?: return false
                if (!allowed()) return false
                return h.sendCheckedDraftKeys(id, keys, viewport, bound.second, target.connection, permit,
                    requireBottom = automatic, agent = target.pane.agent,
                    automaticTab = if (automatic) target.pane.serverTabLabel ?: target.pane.tabLabel else null)
            }
            override fun linkLost(error: LinkDown) {
                if (herdr === h) this@paneDraftAct.linkLostForPaneRead(error)
            }
            override suspend fun pause(ms: Long) = delay(ms)
        }
        val refused = com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.REFUSED
        // A refusal before any key, and the computer's box check failing on a draft that reads the same (review r1 B1:
        // nothing was typed, so the next try re-checks everything).
        fun soft(o: com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome) = o == refused ||
            o == com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.CHANGED && paneDraftAction.lastChange[lane] == com.billmongan.herdrdroid.herdr.DRAFT_UNCHANGED
        val outcome = if (clear) paneDraftAction.clear(target.server, target.pane, shown.text, ::allowed, port)
            else paneDraftAction.sendOnTap(target.server, target.pane, shown.text, ::allowed, port, watchInBackground = true)
        com.billmongan.herdrdroid.diag.DiagLog.log("draft", "${target.pane.id}: ${if (clear) "clear" else "send"} ${outcome.name.lowercase()} (${shown.text.length} chars)", target.server)
        // Send says for itself why it stopped; every other result has the outcome's own words.
        // Taken out as it is read, so a closed pane leaves nothing behind.
        val said = paneDraftAction.stopNote.remove(lane)?.takeIf { !clear && outcome != com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.SENT }
            ?: com.billmongan.herdrdroid.herdr.draftOutcomeText(outcome, agentName, clear, paneDraftAction.lastChange[lane])
        // 2.2.32: with nothing typed, what passes by itself is waited out. Another session in the pane ends it.
        if (automatic && outcome != com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.SENT) {
            if (outcome != com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.UNCERTAIN)
                stuckDraftSent.remove(lane to shown.text)
            return false
        }
        if ((if (clear) soft(outcome) else lane in paneDraftAction.passing) && !draftSessionGone(target)) {
            waitWithDraft(lane, clear, if (clear) "$agentName isn't ready" else said, began)
            return true
        }
        when (outcome) {
            com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.SENT ->
                if (target.server == current?.id) watchDraftSend(target, shown.text, baseline, automatic)
            com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.CLEARED -> onCleared?.invoke() ?: flash(said)
            com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.UNCERTAIN,
            com.billmongan.herdrdroid.herdr.PaneDraftAction.Outcome.PARTIAL -> error = said
            else -> flash(if (draftSessionGone(target)) "${if (clear) "Not cleared" else "Not sent"}: another agent or session is in this pane now, so open its chat instead." else said)
        }
        if (target.isCurrent(h)) readPane(target.pane.id)
        return false
    }
    val job = viewModelScope.launch {
        try {
            while (attempt()) {
                // On today's connection, and only while the same session is in the pane.
                while (!draftSessionGone(target) && draftTargetNow(target) == null) waitWithDraft(lane, clear, "the app left this pane or lost the connection", began)
                draftTargetNow(target)?.let { target = it }
                draftActions = draftActions + (lane to DRAFT_WAITS)
            }
        } finally {
            draftActions = draftActions - lane
            draftReadFor = null
            if (lastWaitNote(lane)) dismissSendNotice(lane.second)
        }
    }
    paneDraftAction.waits[lane] = job
    job.invokeOnCompletion { paneDraftAction.waits.remove(lane, job) }
}

internal fun AppViewModel.codexActivityViewportImpl(paneId: String): String? =
    codexActivityTarget?.takeIf { target ->
        paneTextTarget === target && target.pane.id == paneId && paneTextPane == paneId &&
            paneReadProblem == null && pane(paneId)?.scrollOffset == 0 && target.isCurrent(target.client)
    }?.let { paneText }

private fun AppViewModel.cardStatus(pane: Pane): Status {
    val shown = shownStatus(pane)
    return if (shown == Status.NEEDS_YOU && (openCodeComposerIsCurrent(pane) || pane.id in paneDrafts)) Status.IDLE else shown
}

private fun AppViewModel.styledCardText(paneId: String, text: String): String? =
    styledCardRead?.takeIf {
        it.target.pane.id == paneId && it.text == text && it.target.isCurrent(it.target.client)
    }?.styled

internal fun AppViewModel.cardParseImpl(paneId: String, text: String): Prompt? {
    val pane = pane(paneId) ?: return null
    clippedCardRead?.takeIf {
        it.target.pane.id == paneId && it.text == text && it.target.isCurrent(it.target.client)
    }?.let { return it.prompt.forCard() }

    if (requiresLivePiQuestion(pane)) return withPiLogRead(currentPiQuestion(pane), current?.id, paneId)?.forCard()
    val parseText = styledCardText(paneId, text) ?: text
    if (pane.agent in OMP_ASK_AGENTS) { ompAskReads; noteOmpAskLog(current?.id, paneId) }
    // 2.2.19: a dialog on screen is read as one before herdr says the pane waits (background agents keep it "working").
    val blocked = com.billmongan.herdrdroid.ui.ChatFallback.effectiveBlocked(cardStatus(pane) == Status.NEEDS_YOU, parseText, pane.agent)
    val card = com.billmongan.herdrdroid.herdr.HermesTelegramPrompt.forPane(detectPrompt(parseText, blocked, pane.agent, versionOf(paneId)), pane)?.forCard()
    // 2.2.15: a tall Claude question the screen shows only part of: the whole of it from Claude's log, to read.
    val raw = if (pane.agent.equals("claude", true))
        com.billmongan.herdrdroid.herdr.withLoggedAskReview(card, parseText, pendingClaudeAsk(current?.id, paneId), clippedClaudeAsk(current?.id, paneId))?.forCard()
    else if (pane.agent in OMP_ASK_AGENTS) withPiLogRead(card, current?.id, paneId) else card
    return applyStructuredCard(current?.id, paneId, pane, raw, cardStatus(pane) == Status.NEEDS_YOU, parseText)
}

internal fun AppViewModel.questionCardForImpl(paneId: String, parsed: Prompt?, agent: String, screenText: String? = null): Prompt? {
    val key = "${current?.id}|$paneId"
    // A pane no read has reached yet (a screen set without one): as before 2.2.2.
    if (parsed?.ompApproval == true && current?.id?.let { ompRedraw(it, paneId, parsed) } == true) return null
    val decision = cardDecisions[key]
    val confirmed = decision?.parsed
    val coherent = if (decision != null && confirmed != null && parsed != null && claudeChatAnswerFits(confirmed, parsed))
        decision.copy(parsed = parsed) else decision
    // 2.2.20: a preview from the background is no read of this visit: its question waits for one.
    val shown = if (!questionConfirm.seen(key) && prefetchedPaneText(paneId) == null) parsed
        else com.billmongan.herdrdroid.herdr.shownCard(parsed, coherent, agent)
    if ((shown == null || shown.unreadQuestion) && pane(paneId)?.agent.equals("claude", true) && screenText != null)
        return com.billmongan.herdrdroid.herdr.claudeReviewPreview(screenText, parsed) ?: shown
    if (shown != null && shown.unreadQuestion && screenText != null &&
        (shown.region == null || shown.region == listOf(com.billmongan.herdrdroid.herdr.UNREAD_SCREEN))) {
        return com.billmongan.herdrdroid.herdr.terminalReviewFallback(agent, screenText)
    }
    return shown
}

/** One read of [paneId]'s screen offered to the question confirmation: the card [cardParse] gives for it. */
internal fun AppViewModel.offerQuestionRead(
    serverId: String?, paneId: String, text: String, countRead: Boolean = true,
    // Replaying a cached screen after the log loads cannot confirm that a submitted question is still open.
    submissionAtStart: AppViewModel.SubmittedQuestion? = null,
): Pair<Prompt?, com.billmongan.herdrdroid.herdr.CardShows> {
    val key = "$serverId|$paneId"
    val pane = pane(paneId)
    val parseText = styledCardText(paneId, text) ?: text
    // A blocked pane can produce a fallback prompt even on a blank screen.
    // Keep the confirmed question as a preview until the pane has readable content.
    val waiting = text.isBlank() && serverId != null && pane != null &&
        (pane.status == Status.NEEDS_YOU && pane.agent == "claude" &&
            cardCache.get(serverId, paneId, pane)?.prompt?.claudeAsk == true ||
            pane.agent == "codex" && cardCache.queuedPreview(serverId, pane) != null)
    val parsed = if (waiting) null else cardParse(paneId, text)
    val read = parsed?.let {
        com.billmongan.herdrdroid.herdr.questionRead(parseText, it, pane?.agent, versionOf(paneId),
            com.billmongan.herdrdroid.ui.ChatFallback.effectiveBlocked(pane?.let(::cardStatus) == Status.NEEDS_YOU, parseText, pane?.agent),
            framed = pane != null && requiresLivePiQuestion(pane))
    }
    // 2.2.20: a preview from the background is no read of this visit: it confirms nothing and counts nothing.
    val result = if (countRead) questionConfirm.decide(key, read) else questionConfirm.preview(key, read)
    val verdict = if (waiting) result.copy(shows = com.billmongan.herdrdroid.herdr.CardShows.READING) else result
    if (verdict.gaveUp) com.billmongan.herdrdroid.diag.DiagLog.log("prompt", "$paneId: the dialog kept changing; showing the newest complete read")
    val d = com.billmongan.herdrdroid.herdr.CardDecision(parsed, verdict)
    if (cardDecisions[key] != d) cardDecisions[key] = d
    if (countRead && serverId != null && pane != null && parsed != null &&
        verdict.shows == com.billmongan.herdrdroid.herdr.CardShows.CARD) checkSubmitted(serverId, pane, parsed, submissionAtStart)
    if (countRead) noteQuestionState(serverId, paneId, parseText, parsed, verdict.shows == com.billmongan.herdrdroid.herdr.CardShows.CARD)
    return parsed to verdict.shows
}

/** The state of the open pane's question after a full read of one visit over one connection (2.2.20). */
internal data class OpenQuestion(val server: String?, val pane: String, val visit: Any, val connection: Any?,
    val state: com.billmongan.herdrdroid.herdr.QuestionState)

private fun AppViewModel.noteQuestionState(serverId: String?, paneId: String, screen: String, parsed: Prompt?, confirmed: Boolean) {
    val pane = pane(paneId)
    val link = herdr?.connectionIdentity
    val was = openQuestion
    // Another pane, another visit or a reconnect starts again.
    if (was == null || was.server != serverId || was.pane != paneId || was.visit != paneVisit || was.connection !== link) questionReads.clear()
    val status = pane?.let(::cardStatus)
    val logged = transcriptPane == paneId && com.billmongan.herdrdroid.ui.TextQuestion.dialogOpenInLog(liveItems, status)
    // 2.2.33: what a short pane hides of a Claude question comes from its log, which a slow link brings after the screen:
    // no fallback for a moment more, so that it does not flash up before the card.
    val logComing = parsed?.claudeAsk == true && parsed.topOffScreen && pendingClaudeAsk(serverId, paneId) == null
    val whole = !logComing && com.billmongan.herdrdroid.herdr.QuestionReads.wholeDialog(screen, pane?.agent)
    val state = questionReads.onRead("$serverId|$paneId", screen, pane?.agent, parsed, confirmed, status == Status.NEEDS_YOU, logged,
        whole = whole, mayWait = status != Status.WORKING)
    if (state == com.billmongan.herdrdroid.herdr.QuestionState.FAILED && (was?.state != state || was.pane != paneId)) {
        val rows = com.billmongan.herdrdroid.ui.ChatFallback.snapshot(screen, 60)
        com.billmongan.herdrdroid.diag.ParserGaps.add(com.billmongan.herdrdroid.diag.ParserGap(System.currentTimeMillis(), pane?.agent ?: "unknown agent", versionOf(paneId), rows,
            com.billmongan.herdrdroid.diag.LinkDiag.serverTag(serverId), height = serverId?.let { screenHeight(it, paneId) } ?: rows.size)
        )
        noteFailure(serverId, paneId, NO_CARD, known = true, screen = screen, mark = rows.joinToString("\n"))
    }
    openQuestion = OpenQuestion(serverId, paneId, paneVisit, link, state)
}

/**
 * What Chat may say about the question on [paneId] when it would draw [prompt]. Before a full read of this visit, and
 * while the pane can't be read (a dropped link), it is still being read.
 */
internal fun AppViewModel.questionState(paneId: String, waits: Boolean, prompt: Prompt?, promptLike: Boolean): com.billmongan.herdrdroid.herdr.QuestionState = when {
    com.billmongan.herdrdroid.herdr.answersItself(prompt) -> com.billmongan.herdrdroid.herdr.QuestionState.READ
    !waits && !promptLike && prompt == null -> com.billmongan.herdrdroid.herdr.QuestionState.NONE
    link == Link.CONNECTED && paneReadProblem == null && paneTextPane == paneId && openQuestion?.let {
        it.server == current?.id && it.pane == paneId && it.visit == paneVisit && it.connection === herdr?.connectionIdentity
    } == true && openQuestion?.state == com.billmongan.herdrdroid.herdr.QuestionState.FAILED -> com.billmongan.herdrdroid.herdr.QuestionState.FAILED
    else -> com.billmongan.herdrdroid.herdr.QuestionState.READING
}

internal fun AppViewModel.voiceCardStillReadingImpl(target: CardTarget): Boolean {
    val id = target.pane.id
    if ((screen as? Screen.Agent)?.paneId != id) return false
    // Fails closed: nothing read yet (or only the opening preview), or a card that isn't confirmed
    // for exactly what the screen shows, whatever the pane's target says.
    val text = openCardText(id) ?: return true
    val parsed = cardParse(id, text)?.takeIf { com.billmongan.herdrdroid.herdr.needsConfirmation(it) } ?: return false
    val key = "${current?.id}|$id"
    val d = cardDecisions[key]
    return !(questionConfirm.seen(key) && d != null && d.parsed == parsed && d.verdict.shows == com.billmongan.herdrdroid.herdr.CardShows.CARD)
}

/** The text the open pane's card is drawn from (2.2.2): its read screen, or the opening preview before one. */
internal fun AppViewModel.openCardText(paneId: String): String? =
    paneText.takeIf { paneTextPane == paneId && it.isNotEmpty() } ?: prefetchedPaneText(paneId)
